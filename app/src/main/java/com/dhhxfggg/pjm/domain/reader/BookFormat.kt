package com.dhhxfggg.pjm.domain.reader

/**
 * 阅读器支持的电子书格式。
 *
 * 选取原则：只用纯本地解析能稳妥读出来的格式，不引入需要完整排版引擎的重格式。
 * 带 DRM 的（AZW3/MOBI 的加密变体）一律不支持 —— 与其读到乱码，不如明确告诉用户。
 */
enum class BookFormat(
    /** 归到「文本」分类、能用阅读器打开的扩展名 */
    val extensions: Set<String>,
    /** 是否是「有结构」的格式（自带章节/元数据），false 表示按行切段 + 正则识别章节 */
    val structured: Boolean,
) {
    /** 纯文本：按编码检测解码后切段，章节靠正则识别 */
    TXT(setOf("txt", "text", "log"), false),

    /** EPUB：zip + OPF，spine 顺序即章节顺序，自带元数据与封面 */
    EPUB(setOf("epub"), true),

    /** FB2（FictionBook）：单文件 XML，自带 section 层级与书名/作者 */
    FB2(setOf("fb2"), true),

    /** HTML / XHTML：单文件网页，按标题标签切章 */
    HTML(setOf("html", "htm", "xhtml"), true),

    /** Markdown：标题行切章，去掉标记符号 */
    MARKDOWN(setOf("md", "markdown", "mdown"), false),

    /**
     * Word 文档（.docx）：本质是 zip + `word/document.xml`。
     *
     * 不解析完整排版（表格样式、浮动图片、页眉页脚一律不进正文）：
     * 阅读器要的是「能连续读的文字」，照搬 Word 的版式只会在手机上又挤又乱。
     * 段落顺序、标题层级、表格行文本这三样保留就够了。
     */
    DOCX(setOf("docx"), true),

    /**
     * OpenDocument 文本（.odt）：zip + `content.xml`，与 DOCX 同一个思路。
     *
     * 单列一个格式而不是并进 DOCX：两者 XML 结构完全不同，
     * 混在一个分支里靠「试着解析哪个成功」会掩盖真正的结构错误。
     */
    ODT(setOf("odt"), true),

    /** RTF：纯文本的控制字格式，按 `\par` 分段、按字符集解码 */
    RTF(setOf("rtf"), false),

    /**
     * MOBI / PRC（老 Kindle 格式）：PalmDB 容器 + PalmDOC 压缩。
     *
     * 只支持**无 DRM** 的包；加密包一律拒绝（读到乱码比明确告知糟糕得多）。
     */
    MOBI(setOf("mobi", "prc"), true),

    ;

    companion object {
        /** 阅读器可打开的全部扩展名 */
        val allExtensions: Set<String> = entries.flatMap { it.extensions }.toSet()

        /**
         * 按文件名判格式。
         *
         * 纯文本这一支故意收得很窄：json / kt / xml 这类代码和配置文件虽然也是文本，
         * 但用「小说阅读器」打开只会把结构信息全丢掉，它们继续走代码查看器更合适。
         */
        fun of(fileName: String): BookFormat? {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            if (ext.isEmpty()) return null
            return entries.firstOrNull { ext in it.extensions }
        }
    }
}
