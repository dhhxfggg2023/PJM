package com.dhhxfggg.pjm.domain.ai.knowledge

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.dhhxfggg.pjm.domain.ai.search.PageFetch
import com.dhhxfggg.pjm.domain.ai.search.PageFetcher
import com.dhhxfggg.pjm.domain.ai.search.WebUrlGuard
import com.dhhxfggg.pjm.domain.reader.BookFormat
import com.dhhxfggg.pjm.domain.reader.BookLoadFailure
import com.dhhxfggg.pjm.domain.reader.BookLoadResult
import com.dhhxfggg.pjm.domain.reader.BookLoader
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 把「文件 / 网页 / 粘贴的文字」变成知识库里的一份资料。
 *
 * ### 三条入口，一条落库路径
 * 文件与网页的差别只在**怎么拿到正文**；拿到之后，「截断 → 切块 → 存原文 → 写元数据」
 * 必须完全一样。所以三段都收敛到 [importText]。
 *
 * ### 文件解析用的是阅读器那一套
 * 用户手机里的一本书，阅读器能打开，知识库就应该能收 —— 两边各写一套解析，
 * 迟早出现「阅读器能看，导入说格式不支持」。所以这里直接调
 * [BookLoader.loadWithReason]，连失败原因（DRM / 固定版式 / 编码不认识）都复用。
 *
 * ### 大文件为什么截断而不是拒绝
 * 一份资料要参与**每一轮**提问的本地检索：500 万字的书切出一万块，
 * 每轮光切词就要几百毫秒，正文还要常驻内存。截到 [KnowledgeLimits.MAX_CHARS]
 * 并在资料上标「已截断」是诚实的做法 —— 用户知道少了，也知道为什么。
 */
@Singleton
class KnowledgeImporter
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val store: KnowledgeStore,
        private val pageFetcher: PageFetcher,
    ) {
        /**
         * 导入一段文字（粘贴框走的也是这条）。
         *
         * 空白内容不产生空文档：知识库里一条「什么都没有」的资料，
         * 只会在检索时占一个位置，用户还得手动删掉它。
         */
        suspend fun importText(
            title: String,
            text: String,
            source: String = "text",
        ): KnowledgeImportOutcome {
            val (body, truncated) = KnowledgeText.clamp(text)
            if (body.isEmpty()) return KnowledgeImportOutcome.Failure(KnowledgeImportFailure.EMPTY)
            val doc =
                store.addDocument(title = title, text = body, source = source, truncated = truncated)
                    ?: return KnowledgeImportOutcome.Failure(KnowledgeImportFailure.EMPTY)
            return KnowledgeImportOutcome.Success(doc = doc, truncated = truncated)
        }

        /**
         * 从系统文件选择器拿到的 [uri] 导入。
         *
         * ### 为什么要先复制到 cache 再解析
         * [BookLoader] 要的是 [File]（zip 要随机访问、要 seek），而 SAF 给的是流。
         * 复制一份到 cacheDir、解析完立刻删掉，是这两头之间最短的路。
         * 扩展名必须带上：格式判定完全靠它。
         */
        suspend fun importFile(uri: Uri): KnowledgeImportOutcome =
            withContext(Dispatchers.IO) {
                val name = displayNameOf(uri)
                val extension = name.substringAfterLast('.', "").lowercase()
                if (!isSupported(name)) {
                    return@withContext KnowledgeImportOutcome.Failure(
                        KnowledgeImportFailure.UNSUPPORTED_FORMAT,
                        extension.ifBlank { null },
                    )
                }
                val temp =
                    File(
                        context.cacheDir,
                        "knowledge_import_" + UUID.randomUUID() +
                            if (extension.isEmpty()) "" else "." + extension,
                    )
                try {
                    when (copyTo(temp, uri)) {
                        CopyResult.TOO_LARGE ->
                            return@withContext KnowledgeImportOutcome.Failure(KnowledgeImportFailure.TOO_LARGE)
                        CopyResult.FAILED ->
                            return@withContext KnowledgeImportOutcome.Failure(KnowledgeImportFailure.UNREADABLE)
                        CopyResult.OK -> Unit
                    }
                    val loaded = BookLoader.loadWithReason(temp)
                    when (loaded) {
                        is BookLoadResult.Success -> {
                            val text = KnowledgeText.of(loaded.book.paragraphs)
                            val title =
                                loaded.book.title
                                    ?.trim()
                                    ?.takeIf { it.isNotEmpty() }
                                    ?: name.substringBeforeLast('.').trim()
                            importText(title = title, text = text, source = "file")
                        }
                        is BookLoadResult.Failure ->
                            KnowledgeImportOutcome.Failure(loaded.reason.toImportFailure())
                    }
                } catch (e: Throwable) {
                    PjmLogger.w(TAG, "文件导入失败", e)
                    KnowledgeImportOutcome.Failure(KnowledgeImportFailure.UNREADABLE, e.message)
                } finally {
                    // 解析用的副本不留在盘上，用户清缓存时不用猜它是干什么的
                    temp.delete()
                }
            }

        /**
         * 从网页链接导入。
         *
         * 地址合法性走 [WebUrlGuard]（与 AI 的读网页工具同一份判定），
         * 抓取走 [PageFetcher]，并且**允许直连**：这是用户自己粘的链接、自己按的导入，
         * 不该因为「没配置联网搜索」就做不到。
         */
        suspend fun importUrl(rawUrl: String): KnowledgeImportOutcome {
            val url =
                when (val verdict = WebUrlGuard.check(rawUrl)) {
                    is WebUrlGuard.Verdict.Ok -> verdict.url
                    is WebUrlGuard.Verdict.Rejected ->
                        return KnowledgeImportOutcome.Failure(KnowledgeImportFailure.BAD_URL, verdict.reason.name)
                }
            return when (val page = pageFetcher.fetch(url, allowDirectFallback = true)) {
                is PageFetch.Success -> {
                    // 标题优先级：页面标题 > 站点名。页面标题常带站点后缀，但不额外裁剪 ——
                    // 裁错了（例如「React - 入门」）比留着更糟，用户能自己改的事别替他猜。
                    val title =
                        page.title
                            .trim()
                            .take(80)
                            .ifBlank { url.host }
                    importText(title = title, text = page.content, source = "url")
                }
                is PageFetch.Failure ->
                    KnowledgeImportOutcome.Failure(
                        reason =
                            if (page.reason == PageFetch.Failure.Reason.TOO_LARGE) {
                                KnowledgeImportFailure.TOO_LARGE
                            } else {
                                KnowledgeImportFailure.NETWORK
                            },
                        detail = page.detail,
                    )
            }
        }

        /** 扩展名在阅读器支持范围内，或属于应用认得的纯文本 */
        private fun isSupported(name: String): Boolean = BookFormat.of(name) != null || FileUtils.isTextFile(name)

        /**
         * 从 URI 里取一个**给人看的文件名**。
         *
         * SAF 的 lastPathSegment 常常是一串 id（document/1234），
         * 真正的名字在 OpenableColumns.DISPLAY_NAME 里。
         */
        private fun displayNameOf(uri: Uri): String {
            if (uri.scheme == "file") return uri.path?.substringAfterLast('/').orEmpty()
            runCatching {
                context.contentResolver
                    .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0 && cursor.moveToFirst()) {
                            val value = cursor.getString(index)
                            if (!value.isNullOrBlank()) return value
                        }
                    }
            }.onFailure { PjmLogger.w(TAG, "读文件名失败", it) }
            return uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        }

        /** 打开源文件；file:// 也要能读（分享与测试进来的文件都是这种形式） */
        private fun openStream(uri: Uri): InputStream? =
            if (uri.scheme == "file") {
                uri.path?.let { path -> File(path).takeIf { it.isFile }?.inputStream() }
            } else {
                context.contentResolver.openInputStream(uri)
            }

        /**
         * 复制到 cache，边拷边量。
         *
         * 不能先看 length() 再决定：content provider 常常报 -1 或者报一个不准的值，
         * 真正的体积只有读出来才知道。
         */
        private fun copyTo(
            target: File,
            uri: Uri,
        ): CopyResult {
            val input = openStream(uri) ?: return CopyResult.FAILED
            input.use { stream ->
                target.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > KnowledgeLimits.MAX_FILE_BYTES) return CopyResult.TOO_LARGE
                        out.write(buffer, 0, read)
                    }
                }
            }
            return if (target.length() > 0L) CopyResult.OK else CopyResult.FAILED
        }

        /** 阅读器的失败原因 → 知识库的失败原因（两边分类是对齐的，只是各说各的话） */
        private fun BookLoadFailure.toImportFailure(): KnowledgeImportFailure =
            when (this) {
                BookLoadFailure.UNSUPPORTED_FORMAT -> KnowledgeImportFailure.UNSUPPORTED_FORMAT
                BookLoadFailure.DRM_PROTECTED -> KnowledgeImportFailure.DRM
                BookLoadFailure.FIXED_LAYOUT -> KnowledgeImportFailure.FIXED_LAYOUT
                BookLoadFailure.CORRUPTED -> KnowledgeImportFailure.CORRUPTED
                // 编码认不出来与文件读不出来，对用户是同一件事：这份文件没法用
                BookLoadFailure.DECODE_FAILED, BookLoadFailure.FILE_UNREADABLE -> KnowledgeImportFailure.UNREADABLE
            }

        private enum class CopyResult { OK, FAILED, TOO_LARGE }

        private companion object {
            private const val TAG = "KnowledgeImporter"
        }
    }
