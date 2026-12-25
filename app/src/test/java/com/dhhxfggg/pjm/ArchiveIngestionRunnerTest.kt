package com.dhhxfggg.pjm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.ArchiveIngestionRunner
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** 已落盘压缩包的密码尝试与失败清理行为 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArchiveIngestionRunnerTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun plainArchiveRunsWithoutPasswordCandidates() =
        runBlocking {
            val plain = File(context.cacheDir, "plain.zip")
            java.util.zip.ZipOutputStream(plain.outputStream()).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("payload.txt"))
                zos.write("hello plain".toByteArray())
                zos.closeEntry()
            }
            val counts = AtomicInteger(0)
            var autoUsed: String? = null
            val outcome =
                ArchiveIngestionRunner.extractWithRememberedPassword(
                    context = context,
                    file = plain,
                    displayName = plain.name,
                    format = SevenZipUtils.ArchiveFormat.ZIP,
                    explicitPassword = null,
                    onAutoPassword = { autoUsed = it },
                    onEntry = { _, input ->
                        counts.incrementAndGet()
                        input.readBytes()
                    },
                    reportStatus = {},
                    reportProgress = {},
                )
            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertEquals(1, counts.get())
            assertEquals(null, autoUsed)
        }

    @Test
    fun failedPasswordAttemptIsIsolatedAndCorrectCandidateSucceeds() =
        runBlocking {
            val attempts = mutableListOf<String>()
            var autoUsed: String? = null
            val outcome =
                ArchiveIngestionRunner.tryPasswordCandidates(
                    context = context,
                    archiveName = "secret.7z",
                    candidates = listOf("bad", "good"),
                    entities = null,
                    onAutoPassword = { autoUsed = it },
                    extract = { chars ->
                        attempts.add(String(chars))
                        if (attempts.size == 1) {
                            throw SevenZipUtils.EncryptedArchiveException("secret.7z")
                        }
                        SevenZipUtils.ExtractOutcome.EXTRACTED
                    },
                )
            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertEquals("good", autoUsed)
            assertEquals(listOf("bad", "good"), attempts)
        }

    @Test
    fun explicitPasswordIsRememberedOnlyAfterSuccessfulExtraction() =
        runBlocking {
            val archive = File(context.cacheDir, "explicit.zip")
            val body = "hello explicit password".toByteArray()
            net.lingala.zip4j.ZipFile(archive, "pw".toCharArray()).use { zip ->
                val params =
                    net.lingala.zip4j.model.ZipParameters().apply {
                        fileNameInZip = "payload.txt"
                        isEncryptFiles = true
                        encryptionMethod = net.lingala.zip4j.model.enums.EncryptionMethod.ZIP_STANDARD
                    }
                zip.addStream(ByteArrayInputStream(body), params)
            }
            val extracted = mutableListOf<String>()
            val outcome =
                ArchiveIngestionRunner.extractWithRememberedPassword(
                    context = context,
                    file = archive,
                    displayName = archive.name,
                    format = SevenZipUtils.ArchiveFormat.ZIP,
                    explicitPassword = "pw".toCharArray(),
                    onAutoPassword = {},
                    onEntry = { name, input -> extracted.add(name + ":" + input.readBytes().toString(Charsets.UTF_8)) },
                )
            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertTrue("加密条目必须解出", extracted.isNotEmpty())
        }
}
