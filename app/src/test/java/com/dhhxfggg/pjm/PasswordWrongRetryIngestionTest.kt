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
import com.dhhxfggg.pjm.domain.util.SettingKeys
import com.dhhxfggg.pjm.domain.util.SettingsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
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
 * 贯通 IngestionArchiveHelper → IngestionEngine → OperationResult.PasswordRequired 的密码错误判据：
 * 首次未给密码（passwordChars == null）isWrongPassword=false；
 * 用户显式提交密码但解压仍抛 EncryptedArchiveException 时 isWrongPassword=true。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PasswordWrongRetryIngestionTest {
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
    fun firstPromptIsNotWrongPasswordButExplicitWrongRetryIsMarkedWrong() =
        runBlocking {
            val emitted = mutableListOf<OperationResult>()
            val scope = CoroutineScope(Dispatchers.Unconfined)
            val job =
                scope.launch {
                    CabinetManager.operationResults.collect { emitted.add(it) }
                }
            try {
                yield()
                val dir = File(context.cacheDir, "wrong_pw_" + System.nanoTime()).apply { mkdirs() }
                val zip = File(dir, "wrong_secret.zip")
                ZipFile(zip, "rightpass".toCharArray()).use { z ->
                    val params =
                        ZipParameters().apply {
                            fileNameInZip = "inner.txt"
                            isEncryptFiles = true
                            encryptionMethod = EncryptionMethod.ZIP_STANDARD
                        }
                    z.addStream(ByteArrayInputStream("secret body".toByteArray()), params)
                }
                val bytes = zip.readBytes()
                val uri = Uri.parse("content://wrong-pw.test/wrong_secret.zip")
                shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) as java.io.InputStream }

                val first = IngestionEngine.store(context = context, uris = listOf(uri), fileDao = db.fileDao(), password = null)
                assertEquals(0, first.failed)
                val firstReq = emitted.filterIsInstance<OperationResult.PasswordRequired>().lastOrNull()
                assertTrue("首次加密压缩包必须发出 PasswordRequired", firstReq != null)
                assertFalse("首次索要密码不得标记为密码错误", firstReq!!.isWrongPassword)

                val second = IngestionEngine.store(context = context, uris = listOf(uri), fileDao = db.fileDao(), password = "wrongpass")
                assertEquals("密码错误不得入库原包或伪报成功", 0, second.imported)
                val wrongReq = emitted.filterIsInstance<OperationResult.PasswordRequired>().lastOrNull()
                assertTrue("密码错误重试后必须再次发出 PasswordRequired", wrongReq != null && wrongReq !== firstReq)
                assertEquals(listOf(uri), wrongReq!!.uris)
                assertTrue("显式提交密码后仍抛密码异常必须标记 isWrongPassword=true", wrongReq.isWrongPassword)
            } finally {
                job.cancel()
            }
        }
}
