package com.dhhxfggg.pjm.domain.ai

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.dhhxfggg.pjm.domain.util.PjmLogger
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 把 PDF 的前几页渲染成 JPEG 图片，交给能看图的模型。
 *
 * ### 为什么是「渲染成图」而不是「抽文本」
 * 这个应用说的是 OpenAI 兼容的 `chat/completions`，协议里没有文档块。
 * 抽文本需要额外引入一个 PDF 解析库（体积 +5MB 起），而且**丢掉版式** ——
 * 表格、图表、扫描件抽出来全是乱的。
 * 渲染成图用的是系统自带的 [PdfRenderer]，不加依赖，且模型看到的就是「那一页」。
 *
 * ### 代价要如实说
 * 一页图按 800 万像素封顶、JPEG 80 压缩，单页几十到几百 KB。
 * 丢 5 页进去就是几百 KB 的 base64 与一大笔图片 token ——
 * 所以只在用户**主动发 PDF** 时才这么做，且页数有上限。
 *
 * ### 为什么不用 Context
 * [PdfRenderer] 只认一个 `ParcelFileDescriptor`，不需要 Context。
 * 不需要 Context 才让这件事留在领域层（装配请求的地方），
 * 而不是被迫上浮到界面层去做「发送前预处理」。
 */
internal object PdfPageRenderer {
    /** 单页最长边像素：再大模型也看不更清，只是白烧 token */
    private const val MAX_EDGE_PX = 1600

    /** JPEG 质量：85 是「图表上的小字还能认」与「体积可接受」之间的位置 */
    private const val JPEG_QUALITY = 85

    /**
     * 渲染前 [maxPages] 页。
     *
     * 失败（加密、损坏、渲染器不接受）返回空列表：调用方据此回落到
     * 「只给一段文字说明」，而不是让整条消息发不出去。
     */
    fun render(
        file: File,
        maxPages: Int,
    ): List<ToolImage> {
        if (maxPages <= 0 || !file.isFile) return emptyList()
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        return try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd)
            buildList {
                val pages = minOf(renderer.pageCount, maxPages)
                for (index in 0 until pages) {
                    renderer.openPage(index).use { page ->
                        val image = renderPage(page) ?: return@use
                        add(image)
                    }
                }
            }
        } catch (t: Throwable) {
            PjmLogger.w(TAG, "PDF 渲染失败：" + file.name, t)
            emptyList()
        } finally {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
        }
    }

    private fun renderPage(page: PdfRenderer.Page): ToolImage? {
        if (page.width <= 0 || page.height <= 0) return null
        val scale = MAX_EDGE_PX.toFloat() / maxOf(page.width, page.height)
        val width = (page.width * scale).toInt().coerceAtLeast(1)
        val height = (page.height * scale).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        // PDF 页面本身是透明的：不铺白底时，透明区域压成 JPEG 会变成黑块，
        // 而黑底白字的扫描件在模型眼里就是一张全黑的图。
        bitmap.eraseColor(Color.WHITE)
        return try {
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            ToolImage(out.toByteArray(), "image/jpeg")
        } catch (t: Throwable) {
            PjmLogger.w(TAG, "PDF 单页渲染失败", t)
            null
        } finally {
            bitmap.recycle()
        }
    }

    private const val TAG = "PdfPageRenderer"
}
