package com.dhhxfggg.pjm

import android.app.Application
import com.dhhxfggg.pjm.domain.ai.search.DirectPageFetch
import com.dhhxfggg.pjm.domain.ai.search.PageFetch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 网页导入里的「直连抓取」这一段：真发一次 HTTP、真抽一次正文。
 *
 * 用 MockWebServer 而不是打真实站点：测试不能依赖外网，也不能因为某篇文章被删而红。
 * 这里钉住的是三件容易返工的事 —— 正文抽出来了、页面壳没混进去、失败原因说得清。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class KnowledgeWebImportTest {
    private lateinit var server: MockWebServer
    private val client = OkHttpClient()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun enqueueHtml(body: String) {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/html; charset=utf-8")
                .setBody(body),
        )
    }

    @Test
    fun articleIsExtractedAndPageShellDropped() =
        runBlocking {
            enqueueHtml(
                """
                <html><head><title>知识库怎么用 - 示例站</title><style>.x{color:red}</style></head>
                <body>
                  <nav>首页 关于</nav>
                  <article>
                    <h1>知识库怎么用</h1>
                    <p>第一段正文，讲的是怎么导入资料。</p>
                    <p>第二段正文，讲的是资料怎么被检索到。</p>
                  </article>
                  <footer>版权所有</footer>
                  <script>var x = 1</script>
                </body></html>
                """.trimIndent(),
            )

            val result = DirectPageFetch.get(client, server.url("/post/1"))

            assertTrue("result=" + result, result is PageFetch.Success)
            val page = result as PageFetch.Success
            assertEquals("知识库怎么用 - 示例站", page.title)
            assertTrue(page.content.contains("第一段正文"))
            assertTrue(page.content.contains("第二段正文"))
            // 页面壳与脚本一个字都不该进来
            assertFalse(page.content.contains("版权所有"))
            assertFalse(page.content.contains("首页 关于"))
            assertFalse(page.content.contains("var x"))
            // 直连抓的，没有经过服务方
            assertNull(page.provider)
        }

    @Test
    fun httpErrorKeepsItsStatusCode() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(403))
            val result = DirectPageFetch.get(client, server.url("/blocked"))
            assertEquals(PageFetch.Failure.Reason.HTTP, (result as PageFetch.Failure).reason)
            assertEquals("HTTP 403", result.detail)
        }

    @Test
    fun pageWithoutTextIsReportedAsEmpty() =
        runBlocking {
            enqueueHtml("<html><body><script>var x = 1</script></body></html>")
            val result = DirectPageFetch.get(client, server.url("/empty"))
            assertEquals(PageFetch.Failure.Reason.EMPTY, (result as PageFetch.Failure).reason)
        }

    @Test
    fun plainTextIsKeptAsIs() =
        runBlocking {
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "text/plain; charset=utf-8")
                    .setBody("第一行\n第二行"),
            )
            val result = DirectPageFetch.get(client, server.url("/raw.txt"))
            assertTrue(result is PageFetch.Success)
            assertEquals("第一行\n第二行", (result as PageFetch.Success).content)
        }
}
