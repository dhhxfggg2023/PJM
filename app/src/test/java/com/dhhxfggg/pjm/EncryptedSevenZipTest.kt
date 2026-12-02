package com.dhhxfggg.pjm

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 加密 7z 的密码路径回归测试（走 [SevenZipUtils.extractArchive] 真实生产路径）。
 *
 * 修复前的两层缺陷：
 * 1. 无密码时 SevenZFile 不报错，条目照常枚举并可读，直到把解密出的乱码喂给 LZMA2 才抛
 *    CorruptedInputException("Compressed data is corrupt") —— 消息里没有 password/decrypt，
 *    isPasswordError 全部落空，加密 7z 被判成「解压失败」，原包按普通文件进 others；
 * 2. 输入错误密码时同样是这条路径，用户永远回到不到密码框。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EncryptedSevenZipTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun buildEncrypted7z(
        password: String,
        content: String,
    ): File {
        val dir = File(context.cacheDir, "enc7z_" + System.nanoTime())
        dir.mkdirs()
        val f = File(dir, "secret.7z")
        SevenZOutputFile(f, password.toCharArray()).use { out ->
            out.setContentCompression(SevenZMethod.LZMA2)
            val e =
                SevenZArchiveEntry().apply {
                    name = "payload.txt"
                    setSize(content.toByteArray().size.toLong())
                }
            out.putArchiveEntry(e)
            out.write(content.toByteArray())
            out.closeArchiveEntry()
        }
        return f
    }

    @Test
    fun encrypted7zWithoutPasswordAsksForPassword() {
        val archive = buildEncrypted7z("secret", "seven zip body")
        try {
            runBlocking {
                SevenZipUtils.extractArchive(context = context, uri = Uri.fromFile(archive)) { _, input ->
                    input.readBytes()
                }
            }
            fail("无密码解压加密 7z 必须抛 EncryptedArchiveException 以触发密码弹窗")
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            assertEquals("secret.7z", e.fileName)
        }
    }

    @Test
    fun encrypted7zWithCorrectPasswordExtractsContent() {
        val body = "seven zip body"
        val archive = buildEncrypted7z("secret", body)
        val extracted = mutableMapOf<String, String>()
        val outcome =
            runBlocking {
                SevenZipUtils.extractArchive(
                    context = context,
                    uri = Uri.fromFile(archive),
                    password = "secret".toCharArray(),
                ) { name, input ->
                    extracted[name] = input.readBytes().toString(Charsets.UTF_8)
                }
            }
        assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
        assertTrue("必须解出条目，实际=$extracted", extracted.isNotEmpty())
        assertEquals(body, extracted.values.first())
    }

    @Test
    fun encrypted7zWithWrongPasswordAsksAgain() {
        val archive = buildEncrypted7z("secret", "seven zip body")
        try {
            runBlocking {
                // 必须真的把流读干：7z 的密码错误只有读内容时才暴露，
                // 只拿流不读等于什么都没验（真实入库路径由 digestFileToEntity 读干）。
                SevenZipUtils.extractArchive(
                    context = context,
                    uri = Uri.fromFile(archive),
                    password = "wrong".toCharArray(),
                ) { _, input -> input.readBytes() }
            }
            fail("错误密码必须重新抛 EncryptedArchiveException 让用户重输")
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            assertEquals("secret.7z", e.fileName)
        }
    }
}
