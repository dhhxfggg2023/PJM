package com.dhhxfggg.pjm.domain.reader

import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.Charset
import java.util.zip.ZipFile

/**
 * 电子书加载器：把磁盘上的文件解析成 [BookDocument]。
 *
 * 支持 TXT / EPUB / FB2 / HTML / Markdown。全部本地解析，不联网、不引三方排版引擎。
 * 每种格式最终都收敛到「段落列表 + 章节列表」，阅读器只需面对这一种结构。
 */
object BookLoader {
    private const val TAG = "BookLoader"

    /** 非流式格式（HTML/MD/FB2/RTF/MOBI）的单次读取上限 */
    const val TEXT_READ_LIMIT_BYTES = 8L * 1024 * 1024

    /** 纯文本 TXT 流式读取上限（64 MB，足以完整装下绝大多数长篇小说） */
    const val TXT_STREAM_LIMIT_BYTES = 64L * 1024 * 1024

    /** 单个压缩条目的解压上限，防 zip 炸弹 */
    private const val MAX_ENTRY_BYTES = 32L * 1024 * 1024

    /** 单段最大字符数：超长行按这个切开，避免一段就占满整页导致排版畸形 */
    private const val MAX_PARAGRAPH_CHARS = 2000

    /**
     * 一个压缩包（EPUB/DOCX/ODT）解压后的**总字符数**上限。
     *
     * 单条目 32MB 的上限挡不住「条目多」：10MB 的 zip 可以解压出几 GB。
     * 这个上限管总量。
     *
     * 按字符算而不是字节：内存占用与字符数同量级（UTF-16 每字符 2 字节），
     * 而解压后的内容已经以字符串形式存在内存里。
     */
    private const val MAX_TOTAL_UNCOMPRESSED_CHARS = 64L * 1024 * 1024

    /** 一个压缩包解压后的**总段落数**上限 */
    private const val MAX_TOTAL_PARAGRAPHS = 200_000

    /** 流式 TXT 最大段落数上限 */
    private const val MAX_TXT_PARAGRAPHS = 400_000

    fun load(file: File): BookDocument? =
        when (val result = loadWithReason(file)) {
            is BookLoadResult.Success -> result.book
            is BookLoadResult.Failure -> null
        }

    /**
     * 加载并给出失败原因。
     *
     * 与 [load] 的区别只在于**失败时能说清为什么**：
     * 界面据此给不同的下一步动作（换应用 / 重新拿文件 / 手动指定编码 / 提示有 DRM）。
     * 合成一句「打不开」等于把判断的责任推给用户。
     */
    fun loadWithReason(file: File): BookLoadResult {
        // 代码 / 配置 / 日志这类文件不在「书籍格式」里，但它们本来就是纯文本：
        // 退回 TXT 分支，按纯文本打开，不要因为扩展名不认识就报「打不开」。
        val known = BookFormat.of(file.name)
        val format =
            if (known != null) {
                known
            } else if (FileUtils.isTextFile(file.name)) {
                BookFormat.TXT
            } else {
                return BookLoadResult.Failure(BookLoadFailure.UNSUPPORTED_FORMAT)
            }
        if (!file.exists() || !file.canRead()) {
            return BookLoadResult.Failure(BookLoadFailure.FILE_UNREADABLE)
        }
        return try {
            val book =
                when (format) {
                    BookFormat.TXT -> loadText(file)
                    BookFormat.EPUB -> loadEpub(file)
                    BookFormat.FB2 -> loadFb2(file)
                    BookFormat.HTML -> loadHtml(file)
                    BookFormat.MARKDOWN -> loadMarkdown(file)
                    BookFormat.DOCX -> loadOffice(file, docx = true)
                    BookFormat.ODT -> loadOffice(file, docx = false)
                    BookFormat.RTF -> loadRtf(file)
                    BookFormat.MOBI -> loadMobi(file)
                }
            if (book != null) {
                BookLoadResult.Success(book)
            } else {
                BookLoadResult.Failure(classifyFailure(file, format))
            }
        } catch (e: Throwable) {
            PjmLogger.w(TAG, "加载失败: " + file.name, e)
            BookLoadResult.Failure(classifyFailure(file, format))
        }
    }

    /**
     * 把「加载不出来」细分成几种原因。
     *
     * 顺序有意义：DRM 与固定版式要在「内容损坏」之前判 ——
     * 一本带 DRM 的书同样解不出正文，但用户拿到「损坏」的提示会去重新下载，
     * 而正确答案是「这本书加密了，本应用打不开」。
     */
    private fun classifyFailure(
        file: File,
        format: BookFormat,
    ): BookLoadFailure {
        if (format == BookFormat.EPUB) {
            if (hasEpubDrm(file)) return BookLoadFailure.DRM_PROTECTED
            if (isFixedLayoutEpub(file)) return BookLoadFailure.FIXED_LAYOUT
        }
        // 纯文本读不出段落：要么是空的，要么编码完全认不出来
        if (format == BookFormat.TXT && file.length() > 0L) {
            return BookLoadFailure.DECODE_FAILED
        }
        return BookLoadFailure.CORRUPTED
    }

    /**
     * EPUB 是否带 DRM。
     *
     * EPUB 的 DRM 标志写在 `META-INF/encryption.xml` 里。
     * 带 DRM 的书不解密也能列出条目名，但正文是乱码 —— 表现为「打不开」，
     * 而真实原因是「这本书加密了」，换个应用也未必能开。
     */
    private fun hasEpubDrm(file: File): Boolean =
        runCatching {
            ZipFile(file).use { zip ->
                val encryption = readEntry(zip, "META-INF/encryption.xml") ?: return@use false
                // 只要 encryption.xml 存在且列出了加密条目，就认为有 DRM。
                // 不区分算法：判断的目的是「告诉用户这本书加密了」，不是判断能否解开。
                XmlText.tags(encryption, "encryptedData").isNotEmpty()
            }
        }.getOrDefault(false)

    /**
     * EPUB 是否是固定版式（pre-paginated）。
     *
     * 固定版式的书每页尺寸固定、不能重排，本应用按可重排文本处理会排版全乱。
     * 与其排出一堆错乱的页，不如直接告诉用户这本要用别的应用打开。
     */
    private fun isFixedLayoutEpub(file: File): Boolean =
        runCatching {
            ZipFile(file).use { zip ->
                val container = readEntry(zip, "META-INF/container.xml") ?: return@use false
                val opfPath = XmlText.attr(container, "full-path") ?: return@use false
                val opf = readEntry(zip, opfPath) ?: return@use false
                opf.contains("pre-paginated")
            }
        }.getOrDefault(false)

    // ---------------- TXT ----------------

    internal fun loadText(
        file: File,
        maxBytes: Long = TXT_STREAM_LIMIT_BYTES,
    ): BookDocument? {
        if (file.length() <= 0L) return null
        val head = ByteArray(4)
        val headLen =
            file.inputStream().use { input ->
                var n = 0
                while (n < head.size) {
                    val r = input.read(head, n, head.size - n)
                    if (r <= 0) break
                    n += r
                }
                n
            }
        if (headLen == 0) return null
        val headSlice = if (headLen == head.size) head else head.copyOf(headLen)
        val bomLen = TextDecoding.bomLength(headSlice)
        val charset = TextDecoding.bomCharset(headSlice) ?: TextDecoding.detectCharset(file)

        val paragraphs = ArrayList<String>(1024)
        var hitParagraphLimit = false
        file.inputStream().use { raw ->
            var toSkip = bomLen
            while (toSkip > 0) {
                val skipped = raw.skip(toSkip.toLong())
                if (skipped <= 0) {
                    if (raw.read() < 0) break else toSkip--
                } else {
                    toSkip -= skipped.toInt()
                }
            }
            val bounded = BoundedInputStream(raw, (maxBytes - bomLen).coerceAtLeast(0L))
            BufferedReader(InputStreamReader(bounded, charset), 64 * 1024).use { reader ->
                while (true) {
                    val rawLine = reader.readLine() ?: break
                    val line = rawLine.trim().trimEnd('\u3000').trimStart('\uFEFF')
                    if (line.isEmpty()) continue
                    if (line.length <= MAX_PARAGRAPH_CHARS) {
                        paragraphs.add(line)
                    } else {
                        paragraphs.addAll(splitLongParagraph(line))
                    }
                    if (paragraphs.size >= MAX_TXT_PARAGRAPHS) {
                        hitParagraphLimit = true
                        break
                    }
                }
            }
        }
        if (paragraphs.isEmpty()) return null
        val truncated = file.length() > maxBytes || hitParagraphLimit
        return BookDocument(
            format = BookFormat.TXT,
            paragraphs = paragraphs,
            chapters = ChapterDetection.detect(paragraphs),
            truncated = truncated,
        )
    }

    private class BoundedInputStream(
        input: InputStream,
        private var remaining: Long,
    ) : FilterInputStream(input) {
        override fun read(): Int {
            if (remaining <= 0L) return -1
            val b = super.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (remaining <= 0L) return -1
            val allowed = minOf(len.toLong(), remaining).toInt()
            val n = super.read(b, off, allowed)
            if (n > 0) remaining -= n
            return n
        }
    }

    private fun readLimited(
        file: File,
        limit: Long,
    ): ByteArray {
        val length = file.length()
        if (length <= limit) return file.readBytes()
        val buffer = ByteArray(limit.toInt())
        var read = 0
        file.inputStream().use { input ->
            while (read < buffer.size) {
                val n = input.read(buffer, read, buffer.size - read)
                if (n <= 0) break
                read += n
            }
        }
        return if (read == buffer.size) buffer else buffer.copyOf(read)
    }

    // ---------------- 通用规整 ----------------

    /**
     * 纯文本 → 段落。
     *
     * 中文 txt 常见两种排版：一条自然段一行，或者整章挤在一行里靠缩进/空行分隔。
     * 这里按行切，再把超长行按句末标点回卷成合适长度，保证分页不会出现巨大段。
     */
    fun toParagraphs(text: String): List<String> {
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val out = ArrayList<String>(normalized.length / 40 + 8)
        for (rawLine in normalized.lineSequence()) {
            val line = rawLine.trim().trimEnd('\u3000')
            if (line.isEmpty()) continue
            if (line.length <= MAX_PARAGRAPH_CHARS) {
                out.add(line)
            } else {
                out.addAll(splitLongParagraph(line))
            }
        }
        return out
    }

    /** 超长行按句号/问号/感叹号回卷，找不到标点就硬切 */
    private fun splitLongParagraph(line: String): List<String> {
        val result = ArrayList<String>(line.length / MAX_PARAGRAPH_CHARS + 1)
        var start = 0
        while (start < line.length) {
            val end = minOf(start + MAX_PARAGRAPH_CHARS, line.length)
            if (end == line.length) {
                result.add(line.substring(start))
                break
            }
            // 从后往前找最近的句末标点，让切开的位置落在句子边界上
            var cut = -1
            for (i in end - 1 downTo start + MAX_PARAGRAPH_CHARS / 2) {
                if (line[i] in "。！？；…") {
                    cut = i + 1
                    break
                }
            }
            if (cut <= start) cut = end
            result.add(line.substring(start, cut))
            start = cut
        }
        return result
    }

    // ---------------- EPUB ----------------

    private fun loadEpub(file: File): BookDocument? {
        if (file.length() <= 0L) return null
        return ZipFile(file).use { zip ->
            val container = readEntry(zip, "META-INF/container.xml") ?: return null
            val opfPath = XmlText.attr(container, "full-path") ?: return null
            val opf = readEntry(zip, opfPath) ?: return null
            val base = opfPath.substringBeforeLast('/', "")
            val meta = XmlText.parseOpfMetadata(opf)

            val manifest = HashMap<String, String>()
            XmlText.tags(opf, "item").forEach { tag ->
                val id = XmlText.attr(tag, "id") ?: return@forEach
                val href = XmlText.attr(tag, "href") ?: return@forEach
                val type = XmlText.attr(tag, "media-type").orEmpty()
                if (type.contains("html")) manifest[id] = XmlText.join(base, href)
            }
            val order = ArrayList<String>()
            XmlText.tags(opf, "itemref").forEach { tag ->
                val idref = XmlText.attr(tag, "idref") ?: return@forEach
                manifest[idref]?.let { order.add(it) }
            }

            val navTitles = readNavTitles(zip, base, opf)
            val paragraphs = ArrayList<String>()
            val chapters = ArrayList<BookChapter>()
            // ### 解压总量预算
            //
            // 单个条目有 32MB 上限（见 [readEntryBytes]），但**条目数无上限**：
            // 一个 10MB 的 zip 可以解压出几 GB 文本，全部驻留内存 → OOM。
            //
            // 所以除了单条目上限，还要有**累计**上限：总字符数与总段落数。
            // 超限时停止读取并置 truncated —— 界面上会标注「只显示前一部分」，
            // 而不是默默崩掉。
            //
            // 这里按**字符**计（[readEntry] 已经把字节解成了字符串），
            // 上限同样按字符算 —— 内存占用与字符数同量级（UTF-16 每字符 2 字节）。
            var totalChars = 0L
            var truncated = false

            order.forEach { path ->
                if (truncated) return@forEach
                val html = readEntry(zip, path) ?: return@forEach
                totalChars += html.length
                if (totalChars > MAX_TOTAL_UNCOMPRESSED_CHARS || paragraphs.size >= MAX_TOTAL_PARAGRAPHS) {
                    truncated = true
                    return@forEach
                }
                val body = HtmlText.toPlainText(html)
                if (body.isEmpty()) return@forEach
                val title =
                    navTitles[path]
                        ?: HtmlText.firstHeading(html)
                        ?: path.substringAfterLast('/').substringBeforeLast('.')
                chapters.add(BookChapter(title, paragraphs.size, HtmlText.headingLevel(html)))
                paragraphs.addAll(body)
            }
            if (paragraphs.isEmpty()) return null
            BookDocument(
                format = BookFormat.EPUB,
                paragraphs = paragraphs,
                chapters = chapters,
                title = meta.title,
                author = meta.author,
                coverBytes = readCover(zip, base, opf),
                truncated = truncated,
            )
        }
    }

    private fun readNavTitles(
        zip: ZipFile,
        base: String,
        opf: String,
    ): Map<String, String> {
        val out = HashMap<String, String>()
        val navTag =
            XmlText.tags(opf, "item").firstOrNull { XmlText.attr(it, "properties")?.contains("nav") == true }
        val navHref = navTag?.let { XmlText.attr(it, "href") } ?: return out
        val nav = readEntry(zip, XmlText.join(base, navHref)) ?: return out
        val re = Regex("<a\\s[^>]*href\\s*=\\s*[\"']([^\"'#]+)[^\"']*[\"'][^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL)
        re.findAll(nav).forEach { m ->
            val href = XmlText.join(base, m.groupValues[1].trim())
            val title = XmlText.stripTags(m.groupValues[2]).trim()
            if (title.isNotEmpty()) out.putIfAbsent(href, title)
        }
        return out
    }

    private fun readCover(
        zip: ZipFile,
        base: String,
        opf: String,
    ): ByteArray? {
        val coverId =
            XmlText
                .tags(opf, "meta")
                .firstOrNull { XmlText.attr(it, "name") == "cover" }
                ?.let { XmlText.attr(it, "content") }
        val item =
            XmlText.tags(opf, "item").firstOrNull { tag ->
                val props = XmlText.attr(tag, "properties").orEmpty()
                props.contains("cover-image") || (coverId != null && XmlText.attr(tag, "id") == coverId)
            } ?: return null
        val href = XmlText.attr(item, "href") ?: return null
        return readEntryBytes(zip, XmlText.join(base, href))
    }

    // ---------------- FB2 ----------------

    private fun loadFb2(file: File): BookDocument? {
        val text = TextDecoding.decode(readLimited(file, TEXT_READ_LIMIT_BYTES))
        if (text.isBlank()) return null
        val title = XmlText.firstTagText(text, "book-title")
        val author =
            listOf("first-name", "middle-name", "last-name")
                .mapNotNull { XmlText.firstTagText(text, it) }
                .joinToString(" ")
                .trim()
                .ifBlank { null }
        val paragraphs = ArrayList<String>()
        val chapters = ArrayList<BookChapter>()
        // 按 section 切章：FB2 的 section 允许嵌套。
        // 非贪婪正则会命中内层第一个 </section>，内层之后、外层结束前的正文
        // 不属于任何匹配，被静默丢弃（不报错、也不标记 truncated）。所以手写深度扫描：
        // 只在「顶层 section」边界切章，内层标签及其正文原样留在 chunk 中，一字不丢。
        val bodyRe = Regex("<body[^>]*>(.*?)</body>", RegexOption.DOT_MATCHES_ALL)
        val body = bodyRe.find(text)?.groupValues?.get(1) ?: text
        val sectionOpen = Regex("<section(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE)
        val sectionClose = Regex("</section\\s*>", RegexOption.IGNORE_CASE)
        var cursor = 0
        while (cursor < body.length) {
            val open = sectionOpen.find(body, cursor) ?: break
            val start = open.range.last + 1
            var depth = 1
            var pos = start
            var end = -1
            while (depth > 0) {
                val nextOpen = sectionOpen.find(body, pos)
                val nextClose = sectionClose.find(body, pos)
                when {
                    nextClose == null -> break
                    nextOpen != null && nextOpen.range.first < nextClose.range.first -> {
                        depth++
                        pos = nextOpen.range.last + 1
                    }
                    else -> {
                        depth--
                        pos = nextClose.range.last + 1
                        if (depth == 0) end = nextClose.range.first
                    }
                }
            }
            if (end < 0) break
            val chunk = body.substring(start, end)
            val sectionTitle = XmlText.firstTagText(chunk, "title")?.replace(Regex("\\s+"), " ")?.trim()
            val plain = HtmlText.toPlainText(chunk)
            if (plain.isNotEmpty()) {
                if (sectionTitle != null && sectionTitle.isNotBlank()) {
                    chapters.add(BookChapter(sectionTitle, paragraphs.size))
                }
                paragraphs.addAll(plain)
            }
            cursor = pos
        }
        if (paragraphs.isEmpty()) {
            val plain = HtmlText.toPlainText(body)
            if (plain.isEmpty()) return null
            paragraphs.addAll(plain)
        }
        return BookDocument(
            format = BookFormat.FB2,
            paragraphs = paragraphs,
            chapters = chapters.ifEmpty { ChapterDetection.detect(paragraphs) },
            title = title,
            author = author,
            coverBytes = readFb2Cover(text),
            // 截断标记必须和实际读法一致：这里同样只读了前 8MB，
            // 不标注的话用户会以为整本就这么长。
            truncated = file.length() > TEXT_READ_LIMIT_BYTES,
        )
    }

    private fun readFb2Cover(text: String): ByteArray? {
        val binaryRe = Regex("<binary[^>]*id\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</binary>", RegexOption.DOT_MATCHES_ALL)
        val coverHref =
            XmlText
                .firstTagText(text, "coverpage")
                ?.let { null }
        // 常见结构：<coverpage><image l:href="#cover.jpg"/></coverpage>
        val coverId =
            Regex("<coverpage[^>]*>(.*?)</coverpage>", RegexOption.DOT_MATCHES_ALL)
                .find(text)
                ?.groupValues
                ?.get(1)
                ?.let { HexRef.find(it) }
        val id = coverId ?: coverHref ?: return null
        val m = binaryRe.find(text) ?: return null
        if (m.groupValues[1].trim() != id) return null
        return runCatching { android.util.Base64.decode(m.groupValues[2].filterNot { it.isWhitespace() }, android.util.Base64.DEFAULT) }.getOrNull()
    }

    // ---------------- HTML / Markdown ----------------

    private fun loadHtml(file: File): BookDocument? {
        val html = TextDecoding.decode(readLimited(file, TEXT_READ_LIMIT_BYTES))
        if (html.isBlank()) return null
        val title = XmlText.firstTagText(html, "title")
        val chapters = HtmlText.headings(html)
        val paragraphs = HtmlText.toPlainText(html)
        if (paragraphs.isEmpty()) return null
        return BookDocument(
            format = BookFormat.HTML,
            paragraphs = paragraphs,
            chapters = chapters.ifEmpty { ChapterDetection.detect(paragraphs) },
            title = title,
            truncated = file.length() > TEXT_READ_LIMIT_BYTES,
        )
    }

    private fun loadMarkdown(file: File): BookDocument? {
        val md = TextDecoding.decode(readLimited(file, TEXT_READ_LIMIT_BYTES))
        if (md.isBlank()) return null
        val paragraphs = ArrayList<String>()
        val chapters = ArrayList<BookChapter>()
        var inCodeFence = false
        MarkdownText.split(md).forEach { block ->
            when (block) {
                is MarkdownText.Block.Code -> {
                    paragraphs.addAll(block.lines)
                    inCodeFence = false
                }
                is MarkdownText.Block.Heading -> {
                    chapters.add(BookChapter(block.text, paragraphs.size, block.level.coerceAtMost(3) - 1))
                    paragraphs.add(block.text)
                }
                is MarkdownText.Block.Paragraph -> paragraphs.addAll(block.lines)
            }
        }
        if (paragraphs.isEmpty()) return null
        return BookDocument(
            format = BookFormat.MARKDOWN,
            paragraphs = paragraphs,
            chapters = chapters,
            title = chapters.firstOrNull { it.level <= 0 }?.title ?: file.nameWithoutExtension,
            truncated = file.length() > TEXT_READ_LIMIT_BYTES,
        )
    }

    // ---------------- Office（DOCX / ODT） ----------------

    /**
     * DOCX / ODT：zip 容器 + 一份主体 XML。
     *
     * 两者共用 zip 读取与段落模型，只是 XML 方言不同（分别交给 [OfficeText]
     * 的两个入口），因此合并成一个加载函数、用参数区分。
     */
    private fun loadOffice(
        file: File,
        docx: Boolean,
    ): BookDocument? {
        if (file.length() <= 0L) return null
        return ZipFile(file).use { zip ->
            val content = (if (docx) OfficeText.readDocx(zip) else OfficeText.readOdt(zip)) ?: return null
            if (content.paragraphs.isEmpty()) return null
            BookDocument(
                format = if (docx) BookFormat.DOCX else BookFormat.ODT,
                paragraphs = content.paragraphs,
                // 没有标题样式时退回正则识别章节，避免目录完全空白
                chapters = content.chapters.ifEmpty { ChapterDetection.detect(content.paragraphs) },
                // Office 文件里没有可靠的「书名」，用文件名；
                // 但文档第一段是标题样式时，它通常就是书名 —— 只在没有标题样式时用文件名。
                title = content.chapters.firstOrNull { it.level == 0 }?.title ?: file.nameWithoutExtension,
                // truncated 必须按**解压后**的正文量判断，不能看压缩包大小 ——
                // 一个 20MB 的 docx（压缩后）解压后可能只有 20KB 正文（不该标截断），
                // 一个 9MB 的 docx 解压后可能有几百 MB 正文（该标）。
                // [OfficeText] 自己有段落数上限，超了就说明确实没读全。
                truncated = content.paragraphs.size >= MAX_TOTAL_PARAGRAPHS,
            )
        }
    }

    // ---------------- RTF ----------------

    private fun loadRtf(file: File): BookDocument? {
        // RTF 必须按字节解析：代码页（\ansicpg936）声明在文件内部，
        // 先按 UTF-8 转成 String 会把中文全变成乱码。
        val bytes = readLimited(file, TEXT_READ_LIMIT_BYTES)
        val paragraphs = RtfText.toParagraphs(bytes)
        if (paragraphs.isEmpty()) return null
        return BookDocument(
            format = BookFormat.RTF,
            paragraphs = paragraphs,
            chapters = ChapterDetection.detect(paragraphs),
            title = file.nameWithoutExtension,
            truncated = file.length() > TEXT_READ_LIMIT_BYTES,
        )
    }

    // ---------------- MOBI ----------------

    private fun loadMobi(file: File): BookDocument? {
        val bytes = readLimited(file, TEXT_READ_LIMIT_BYTES)
        val content = MobiText.read(bytes) ?: return null
        if (content.paragraphs.isEmpty()) return null
        return BookDocument(
            format = BookFormat.MOBI,
            paragraphs = content.paragraphs,
            chapters = ChapterDetection.detect(content.paragraphs),
            title = content.title ?: file.nameWithoutExtension,
            author = content.author,
            truncated = file.length() > TEXT_READ_LIMIT_BYTES,
        )
    }

    // ---------------- zip 读取 ----------------

    private fun readEntry(
        zip: ZipFile,
        path: String,
    ): String? = readEntryBytes(zip, path)?.let { TextDecoding.decode(it) }

    private fun readEntryBytes(
        zip: ZipFile,
        path: String,
    ): ByteArray? =
        runCatching {
            val entry = zip.getEntry(path) ?: zip.getEntry(path.replace('\\', '/')) ?: return null
            if (entry.size > MAX_ENTRY_BYTES) return null
            zip.getInputStream(entry).use { input ->
                // 声明大小不可信（ZIP64 / 流式条目 size 可能是 -1）：按块限长读，超限放弃
                val initial = if (entry.size in 1L..MAX_ENTRY_BYTES) entry.size.toInt() else 0
                val out = ByteArrayOutputStream(minOf(initial, 1 shl 20))
                val buf = ByteArray(8192)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_ENTRY_BYTES) return null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        }.getOrNull()

    /** 供外部（缩略图/封面）复用的一次性编码判定 */
    fun charsetOf(file: File): Charset = TextDecoding.detectCharset(file)
}

/** FB2 里 l:href="#id" 的引用 */
private object HexRef {
    private val re = Regex("href\\s*=\\s*[\"']#([^\"']+)[\"']")

    fun find(html: String): String? = re.find(html)?.groupValues?.get(1)
}
