package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.ArchiveIngestionRunner
import com.dhhxfggg.pjm.domain.util.ArchivePasswordBook
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * 已落盘压缩包的密码尝试与失败清理行为。
 *
 * 密码本用 [FakePasswordBook] 注入（不依赖 AndroidKeyStore），保证 JVM 下测试绝不空转。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ArchiveIngestionRunnerTest {
    private val context: Application get() = ApplicationProvider.getApplicationContext()

    private class FakePasswordBook(
        private val initial: List<String>,
    ) : ArchivePasswordBook {
        val remembered = mutableListOf<String>()
        val touched = mutableListOf<String>()

        override fun candidates(): List<String> = initial

        override fun remember(password: String) {
            remembered.add(password)
        }

        override fun touch(password: String) {
            touched.add(password)
        }
    }

    private fun writePlainZip(name: String): File {
        val file = File.createTempFile(name, ".zip", context.cacheDir)
        java.util.zip.ZipOutputStream(file.outputStream()).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("payload.txt"))
            zos.write("hello plain".toByteArray())
            zos.closeEntry()
        }
        file.deleteOnExit()
        return file
    }

    private fun writeEncryptedZip(
        name: String,
        password: String,
    ): File {
        val file = File.createTempFile(name, ".zip", context.cacheDir)
        file.delete()
        ZipFile(file, password.toCharArray()).use { zip ->
            val params =
                ZipParameters().apply {
                    fileNameInZip = "secret.txt"
                    isEncryptFiles = true
                    encryptionMethod = EncryptionMethod.ZIP_STANDARD
                }
            zip.addStream(ByteArrayInputStream("secret body".toByteArray()), params)
        }
        file.deleteOnExit()
        return file
    }

    @Test
    fun plainArchiveNeverTouchesSavedPasswordsEvenWhenStoreHasCandidates() =
        runBlocking {
            val plain = writePlainZip("plain")
            val book = FakePasswordBook(listOf("savedpass", "anotherpass"))
            var autoUsed: String? = null
            val outcome =
                ArchiveIngestionRunner.extractWithRememberedPassword(
                    context = context,
                    file = plain,
                    displayName = plain.name,
                    format = SevenZipUtils.ArchiveFormat.ZIP,
                    explicitPassword = null,
                    onAutoPassword = { autoUsed = it },
                    onEntry = { _, input -> input.readBytes() },
                    passwordBook = book,
                )
            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertEquals("明文包必须一次成功，绝不拿密码本逐个试", null, autoUsed)
            assertTrue("明文包不应 touch 或 remember 密码本", book.touched.isEmpty() && book.remembered.isEmpty())
        }

    @Test
    fun explicitPasswordOnPlainZipIsNeverRemembered() =
        runBlocking {
            val plain = writePlainZip("plain-with-pw")
            val book = FakePasswordBook(emptyList())
            val outcome =
                ArchiveIngestionRunner.extractWithRememberedPassword(
                    context = context,
                    file = plain,
                    displayName = plain.name,
                    format = SevenZipUtils.ArchiveFormat.ZIP,
                    explicitPassword = "typedbyuser".toCharArray(),
                    onAutoPassword = {},
                    onEntry = { _, input -> input.readBytes() },
                    passwordBook = book,
                )
            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertTrue("未加密 zip 忽略了密码也能解开：绝不能把这个密码记入密码本", book.remembered.isEmpty())
        }

    @Test
    fun explicitPasswordOnEncryptedZipRememberedOnlyOnSuccess() =
        runBlocking {
            val encrypted = writeEncryptedZip("explicit-enc", "rightpw")
            val bookWrong = FakePasswordBook(emptyList())
            try {
                ArchiveIngestionRunner.extractWithRememberedPassword(
                    context = context,
                    file = encrypted,
                    displayName = encrypted.name,
                    format = SevenZipUtils.ArchiveFormat.ZIP,
                    explicitPassword = "wrongpw".toCharArray(),
                    onAutoPassword = {},
                    onEntry = { _, input -> input.readBytes() },
                    passwordBook = bookWrong,
                )
                fail("错误显式密码必须抛 EncryptedArchiveException")
            } catch (e: SevenZipUtils.EncryptedArchiveException) {
                assertTrue("错误密码绝不能写进密码本", bookWrong.remembered.isEmpty())
            }

            val bookRight = FakePasswordBook(emptyList())
            val outcome =
                ArchiveIngestionRunner.extractWithRememberedPassword(
                    context = context,
                    file = encrypted,
                    displayName = encrypted.name,
                    format = SevenZipUtils.ArchiveFormat.ZIP,
                    explicitPassword = "rightpw".toCharArray(),
                    onAutoPassword = {},
                    onEntry = { _, input -> input.readBytes() },
                    passwordBook = bookRight,
                )
            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertEquals(listOf("rightpw"), bookRight.remembered)
        }

    @Test
    fun failedAttemptRollsBackBothEntitiesAndFailureCounter() =
        runBlocking {
            val entities = mutableListOf<com.dhhxfggg.pjm.data.model.FileEntity>()
            val failedCounter = AtomicInteger(0)
            val outcome =
                ArchiveIngestionRunner.tryPasswordCandidates(
                    context = context,
                    archiveName = "secret.7z",
                    candidates = listOf("wrong", "right"),
                    entities = entities,
                    failedCounter = failedCounter,
                    onAutoPassword = {},
                    extract = { chars ->
                        if (String(chars) == "wrong") {
                            // 模拟「错密码先写出 2 个垃圾文件 + 3 次读流失败」，然后才抛异常
                            repeat(2) { entities.add(fakeEntity("garbage-$it.bin")) }
                            failedCounter.addAndGet(3)
                            throw SevenZipUtils.EncryptedArchiveException("secret.7z")
                        }
                        entities.add(fakeEntity("good.txt"))
                        SevenZipUtils.ExtractOutcome.EXTRACTED
                    },
                )
            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertEquals("失败尝试的实体必须全部回滚", listOf("good.txt"), entities.map { it.name })
            assertEquals("失败尝试累加的 uriFailedCount 必须回滚到 0", 0, failedCounter.get())
        }

    @Test
    fun nonExtractedFailureAlsoRollsBackAndTriesNextCandidate() =
        runBlocking {
            val entities = mutableListOf<com.dhhxfggg.pjm.data.model.FileEntity>()
            val failedCounter = AtomicInteger(0)
            var autoUsed: String? = null
            val outcome =
                ArchiveIngestionRunner.tryPasswordCandidates(
                    context = context,
                    archiveName = "secret.zip",
                    candidates = listOf("bad1", "bad2", "good"),
                    entities = entities,
                    failedCounter = failedCounter,
                    onAutoPassword = { autoUsed = it },
                    extract = { chars ->
                        entities.add(fakeEntity("staged-${String(chars)}.bin"))
                        when (String(chars)) {
                            "bad1" -> {
                                failedCounter.incrementAndGet()
                                SevenZipUtils.ExtractOutcome.FAILED
                            }
                            "bad2" -> {
                                failedCounter.incrementAndGet()
                                throw SevenZipUtils.EncryptedArchiveException("secret.zip")
                            }
                            else -> {
                                // 模拟候选 3 正常成功：不会额外累加 failedCounter（前两次失败累加的已被回滚到 0）
                                SevenZipUtils.ExtractOutcome.EXTRACTED
                            }
                        }
                    },
                )
            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertEquals("good", autoUsed)
            assertEquals(listOf("staged-good.bin"), entities.map { it.name })
            assertEquals(0, failedCounter.get())
        }

    private fun fakeEntity(name: String) =
        com.dhhxfggg.pjm.data.model.FileEntity(
            relativePath = "others/$name",
            name = name,
            size = 10L,
            category = "others",
            lastModified = 1L,
            isImage = false,
            extension = "bin",
            contentHash = null,
        )
}
