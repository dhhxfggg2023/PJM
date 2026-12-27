package com.dhhxfggg.pjm

import android.app.Application
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetTasks
import com.dhhxfggg.pjm.domain.util.IngestionEngine
import com.dhhxfggg.pjm.domain.util.OperationResult
import com.dhhxfggg.pjm.domain.util.ProgressChains
import com.dhhxfggg.pjm.domain.util.SettingKeys
import com.dhhxfggg.pjm.domain.util.SettingsManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

/**
 * 导入加密压缩包缺密码时：
 * 1. 必须发出携带**真实 URI** 的 `OperationResult.PasswordRequired`（不是 emptyList），使 `CryptoViewModel` 能入队弹密码框；
 * 2. 不得把「需要密码」误计为「解压失败」，也不入库原压缩包；
 * 3. 随后用 `password` 重试时成功入库（`retryWithPassword` 闭环）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ArchivePasswordRetryFlowTest {
    private val context: Application get() = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        CabinetTasks.resetForTest()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        runBlocking { SettingsManager(context).updateBooleanSetting(SettingKeys.ARCHIVE_AUTO_EXTRACTION, true) }
    }

    @After
    fun tearDown() {
        runBlocking { SettingsManager(context).updateBooleanSetting(SettingKeys.ARCHIVE_AUTO_EXTRACTION, true) }
        db.close()
        CabinetTasks.resetForTest()
    }

    @Test
    fun encryptedZipWithoutPasswordEmitsPasswordRequiredWithRealUriAndRetriesSuccessfully() =
        runBlocking {
            val emitted = mutableListOf<OperationResult>()
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
            val job =
                scope.launch {
                    CabinetManager.operationResults.collect { emitted.add(it) }
                }
            kotlinx.coroutines.yield()
            val dir = File(context.cacheDir, "retry_flow_" + System.nanoTime()).apply { mkdirs() }
            val zip = File(dir, "secret_flow.zip")
            ZipFile(zip, "flowpass".toCharArray()).use { z ->
                val params =
                    ZipParameters().apply {
                        fileNameInZip = "flow.txt"
                        isEncryptFiles = true
                        encryptionMethod = EncryptionMethod.ZIP_STANDARD
                    }
                z.addStream(ByteArrayInputStream("encrypted flow body".toByteArray()), params)
            }
            val bytes = zip.readBytes()
            val uri = Uri.parse("content://flow.test/secret_flow.zip")
            shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) as java.io.InputStream }

            val first = IngestionEngine.store(context = context, uris = listOf(uri), fileDao = db.fileDao(), password = null)
            assertEquals("需要密码不能计入解压失败", 0, first.failed)
            assertEquals("缺密码时不得入库任何内容", 0, first.imported)
            val waiting = CabinetManager.activeTasks.value.firstOrNull { it.taskId == CabinetTasks.TASK_STORE }
            assertTrue("等待密码时进度横幅必须仍在", waiting != null)
            assertEquals("等待密码时不能标红为失败", false, waiting!!.isError)
            assertFalse("还在等密码，链路没有完成，绝不能显示 100%", waiting.progress >= 1f)
            assertEquals(ProgressChains.INGESTION, waiting.stages)

            val result = emitted.lastOrNull()
            assertTrue("必须发出 PasswordRequired，实际=$result", result is OperationResult.PasswordRequired)
            result as OperationResult.PasswordRequired
            assertEquals("uris 绝不能是 emptyList，否则 CryptoViewModel 不弹密码框", listOf(uri), result.uris)

            // 模拟 CryptoViewModel.retryWithPassword(password)：带着用户输入的密码重试
            val second = IngestionEngine.store(context = context, uris = result.uris, fileDao = db.fileDao(), password = "flowpass")
            assertEquals(1, second.imported)
            assertEquals(0, second.failed)
            val done = CabinetManager.activeTasks.value.firstOrNull { it.taskId == CabinetTasks.TASK_STORE }
            assertTrue("导入完成后进度横幅必须带分色阶段", done != null)
            assertEquals(1f, done!!.progress, 0.0001f)
            assertEquals(ProgressChains.INGESTION, done.stages)
            val names =
                db
                    .fileDao()
                    .getAllFiles()
                    .first()
                    .map { it.name }
            assertEquals(listOf("flow.txt"), names)
            job.cancel()
        }
}
