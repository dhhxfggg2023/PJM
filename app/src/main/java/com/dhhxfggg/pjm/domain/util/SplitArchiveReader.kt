package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.net.Uri
import com.dhhxfggg.pjm.R
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * 分卷压缩包的**拼接与解压**。
 *
 * 三种命名习惯的拼接方式不同，这里按 [SplitArchiveSet.Style] 分派：
 *
 * | 形态 | 拼接方式 | 交给谁 |
 * |---|---|---|
 * | `X.zip.001` / `X.7z.001` | 字节按卷序直接连起来 | 普通通道（[SevenZipUtils.extractArchiveFile]） |
 * | `X.z01` + `X.zip` | 每卷带分卷签名、偏移按卷计算 | `ZipSplitReadOnlySeekableByteChannel` |
 * | `X.part1.rar` | 每卷有独立卷头 | junrar 按卷名连续读（见 [SevenZipUtils.extractArchiveFile]） |
 *
 * ### 临时文件为什么放 filesDir
 * 与 RAR 那条路径同因：cacheDir 与 filesDir 在同一卷上，一个 2GB 的分卷集合
 * 在 cacheDir 里等于双倍占用，而解压产物最终要写进 filesDir（#50）。
 *
 * ### 失败一律走「不是压缩包」
 * 拼接/落盘/格式识别失败一律返回 [SevenZipUtils.ExtractOutcome.FAILED]，
 * 由调用方回退成「按普通文件入库」—— 用户选中的几卷至少还在库里，
 * 而不是既解不开、又什么都没留下。
 */
internal object SplitArchiveReader {
    /** 临时目录前缀：带乱码标记，任何扫描路径都会把它当残留排除 */
    private const val TEMP_PREFIX = "split_"

    /** 拼接/解压过程中单次读写的缓冲（复用全局缓冲池，避免每次分配 1MB） */
    private const val COPY_BUFFER = 256 * 1024

    /**
     * 解压一个完整的分卷集合。
     *
     * @param group 规划结果（卷序已在 `members` 里排好）
     * @param parts 与 `group.members` 同序的「卷号 → URI」
     */
    suspend fun extract(
        context: Context,
        group: SplitArchiveSet.Group,
        parts: List<Pair<Int, Uri>>,
        onStatus: (String) -> Unit = {},
        onProgress: (Long) -> Unit = {},
        /** 合并分卷（拼接/落盘）阶段上报的读取字节数；默认并入 [onProgress] 保持旧调用兼容。 */
        onCopyProgress: (Long) -> Unit = onProgress,
        /** 解压/解密阶段上报的处理字节数；默认并入 [onProgress] 保持旧调用兼容。 */
        onExtractProgress: (Long) -> Unit = onProgress,
        onEntry: suspend (String, InputStream) -> Unit,
    ): SevenZipUtils.ExtractOutcome {
        if (parts.isEmpty()) return SevenZipUtils.ExtractOutcome.NOT_AN_ARCHIVE
        val dir = File(context.filesDir, TEMP_PREFIX + System.nanoTime() + CryptoUtils.TEMP_FILE_MARKER)
        if (!dir.mkdirs()) return SevenZipUtils.ExtractOutcome.NOT_AN_ARCHIVE
        try {
            return when (group.style) {
                SplitArchiveSet.Style.NUMERIC_SUFFIX -> extractJoined(context, group, parts, dir, onStatus, onCopyProgress, onExtractProgress, onEntry)
                SplitArchiveSet.Style.PKZIP_SPAN -> extractZipSpan(context, group, parts, dir, onStatus, onCopyProgress, onExtractProgress, onEntry)
                SplitArchiveSet.Style.RAR_PART -> extractRarVolumes(context, group, parts, dir, onStatus, onCopyProgress, onExtractProgress, onEntry)
            }
        } finally {
            runCatching { dir.deleteRecursively() }
        }
    }

    /** `X.zip.001` 这类：把各卷字节按序写进同一个文件即得到原压缩包 */
    private suspend fun extractJoined(
        context: Context,
        group: SplitArchiveSet.Group,
        parts: List<Pair<Int, Uri>>,
        dir: File,
        onStatus: (String) -> Unit,
        onCopyProgress: (Long) -> Unit,
        onExtractProgress: (Long) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ): SevenZipUtils.ExtractOutcome {
        // 目标名带上内层扩展名：`formatOf` 靠扩展名分派，丢了这个名字就只剩魔数一条判据
        val targetName = if (group.inner.isNotBlank()) "${safeName(group.base)}.${group.inner}" else safeName(group.base)
        val target = File(dir, targetName)
        onStatus(context.getString(R.string.status_joining_volumes, group.base))
        try {
            FileOutputStream(target).use { out ->
                parts.forEach { (_, uri) -> copyPart(context, uri, out, onCopyProgress) }
            }
        } catch (e: Exception) {
            PjmLogger.e(TAG, "分卷拼接失败: " + group.base, e)
            // 拼接 IO 失败 = 解压失败，不能降级成「不是压缩包」按普通文件入库，
            // 否则用户选的分卷被当成普通文件收进去、还以为解压成功。
            return SevenZipUtils.ExtractOutcome.FAILED
        }
        // 内层扩展名认得出就按它分派；认不出（`X.001`）按首卷魔数判
        // 魔数优先：内层扩展名可能缺失（X.001）或与实际不符（7z 被改名成 .zip.001）。
        val format =
            SevenZipUtils.sniffFormatOfFile(target)
                ?: group.format
                // 分卷拼接成功却认不出内层格式 = 坏卷，按失败上报，不能按普通文件入库。
                ?: return SevenZipUtils.ExtractOutcome.FAILED
        return SevenZipUtils.extractArchiveFile(
            context = context,
            file = target,
            displayName = group.base,
            format = format,
            onStatus = onStatus,
            onProgress = onExtractProgress,
            onEntry = onEntry,
        )
    }

    /** `X.z01…X.zip`：各卷按原名落盘，交给分卷通道 */
    private suspend fun extractZipSpan(
        context: Context,
        group: SplitArchiveSet.Group,
        parts: List<Pair<Int, Uri>>,
        dir: File,
        onStatus: (String) -> Unit,
        onCopyProgress: (Long) -> Unit,
        onExtractProgress: (Long) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ): SevenZipUtils.ExtractOutcome {
        val base = safeName(group.base)
        val segments =
            try {
                parts.map { (index, uri) ->
                    // 卷号还原成规范文件名：`X.z01`、`X.z02`…，末卷 `X.zip`
                    val name = if (index == SplitArchiveSet.LAST_SPAN_INDEX) "$base.zip" else "$base.z%02d".format(index)
                    val f = File(dir, name)
                    FileOutputStream(f).use { out -> copyPart(context, uri, out, onCopyProgress) }
                    f
                }
            } catch (e: Exception) {
                PjmLogger.e(TAG, "分卷落盘失败: " + group.base, e)
                return SevenZipUtils.ExtractOutcome.FAILED
            }
        // 通道要求末卷是 .zip：规划阶段已保证，这里再挡一次，
        // 否则拿到的是「卷序错了」的通道，读出来的内容全错却不会报错
        if (!segments.last().name.endsWith(".zip")) return SevenZipUtils.ExtractOutcome.FAILED
        return SevenZipUtils.extractZipSegments(
            context = context,
            segments = segments,
            displayName = group.base,
            onStatus = onStatus,
            onProgress = onExtractProgress,
            onEntry = onEntry,
        )
    }

    /** `X.part1.rar`：各卷按原卷名落盘，junrar 会自己顺着卷名往下读 */
    private suspend fun extractRarVolumes(
        context: Context,
        group: SplitArchiveSet.Group,
        parts: List<Pair<Int, Uri>>,
        dir: File,
        onStatus: (String) -> Unit,
        onCopyProgress: (Long) -> Unit,
        onExtractProgress: (Long) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ): SevenZipUtils.ExtractOutcome {
        val base = safeName(group.base)
        val first =
            try {
                val files =
                    parts.map { (index, uri) ->
                        val f = File(dir, "$base.part$index.rar")
                        FileOutputStream(f).use { out -> copyPart(context, uri, out, onCopyProgress) }
                        f
                    }
                files.first()
            } catch (e: Exception) {
                PjmLogger.e(TAG, "分卷落盘失败: " + group.base, e)
                return SevenZipUtils.ExtractOutcome.FAILED
            }
        return SevenZipUtils.extractArchiveFile(
            context = context,
            file = first,
            displayName = group.base,
            format = SevenZipUtils.ArchiveFormat.RAR,
            onStatus = onStatus,
            onProgress = onExtractProgress,
            onEntry = onEntry,
        )
    }

    /** 把一卷的字节写进 [out]，边写边汇报进度（进度总量按各卷大小计过一次） */
    private fun copyPart(
        context: Context,
        uri: Uri,
        out: FileOutputStream,
        onProgress: (Long) -> Unit,
    ) {
        val input: InputStream =
            context.contentResolver.openInputStream(uri)
                ?: throw IOException("Cannot open volume stream: $uri")
        input.use { src ->
            val buffer = ByteArray(COPY_BUFFER)
            while (true) {
                val n = src.read(buffer)
                if (n <= 0) break
                out.write(buffer, 0, n)
                onProgress(n.toLong())
            }
        }
    }

    /**
     * 临时文件名的安全化：只去掉路径分隔符与控制字符。
     *
     * 基底名来自用户文件名，在原目录里是合法的；这里只是防止它把临时文件写到目录之外
     * （`..` 与 `/` 是唯一能改变落点的东西）。
     */
    private fun safeName(base: String): String {
        val cleaned = base.replace('/', '_').replace('\\', '_').filter { it.code >= 0x20 }
        return cleaned.ifBlank { "volumes" }.take(96)
    }

    private const val TAG = "SplitArchiveReader"
}
