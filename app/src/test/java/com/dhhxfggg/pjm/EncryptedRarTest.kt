package com.dhhxfggg.pjm

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 加密 RAR 的密码路径回归测试（走 [SevenZipUtils.extractArchive] 真实生产路径）。
 *
 * 修复前的缺陷：旧实现只判断 archive.isEncrypted，而 junrar 的这个属性**只反映加密头**。
 * 实测（junrar 7.5.5）：
 * · 只加密文件内容的 RAR → isEncrypted=false、isPasswordProtected=true、条目 isEncrypted=true
 * 于是这类最常见的加密 RAR 完全不检查，被当作普通包按普通文件入库，
 * 用户永远看不到密码框。修复改为判断 isPasswordProtected。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EncryptedRarTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun writeRar(
        encryption: RarFixtures.Encryption,
        content: String = "RAR_SECRET_PAYLOAD",
    ): File {
        val dir = File(context.cacheDir, "rar_" + System.nanoTime())
        dir.mkdirs()
        val file = File(dir, "secret.rar")
        file.writeBytes(RarFixtures.build(content, encryption))
        return file
    }

    @Test
    fun contentOnlyEncryptedRarAsksForPassword() {
        // 这一条锁住的正是旧实现的漏洞形态：不是加密头，但条目被加密
        val rar = writeRar(RarFixtures.Encryption.FILE)
        try {
            runBlocking {
                SevenZipUtils.extractArchive(context = context, uri = Uri.fromFile(rar)) { _, input ->
                    input.readBytes()
                }
            }
            fail("只加密文件内容的 RAR 也必须请求密码，不能按普通文件入库")
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            assertEquals("secret.rar", e.fileName)
        }
    }

    @Test
    fun headerEncryptedRarAsksForPassword() {
        val rar = writeRar(RarFixtures.Encryption.HEADER)
        try {
            runBlocking {
                SevenZipUtils.extractArchive(context = context, uri = Uri.fromFile(rar)) { _, input ->
                    input.readBytes()
                }
            }
            fail("加密头的 RAR 必须请求密码")
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            assertEquals("secret.rar", e.fileName)
        }
    }

    @Test
    fun plainRarStillExtractsWithoutPassword() {
        // 反向用例：确认新判定没有把所有 RAR 都当成加密包 —— 那会让普通 RAR 全部无法导入
        val content = "PLAIN_RAR_BODY"
        val rar = writeRar(RarFixtures.Encryption.NONE, content)
        val extracted = mutableMapOf<String, String>()
        val outcome =
            runBlocking {
                SevenZipUtils.extractArchive(context = context, uri = Uri.fromFile(rar)) { name, input ->
                    extracted[name] = input.readBytes().toString(Charsets.UTF_8)
                }
            }
        assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
        assertTrue("普通 RAR 必须能正常解出内容，实际=$extracted", extracted.isNotEmpty())
        assertEquals(content, extracted.values.first())
    }

    @Test
    fun encryptedRarWithPasswordDoesNotSilentlySucceed() {
        // 修复前 getInputStream 把 RarException 吞在后台线程里，
        // 密码错误会得到一条被截断的流并"成功"入库。这里要求它明确失败或要求密码。
        val rar = writeRar(RarFixtures.Encryption.FILE)
        var threw = false
        try {
            runBlocking {
                SevenZipUtils.extractArchive(
                    context = context,
                    uri = Uri.fromFile(rar),
                    password = "wrong".toCharArray(),
                ) { _, input -> input.readBytes() }
            }
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            threw = true
        } catch (e: Exception) {
            threw = true
        }
        assertTrue("错误密码不得静默成功", threw)
    }
}
