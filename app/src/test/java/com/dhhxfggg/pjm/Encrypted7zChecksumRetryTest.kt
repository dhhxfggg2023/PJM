package com.dhhxfggg.pjm

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.ArchiveIngestionRunner
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 错误密码偶发走的「校验和失败」分支必须仍然触发密码重试，
 * 而不是被归类成 FAILED 让正确密码失去重试机会。
 *
 * 7z 的 AES 不校验密码：错误密码解出的乱码交给 LZMA2，
 * 多数情况下抛 CorruptedInputException（已被识别），
 * 少数情况下绕过 LZMA2、在条目校验和处抛
 * IOException("Checksum verification failed.")。
 * 这份 157 字节的固定夹具稳定复现后者。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Encrypted7zChecksumRetryTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun checksumFailureIsRecognizedAsSevenZContentCorruption() {
        // 错误密码解出的乱码偶尔骗过 LZMA2、在条目校验和处失败；
        // 这条消息没有 password/decrypt 字样，必须单独识别，否则会漏掉重试。
        assertTrue(SevenZipUtils.isSevenZContentCorruption(java.io.IOException("Checksum verification failed.")))
        assertTrue(SevenZipUtils.isSevenZContentCorruption(java.io.IOException("checksum verification FAILED")))
        assertFalse(SevenZipUtils.isSevenZContentCorruption(java.io.IOException("disk full")))
    }

    @Test
    fun wrongPasswordChecksumFailureRetriesWithCorrectPassword() =
        runBlocking {
            val bytes =
                javaClass.classLoader!!.getResourceAsStream("sevenz-wrong-password-checksum.7z").use { it!!.readBytes() }
            val archive = File(context.cacheDir, "checksum-retry.7z")
            archive.writeBytes(bytes)

            val extracted = mutableMapOf<String, String>()
            var usedPassword: String? = null
            val outcome =
                ArchiveIngestionRunner.tryPasswordCandidates(
                    context = context,
                    archiveName = "checksum-retry.7z",
                    candidates = listOf("wrongpass", "rightpass"),
                    entities = null,
                    onAutoPassword = { usedPassword = it },
                ) { chars ->
                    SevenZipUtils.extractArchive(
                        context = context,
                        uri = Uri.fromFile(archive),
                        password = chars,
                    ) { name, input -> extracted[name] = input.readBytes().toString(Charsets.UTF_8) }
                }

            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertEquals("rightpass", usedPassword)
            assertEquals("seven zip body", extracted.values.first())
            assertTrue("必须解出条目", extracted.isNotEmpty())
        }
}
