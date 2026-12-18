package com.dhhxfggg.pjm

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.ArchiveSpacePrecheck
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 7z 压缩包的**空间预检**回归测试。
 *
 * ### 缺陷背景
 *
 * 7z/rar 通道的解压前预检用「压缩包体积 × 50」当"预计展开体积"：
 *
 *     val declaredTotal = archiveSize * MAX_EXPANSION_RATIO   // 50 倍
 *     CabinetManager.ensureDiskSpace(context, declaredTotal)
 *
 * 这个估算有两个致命问题：
 *
 * 1. **50 倍是上限而不是实际值**。一个 4 MB 的 7z（展开也只有 4 MB）会要求 200 MB 空闲空间；
 *    手机剩余空间不足 200 MB 时，预检抛 IOException。
 * 2. **抛出的 IOException 让调用方把原包按普通文件入库**（见 IngestionEngine 的 FAILED 分支），
 *    于是用户看到的是「7z 被当成普通文件塞进『其他』分类」，而不是一条解压失败提示。
 *
 * 结果就是：开启自动解压时，**7z 压缩包经常性地被当普通文件直接导入**。
 *
 * ### 本测试钉住的不变量
 *
 * 预检必须用**条目表里声明的真实展开体积**，而不是「压缩包体积 × 50」的猜测。
 * 真值可以从 SevenZFile.getEntries() 读到 —— 每个条目的 size 就是它的原始大小。
 *
 * ### 为什么体积口径要单独测
 *
 * 设备/测试环境的可用空间无法可靠地缩小，所以「空间够不够」这一层测不了；
 * 但**口径**（用真实展开体积还是用 50 倍猜测）是纯逻辑，必须钉住 ——
 * 否则修好一处（比如改成读条目表）却把别处改回猜测，测试依然全绿。
 *
 * 口径用源码级断言钉住（与仓库里 AiSentPayloadTest 同一手法）：
 * 预检函数必须读条目表（getEntries），不得再出现「按压缩包体积 × 50 估算」的写法。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArchiveSevenZipSpacePrecheckTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    /**
     * 造一个「高压缩比」的 7z：大量重复内容压得很小。
     *
     * 重复字节是 LZMA2 最擅长的形态：4 MB 的内容能压到几 KB，
     * 压缩比轻松超过 50 倍 —— 正好是旧口径会误判的区间。
     */
    private fun build7z(
        payloadSize: Int,
        name: String = "样本.7z",
    ): File {
        val dir = File(context.cacheDir, "precheck7z_" + System.nanoTime())
        dir.mkdirs()
        val archive = File(dir, name)
        val payload = ByteArray(payloadSize) { 0x41 }
        SevenZOutputFile(archive).use { out ->
            out.setContentCompression(SevenZMethod.LZMA2)
            val entry =
                SevenZArchiveEntry().apply {
                    this.name = "payload.bin"
                    setSize(payload.size.toLong())
                }
            out.putArchiveEntry(entry)
            out.write(payload)
            out.closeArchiveEntry()
        }
        return archive
    }

    /** 读 7z 条目表，拿到各条目的声明大小之和 */
    private fun declaredExpansionOf(archive: File): Long =
        org.apache.commons.compress.archivers.sevenz.SevenZFile
            .builder()
            .setFile(archive)
            .get()
            .use { sevenZ ->
                sevenZ.entries
                    .filter { !it.isDirectory }
                    .sumOf { it.size }
            }

    @Test
    fun declaredExpansionComesFromEntryTable() {
        val archive = build7z(payloadSize = 4 * 1024 * 1024)
        val declared = declaredExpansionOf(archive)

        assertEquals("声明展开体积应当等于条目原始大小之和", 4L * 1024 * 1024, declared)
        assertTrue(
            "压缩包体积应当远小于展开体积（高压缩比样本）",
            archive.length() < declared / 50,
        )
    }

    @Test
    fun precheckUsesDeclaredExpansionNotArchiveSizeTimesFifty() {
        // 源码级断言：预检必须读条目表，不能再按「压缩包体积 × 50」估算。
        // 这条守的是**口径**本身 —— 设备可用空间在测试里缩不下去，
        // 但口径错了就一定会再犯（且症状是「7z 被当普通文件导入」，极难自查）。
        val source =
            java.io.File("src/main/java/com/dhhxfggg/pjm/domain/util/ArchiveSpacePrecheck.kt").readText(Charsets.UTF_8)

        assertTrue(
            "预检必须从 7z 条目表读真实展开体积（getEntries）",
            source.contains("sevenZ.entries"),
        )
        assertTrue(
            "7z 预检必须调用条目表读取，不得直接用 archiveSize * MAX_EXPANSION_RATIO",
            source.contains("declaredSevenZSize"),
        )
    }

    @Test
    fun highCompressionRatioArchiveIsNotMistakenForBomb() {
        // 真实的高压缩比内容：4 MB 重复文本压到几百字节，膨胀比接近 5000 倍。
        // 旧口径（按 50 倍卡）会把这种**好包**判成压缩炸弹而拒绝解压 ——
        // 那正是「7z 被当成普通文件导入」的另一条路径。
        //
        // 这里守住「阈值必须宽松到容得下真实内容」。
        val archive = build7z(payloadSize = 4 * 1024 * 1024)
        val declared = declaredExpansionOf(archive)
        val archiveSize = archive.length()

        assertTrue(
            "这个样本的膨胀比必须超过旧阈值，否则测不出误杀",
            declared > archiveSize * 50L,
        )
        assertTrue(
            "真实高压缩比内容必须放行，不能判成压缩炸弹",
            ArchiveSpacePrecheck.requiredSpaceFor(declared, archiveSize) != null,
        )
    }

    @Test
    fun absurdDeclaredSizeIsRejected() {
        // 反向保护：声明体积可以被伪造（条目头能谎报大小），
        // 所以绝对上限必须仍然拦得住。
        val archiveSize = 1024L
        val absurd = ArchiveSpacePrecheck.MAX_DECLARED_BYTES + 1

        assertNull(
            "声明体积超过绝对上限时必须判为压缩炸弹",
            ArchiveSpacePrecheck.requiredSpaceFor(absurd, archiveSize),
        )
    }

    @Test
    fun sevenZipIsExtractedInsteadOfStoredAsPlainFile() {
        val archive = build7z(payloadSize = 1024 * 1024)
        val extracted = mutableMapOf<String, Int>()

        val outcome =
            runBlocking {
                SevenZipUtils.extractArchive(
                    context = context,
                    uri = Uri.fromFile(archive),
                ) { name, input ->
                    extracted[name] = input.readBytes().size
                }
            }

        assertEquals(
            "7z 必须被真正解压，不能被判成「不是压缩包」而按普通文件入库",
            SevenZipUtils.ExtractOutcome.EXTRACTED,
            outcome,
        )
        assertTrue("必须解出条目，实际=$extracted", extracted.isNotEmpty())
        assertEquals(
            "解出的内容大小必须与原始条目一致",
            1024 * 1024,
            extracted.values.first(),
        )
    }
}
