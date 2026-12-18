package com.dhhxfggg.pjm

import android.content.Context
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 头部加密 7z 的**真机**回归测试。
 *
 * ### 为什么必须是设备测试
 *
 * 这个缺陷挂在**磁盘空间**上：预检算出的「需要预留的空间」超过实际空闲时，
 * 才会在密码框之前抛空间异常。于是：
 *
 *  - 设备空间紧张 → 用户看不到密码框，包被当成普通文件入库（缺陷现场）
 *  - 设备空间充裕 → 侥幸走通，JVM 单测全绿也证明不了什么
 *
 * JVM 侧（[com.dhhxfggg.pjm.Encrypted7zHeaderPasswordTest]）用**直调预检**
 * 把这条摘掉了：直调时无论剩多少空间，旧实现都拿不出「需要密码」这个结论。
 * 但真机这条测的是**另一件事** —— 空间判断在真实 Android 运行时下
 * 是否与预检口径一致（Robolectric 的 `usableSpace` 与真机不是一回事）。
 *
 * 夹具由 7-Zip 生成（密码见 `src/androidTest/resources/sevenz-fixtures.md`）：
 * 头部加密的包没有密码读不出条目表，这正是缺陷的触发条件。
 */
@RunWith(AndroidJUnit4::class)
class Encrypted7zHeaderDeviceTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** 从测试 APK 的 resources 里读夹具 */
    private fun fixture(name: String): File {
        val resources = InstrumentationRegistry.getInstrumentation().context.resources
        val id = resources.getIdentifier(name, "raw", context.packageName + ".test")
        val bytes =
            if (id != 0) {
                resources.openRawResource(id).use { it.readBytes() }
            } else {
                // 资源名与包名对不上时退回到按路径读
                javaClass.classLoader!!.getResourceAsStream(name).use { it!!.readBytes() }
            }
        val target = File(context.cacheDir, "dev7z_" + name)
        target.writeBytes(bytes)
        return target
    }

    private fun headerEncrypted(): File = fixture("sevenz-encrypted-header.7z")

    /**
     * 没有密码时必须走到「需要密码」，不能先被空间预检拦下。
     *
     * 真机上这条断言的是**完整链路**：预检 → 密码判定 → 弹密码框。
     */
    @Test
    fun headerEncryptedArchiveAsksForPasswordOnDevice() {
        val archive = headerEncrypted()

        try {
            runBlocking {
                SevenZipUtils.extractArchive(context, Uri.fromFile(archive)) { _, input -> input.readBytes() }
            }
            fail("头部加密的 7z 必须请求密码，而不是先报『磁盘空间不足』")
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            assertEquals("密码框里必须是这个包的名字", archive.name, e.fileName)
        }
    }

    /** 给了正确密码时必须真的解开：预检不能因为「头部加密」而误杀好包。 */
    @Test
    fun headerEncryptedArchiveExtractsWithTheRightPasswordOnDevice() {
        val archive = headerEncrypted()
        val extracted = mutableMapOf<String, String>()

        val outcome =
            runBlocking {
                SevenZipUtils.extractArchive(
                    context = context,
                    uri = Uri.fromFile(archive),
                    password = "PjmHeaderSecret".toCharArray(),
                ) { name, input -> extracted[name] = input.readBytes().toString(Charsets.UTF_8) }
            }

        assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
        assertTrue("必须解出条目，实际=$extracted", extracted.isNotEmpty())
        assertEquals("encrypted-header-7z-payload", extracted.values.first().trim())
    }

    /** 密码错误时必须再问一次密码，不能把包当成普通文件入库。 */
    @Test
    fun headerEncryptedArchiveWithWrongPasswordAsksAgainOnDevice() {
        val archive = headerEncrypted()
        try {
            runBlocking {
                SevenZipUtils.extractArchive(
                    context = context,
                    uri = Uri.fromFile(archive),
                    password = "wrong-password".toCharArray(),
                ) { _, input -> input.readBytes() }
            }
            fail("错误密码必须重新请求密码，而不是按普通文件入库")
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            assertEquals(archive.name, e.fileName)
        }
    }
}
