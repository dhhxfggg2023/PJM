package com.dhhxfggg.pjm.domain.util

/**
 * 文件类型扩展名集合（从 FileUtils 抽出，单一事实来源）。
 *
 * 入库分类、图标族判定与文本/媒体识别均以此为准；新增格式需同步阅读器
 * [com.dhhxfggg.pjm.domain.reader.BookFormat] 的解析能力。
 */
object FileTypes {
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
}
