package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.FileUtils
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 分享图片回归：provider 不给 DISPLAY_NAME、URI path 又是无扩展名 ID 时，
 * 必须按 MIME 补上扩展名，否则图片会被当成 others，不进图片分类、不算指纹、不生成缩略图，
 * 用户看到的就是「分享图片失败」。
 *
 * MIME → 扩展名由生产代码用 android.webkit.MimeTypeMap 解析（真机行为），
 * 这里只测补名这一纯字符串规则：解析出的 ext 怎么拼到无扩展名上、已有扩展名不覆盖、
 * 解析不到时保持原名。不需要 Robolectric 起整个 Android 环境。
 */
class ShareImageNameTest {
    @Test
    fun namelessNameUsesResolvedExtension() {
        val name = FileUtils.ensureMimeExtension("12345", "png")

        assertEquals("12345.png", name)
        assertEquals("images", FileUtils.getCategory(name))
    }

    @Test
    fun existingExtensionIsNotOverwritten() {
        assertEquals("photo.jpg", FileUtils.ensureMimeExtension("photo.jpg", "png"))
    }

    @Test
    fun missingExtensionKeepsOriginalName() {
        assertEquals("12345", FileUtils.ensureMimeExtension("12345", null))
        assertEquals("12345", FileUtils.ensureMimeExtension("12345", ""))
    }
}
