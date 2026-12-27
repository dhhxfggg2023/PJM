package com.dhhxfggg.pjm.domain.util

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import java.io.File
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 文件类型判定、URI 解析与 MediaStore 操作的工具集。
 *
 * 分类与扩展名判定是入库、扫描与列表展示的共同依据，改动会同时影响三处的行为。
 */
object FileUtils {
    private const val TAG = "FileUtils"

    private val ALREADY_COMPRESSED =
        setOf(
            "jpg",
            "jpeg",
            "png",
            "gif",
            "webp",
            "heic",
            "heif",
            "mp4",
            "mkv",
            "avi",
            "mov",
            "wmv",
            "flv",
            "webm",
            "m4v",
            "3gp",
            "mp3",
            "aac",
            "ogg",
            "flac",
            "m4a",
            "wav",
            "opus",
            "zip",
            "rar",
            "7z",
            "pjm",
            "tar",
            "gz",
            "bz2",
            "xz",
            "iso",
            // 这两个格式内部已经是压缩流（apk 是 zip，pdf 的内容流多为 deflate），
            // 再压一遍只会白耗 CPU，体积几乎不降。
            "apk",
            "pdf",
        )

    /**
     * 图片扩展名集合；公开供 UI 侧按同一套族判定图标（#133）。
     *
     * 收录标准是「系统能解码」：
     * - `svg` 需要 Coil 的 SvgDecoder（已在 ImageLoader 里注册）；
     * - `avif` 需要 API 31+（低版本解不出来时会显示为加载失败，不会崩）；
     * - `jfif`/`jpe` 是老 JPEG 后缀，实际内容就是 jpg；
     * - `heic`/`heif` 在 API 28+ 由系统支持。
     */
    val IMAGE_EXT =
        setOf(
            "jpg",
            "jpeg",
            "jpe",
            "jfif",
            "png",
            "gif",
            "bmp",
            "webp",
            "heic",
            "heif",
            "avif",
            "ico",
            "tiff",
            "tif",
            "svg",
            "dng",
        )

    /**
     * 视频扩展名集合；公开供 UI 侧按同一套族判定图标（#133）。
     *
     * 只收敛到 ExoPlayer 默认 extractor 能解复用的容器：
     * mp4/m4v/mov/3gp/ts/mkv/webm/avi/flv/wmv/asf/rmvb/ogv 都有对应 extractor。
     * 真正解不了的是容器里的**编码**（例如某些 RMVB 的 RealVideo），
     * 那种情况由播放失败提示引导用户换应用 —— 而不是在这里假装不支持。
     */
    val VIDEO_EXT =
        setOf(
            "mp4",
            "m4v",
            "mov",
            "3gp",
            "3g2",
            "ts",
            "mts",
            "m2ts",
            "mkv",
            "webm",
            "avi",
            "flv",
            "wmv",
            "asf",
            "rmvb",
            "rm",
            "ogv",
            "mpg",
            "mpeg",
            "vob",
        )

    /**
     * 音频扩展名集合；公开供 UI 侧按同一套族判定图标（#133）。
     *
     * `ape`/`wv`/`tta` 这类无损格式 ExoPlayer 没有 extractor，收录它们只会让
     * 文件进音频库却播不出来 —— 那是「声明支持却打不开」，比不收录更糟，因此排除。
     */
    val AUDIO_EXT =
        setOf(
            "mp3",
            "aac",
            "m4a",
            "ogg",
            "oga",
            "opus",
            "flac",
            "wav",
            "wave",
            "amr",
            "wma",
            "mid",
            "midi",
            "ac3",
            "eac3",
            "mka",
        )

    /**
     * 应用内可直接查看的纯文本类型，含配置、日志与代码。
     * 公开供 UI 侧按同一套族判定图标（#133）。
     *
     * 这里同时决定「哪些文件进文本分类」：阅读器能打开的电子书格式必须在此列出，
     * 否则它们会落到「其他」分类，用户点不到阅读器 —— 加新格式时两处要一起看
     * （[com.dhhxfggg.pjm.domain.reader.BookFormat]）。
     */
    val TEXT_EXT =
        setOf(
            "txt",
            "text",
            "epub",
            "fb2",
            "xhtml",
            // 电子书/文档格式：阅读器能解析，必须归入文本分类
            "docx",
            "odt",
            "rtf",
            "mobi",
            "prc",
            "md",
            "markdown",
            "mdown",
            "log",
            "json",
            "xml",
            "yaml",
            "yml",
            "ini",
            "conf",
            "cfg",
            "csv",
            "tsv",
            "html",
            "htm",
            "css",
            "js",
            "ts",
            "jsx",
            "tsx",
            "kt",
            "kts",
            "java",
            "py",
            "c",
            "cpp",
            "h",
            "hpp",
            "cs",
            "go",
            "rs",
            "rb",
            "php",
            "sh",
            "bat",
            "sql",
            "gradle",
            "properties",
            "proguard",
        )

    private val cachedDateFormat =
        object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        }

    /**
     * 显示名用的入库时间戳，精确到毫秒（`yyyyMMdd_HHmmssSSS`）。
     *
     * 必须与磁盘名里的图片命名（[CabinetPaths.getNextCabinetPath] 的 `PJM_` + 同一格式）
     * 保持同一精度：只到秒时，同一秒入库的两张图显示名完全相同，
     * 「导出到相册 / 分享到外部」按显示名落盘就会互相覆盖，用户只看到一张。
     */
    private val compactTsFormat =
        object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyyMMdd_HHmmssSSS", Locale.US)
        }

    /**
     * 规范命名分享目录：位于缓存目录，存放与原文件同内容的硬链接或副本。
     *
     * 回收靠 [cleanupOldNamedFiles] 的 24 小时 TTL，**不能**在「清除缓存」时整目录删掉：
     * 分享刚发起时外部应用正在读这里的文件，删掉会让对方读到半个文件。
     */
    private const val NAMED_SHARE_DIR = "pjm_named_share"

    /** 分享副本重名时最多尝试的候选名数量，再不行就用 UUID 兜底 */
    private const val MAX_NAMED_FILE_ATTEMPTS = 100

    /** 硬链接不可用时的复制上限：超过该体积不再复制，直接退回原始文件名，避免分享卡顿 */
    private const val MAX_COPY_FALLBACK_BYTES = 256L * 1024 * 1024

    /** 分享副本的文件名长度上限：多数文件系统单段上限 255 字节，留足余量 */
    private const val MAX_SHARE_NAME_LENGTH = 120

    /** 由扩展名、大小与修改时间拼出的轻量指纹 */
    fun getFileFingerprint(entity: FileEntity): String = "${entity.extension}_${entity.size}_${entity.lastModified}"

    /**
     * 规范化显示名，供列表、详情、导出与分享使用；磁盘文件不改名。
     *
     * - 加密容器：本身已是规范命名，原样返回
     * - 图片：统一为 `yyyyMMdd_HHmmssSSS.扩展名`（毫秒精度），时间取入库时间，不暴露原始文件名
     * - 其他类型：保留导入时的原始文件名以便辨认；名字若仍是机器名，则退回入库时间
     */
    fun normalizedDisplayName(entity: FileEntity): String {
        if (entity.extension.equals("pjm", ignoreCase = true)) return entity.name
        if (!entity.isImage) {
            // 先用数据库中的 name（导入时的原名）；旧数据可能把带 16 位十六进制尾缀的磁盘名存了进去
            val stored = stripDiskSuffix(entity.name.trim())
            if (stored.isNotEmpty() && !isUnreadableName(stored)) return stored
            // 数据库中的名字不可读（机器名）时改用磁盘名，同样要剥掉尾缀
            val diskName = stripDiskSuffix(entity.relativePath.substringAfterLast('/').trim())
            if (diskName.isNotEmpty() && !diskName.equals(stored, ignoreCase = true) && !isUnreadableName(diskName)) {
                return diskName
            }
        }
        // 用入库时间而非文件自身时间：重命名或复制会改变 lastModified，入库时间不变
        val ts = compactTsFormat.get()?.format(Date(entity.importedAt.takeIf { it > 0 } ?: entity.lastModified)) ?: "unknown"
        // 只保留时间，不加 PJM_ 前缀：显示名必须和图片物理名的时间部分采用同一精度，
        // 否则同一秒入库的两张图在导出/分享时仍会按显示名互相覆盖。
        val ext = entity.extension.lowercase().trim('.')
        return if (ext.isEmpty()) ts else "$ts.$ext"
    }

    /**
     * 剥掉入库时追加在磁盘名里的防重名尾缀（下划线加 16 位小写十六进制）。
     *
     * 物理名必须唯一，但该尾缀只对文件系统有意义，显示、分享与导出都应呈现原始文件名。
     * 只改显示，不动磁盘也不改数据库。
     *
     * 匹配范围严格限定为自身生成的形态（位于扩展名之前），
     * 避免误伤「报告_20260101ABCDEF01」这类用户自己的文件名。
     */
    internal fun stripDiskSuffix(raw: String): String {
        if (raw.isEmpty()) return raw
        val dot = raw.lastIndexOf('.')
        val base = if (dot > 0) raw.substring(0, dot) else raw
        val ext = if (dot > 0) raw.substring(dot) else ""
        val m = DISK_SUFFIX_PATTERN.find(base) ?: return raw
        val stripped = m.groupValues[1].trim()
        // 剥完为空（名字本身就是机器名）时保留原名，由 isUnreadableName 走时间兜底
        return if (stripped.isEmpty()) raw else stripped + ext
    }

    /** 与 CabinetPaths.getNextCabinetPath 写入的形态严格一致：下划线加 16 位小写十六进制 */
    private val DISK_SUFFIX_PATTERN = Regex("^(.*)_[0-9a-f]{16}$")

    /**
     * 名字是否为不可读的机器名：UUID、纯十六进制哈希或纯数字时间戳。
     *
     * 不能用「名字等于磁盘文件名」作判据：非图片入库时磁盘名就是用户原名，
     * 那样会把「我的视频.mp4」也判成机器名。
     */
    fun isMachineName(entity: FileEntity): Boolean = isUnreadableName(entity.name)

    /**
     * 名字字符串本身是否为不可读的机器名（UUID / 哈希 / 纯数字）。
     *
     * 面向「还没有实体」的场景：入库阶段要先判断导入名能不能直接当显示名，
     * 此时只有字符串可用。判定规则与 [isMachineName] 完全一致。
     */
    fun isMachineNameText(raw: String): Boolean = isUnreadableName(raw)

    private fun isUnreadableName(raw: String): Boolean {
        val base = raw.substringBeforeLast('.').trim()
        if (base.isEmpty()) return true
        if (UUID_PATTERN.matches(base)) return true
        if (base.length >= 16 && base.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) return true
        if (base.length >= 9 && base.all { it.isDigit() }) return true
        // Telegram 保存到 Android/data 的机器名：可选连字符/数字前缀 + 下划线 + 长数字 ID
        // 真机样本：5_6161158262881265685、-6154391877373861498_121
        if (TELEGRAM_NUMERIC_ID_PATTERN.matches(base)) return true
        return false
    }

    private val UUID_PATTERN =
        Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    private val TELEGRAM_NUMERIC_ID_PATTERN =
        Regex("^-?[0-9]{1,6}_[0-9]{10,}$|^[0-9]{10,}_[0-9]{1,6}$")

    /**
     * 取得一个文件名为规范名、可由 FileProvider 暴露的副本。
     *
     * 先尝试硬链接（同文件系统、零拷贝），失败则对小文件复制兜底；
     * 磁盘原文件始终不改动。大文件无法复制时退回原文件，外部看到的是磁盘原名。
     */
    fun obtainNamedShareFile(
        context: Context,
        entity: FileEntity,
    ): File {
        val src = CabinetManager.getFileFromEntity(context, entity)
        if (!src.exists()) return src
        val displayName = normalizedDisplayName(entity)
        // 磁盘名已是规范名（容器或已规范命名的文件）时直接返回
        if (src.name == displayName) return src

        // 显示名要当**文件名**用，必须先清洗：
        // normalizedDisplayName 对音频返回的是 ID3 标题原文，一个写成
        // `../../../databases/x` 的标题会让副本落到 cacheDir 之外（#74）。
        // 清洗规则与 CabinetPaths.safeFileName 一致：去路径分隔符与控制字符、
        // 挡掉 `..`，并截到合理长度。
        val safeName = sanitizeFileNameForShare(displayName)

        val dir = File(context.cacheDir, NAMED_SHARE_DIR)
        runCatching { dir.mkdirs() }
        cleanupOldNamedFiles(dir)

        // 1) 硬链接：零拷贝，与原文件同 inode，删除副本不影响原文件；需要 API 26 及以上
        //    createLink 本身就是原子的：目标已存在时直接失败，**不会覆盖**已有副本。
        //    撞名就换下一个候选名，而不是把对方的副本改写掉。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            for (candidate in namedFileCandidates(dir, safeName)) {
                val link = runCatching { Files.createLink(candidate.toPath(), src.toPath()) }
                if (link.isSuccess) return candidate
                // 候选名已被占用（别的分享用过了）：换下一个，绝不覆盖对方的副本
                if (candidate.exists()) continue
                // 硬链接本身不可用（跨文件系统等）：不必再试下一个名字，直接退回复制兜底
                break
            }
        }
        // 2) 复制兜底：仅限体积适中的文件，避免大文件分享卡顿
        //    目标名先用 createNewFile 原子占住：占不到就换下一个，
        //    绝不覆盖别的分享已经生成的副本（否则接收方可能读到别人的内容）。
        if (src.length() <= MAX_COPY_FALLBACK_BYTES) {
            val reserved = reserveNamedFile(dir, safeName)
            if (reserved != null) {
                // 名字已由本次独占，可以安全写入。
                // 不能用 File.copyTo(overwrite = true)：它会先删掉目标文件再改名，
                // 那一删就把名字释放出去了，别的分享可能抢到同名并被我们覆盖。
                // 直接写进自己占住的那个文件，名字始终属于本次分享。
                val copied =
                    runCatching {
                        src.inputStream().use { input ->
                            reserved.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                if (copied.isSuccess) return reserved
                // 复制失败：把占位删掉，别留下一个 0 字节的「有效副本」
                reserved.delete()
            }
        }
        // 3) 两种方式都失败时退回原文件，外部看到的仍是磁盘原名
        PjmLogger.w(TAG, "无法生成规范名副本，退回原文件: ${src.name}")
        return src
    }

    /**
     * 把显示名清洗成可安全用作文件名的形式。
     *
     * 显示名来自用户导入时的原始文件名或音频 ID3 标题，**不可信**：
     * 既可能含 `/` `\\` 与控制字符，也可能就是 `..` 或 `../../databases/x`。
     * 直接拿它拼路径会让副本落到目标目录之外。
     *
     * 规则：
     * - 去掉路径分隔符与 Windows 非法字符、去掉控制字符；
     * - 名字整体为 `..`（或 `.`）时替换掉 —— 否则会被当成父目录引用；
     * - 保留扩展名，只截断主名部分；
     * - 清洗后为空时退回一个安全的占位名。
     *
     * 纯函数，便于单测钉住「越界路径被挡」这条不变量。
     */
    internal fun sanitizeFileNameForShare(displayName: String): String {
        val base = displayName.trim()
        if (base.isEmpty()) return "file"
        // 只保留最后一段：路径分隔符之前的内容一律丢掉
        val leaf = base.substringAfterLast('/').substringAfterLast('\\')
        // 非法字符与控制字符一律替换（与 CabinetPaths.safeFileName 同一套规则）
        val cleaned =
            leaf.replace(Regex("[\\u0000-\\u001f:/\\\\*?\"<>|]"), "_").trim()
        // 清洗后可能变成 `.` 或 `..`：它们在路径里有特殊含义，必须挡掉
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return "file"
        // 名字太长时截断主名、保留扩展名：扩展名决定系统怎么识别这个文件
        if (cleaned.length <= MAX_SHARE_NAME_LENGTH) return cleaned
        val dot = cleaned.lastIndexOf('.')
        val stem = if (dot > 0) cleaned.substring(0, dot) else cleaned
        val ext = if (dot > 0) cleaned.substring(dot) else ""
        return stem.take((MAX_SHARE_NAME_LENGTH - ext.length).coerceAtLeast(1)) + ext
    }

    /**
     * 分享副本的候选文件名序列。
     *
     * 先按显示名原样，再依次退让成 `_2`、`_3`……
     * 名字必须以显示名开头，接收方（相册、聊天软件）才认得出这是什么文件；
     * 后缀只是重名或并发时的退让，不是常态。
     */
    private fun namedFileCandidates(
        dir: File,
        displayName: String,
    ): Sequence<File> =
        sequence {
            val dot = displayName.lastIndexOf('.')
            val base = if (dot > 0) displayName.substring(0, dot) else displayName
            val ext = if (dot > 0) displayName.substring(dot) else ""
            yield(File(dir, displayName))
            var n = 2
            while (n <= MAX_NAMED_FILE_ATTEMPTS) {
                yield(File(dir, "${base}_$n$ext"))
                n++
            }
            // 前面的名字全被占满时的兜底：UUID 保证一定能落一个独占名字
            yield(File(dir, "${base}_${UUID.randomUUID()}$ext"))
        }

    /**
     * 原子地占一个还没被占用的副本文件名。
     *
     * createNewFile 底层是 O_EXCL：同一个名字只有一个调用方能占到，
     * 占不到说明已经有别人用过了，换下一个候选名即可。
     * 「先 exists() 再创建」是 check-then-act —— 两次并发分享同名文件会同时拿到
     * 同一个候选名，后一次就会覆盖前一次的副本，接收方可能读到别人的内容。
     *
     * @return 独占的目标文件；候选名全被占死时返回 null
     */
    private fun reserveNamedFile(
        dir: File,
        displayName: String,
    ): File? {
        for (candidate in namedFileCandidates(dir, displayName)) {
            val created = runCatching { candidate.createNewFile() }.getOrDefault(false)
            if (created) return candidate
        }
        return null
    }

    /**
     * 回收超过 24 小时的分享副本。
     *
     * 「清除缓存」刻意**不**删这个目录：分享刚发起时外部应用还在读副本，
     * 删掉会让对方读到半个文件。24 小时的 TTL 既能让副本最终消失，
     * 又不会打断正在进行的分享。
     */
    private fun cleanupOldNamedFiles(dir: File) {
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { f ->
            if (now - f.lastModified() > 24 * 60 * 60 * 1000L) runCatching { f.delete() }
        }
    }

    /**
     * 读取 URI 指向文件的大小，同时支持 content:// 与 file:// 两种 scheme。
     *
     * @return 字节数；读取失败时为 0
     */
    fun getFileSize(
        context: Context,
        uri: Uri,
    ): Long =
        try {
            if (uri.scheme == "content") {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getLong(0) else 0L
                } ?: 0L
            } else {
                File(uri.path ?: "").length()
            }
        } catch (e: Exception) {
            PjmLogger.w(TAG, "Failed to get file size for $uri", e)
            0L
        }

    /**
     * 接管与分享共用的幂等键：能取到真实路径时用 file 前缀加绝对路径，否则退回 URI 字符串。
     *
     * 两条导入路径必须使用同一套键，否则同一文件会被各处理一次：
     * 其中一个入库成功，另一个因源文件已删除而误报失败。
     */
    fun takeoverKey(
        context: Context,
        uri: Uri,
    ): String {
        val path = getPathFromUri(context, uri)
        return if (!path.isNullOrBlank()) {
            "file://" + File(path).absolutePath
        } else {
            uri.toString()
        }
    }

    /** 解析 URI 对应的显示名，取不到时返回带时间戳的占位名 */
    fun getFileName(
        context: Context,
        uri: Uri,
    ): String {
        var result: String? = null
        if (uri.scheme == "content") {
            try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) result = cursor.getString(0)
                }
            } catch (e: Exception) {
                PjmLogger.e(TAG, "Filename query failed for $uri", e)
            }
        }
        if (result == null) {
            // 同时兼容正斜杠与反斜杠：真机路径都是正斜杠，但在 Windows JVM（如 Robolectric）上
            // Uri.fromFile 的 path 使用反斜杠，只按正斜杠切分会返回整条路径，
            // 使容器内的条目名变成绝对路径。
            result = uri.path?.substringAfterLast('/')?.substringAfterLast('\\')
        }
        // 分享图片失败的常见根因：相册/相机/第三方 provider 只给 content://.../media/12345，
        // DISPLAY_NAME 查不到，path 末段是没有扩展名的数字 ID。无扩展名会被判为 others，
        // 图片不进 images、不算指纹、不生成缩略图，用户看到的就是「分享图片失败」。
        // 用 provider 报告的 MIME 补一个真实扩展名，保持与内容一致的分类。
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        val ext =
            mime
                ?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
                ?.takeIf { it.isNotBlank() && it.length <= 32 }
        return ensureMimeExtension(result, ext)
            .let { MojibakeNameRepair.repair(it) }
    }

    /**
     * 给没有扩展名的分享文件补真实扩展名。
     *
     * 相册/相机/第三方 provider 经常只给 content://.../media/12345，DISPLAY_NAME 查不到时
     * path 末段是没有扩展名的数字 ID。无扩展名会被判为 others，图片不进 images、不算指纹、
     * 不生成缩略图，用户看到的就是「分享图片失败」。
     *
     * 这里只做「补名」这一纯字符串规则；MIME → 扩展名的解析交给调用方用
     * MimeTypeMap 完成，沿用 Android 权威映射（text/plain→txt、image/svg+xml→svg 等），
     * 同时让这段规则可以在 JVM 单测里直接覆盖。已有扩展名时不覆盖，
     * 避免把文件名自带的正确扩展名改写掉。
     */
    internal fun ensureMimeExtension(
        name: String?,
        ext: String?,
    ): String {
        if (name.isNullOrBlank()) return "file_${System.currentTimeMillis()}"
        if (name.contains('.') || ext.isNullOrBlank()) return name
        return "$name.$ext"
    }

    /**
     * 容器名的唯一判定规则：`X.pjm` 或分卷 `X.pjm.N`（N 为数字）。
     *
     * 全项目只此一处定义。此前有三套口径：
     *  - 这里用 `contains(".pjm.")`：`report.pjm.pdf`、`a.pjm.zip` 都被误判成容器，
     *    于是普通文件进了「容器」分类、点开走解密路径失败；
     *  - [com.dhhxfggg.pjm.domain.util.IngestionEngine] 曾复制过同一份严格正则；
     *  - 命名迁移按 `contains(".pjm")` 收集候选（更宽）。
     * 三者边界不同，同一文件在不同路径上会被判成不同东西。
     */
    private val PJM_CONTAINER_NAME = Regex(""".*\.pjm(\.\d+)?$""", RegexOption.IGNORE_CASE)

    /** 文件名是否是 `.pjm` 容器（含分卷） */
    fun isPjmFile(fileName: String): Boolean = PJM_CONTAINER_NAME.matches(fileName)

    /**
     * 取文件扩展名（统一小写）。
     *
     * 分卷容器 `X.pjm.N` 一律返回 `pjm`，避免把分卷号当成扩展名。
     */
    fun getFileExtension(fileName: String): String {
        if (isPjmFile(fileName)) return "pjm"
        return fileName.substringAfterLast('.', "").lowercase()
    }

    fun shouldCompress(fileName: String): Boolean = getFileExtension(fileName) !in ALREADY_COMPRESSED

    fun isImageFile(fileName: String): Boolean = getFileExtension(fileName) in IMAGE_EXT

    fun isVideoFile(fileName: String): Boolean = getFileExtension(fileName) in VIDEO_EXT

    fun isAudioFile(fileName: String): Boolean = (getFileExtension(fileName) in AUDIO_EXT)

    fun isTextFile(fileName: String): Boolean = getFileExtension(fileName) in TEXT_EXT

    /**
     * PDF 文档。
     *
     * 单列一个判定而不是并进 [TEXT_EXT]：PDF 是排版好的二进制文档，
     * 归进文本分类会被阅读器当成纯文本打开，读出来是乱码。
     * 它有自己的查看器（按页渲染），分类仍落在「其他」。
     */
    fun isPdfFile(fileName: String): Boolean = getFileExtension(fileName) == "pdf"

    /**
     * Android 安装包。
     *
     * 也不并进 [TEXT_EXT]：`.apk` 是 zip 容器，当文本读只会得到二进制垃圾。
     * 它有自己的信息页（解析清单后展示包名/版本/权限），分类同样落在「其他」。
     */
    fun isApkFile(fileName: String): Boolean = getFileExtension(fileName) == "apk"

    /** 压缩包扩展名集合：常量而非每次新建（#69）——入库循环里逐文件调用 */
    private val ARCHIVE_EXT = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz", "tbz2", "tbz", "txz")

    fun isArchiveFile(fileName: String): Boolean = getFileExtension(fileName) in ARCHIVE_EXT

    /**
     * 是否是**已知**扩展名（属于任一分类，或是容器/压缩包）。
     *
     * 供 [FileTypeSniffer] 判断要不要嗅探文件内容：认识的后缀一律按后缀走，
     * 不认识（`.bin`/`.dat`/无后缀）才值得多读一次文件头。
     *
     * 这里刻意包含 [TEXT_EXT] 里那一大批代码/配置后缀：
     * 它们虽然不会进「文本」分类（见 [getCategory] 之外的分流），
     * 但确实是已知类型，不该因为「没见过 .kt」就去嗅探一个有名字的正常文件。
     */
    fun isKnownExtension(ext: String): Boolean {
        val lower = ext.lowercase()
        if (lower.isEmpty()) return false
        return lower in IMAGE_EXT ||
            lower in VIDEO_EXT ||
            lower in AUDIO_EXT ||
            lower in TEXT_EXT ||
            lower in ARCHIVE_EXT ||
            lower == "pjm" ||
            lower == "pdf" ||
            lower == "apk"
    }

    /** 按扩展名归入资源柜分类 */
    fun getCategory(fileName: String): String {
        val ext = getFileExtension(fileName)
        // 用 CabinetCategories 常量而不是字面量（#68）：
        // 字面量与常量各写一份，改名时必然漂移。
        return when (ext) {
            "pjm" -> CabinetCategories.CAT_PJM
            in IMAGE_EXT -> CabinetCategories.CAT_IMAGES
            in VIDEO_EXT -> CabinetCategories.CAT_VIDEOS
            in AUDIO_EXT -> CabinetCategories.CAT_AUDIOS
            in TEXT_EXT -> CabinetCategories.CAT_TEXTS
            else -> CabinetCategories.CAT_OTHERS
        }
    }

    /**
     * 把字节数格式化为带单位的可读字符串（GB、MB、KB、B）。
     *
     * 单位名与进制必须一致（#70）：用 1000 进制却标 GB/MB 是不行的 ——
     * 「1.00 GB」实际是 10^9 字节，与操作系统显示的「1.00 GiB」对不上，
     * 用户核对剩余空间时会以为差了一截。
     * 因此 1024 进制并用 GiB/MiB/KiB 标注，语义与系统一致。
     */
    fun formatFileSize(bytes: Long): String =
        when {
            bytes >= 1L shl 30 -> "%.2f GiB".format(Locale.US, bytes / 1_073_741_824.0)
            bytes >= 1L shl 20 -> "%.2f MiB".format(Locale.US, bytes / 1_048_576.0)
            bytes >= 1L shl 10 -> "%.2f KiB".format(Locale.US, bytes / 1_024.0)
            else -> "$bytes B"
        }

    /** 把时间戳格式化为 yyyy-MM-dd HH:mm */
    fun formatFileTime(timestamp: Long): String = cachedDateFormat.get()?.format(Date(timestamp)) ?: ""

    /** 通过系统意图用外部应用打开文件；APK 使用安装器类型 */
    fun openFileWithSystemApp(
        context: Context,
        file: File,
    ) {
        if (!file.exists()) {
            AppNoticeBus.warning(title = context.getString(R.string.toast_file_missing))
            return
        }
        try {
            val extension = getFileExtension(file.name)
            val authority = "${context.packageName}.fileprovider"
            val uri = FileProvider.getUriForFile(context, authority, file)

            val intent =
                Intent(Intent.ACTION_VIEW).apply {
                    val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
                    if (extension == "apk") {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                    } else {
                        setDataAndType(uri, mimeType)
                    }
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            context.startActivity(intent)
        } catch (e: Exception) {
            PjmLogger.e(TAG, "Failed to open file: ${file.absolutePath}", e)
            AppNoticeBus.warning(title = context.getString(R.string.toast_no_app_for_file))
        }
    }

    /**
     * 构造 MediaStore 删除请求（Android 11 及以上）。
     *
     * 非 MediaStore 来源的 URI 会先反查媒体库索引，以获得可删除的 MediaStore URI。
     */
    fun createDeleteRequest(
        context: Context,
        uris: List<Uri>,
    ): IntentSender? {
        if (uris.isEmpty()) return null

        val mediaStoreUris = mutableListOf<Uri>()
        uris.forEach { uri ->
            if (uri.scheme != "content") return@forEach

            // 只认真正的 MediaStore（#71）：不能用 authority.contains("media")，
            // 任何名字里带 media 的 provider 都会被当成 MediaStore ——
            // 比如某个应用的 media 库 provider，拿它的 URI 去请求系统删除框必然失败。
            // 判据是「authority 等于 MediaStore 权威名，或以它为前缀」。
            val authority = uri.authority
            val isMediaStore =
                authority == MediaStore.AUTHORITY ||
                    authority?.startsWith(MediaStore.AUTHORITY + ".") == true
            if (isMediaStore) {
                mediaStoreUris.add(uri)
            } else {
                // 非 MediaStore URI 先反查媒体库索引，拿到可删除的 MediaStore URI
                try {
                    val filePath = getPathFromUri(context, uri)
                    if (filePath != null) {
                        val mediaUri = getMediaUriFromPath(context, filePath)
                        if (mediaUri != null) {
                            PjmLogger.i(TAG, "Resolved MediaStore URI for non-media provider: $mediaUri")
                            mediaStoreUris.add(mediaUri)
                        }
                    }
                } catch (e: Exception) {
                    PjmLogger.w(TAG, "Failed to resolve MediaStore URI for $uri", e)
                }
            }
        }

        if (mediaStoreUris.isEmpty()) {
            PjmLogger.w(TAG, "No compatible MediaStore URIs found for auto-deletion.")
            return null
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                // 同一文件可能被多条路径解析出来，请求前先去重
                MediaStore.createDeleteRequest(context.contentResolver, mediaStoreUris.distinct()).intentSender
            } catch (e: Exception) {
                PjmLogger.e(TAG, "System MediaStore delete request failed", e)
                null
            }
        } else {
            null
        }
    }

    /**
     * 回查一个 URI 指向的文件是否仍然存在（系统删除对话框结束后使用）。
     *
     * `MediaStore.createDeleteRequest` 的结果只给 RESULT_OK，不携带逐项删除的列表；
     * 但回调送达时删除已经完成。所以「用户实际删了哪几个」只能靠回查存在性判断：
     * 已不存在 = 已删，仍存在 = 用户取消勾选。
     *
     * 查询失败一律按「仍存在」返回：宁可让账本保留一条可重试的失败记录，
     * 也不能把没删掉的文件谎报成已删除（那样原件永远失去重试机会）。
     */
    fun uriStillExists(
        context: Context,
        uri: Uri,
    ): Boolean {
        if (uri.scheme == "file") {
            val path = uri.path ?: return true
            return File(path).exists()
        }
        if (uri.scheme != "content") return true
        return try {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { cursor ->
                cursor.moveToFirst()
            } ?: true
        } catch (e: Exception) {
            PjmLogger.w(TAG, "回查删除结果失败，按「仍存在」保守处理: $uri", e)
            true
        }
    }

    private fun getPathFromUri(
        context: Context,
        uri: Uri,
    ): String? = OriginalFileDeleter.resolveRealPath(context, uri)

    private fun getMediaUriFromPath(
        context: Context,
        path: String,
    ): Uri? {
        val file = File(path)
        val projection = arrayOf(MediaStore.MediaColumns._ID)
        val selection = "${MediaStore.MediaColumns.DATA} = ?"
        val args = arrayOf(file.absolutePath)

        // 依次尝试图片、视频、音频集合：external 集合在部分系统版本上查询 _data 受限
        val collections =
            listOf(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Files.getContentUri("external"),
            )

        for (collection in collections) {
            try {
                context.contentResolver.query(collection, projection, selection, args, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val id = cursor.getLong(0)
                        return Uri.withAppendedPath(collection, id.toString())
                    }
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    /** 经 MediaStore 把图片或视频导出到公共目录 Pictures/PJM 与 Movies/PJM */
    fun exportToPublicDirectory(
        context: Context,
        file: File,
        fileName: String,
    ): Boolean {
        if (!file.exists()) return false
        val extension = getFileExtension(fileName)
        val isImage = isImageFile(fileName)
        val isVideo = isVideoFile(fileName)
        if (!isImage && !isVideo) return false

        // MIME 取不到时不能把 null 塞进 ContentValues（#72）：
        // MediaStore 会直接拒绝这次插入，导出静默失败。
        // 兜底用对应媒体大类的通配类型 —— 插入能成功，系统再按内容识别。
        val mimeType =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
                ?: if (isImage) "image/*" else "video/*"
        val contentValues =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val relativePath = if (isImage) Environment.DIRECTORY_PICTURES + "/PJM" else Environment.DIRECTORY_MOVIES + "/PJM"
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            }

        val collection = if (isImage) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val uri = context.contentResolver.insert(collection, contentValues) ?: return false

        return try {
            val output = context.contentResolver.openOutputStream(uri)
            if (output == null) {
                runCatching { context.contentResolver.delete(uri, null, null) }
                return false
            }
            output.use { out ->
                file.inputStream().use { input ->
                    input.copyTo(out, CabinetManager.ADAPTIVE_BUFFER_SIZE)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                contentValues.clear()
                contentValues.put(MediaStore.MediaColumns.IS_PENDING, 0)
                context.contentResolver.update(uri, contentValues, null, null)
            }
            PjmLogger.i(TAG, "Successfully exported $fileName to public gallery")
            true
        } catch (e: Exception) {
            PjmLogger.e(TAG, "Export failed for $fileName", e)
            context.contentResolver.delete(uri, null, null)
            false
        }
    }
}
