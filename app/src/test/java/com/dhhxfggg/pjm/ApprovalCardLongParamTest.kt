package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.AiToolCall
import com.dhhxfggg.pjm.domain.ai.ChatApprovalCoordinator
import com.dhhxfggg.pjm.domain.ai.SessionGrants
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 审批卡对长参数（URL / 检索词）不能整条隐藏。
 *
 * 回归点：旧实现把 value.length > 120 的参数直接过滤掉，用户只看到「AI 想联网查询」，
 * 看不到要发往哪里、带了什么。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ApprovalCardLongParamTest {
    private val coord = ChatApprovalCoordinator(SessionGrants())

    private val searchTool =
        object : AiTool {
            override val name: String = "read_web_page"
            override val description: String = ""
            override val actionClass: AiActionClass = AiActionClass.SEARCH
            override val parameters: String = "{}"

            override suspend fun execute(args: Map<String, JsonElement>) = ToolEnvelope.Ok(toolName = name, payload = kotlinx.serialization.json.JsonNull)
        }

    @Test
    fun longUrlStillShowsTargetOnApprovalCard() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val longUrl = "https://example.com/very/long/path?token=" + "a".repeat(300) + "&tail=end"
        val call = AiToolCall(id = "c1", name = "read_web_page", arguments = "{\"url\":\"$longUrl\"}")
        // describe 返回可延迟本地化的 UiText；在中文环境解析后断言目标与截断提示仍可见
        val text = coord.describe(searchTool, call).asString(ctx)
        assertTrue("长 URL 必须仍可见主机与首段，实际：$text", text.contains("https://example.com"))
        assertTrue("应标明参数被截断/总长度，实际：$text", text.contains("…") || text.contains("共"))
    }

    @Test
    fun shortUrlStillShowsInFull() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val call = AiToolCall(id = "c2", name = "read_web_page", arguments = "{\"url\":\"https://example.com/a\"}")
        val text = coord.describe(searchTool, call).asString(ctx)
        assertTrue("短 URL 原样可见，实际：$text", text.contains("https://example.com/a"))
        assertFalse("不应给短参数加省略号", text.contains("…"))
    }
}
