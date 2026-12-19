package com.dhhxfggg.pjm.domain.util

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File

/**
 * 统一的系统分享出口。三条约束决定接收方能否正确识别与打开内容：
 *
 * 1. MIME 必须反映真实内容：全部为图片时声明 image 大类通配，视频、音频同理，
 *    混合类型才退化为全通配。接收方据此选择「图片处理器」还是「文件处理器」。
 * 2. 必须写入 ClipData：`FLAG_GRANT_READ_URI_PERMISSION` 只对 getData() 与 getClipData()
 *    中的 URI 生效，只给 EXTRA_STREAM 时部分 ROM 与接收方拿不到读权限。
 * 3. Chooser 也要补授权标志：系统会把内层 Intent 的标志迁移到 chooser，
 *    显式再补一次以规避个别 ROM 的迁移遗漏。
 */
object ShareUtils {
    private const val FILE_PROVIDER_SUFFIX = ".fileprovider"
    private const val FALLBACK_MIME = "application/octet-stream"
    private const val ANY_MIME = "*/*"

    /** 媒体大类：子类型混杂时取该大类的通配类型，而不是具体 MIME */
    private val MEDIA_FAMILIES = setOf("image", "video", "audio")

    /** 构造 FileProvider URI；失败返回 null，不抛异常打断整批分享 */
    fun fileProviderUri(
        context: Context,
        file: File,
    ): Uri? =
        runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}$FILE_PROVIDER_SUFFIX", file)
        }.getOrNull()

    /**
     * 解析单个 URI 的真实 MIME。
     *
     * 先问 ContentResolver（FileProvider 会按扩展名回答），拿不到或只拿到
     * `application/octet-stream` 时，再按 URI 末段扩展名兜底。
     */
    fun resolveMimeType(
        context: Context,
        uri: Uri,
    ): String {
        val fromResolver = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        if (!fromResolver.isNullOrBlank() && fromResolver != FALLBACK_MIME) return fromResolver
        val name = uri.lastPathSegment ?: ""
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext.isNotEmpty()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        }
        // fromResolver 可能是空串（个别 ContentProvider 返回 ""），只判 null 会把空串原样返回；
        // 接收方拿到 type="" 的 Intent 会当作无类型，分享面板可能匹配不到任何应用
        return fromResolver?.takeIf { it.isNotBlank() } ?: FALLBACK_MIME
    }

    /**
     * 推导多文件分享的公共 MIME。
     *
     * - 同属一个媒体大类（image / video / audio）：取该大类的通配类型，接收方据此识别图片
     * - 所有 MIME 完全一致：取该 MIME
     * - 其余情况：全通配
     */
    fun resolveCommonMimeType(
        context: Context,
        uris: List<Uri>,
    ): String {
        if (uris.isEmpty()) return ANY_MIME
        val types = uris.map { resolveMimeType(context, it) }
        val families = types.map { it.substringBefore('/') }.toSet()
        if (families.size == 1 && families.first() in MEDIA_FAMILIES) {
            return "${families.first()}/*"
        }
        val distinct = types.toSet()
        return if (distinct.size == 1) distinct.first() else ANY_MIME
    }

    /**
     * 由文件列表构造可分享的 URI，跳过无法暴露的文件。
     *
     * 返回成功的 URI 与失败的文件名，调用方须据此提示用户，不得静默少发。
     */
    fun toShareUris(
        context: Context,
        files: List<File>,
    ): Pair<List<Uri>, List<String>> {
        val uris = ArrayList<Uri>(files.size)
        val failed = ArrayList<String>()
        files.forEach { file ->
            val uri = fileProviderUri(context, file)
            if (uri != null) uris.add(uri) else failed.add(file.name)
        }
        return uris to failed
    }

    /**
     * 构造交给 `startActivity` 的 chooser Intent；URI 为空时返回 null。
     *
     * 已知限制：全部 URI 会塞进同一个 Intent（EXTRA_STREAM 与 ClipData），而 Binder 事务上限约 1MB，
     * 经验上超过约 200 项时接收方可能抛 TransactionTooLargeException（由调用方兜住）。
     * 这里不做静默截断：少发文件且无提示，比直接失败更难排查。
     */
    fun createShareChooser(
        context: Context,
        uris: List<Uri>,
        chooserTitle: String,
    ): Intent? {
        if (uris.isEmpty()) return null
        // 超过经验上限时留日志，便于把「分享无反应」定位到事务超限而非 MIME / URI 问题
        if (uris.size > MAX_SAFE_SHARE_ITEMS) {
            PjmLogger.w(TAG, "批量分享 " + uris.size + " 项，超过约 " + MAX_SAFE_SHARE_ITEMS + " 项时可能触发 TransactionTooLargeException")
        }
        val mimeType = resolveCommonMimeType(context, uris)
        val multiple = uris.size > 1
        val target =
            Intent(if (multiple) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND).apply {
                type = mimeType
                if (multiple) {
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                } else {
                    putExtra(Intent.EXTRA_STREAM, uris.first())
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                // 所有 URI 的读权限随 ClipData 一并授予接收方
                clipData = buildClipData(context, uris)
            }
        return Intent.createChooser(target, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /**
     * 单文件分享；[mimeType] 为 null 时按真实文件类型推导。
     */
    fun createShareChooser(
        context: Context,
        file: File,
        chooserTitle: String,
        mimeType: String? = null,
    ): Intent? {
        val uri = fileProviderUri(context, file) ?: return null
        if (mimeType == null) return createShareChooser(context, listOf(uri), chooserTitle)
        val target =
            Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = buildClipData(context, listOf(uri))
            }
        return Intent.createChooser(target, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /**
     * 多份副本一起分享（如导出的业务日志 + 错误日志）。
     *
     * 与 [toShareUris] 不同，这里要求**全部**都能暴露给 FileProvider：少带一份错误日志，
     * 用户拿到的"诊断日志"就缺了崩溃堆栈。任何一份失败直接返回 null 让调用方报错，
     * 不静默少发。
     *
     * @return chooser Intent；[files] 为空或任一文件无法暴露时为 null
     */
    fun createShareChooserForFiles(
        context: Context,
        files: List<File>,
        chooserTitle: String,
        mimeType: String? = null,
        multiple: Boolean = false,
    ): Intent? {
        if (files.isEmpty() || (multiple && files.size < 2)) return null
        val uris = files.map { fileProviderUri(context, it) ?: return null }
        return createShareChooserForUris(context, uris, chooserTitle, mimeType, multiple)
    }

    /**
     * 由已解析好的 FileProvider URI 构造分享 Intent（与文件来源解耦，便于单测直接验证 Intent 结构）。
     *
     * - [multiple] 为 true 时用 ACTION_SEND_MULTIPLE，并把全部 URI 同时放进 EXTRA_STREAM 与 ClipData；
     * - 为 false 时按单文件 ACTION_SEND 处理，类型缺省时按 [uris] 首个解析。
     *
     * @return chooser Intent；[uris] 为空或 [multiple] 时不足 2 项返回 null
     */
    fun createShareChooserForUris(
        context: Context,
        uris: List<Uri>,
        chooserTitle: String,
        mimeType: String? = null,
        multiple: Boolean = false,
    ): Intent? {
        if (uris.isEmpty() || (multiple && uris.size < 2)) return null
        val type = mimeType ?: resolveCommonMimeType(context, uris)
        val target =
            if (multiple) {
                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    this.type = type
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                }
            } else {
                Intent(Intent.ACTION_SEND).apply {
                    this.type = type
                    putExtra(Intent.EXTRA_STREAM, uris.first())
                }
            }
        target.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        target.clipData = buildClipData(context, uris)
        return Intent.createChooser(target, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun buildClipData(
        context: Context,
        uris: List<Uri>,
    ): ClipData {
        val clip = ClipData.newUri(context.contentResolver, CLIP_LABEL, uris.first())
        uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
        return clip
    }

    private const val CLIP_LABEL = "pjm_share"

    private const val TAG = "ShareUtils"

    /** 批量分享的经验安全上限（Binder 事务 1MB）；只用于日志提示，不强制截断 */
    private const val MAX_SAFE_SHARE_ITEMS = 200

    /**
     * 判断一批文件是否需要先打包成单个容器再分享。
     *
     * Binder 事务上限约 1MB，每个 Uri 在 Intent 里还会附带 ClipData 与安全标记，
     * 经验上超过约 200 项时接收方可能抛 TransactionTooLargeException。
     * 纯函数，便于单测钉住阈值。
     */
    fun shouldPackBeforeShare(files: List<File>): Boolean = files.size > MAX_SAFE_SHARE_ITEMS

    /**
     * 为一批文件构造分享 Intent：超过安全上限时先打包成单个 .pjm 容器再分享。
     *
     * 打包由调用方提供的 [pack] 回调完成（真正实现在 CabinetPackager，涉及数据库与 IO）；
     * 打包失败时回退到原文件列表并**如实返回**，让调用方提示用户，绝不静默少发。
     *
     * ### 为什么把失败名单一起返回
     * 构造分享 URI 要走一遍 ContentProvider（`fileProviderUri`），
     * 批量分享上百项时这个开销不小。以前调用方为了拿失败名单，
     * 会在拿到 chooser 之后再调一次 [toShareUris] —— 同一批文件走两遍 Provider。
     * 一次调用把两件事都做掉：既省掉重复遍历，也让「哪些没发出去」
     * 与「实际发出去的那一批」出自同一次计算，不会因为两次调用之间文件状态变化而对不上。
     *
     * @return chooser、是否已改为打包分享、以及无法分享的文件名
     */
    fun createShareChooserWithPacking(
        context: Context,
        files: List<File>,
        chooserTitle: String,
        pack: (List<File>) -> File?,
    ): Triple<Intent?, Boolean, List<String>> {
        if (files.isEmpty()) return Triple(null, false, emptyList())
        val (uris, failed) = toShareUris(context, files)
        if (!shouldPackBeforeShare(files)) return Triple(createShareChooser(context, uris, chooserTitle), false, failed)
        val packed = runCatching { pack(files) }.getOrNull()
        if (packed == null) {
            PjmLogger.w(TAG, "批量分享打包失败，回退到原文件列表（可能触发 TransactionTooLargeException）")
            return Triple(createShareChooser(context, uris, chooserTitle), false, failed)
        }
        // 打包成功时整批都进了容器，不再有「漏掉哪几个」这回事
        return Triple(createShareChooser(context, packed, chooserTitle, "application/octet-stream"), true, emptyList())
    }
}
