package com.dhhxfggg.pjm

import android.content.Context
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 加密压缩包的真机回归测试：与 app/src/test 下的同名测试同源，
 * 但跑在真实 Android 运行时（而非 Robolectric 的影子实现）上，
 * 用来确认设备上「无密码要密码 / 密码对能解开 / 密码错再要一次」三条路径都成立。
 */
@RunWith(AndroidJUnit4::class)
class EncryptedArchiveDeviceTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun newDir(tag: String): File = File(context.cacheDir, tag + "_" + System.nanoTime()).apply { mkdirs() }

    private fun buildAesZip(
        password: String,
        body: String,
    ): File {
        val dir = newDir("devzip")
        val payload = File(dir, "payload.txt").apply { writeText(body) }
        val zip = File(dir, "secret.zip")
        ZipFile(zip, password.toCharArray()).use { zf ->
            val p =
                ZipParameters().apply {
                    isEncryptFiles = true
                    encryptionMethod = EncryptionMethod.AES
                    aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                }
            zf.addFile(payload, p)
        }
        return zip
    }

    private fun buildEncrypted7z(
        password: String,
        body: String,
    ): File {
        val dir = newDir("dev7z")
        val bytes = body.toByteArray()
        val archive = File(dir, "secret.7z")
        SevenZOutputFile(archive, password.toCharArray()).use { out ->
            out.setContentCompression(SevenZMethod.LZMA2)
            val e =
                SevenZArchiveEntry().apply {
                    name = "payload.txt"
                    size = bytes.size.toLong()
                }
            out.putArchiveEntry(e)
            out.write(bytes)
            out.closeArchiveEntry()
        }
        return archive
    }

    @Test
    fun encryptedZipAsksForPasswordThenExtracts() {
        val body = "device-zip-body"
        val zip = buildAesZip("secret123", body)
        try {
            runBlocking {
                SevenZipUtils.extractArchive(context, Uri.fromFile(zip)) { _, input -> input.readBytes() }
            }
            fail("无密码解压加密 ZIP 必须请求密码")
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            assertEquals("secret.zip", e.fileName)
        }
        val out = mutableListOf<String>()
        val outcome =
            runBlocking {
                SevenZipUtils.extractArchive(context, Uri.fromFile(zip), password = "secret123".toCharArray()) { _, input ->
                    out.add(input.readBytes().toString(Charsets.UTF_8))
                }
            }
        assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
        assertEquals(body, out.first())
    }

    @Test
    fun encrypted7zAsksForPasswordThenExtracts() {
        val body = "device-7z-body"
        val archive = buildEncrypted7z("secret123", body)
        try {
            runBlocking {
                SevenZipUtils.extractArchive(context, Uri.fromFile(archive)) { _, input -> input.readBytes() }
            }
            fail("无密码解压加密 7z 必须请求密码")
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            assertEquals("secret.7z", e.fileName)
        }
        val out = mutableListOf<String>()
        val outcome =
            runBlocking {
                SevenZipUtils.extractArchive(context, Uri.fromFile(archive), password = "secret123".toCharArray()) { _, input ->
                    out.add(input.readBytes().toString(Charsets.UTF_8))
                }
            }
        assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
        assertEquals(body, out.first())
    }

    @Test
    fun contentOnlyEncryptedRarAsksForPassword() {
        // 只加密文件内容（不是加密头）的 RAR：旧实现只看 isEncrypted，漏判这类包
        val dir = File(context.cacheDir, "devrar_" + System.nanoTime()).apply { mkdirs() }
        val rar =
            File(dir, "secret.rar").apply {
                writeBytes(RarFixtures.build("RAR_SECRET_PAYLOAD", RarFixtures.Encryption.FILE))
            }
        try {
            runBlocking {
                SevenZipUtils.extractArchive(context, Uri.fromFile(rar)) { _, input -> input.readBytes() }
            }
            fail("只加密内容的 RAR 必须请求密码")
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            assertEquals("secret.rar", e.fileName)
        }
    }

    @Test
    fun plainRarExtractsWithoutPassword() {
        val body = "PLAIN_RAR_BODY"
        val dir = File(context.cacheDir, "devrar2_" + System.nanoTime()).apply { mkdirs() }
        val rar =
            File(dir, "plain.rar").apply {
                writeBytes(RarFixtures.build(body, RarFixtures.Encryption.NONE))
            }
        val out = mutableListOf<String>()
        val outcome =
            runBlocking {
                SevenZipUtils.extractArchive(context, Uri.fromFile(rar)) { _, input ->
                    out.add(input.readBytes().toString(Charsets.UTF_8))
                }
            }
        assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
        assertEquals(body, out.first())
    }

    @Test
    fun wrongPasswordOnEncrypted7zAsksAgain() {
        val archive = buildEncrypted7z("secret123", "device-7z-body")
        try {
            runBlocking {
                SevenZipUtils.extractArchive(context, Uri.fromFile(archive), password = "wrong".toCharArray()) { _, input ->
                    input.readBytes()
                }
            }
            fail("错误密码必须重新请求密码，而不是按普通文件入库")
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            assertEquals("secret.7z", e.fileName)
        }
    }

    @Test
    fun wrongPasswordOnEncryptedZipAsksAgain() {
        val zip = buildAesZip("secret123", "device-zip-body")
        try {
            runBlocking {
                SevenZipUtils.extractArchive(context, Uri.fromFile(zip), password = "wrong".toCharArray()) { _, input ->
                    input.readBytes()
                }
            }
            fail("错误密码必须重新请求密码")
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            assertEquals("secret.zip", e.fileName)
        }
    }
}
