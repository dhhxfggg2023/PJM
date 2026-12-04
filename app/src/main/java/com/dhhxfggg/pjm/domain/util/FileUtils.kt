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
        )

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "gif", "bmp", "webp", "heic", "heif", "ico", "tiff", "svg")
    private val VIDEO_EXT = setOf("mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "m4v", "3gp", "ts", "rmvb")
    private val AUDIO_EXT = setOf("mp3", "aac", "ogg", "flac", "m4a", "wav", "opus", "amr", "wma", "mid")

    /** 应用内可直接查看的纯文本类型，含配置、日志与代码 */
    private val TEXT_EXT =
        setOf(
            "txt",
            "text",
            "epub",
            "fb2",
            "xhtml",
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

    /** 规范命名分享目录：位于缓存目录，存放与原文件同内容的硬链接或副本，可被系统回收 */
    private const val NAMED_SHARE_DIR = "pjm_named_share"

    /** 硬链接不可用时的复制上限：超过该体积不再复制，直接退回原始文件名，避免分享卡顿 */
    private const val MAX_COPY_FALLBACK_BYTES = 256L * 1024 * 1024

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
        return false
    }

    private val UUID_PATTERN =
        Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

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

        val dir = File(context.cacheDir, NAMED_SHARE_DIR)
        runCatching { dir.mkdirs() }
        cleanupOldNamedFiles(dir)

        val target = uniqueNamedFile(dir, displayName)
        // 1) 硬链接：零拷贝，与原文件同 inode，删除副本不影响原文件；需要 API 26 及以上
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                Files.createLink(target.toPath(), src.toPath())
                return target
            }
        }
        // 2) 复制兜底：仅限体积适中的文件，避免大文件分享卡顿
        if (src.length() <= MAX_COPY_FALLBACK_BYTES) {
            runCatching {
                src.copyTo(target)
                return target
            }
        }
        // 3) 两种方式都失败时退回原文件，外部看到的仍是磁盘原名
        PjmLogger.w(TAG, "无法生成规范名副本，退回原文件: ${src.name}")
        return src
    }

    private fun uniqueNamedFile(
        dir: File,
        displayName: String,
    ): File {
        val candidate = File(dir, displayName)
        if (!candidate.exists()) return candidate
        val dot = displayName.lastIndexOf('.')
        val base = if (dot > 0) displayName.substring(0, dot) else displayName
        val ext = if (dot > 0) displayName.substring(dot) else ""
        var n = 2
        while (File(dir, "${base}_$n$ext").exists()) n++
        return File(dir, "${base}_$n$ext")
    }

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
     *  - [com.dhhxfggg.pjm.domain.util.IngestionEngine] 用严格正则（正确）；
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

    fun isArchiveFile(fileName: String): Boolean = getFileExtension(fileName) in setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz")

    /** 按扩展名归入资源柜分类 */
    fun getCategory(fileName: String): String {
        val ext = getFileExtension(fileName)
        return when (ext) {
            "pjm" -> "pjm"
            in IMAGE_EXT -> "images"
            in VIDEO_EXT -> "videos"
            in AUDIO_EXT -> "audios"
            in TEXT_EXT -> "texts"
            else -> "others"
        }
    }

    /** 把字节数格式化为带单位的可读字符串（GB、MB、KB、B） */
    fun formatFileSize(bytes: Long): String =
        when {
            bytes >= 1_000_000_000 -> "%.2f GB".format(Locale.US, bytes / 1_000_000_000.0)
            bytes >= 1_000_000 -> "%.2f MB".format(Locale.US, bytes / 1_000_000.0)
            bytes >= 1_000 -> "%.2f KB".format(Locale.US, bytes / 1_000.0)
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

            if (uri.authority == MediaStore.AUTHORITY || uri.authority?.contains("media") == true) {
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

    private fun getPathFromUri(
        context: Context,
        uri: Uri,
    ): String? {
        if (uri.scheme == "file") return uri.path
        return try {
            context.contentResolver.query(uri, arrayOf("_data"), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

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

        val contentValues =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension))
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
