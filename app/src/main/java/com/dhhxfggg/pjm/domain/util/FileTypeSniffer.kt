package com.dhhxfggg.pjm.domain.util

import com.dhhxfggg.pjm.domain.reader.TextDecoding

/**
 * 按**文件内容**判断真实类型，不看名字。
 *
 * ### 为什么需要它
 * 扩展名只是名字的一部分，不是事实：
 * - 微信/QQ 下载的图片常常落成 `.bin`、`.dat`，或者干脆没有后缀；
 * - 聊天软件转存、网页另存的图片也会丢后缀；
 * - 有人手动改名成 `.txt` 只为绕过某些限制。
 *
 * 只看扩展名时这些文件全部落进「其他」分类，图片打不开、视频不能播，
 * 用户看到的是「明明是张图，PJM 说它不认识」。
 *
 * ### 只在必要的时候嗅探
 * 有认识的后缀时完全按后缀走：读文件头要额外一次 IO，绝大多数文件不需要付这个代价。
 * 只有「没后缀」或「后缀不认识」时才读头部若干字节做判断（见 [needsSniff]）。
 *
 * ### 识别不了就什么都不做
 * 返回 null 表示「没有可靠结论」，调用方保持原有按后缀的判断。
 * 宁可把文件留在「其他」，也不能凭猜测把它塞进错误分类 ——
 * 那样用户会看到一个打不开的图片图标，比分类保守得多。
 */
object FileTypeSniffer {
    /** 需要预读的字节数：覆盖 TAR 之外的全部签名（TAR 的 ustar 在 257 偏移，这里不做） */
    const val HEAD_SIZE = 512

    /** 嗅探结论 */
    data class Sniffed(
        /** 建议使用的扩展名（不含点），如 `png` */
        val extension: String,
    )

    /**
     * 这个名字是否需要嗅探内容。
     *
     * 判据：没有后缀，或后缀不在任何已知分类里（`.bin`、`.dat`、`.tmp` 之类）。
     * 已知后缀一律不嗅探 —— 用户把一个 png 改名成 .jpg 是他的选择，
     * 按内容纠正反而会让「我明明叫 a.jpg」变得不可理解。
     */
    fun needsSniff(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty()) return true
        return !FileUtils.isKnownExtension(ext)
    }

    /**
     * 嗅探头部字节；**必须在 IO 线程调用**。
     *
     * 流必须支持 mark/reset，否则返回 null（不冒险消费别人的流）。
     * 读完会 reset，调用方的流仍停在原位。
     */
    fun sniff(input: java.io.InputStream): Sniffed? {
        if (!input.markSupported()) return null
        return try {
            input.mark(HEAD_SIZE)
            val head = readHead(input)
            input.reset()
            head?.let { sniff(it, it.size) }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 读头部若干字节，返回实际读到的部分；读不到返回 null。
     *
     * 与 [sniff] 的区别：**不要求流支持 mark，也不复位** —— 由调用方负责复位。
     * `FileInputStream` 不支持 mark，但调用方可以先记下 `channel.position()`、
     * 读完再设回去，避免把「按文件名判定」这条快速路径退化成多一次全量拷贝。
     */
    fun readHead(
        input: java.io.InputStream,
        size: Int = HEAD_SIZE,
    ): ByteArray? =
        try {
            val head = ByteArray(size)
            var read = 0
            while (read < head.size) {
                val n = input.read(head, read, head.size - read)
                if (n <= 0) break
                read += n
            }
            when {
                read <= 0 -> null
                read == head.size -> head
                else -> head.copyOf(read)
            }
        } catch (_: Exception) {
            null
        }

    /** 纯逻辑版本：给定头部字节判断类型，供单测直接调用 */
    fun sniff(
        head: ByteArray,
        length: Int = head.size,
    ): Sniffed? {
        if (length <= 0) return null

        fun at(offset: Int): Int = if (offset < length) head[offset].toInt() and 0xFF else -1

        fun matches(vararg bytes: Int): Boolean = bytes.indices.all { at(it) == bytes[it] }

        fun ascii(
            offset: Int,
            text: String,
        ): Boolean = text.indices.all { at(offset + it) == text[it].code }

        // ---- 图片 ----
        // JPEG：FF D8 FF（第三字节是标记前缀，所有 JPEG 都是 FF）
        if (at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF) return Sniffed("jpg")
        // PNG：89 50 4E 47 0D 0A 1A 0A
        if (matches(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) return Sniffed("png")
        // GIF：GIF87a / GIF89a
        if (ascii(0, "GIF87a") || ascii(0, "GIF89a")) return Sniffed("gif")
        // BMP：BM，且头部长度字段在小端下合理（避免把纯文本 "BM..." 认成图）
        if (ascii(0, "BM") && length >= 14) {
            val declared = (at(2)) or (at(3) shl 8) or (at(4) shl 16) or (at(5) shl 24)
            if (declared > 0) return Sniffed("bmp")
        }
        // WEBP：RIFF....WEBP
        if (ascii(0, "RIFF") && ascii(8, "WEBP")) return Sniffed("webp")
        // HEIC/HEIF/AVIF：....ftyp + brand。
        // **AVIF 必须单独返回**：它要 API 31+ 才能解码，而 HEIC 是 API 28+；
        // 把 AVIF 标成 heic 会让低版本设备以为能开，实际只得到一张空白。
        if (ascii(4, "ftyp")) {
            val brand = (0 until 4).map { at(8 + it).toChar() }.joinToString("")
            when (brand) {
                "avif", "avis" -> return Sniffed("avif")
                "heic", "heix", "hevc", "heim", "heis", "hevm", "hevs", "mif1", "msf1" -> return Sniffed("heic")
            }
        }
        // TIFF：II*\0 或 MM\0*
        if (matches(0x49, 0x49, 0x2A, 0x00) || matches(0x4D, 0x4D, 0x00, 0x2A)) return Sniffed("tiff")
        // ICO：00 00 01 00
        if (matches(0x00, 0x00, 0x01, 0x00)) return Sniffed("ico")
        // 老 JPEG 后缀没有可辨识的头，靠 EXIF 前的 SOI 已覆盖；此处无需额外分支

        // ---- 视频 ----
        // MP4/MOV/M4V：ftyp（前面已排除 HEIC 系）
        if (ascii(4, "ftyp")) {
            val brand = (0 until 4).map { at(8 + it).toChar() }.joinToString("")
            if (brand.startsWith("qt")) return Sniffed("mov")
            if (brand == "M4V " || brand == "M4VH" || brand == "M4VP") return Sniffed("m4v")
            return Sniffed("mp4")
        }
        // MKV/WebM：EBML 头 1A 45 DF A3
        if (matches(0x1A, 0x45, 0xDF, 0xA3)) return Sniffed("mkv")
        // AVI：RIFF....AVI
        if (ascii(0, "RIFF") && ascii(8, "AVI ")) return Sniffed("avi")
        // FLV：'FLV' + version
        if (ascii(0, "FLV") && at(3) == 0x01) return Sniffed("flv")
        // ASF/WMV：GUID 30 26 B2 75 8E 66 CF 11
        if (matches(0x30, 0x26, 0xB2, 0x75, 0x8E, 0x66, 0xCF, 0x11)) return Sniffed("wmv")
        // MPEG-TS：同步字节 0x47（每 188 字节一个，这里只校验首字节与常见包长）
        if (at(0) == 0x47 && (at(188) == 0x47 || length <= 188)) return Sniffed("ts")
        // MPEG-PS：00 00 01 BA
        if (matches(0x00, 0x00, 0x01, 0xBA)) return Sniffed("mpg")

        // ---- 音频 ----
        // OggS 只表示「Ogg 容器」，音频（Vorbis/Opus）与视频（Theora）共用同一个头。
        // 想靠头部区分需要解析 page 里的 codec magic；这里统一归到 ogg ——
        // ExoPlayer 的 OggExtractor 两种都能解，分类上音频库更常见。
        if (ascii(0, "OggS")) return Sniffed("ogg")
        if (ascii(0, "ID3")) return Sniffed("mp3")
        // MP3 无 ID3 帧同步：FF Ex/Fx，第四位比特排除 AAC(FF F1/F9)
        if (at(0) == 0xFF && (at(1) and 0xE0) == 0xE0) {
            val layer = (at(1) shr 1) and 0x03
            if (layer != 0) return Sniffed("mp3")
        }
        if (ascii(0, "fLaC")) return Sniffed("flac")
        if (ascii(0, "RIFF") && ascii(8, "WAVE")) return Sniffed("wav")
        // AAC 裸流：FF F1 / FF F9
        if (at(0) == 0xFF && (at(1) == 0xF1 || at(1) == 0xF9)) return Sniffed("aac")
        // AMR：'#!AMR'
        if (ascii(0, "#!AMR")) return Sniffed("amr")
        // AC-3 / E-AC3：0B 77
        if (matches(0x0B, 0x77)) return Sniffed("ac3")

        // ---- 压缩包 ----
        if (ascii(0, "PK") && (at(2) == 0x03 || at(2) == 0x05 || at(2) == 0x07)) return Sniffed("zip")
        if (ascii(0, "Rar!")) return Sniffed("rar")
        if (matches(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C)) return Sniffed("7z")
        if (matches(0x1F, 0x8B)) return Sniffed("gz")
        if (ascii(0, "BZh")) return Sniffed("bz2")
        if (matches(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00)) return Sniffed("xz")

        // ---- 文本（最后判断，因为它的判据最宽松） ----
        if (looksLikeText(head, length)) return Sniffed("txt")
        return null
    }

    /**
     * 是否像纯文本。
     *
     * 判据刻意保守：先按项目现有的编码检测解码一小段，再要求几乎不含控制字符与乱码替换符。
     * 只看「可打印字节比例」会把中文 UTF-8 全判成二进制（中文字节都 >0x7F），
     * 所以必须真的解码一次。
     */
    private fun looksLikeText(
        head: ByteArray,
        length: Int,
    ): Boolean {
        // 含 NUL 的一定是二进制：纯文本（含 UTF-16）不会在开头就出现 0x00 密集段
        val nulCount = (0 until length).count { head[it] == 0.toByte() }
        if (nulCount > 0) return false
        val sample = head.copyOf(length)
        val text =
            try {
                TextDecoding.decode(sample)
            } catch (_: Exception) {
                return false
            }
        if (text.isBlank()) return false
        var bad = 0
        for (c in text) {
            if (c == '\uFFFD') {
                bad++
            } else if (c.code < 0x20 && c != '\n' && c != '\r' && c != '\t') {
                bad++
            }
        }
        // 超过 2% 是控制字符/替换符就当成二进制
        return bad * 100 <= text.length * 2
    }

    /**
     * 把嗅探出的扩展名写进文件名。
     *
     * - 名字没有后缀：直接追加
     * - 名字有后缀但不认识（`.bin`）：替换掉那一段，避免出现 `a.bin.png`
     *
     * 图片落盘名与 `isImage` 判断都依赖这个后缀，所以必须写准。
     */
    fun applyExtension(
        fileName: String,
        extension: String,
    ): String {
        val ext = fileName.substringAfterLast('.', "")
        if (ext.isEmpty()) return "$fileName.$extension"
        if (FileUtils.isKnownExtension(ext)) return fileName
        val base = fileName.substringBeforeLast('.')
        if (base.isEmpty()) return "$fileName.$extension"
        return "$base.$extension"
    }
}
