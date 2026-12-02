package com.dhhxfggg.pjm

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import com.dhhxfggg.pjm.domain.util.SevenZipUtils.ExtractOutcome
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 加密压缩包端到端回归测试（走 [SevenZipUtils.extractArchive] 真实生产路径）。
 *
 * 根因：commons-compress 1.27 的 ZipFile 不支持 ZIP 加密解压 —— 构造器第三个 String
 * 是字符集名（传密码会得到 UnsupportedCharsetException: secret），遇加密条目无条件抛
 * UnsupportedZipFeatureException，于是加密包既不弹密码框、还被按普通文件入库进 others。
 *
 * 修复后行为：
 * 1. 首次无密码 → 抛 EncryptedArchiveException（调用方据此弹密码输入框）；
 * 2. 用户输入正确密码重试 → 由 zip4j 真正解密并解出条目内容。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EncryptedArchiveEndToEndTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun buildAesZip(
        password: String,
        name: String,
        content: String,
    ): File {
        val dir = File(context.cacheDir, "enc_" + System.nanoTime())
        dir.mkdirs()
        val payload = File(dir, "payload.txt").apply { writeText(content) }
        val zip = File(dir, name)
        ZipFile(zip, password.toCharArray()).use { zf ->
            val params =
                ZipParameters().apply {
                    isEncryptFiles = true
                    encryptionMethod = EncryptionMethod.AES
                    aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                }
            zf.addFile(payload, params)
        }
        return zip
    }

    @Test
    fun encryptedZipWithoutPasswordThrowsPasswordRequired() {
        val zip = buildAesZip("secret", "enc.zip", "top secret body")
        try {
            runBlocking {
                SevenZipUtils.extractArchive(context = context, uri = Uri.fromFile(zip), onEntry = { _, _ -> })
            }
            fail("无密码解压加密包必须抛 EncryptedArchiveException 以触发密码弹窗")
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            // 预期路径：调用方据此 notifyResult(PasswordRequired) 弹密码框
        }
    }

    @Test
    fun encryptedZipWithCorrectPasswordExtractsContent() {
        val body = "top secret body"
        val zip = buildAesZip("secret", "enc2.zip", body)
        val extracted = mutableMapOf<String, String>()
        val outcome =
            runBlocking {
                SevenZipUtils.extractArchive(
                    context = context,
                    uri = Uri.fromFile(zip),
                    password = "secret".toCharArray(),
                ) { name, input ->
                    extracted[name] = input.readBytes().toString(Charsets.UTF_8)
                }
            }
        assertEquals(ExtractOutcome.EXTRACTED, outcome)
        assertTrue("必须解出至少一个条目，实际=$extracted", extracted.isNotEmpty())
        assertEquals(body, extracted.values.first())
    }

    @Test
    fun encryptedZipWithWrongPasswordThrowsPasswordRequired() {
        val zip = buildAesZip("secret", "enc3.zip", "body")
        try {
            runBlocking {
                SevenZipUtils.extractArchive(
                    context = context,
                    uri = Uri.fromFile(zip),
                    password = "wrong".toCharArray(),
                    onEntry = { _, _ -> },
                )
            }
            fail("错误密码必须重新抛 EncryptedArchiveException 让用户重输")
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            // 预期
        }
    }
}
