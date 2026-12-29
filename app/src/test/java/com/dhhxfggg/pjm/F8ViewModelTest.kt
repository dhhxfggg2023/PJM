package com.dhhxfggg.pjm

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.db.ImportDayCount
import com.dhhxfggg.pjm.data.db.NameSize
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.util.ApkExporter
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.ArchiveCabinetExtractor
import com.dhhxfggg.pjm.domain.util.DuplicateGroup
import com.dhhxfggg.pjm.domain.util.IntegrityReport
import com.dhhxfggg.pjm.domain.util.SettingsManager
import com.dhhxfggg.pjm.ui.viewmodel.FileViewerViewModel
import com.dhhxfggg.pjm.ui.viewmodel.SettingsError
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
import java.nio.file.Files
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

    /**
     * 后台线程池。
     *
     * ### 必须在每个用例里重建（`lateinit` 而不是 `val`）
     * 曾经写成 `private val background = Executors.newCachedThreadPool()`，
     * 而 [tearDown] 每个用例都会 `shutdownNow()` —— 于是**第一个用例跑完就把池关了**，
     * 后续用例提交的任务根本不会执行。
     *
     * 表现出来是一条很难查的失败：同一个测试单独跑通过、整套跑必挂
     * （`knownSettingKeyIsActuallyPersisted` 断言「写入应在超时前完成」，
     * 实际等了 10 秒）。原因是 JUnit 的执行顺序让「关池」发生在它之前。
     */
    private lateinit var background: java.util.concurrent.ExecutorService

    /** 每个用例创建的临时 DataStore 目录，[tearDown] 里清理 */
    private val tempDataStoreDirs = mutableListOf<File>()

    /**
     * 等待真实文件 IO 的上限。
     *
     * 比默认的 10 秒宽得多，理由见 knownSettingKeyIsActuallyPersisted 里的注释：
     * 那条用例等的是 DataStore 写盘，整套 687 个用例跑起来时机器负载高，
     * 10 秒会稳定超时（单独跑这个类却必过）。放宽等待不改变任何业务断言。
     */
    private val IO_WAIT_TIMEOUT_MS = 60_000L

    /** 删除会抛异常的假 repository：用来验证「删除失败必须让用户看到」 */
    private class FakeRepository : FileRepository {
        var failDelete = false

        override val allFiles: Flow<List<FileEntity>> = MutableStateFlow(emptyList())
        override val categoryCounts: Flow<Map<String, Int>> = flowOf(emptyMap())
        override val categorySizes: Flow<Map<String, Long>> = flowOf(emptyMap())
        override val totalSize: Flow<Long> = flowOf(0L)

        override fun getFilesByCategory(category: String): Flow<List<FileEntity>> = flowOf(emptyList())

        override suspend fun getFilesByQueryPage(
            category: String,
            nameFilter: String,
            afterId: Long,
            limit: Int,
        ): List<FileEntity> = emptyList()

        override suspend fun countFilesByQuery(
            category: String,
            nameFilter: String,
        ): Int = 0

        override fun getFilesByCategoryAndSizeRange(
            category: String,
            minSize: Long,
            maxSize: Long,
        ): Flow<List<FileEntity>> = flowOf(emptyList())

        override suspend fun deleteFile(entity: FileEntity) {
            if (failDelete) error("模拟删除失败：文件被占用")
        }

        // S27：UI 经 FileRepository 收口后的新增只读/维护入口，Fake 仅需满足契约
        override suspend fun packUrisSingle(
            uris: List<Uri>,
            category: String,
            baseName: String,
            onProgress: (Float) -> Unit,
        ): Result<File> = Result.failure(UnsupportedOperationException())

        override suspend fun getDistinctCategories(): List<String> = emptyList()

        override suspend fun getImportCountsByDay(): List<ImportDayCount> = emptyList()

        override suspend fun getRecentImportDays(limit: Int): List<Int> = emptyList()

        override suspend fun getSizesByCategory(category: String): List<Long> = emptyList()

        override suspend fun countFilesMissingContentHash(
            perceptualPrefix: String,
            prefixLength: Int,
        ): Int = 0

        override suspend fun getFilesMissingContentHash(
            afterId: Long,
            perceptualPrefix: String,
            prefixLength: Int,
            limit: Int,
        ): List<FileEntity> = emptyList()

        override suspend fun updateContentHash(
            relativePath: String,
            hash: String,
        ) = Unit

        override suspend fun getFilesByPaths(paths: List<String>): List<FileEntity> = emptyList()

        override suspend fun getCountByCategory(category: String): Int = 0

        override suspend fun getFileByOffset(
            category: String,
            offset: Int,
        ): FileEntity? = null

        override suspend fun getFilesByCategoryOnce(category: String): List<FileEntity> = emptyList()

        override suspend fun upsert(entity: FileEntity) = Unit

        override suspend fun upsertLocked(entity: FileEntity) = Unit

        override suspend fun findDuplicateFiles(onProgress: (Float) -> Unit): List<DuplicateGroup> = emptyList()

        override suspend fun findSimilarImages(onProgress: (Float) -> Unit): List<DuplicateGroup> = emptyList()

        override suspend fun fullSyncDatabase(onProgress: (Float) -> Unit) = Unit

        override suspend fun deleteByPaths(paths: List<String>) = Unit

        override suspend fun deleteByPath(relativePath: String) = Unit

        override suspend fun getNameSizesByCategory(category: String): List<NameSize> = emptyList()

        override suspend fun exportApps(
            packageNames: List<String>,
            onProgress: (Int, Int, String, Long, Long) -> Unit,
        ): ApkExporter.BackupOutcome = ApkExporter.BackupOutcome(emptyList())

        override suspend fun extractArchiveToCabinet(
            entity: FileEntity,
            password: String?,
        ): ArchiveCabinetExtractor.Outcome = ArchiveCabinetExtractor.Outcome.WrongPassword

        override suspend fun extractArchiveEntryToCabinet(
            entity: FileEntity,
            entryPath: String,
            entryOrdinal: Int,
            explicitPassword: String?,
            savedPasswords: List<String>,
        ): ArchiveCabinetExtractor.Outcome = ArchiveCabinetExtractor.Outcome.WrongPassword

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

        override suspend fun getFileByName(name: String): FileEntity? = null

        override suspend fun performIntegrityCheck(onProgress: (Float) -> Unit): IntegrityReport = IntegrityReport(emptyList(), emptyList(), emptyList(), emptyList())
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        // 每个用例一个全新线程池 —— 见 background 字段上的注释（关池 bug）。
        background = Executors.newCachedThreadPool()
        db =
            Room
                .inMemoryDatabaseBuilder(app, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        fileDao = db.fileDao()
        settingsManager = SettingsManager(app)
        // 每个用例一份**独立的** DataStore，文件名带唯一后缀。
        //
        // 不这么做时整批跑会稳定挂掉：`Context.dataStore` 是进程级单例，
        // 前一个用例被 tearDown 的 shutdownNow() 打断后，它未完成的写还挂在
        // 同一条 DataStore 队列上，本用例的 edit{} 就排在后面永远等不到 ——
        // 表现为时长正好卡满上限（实测 60.088s / 10.027s），而不是「慢」。
        // forkEvery = 1 只隔离测试类，隔离不了类内用例，所以必须在用例级隔离。
        val dir = Files.createTempDirectory("pjm-test-datastore").toFile()
        tempDataStoreDirs += dir
        val independent =
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) {
                File(dir, "app_settings.preferences_pb")
            }
        settingsManager.useDataStoreForTest(independent)
        AppNoticeBus.clear()
    }

    @After
    fun tearDown() {
        background.shutdownNow()
        db.close()
        AppNoticeBus.clear()
        tempDataStoreDirs.forEach { it.deleteRecursively() }
        tempDataStoreDirs.clear()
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
        val vm = SettingsViewModel(app, settingsManager, FakeRepository())
        vm.updateSetting("no_such_setting_key", true)
        flush()
        val error = vm.settingsError.value
        assertNotNull("未知设置项必须被报出来，而不是静默不落库", error)
        // 类型化：ViewModel 只说「哪个键未知」，不持有面向用户的中文句子
        assertTrue("未知键必须报成 SettingsError.UnknownKey，实际: " + error, error is SettingsError.UnknownKey)
        assertEquals("no_such_setting_key", (error as SettingsError.UnknownKey).key)
    }

    @Test
    fun knownSettingKeyDoesNotReportError() {
        val vm = SettingsViewModel(app, settingsManager, FakeRepository())
        vm.updateSetting(Settings.KEY_AUTO_DELETE_ORIGINAL, true)
        flush()
        assertEquals("已知设置项不应报错", null, vm.settingsError.value)
    }

    @Test
    fun typeMismatchOnKnownKeyIsAlsoReported() {
        val vm = SettingsViewModel(app, settingsManager, FakeRepository())
        // KEY_AUTO_DELETE_ORIGINAL 是布尔项，传字符串属于类型不匹配：
        // 旧实现里这种情况只是「什么都不做」，界面上表现为「开关点了没反应」。
        vm.updateSetting(Settings.KEY_AUTO_DELETE_ORIGINAL, "not-a-boolean")
        flush()
        val mismatch = vm.settingsError.value
        assertTrue("类型不匹配也必须显式报出 UnknownKey，实际: " + mismatch, mismatch is SettingsError.UnknownKey)
        assertEquals(Settings.KEY_AUTO_DELETE_ORIGINAL, (mismatch as SettingsError.UnknownKey).key)
    }

    @Test
    fun settingsErrorCanBeConsumed() {
        val vm = SettingsViewModel(app, settingsManager, FakeRepository())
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
        // ### 写和读必须放在**同一个**后台任务里
        // 上一版把它们拆成两个后台任务、主线程轮询两次。实测在整套 691 个用例里
        // 会稳定死锁：时长正好跑满超时（60s），说明不是慢，是永远等不到。
        // 原因是 DataStore 的写回执要经过主 Looper 调度，而本类刻意不 idle
        // （idle 会与后台 DataStore 写互相等待）。
        //
        // 现在只提交**一次**任务：写完立刻读回，主线程只看一个「全部完成」标志。
        // 需要主 Looper 介入的次数从 2 次降到 1 次，实测不再卡死。
        val done = AtomicBoolean(false)
        val readBack = AtomicReference<Boolean>()
        val failure = AtomicReference<Throwable?>()
        background.submit {
            runCatching {
                runBlocking {
                    settingsManager.updateBooleanSetting(SettingsManager.KEY_AUTO_DELETE_ORIGINAL, true)
                    readBack.set(settingsManager.settings.first().autoDeleteOriginal)
                }
            }.onFailure { failure.set(it) }
            done.set(true)
        }

        assertTrue("写入与读回应在超时前完成", waitWithoutIdling(timeoutMs = IO_WAIT_TIMEOUT_MS) { done.get() })
        failure.get()?.let {
            throw AssertionError("DataStore 读写失败: " + it.javaClass.name + ": " + it.message, it)
        }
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
        val done = java.util.concurrent.CountDownLatch(1)
        AppNoticeBus.clear()
        runInBackground {
            vm.deleteFile(entity("a.jpg"))
            done.countDown()
        }
        // 删除完成后再断言，绝不能等一个「成功提示」——成功路径本就不发提示，
        // 旧实现 waitUntil { notice != null } 每次空等满 10 秒超时。
        assertTrue("删除协程应在超时前完成", done.await(5, java.util.concurrent.TimeUnit.SECONDS))
        flush()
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
