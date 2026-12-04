package com.dhhxfggg.pjm

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.SettingsManager
import com.dhhxfggg.pjm.ui.viewmodel.FileViewerViewModel
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * ViewModel 层的接线测试（#259）。
 *
 * 全项目原先**没有任何一条测试覆盖 ViewModel 层**（16 个 ViewModel 零测试）：
 * 只有纯函数被测，接线层无测试。于是这些只有接线层才会出问题的地方长期没人守：
 *  - `SettingsViewModel.updateSetting` 的未知 key 与类型不匹配（#151）
 *  - `FileViewerViewModel` 单删失败时的提示（#141）
 *
 * 这里用真实 DataStore（SettingsManager）+ 真实 Room（内存库）+ 假 repository 覆盖这两条。
 *
 * ### Robolectric 下的并发要点
 * - 主 Looper 默认是 PAUSED，必须显式 `idle()` 才能让续体跑起来；
 * - `viewModelScope` 与 `withContext(Dispatchers.Main)` 都要回到主线程 ——
 *   所以阻塞式的工作必须放到**后台线程**，而主线程只负责 idle；
 * - 后台线程一旦切到 Main 又被主线程 join，就成了死锁（这正是初版测试的失败原因）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class F8ViewModelTest {
    private lateinit var app: Application
    private lateinit var db: AppDatabase
    private lateinit var fileDao: FileDao
    private lateinit var settingsManager: SettingsManager

    private val background = Executors.newCachedThreadPool()

    /** 删除会抛异常的假 repository：用来验证「删除失败必须让用户看到」 */
    private class FakeRepository : FileRepository {
        var failDelete = false

        override val allFiles: Flow<List<FileEntity>> = MutableStateFlow(emptyList())
        override val categoryCounts: Flow<Map<String, Int>> = flowOf(emptyMap())
        override val categorySizes: Flow<Map<String, Long>> = flowOf(emptyMap())
        override val totalSize: Flow<Long> = flowOf(0L)

        override fun getFilesByCategory(category: String): Flow<List<FileEntity>> = flowOf(emptyList())

        override fun getFilesByCategoryAndSizeRange(
            category: String,
            minSize: Long,
            maxSize: Long,
        ): Flow<List<FileEntity>> = flowOf(emptyList())

        override suspend fun deleteFile(entity: FileEntity) {
            if (failDelete) error("模拟删除失败：文件被占用")
        }

        override suspend fun deleteFiles(entities: List<FileEntity>) {
            if (failDelete) error("模拟删除失败：文件被占用")
        }

        override suspend fun initialize(onProgress: (Float) -> Unit) {}

        override suspend fun syncDatabase() {}

        override suspend fun updateDisplayName(
            relativePath: String,
            name: String,
        ) {}

        override suspend fun backfillAudioNames() {}

        override suspend fun getRandomFileByCategory(category: String): FileEntity? = null

        override suspend fun getCoverFile(
            category: String,
            daySeed: Int?,
        ): FileEntity? = null

        override suspend fun totalFileCount(): Long = 0L

        override suspend fun getLatestFileByCategory(category: String): FileEntity? = null

        override suspend fun storeFiles(
            uris: List<Uri>,
            password: String?,
            onStatus: (String) -> Unit,
            onProgress: (Float) -> Unit,
            onUnsupported: (Uri, String) -> Unit,
        ) = error("未使用")

        override suspend fun packAndEncrypt(
            uris: List<Uri>,
            onProgress: (Float) -> Unit,
        ): Result<Int> = error("未使用")

        override suspend fun getNextCabinetPath(
            category: String,
            originalName: String,
        ): File = error("未使用")

        override suspend fun extractPjmToCabinet(entity: FileEntity) {}

        override suspend fun getFileByPath(relativePath: String): FileEntity? = null

        override suspend fun performIntegrityCheck(onProgress: (Float) -> Unit): Map<String, List<FileEntity>> = emptyMap()
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(app, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        fileDao = db.fileDao()
        settingsManager = SettingsManager(app)
        AppNoticeBus.clear()
    }

    @After
    fun tearDown() {
        background.shutdownNow()
        db.close()
        AppNoticeBus.clear()
    }

    /** 让主 Looper 队列里已排队的任务跑完（Robolectric 的 PAUSED 模式必须显式 idle） */
    private fun flush() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    /**
     * 轮询等待条件成立。
     *
     * 主线程只做两件事：idle 主 Looper（让 Main.immediate 的续体跑起来）+ 短暂休眠让出 CPU。
     * 阻塞式工作一律放后台线程，否则两者互等。
     */
    private fun waitUntil(
        timeoutMs: Long = 10_000,
        predicate: () -> Boolean,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            flush()
            if (predicate()) return true
            Thread.sleep(20)
        }
        flush()
        return predicate()
    }

    /**
     * Poll until the condition holds, WITHOUT idling the main looper.
     *
     * Idling the Robolectric main looper while a DataStore write runs on a
     * background thread deadlocks: the main thread waits for the write, and the
     * write waits for the main looper to make progress. Measured symptom: the
     * write never returns and the test hits the 10s timeout.
     */
    private fun waitWithoutIdling(
        timeoutMs: Long = 10_000,
        predicate: () -> Boolean,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return true
            Thread.sleep(20)
        }
        return predicate()
    }

    /** 在后台线程跑一段挂起代码（不阻塞调用方） */
    private fun runInBackground(block: suspend () -> Unit) {
        background.submit {
            runCatching { runBlocking { block() } }
        }
    }

    // ---------------- #151 未知设置项 ----------------

    @Test
    fun unknownSettingKeyIsReportedInsteadOfSilentlyIgnored() {
        val vm = SettingsViewModel(app, settingsManager, FakeRepository(), fileDao)
        vm.updateSetting("no_such_setting_key", true)
        flush()
        val error = vm.settingsError.value
        assertNotNull("未知设置项必须被报出来，而不是静默不落库", error)
        assertTrue("错误信息里应含出问题的 key: " + error, error!!.contains("no_such_setting_key"))
    }

    @Test
    fun knownSettingKeyDoesNotReportError() {
        val vm = SettingsViewModel(app, settingsManager, FakeRepository(), fileDao)
        vm.updateSetting(Settings.KEY_AUTO_DELETE_ORIGINAL, true)
        flush()
        assertEquals("已知设置项不应报错", null, vm.settingsError.value)
    }

    @Test
    fun typeMismatchOnKnownKeyIsAlsoReported() {
        val vm = SettingsViewModel(app, settingsManager, FakeRepository(), fileDao)
        // KEY_AUTO_DELETE_ORIGINAL 是布尔项，传字符串属于类型不匹配：
        // 旧实现里这种情况只是「什么都不做」，界面上表现为「开关点了没反应」。
        vm.updateSetting(Settings.KEY_AUTO_DELETE_ORIGINAL, "not-a-boolean")
        flush()
        assertNotNull("类型不匹配也必须显式报出", vm.settingsError.value)
    }

    @Test
    fun settingsErrorCanBeConsumed() {
        val vm = SettingsViewModel(app, settingsManager, FakeRepository(), fileDao)
        vm.updateSetting("bad_key_2", 1)
        flush()
        assertNotNull(vm.settingsError.value)
        vm.consumeSettingsError()
        assertEquals("消费后必须清空", null, vm.settingsError.value)
    }

    @Test
    fun knownSettingKeyIsActuallyPersisted() {
        // 直接走 SettingsManager 的写入路径（挂起、可等待），不经过 ViewModel 的
        // viewModelScope —— 后者在 Robolectric 的 PAUSED 主 Looper 下需要额外冲队列，
        // 断言会变成竞态。这里要钉的是「设置确实落库、且能被读回来」这条数据契约。
        //
        // 写入与读回都必须放后台线程。Robolectric 的主 Looper 默认 PAUSED，
        // 主线程一旦被 runBlocking 占住就不再推进，DataStore 的写就永远等不到回执 ——
        // 实测表现为「这条用例单独跑通过、与别的测试类一起跑必挂死」。
        // 主线程只负责 idle 与轮询，正是本类头注释写的那条规则。
        val writeError = AtomicReference<Throwable?>()
        val written = AtomicBoolean(false)
        background.submit {
            runCatching { runBlocking { settingsManager.updateBooleanSetting(SettingsManager.KEY_AUTO_DELETE_ORIGINAL, true) } }
                .onFailure { writeError.set(it) }
            written.set(true)
        }
        assertTrue("写入应在超时前完成", waitWithoutIdling { written.get() })
        writeError.get()?.let { throw AssertionError("写入 DataStore 失败: " + it.javaClass.name + ": " + it.message, it) }

        val readError = AtomicReference<Throwable?>()
        val readBack = AtomicReference<Boolean>()
        background.submit {
            runCatching { runBlocking { readBack.set(settingsManager.settings.first().autoDeleteOriginal) } }
                .onFailure { readError.set(it) }
        }
        assertTrue("读回应在超时前完成", waitWithoutIdling { readBack.get() != null })
        readError.get()?.let { throw AssertionError("读回 DataStore 失败: " + it.javaClass.name + ": " + it.message, it) }
        assertTrue("设置必须真的落库", readBack.get() == true)
    }

    // ---------------- #141 单删失败必须提示 ----------------

    @Test
    fun singleDeleteFailurePostsAVisibleNotice() {
        val repo = FakeRepository()
        repo.failDelete = true
        val vm = FileViewerViewModel(app, repo)
        AppNoticeBus.clear()
        // deleteFile 是 suspend：放到后台线程跑，主线程留给 flush()
        runInBackground { vm.deleteFile(entity("a.jpg")) }
        val shown = waitUntil { AppNoticeBus.currentOrNull() != null }
        val notice = AppNoticeBus.currentOrNull()
        assertTrue("单删失败必须让用户看到（原来只写日志，界面一片安静）", shown)
        assertNotNull(notice)
        assertEquals("必须是警告语气", AppNoticeBus.Tone.Warning, notice!!.tone)
    }

    @Test
    fun batchDeleteFailurePostsAVisibleNotice() {
        val repo = FakeRepository()
        repo.failDelete = true
        val vm = FileViewerViewModel(app, repo)
        AppNoticeBus.clear()
        runInBackground { vm.deleteFiles(listOf(entity("a.jpg"), entity("b.jpg"))) }
        val shown = waitUntil { AppNoticeBus.currentOrNull() != null }
        assertTrue("批量删除失败必须让用户看到", shown)
    }

    @Test
    fun successfulDeletePostsNoWarningNotice() {
        val repo = FakeRepository()
        repo.failDelete = false
        val vm = FileViewerViewModel(app, repo)
        AppNoticeBus.clear()
        runInBackground { vm.deleteFile(entity("a.jpg")) }
        waitUntil { AppNoticeBus.currentOrNull() != null }
        val notice = AppNoticeBus.currentOrNull()
        assertTrue(
            "删除成功时不应弹失败提示（实际: " + notice?.title + "）",
            notice == null || notice.tone != AppNoticeBus.Tone.Warning,
        )
    }

    private fun entity(name: String) =
        FileEntity(
            relativePath = "images/" + name,
            name = name,
            size = 100L,
            category = "images",
            lastModified = 1_700_000_000_000L,
            isImage = true,
            extension = "jpg",
            contentHash = null,
            importedAt = 1_700_000_000_000L,
        )
}
