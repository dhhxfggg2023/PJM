package com.dhhxfggg.pjm

import android.content.Context
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dhhxfggg.pjm.domain.util.ArchiveBrowser
import com.dhhxfggg.pjm.domain.util.ArchivePasswordStore
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 压缩包导入与密码记忆的**真机**回归测试。
 *
 * JVM（Robolectric）测不了两件事，这里补上：
 *
 * 1. **真实设备上的磁盘空间与文件锁行为**。
 *    7z 的空间预检旧实现按「压缩包体积 × 50」估算展开体积，
 *    空间不足时预检抛异常，调用方把原包按普通文件入库 ——
 *    症状是「7z 被塞进『其他』分类」，根本不像错误。
 *    这里用真实设备验证：7z 确实被解压成条目。
 *
 * 2. **AndroidKeyStore 下的密码记忆闭环**。
 *    浏览页输入的密码必须真的进密码本（remember，不是 touch），
 *    并能被下一次自动尝试取回。
 */
@RunWith(AndroidJUnit4::class)
class ArchiveImportDeviceTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun reset() {
        ArchivePasswordStore.clear(context)
        ArchivePasswordStore.setEnabled(context, true)
    }

    private fun build7z(
        password: String?,
        payloadSize: Int,
    ): File {
        val dir = File(context.cacheDir, "dev7z_" + System.nanoTime()).apply { mkdirs() }
        val archive = File(dir, "sample.7z")
        val payload = ByteArray(payloadSize) { 0x41 }
        SevenZOutputFile(archive, password?.toCharArray()).use { out ->
            out.setContentCompression(SevenZMethod.LZMA2)
            val entry =
                SevenZArchiveEntry().apply {
                    name = "payload.bin"
                    setSize(payload.size.toLong())
                }
            out.putArchiveEntry(entry)
            out.write(payload)
            out.closeArchiveEntry()
        }
        return archive
    }

    @Test
    fun plainSevenZipIsExtractedNotStoredAsPlainFile() {
        val archive = build7z(password = null, payloadSize = 1024 * 1024)
        val extracted = mutableMapOf<String, Int>()

        val outcome =
            runBlocking {
                SevenZipUtils.extractArchive(context, Uri.fromFile(archive)) { name, input ->
                    extracted[name] = input.readBytes().size
                }
            }

        assertEquals(
            "7z 必须被真正解压，不能被判成「不是压缩包」而按普通文件入库",
            SevenZipUtils.ExtractOutcome.EXTRACTED,
            outcome,
        )
        assertTrue("必须解出条目，实际=$extracted", extracted.isNotEmpty())
        assertEquals("解出的内容大小必须与原始条目一致", 1024 * 1024, extracted.values.first())
    }

    @Test
    fun highCompressionRatioSevenZipIsExtracted() {
        // 4 MB 重复内容压成几 KB：膨胀比接近 5000 倍。
        // 旧口径（按 50 倍卡）会把这种**好包**判成压缩炸弹而拒绝解压。
        val archive = build7z(password = null, payloadSize = 4 * 1024 * 1024)
        val extracted = mutableMapOf<String, Int>()

        val outcome =
            runBlocking {
                SevenZipUtils.extractArchive(context, Uri.fromFile(archive)) { name, input ->
                    extracted[name] = input.readBytes().size
                }
            }

        assertEquals(
            "高压缩比的 7z 必须照常解压",
            SevenZipUtils.ExtractOutcome.EXTRACTED,
            outcome,
        )
        assertEquals(4 * 1024 * 1024, extracted.values.first())
    }

    @Test
    fun passwordUsedInBrowserIsRememberedAndReused() {
        // 闭环：用户输入密码 → 记进密码本 → 下次自动尝试时能取回。
        val password = "browser-secret-123"
        val archive = build7z(password = password, payloadSize = 4096)
        val entryName = "payload.bin"
        val target = File(context.cacheDir, "extracted_" + System.nanoTime() + ".bin")

        // 第一次：用户输入密码，条目解开了 → 命中回调把密码记进密码本
        val first =
            runBlocking {
                ArchiveBrowser.extractEntryWithSavedPassword(
                    archive = archive,
                    entryPath = entryName,
                    target = target,
                    explicitPassword = password,
                    savedPasswords = emptyList(),
                    onPasswordHit = { hit -> ArchivePasswordStore.remember(context, hit) },
                )
            }
        assertEquals(ArchiveBrowser.ExtractResult.Ok, first)

        assertEquals(
            "用户刚输入的密码必须进密码本（否则下次浏览还要重输）",
            listOf(password),
            ArchivePasswordStore.candidates(context),
        )

        // 第二次：不提供密码，只靠密码本自动命中
        val secondTarget = File(context.cacheDir, "extracted2_" + System.nanoTime() + ".bin")
        val second =
            runBlocking {
                ArchiveBrowser.extractEntryWithSavedPassword(
                    archive = archive,
                    entryPath = entryName,
                    target = secondTarget,
                    explicitPassword = null,
                    savedPasswords = ArchivePasswordStore.candidates(context),
                )
            }
        assertEquals(
            "记住的密码必须能被自动复用",
            ArchiveBrowser.ExtractResult.Ok,
            second,
        )
        assertTrue("第二次也必须真的解出了内容", secondTarget.exists())
    }
}
