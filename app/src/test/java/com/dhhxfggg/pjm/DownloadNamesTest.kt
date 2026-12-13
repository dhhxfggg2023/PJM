package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.net.DownloadNames
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下载文件名的推断与消毒。
 *
 * 这些用例保护的是两件事：**能打开**（扩展名对）、**写不出去**（路径穿越）。
 * 前者错了表现为「入库后打不开」，后者错了是安全问题 —— 两者都不会报错。
 */
class DownloadNamesTest {
    @Test
    fun readsRfc5987ExtendedFilename() {
        val name = DownloadNames.fromDisposition("attachment; filename*=UTF-8''%E4%B8%AD%E6%96%87.txt")
        assertEquals("中文.txt", name)
    }

    @Test
    fun readsQuotedFilename() {
        assertEquals("报告.pdf", DownloadNames.fromDisposition("attachment; filename=\"报告.pdf\""))
    }

    @Test
    fun readsUnquotedFilename() {
        assertEquals("a.txt", DownloadNames.fromDisposition("inline; filename=a.txt"))
    }

    @Test
    fun prefersExtendedOverPlain() {
        val header = "attachment; filename=\"fallback.txt\"; filename*=UTF-8''%E7%9C%9F.txt"
        assertEquals("真.txt", DownloadNames.fromDisposition(header))
    }

    @Test
    fun decodesPlusAsPlusNotSpace() {
        // URLDecoder 会把 + 变成空格，而文件名里的 + 就是加号
        assertEquals("a+b.txt", DownloadNames.fromDisposition("attachment; filename*=UTF-8''a%2Bb.txt"))
    }

    @Test
    fun fallsBackToUrlPath() {
        val url = "https://example.com/books/%E4%B9%A6.epub".toHttpUrl()
        assertEquals("书.epub", DownloadNames.fromUrl(url))
    }

    @Test
    fun urlWithoutPathHasNoName() {
        assertNull(DownloadNames.fromUrl("https://example.com/".toHttpUrl()))
    }

    @Test
    fun stripsDirectoryTraversal() {
        // 服务端能塞进来任意路径：不消毒就等于把写文件的位置交出去
        assertEquals("passwd", DownloadNames.sanitize("../../etc/passwd"))
        assertEquals("evil.exe", DownloadNames.sanitize("C:\\Windows\\evil.exe"))
        assertNull(DownloadNames.sanitize(".."))
        assertNull(DownloadNames.sanitize("/"))
    }

    @Test
    fun replacesForbiddenCharacters() {
        assertEquals("a_b_c_.txt", DownloadNames.sanitize("a:b*c?.txt"))
        assertEquals("x_.txt", DownloadNames.sanitize("x\u0001.txt"))
    }

    @Test
    fun longNameKeepsExtension() {
        val name = DownloadNames.sanitize("a".repeat(300) + ".epub")
        assertTrue(name != null)
        assertTrue(name!!.length <= DownloadNames.MAX_NAME_CHARS)
        assertTrue("扩展名必须保住，否则分不清怎么打开", name.endsWith(".epub"))
    }

    @Test
    fun suggestedNameUsesDispositionFirst() {
        val url = "https://example.com/raw.bin".toHttpUrl()
        assertEquals("真名.zip", DownloadNames.suggest(url, "attachment; filename=\"真名.zip\""))
        assertEquals("raw.bin", DownloadNames.suggest(url, null))
    }
}
