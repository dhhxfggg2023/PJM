package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.AiToolCall
import com.dhhxfggg.pjm.domain.ai.ChatApprovalCoordinator
import com.dhhxfggg.pjm.domain.ai.SessionGrants
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import com.dhhxfggg.pjm.domain.ai.tool.SettingsWriteTool
import com.dhhxfggg.pjm.domain.util.SettingsManager
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 审批卡必须把「改什么」和「改成什么」一起给用户看。
 *
 * 用户点的是一次不可撤销的批准：只显示目标、不显示新值，等于让人盲签。
 * 但正文参数绝不能上卡 —— 它可能很长，也可能就是文件全文。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ApprovalCardDetailTest {
    private val coord = ChatApprovalCoordinator(SessionGrants())

    private fun call(json: String) = AiToolCall(id = "c1", name = "update_setting", arguments = json)

    /**
     * 审批说明现在是可延迟本地化的 UiText（宿主基句走资源、参数摘要原样保留）。
     * 测试在中文环境下解析成最终文案，断言的内容不变：目标与值都必须可见。
     */
    private fun describe(json: String): String {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        return coord.describe(SettingsWriteTool(SettingsManager(ctx)), call(json)).asString(ctx)
    }

    private fun describeTool(
        tool: AiTool,
        call: AiToolCall,
    ): String {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        return coord.describe(tool, call).asString(ctx)
    }

    @Test
    fun showsBothKeyAndNewValue() {
        val text = describe("{\"key\":\"theme\",\"value\":\"dark\"}")
        assertTrue("必须显示改哪一项，实际：$text", text.contains("theme"))
        assertTrue("必须显示改成什么，实际：$text", text.contains("dark"))
    }

    @Test
    fun showsScopeForDuplicateDeletion() {
        val tool =
            object : AiTool {
                override val name = "delete_duplicates"
                override val description = ""
                override val actionClass = AiActionClass.DELETE
                override val parameters = "{}"

                override suspend fun execute(args: Map<String, JsonElement>) = ToolEnvelope.Ok(toolName = name, payload = kotlinx.serialization.json.JsonNull)
            }
        val text =
            describeTool(
                tool,
                AiToolCall(id = "c2", name = "delete_duplicates", arguments = "{\"scope\":\"similar\"}"),
            )
        assertTrue("删除范围必须可见（similar 会删相似图片），实际：$text", text.contains("similar"))
    }

    /** 正文不能出现在审批卡上，哪怕它很短。 */
    @Test
    fun neverShowsBodyContent() {
        val tool =
            object : AiTool {
                override val name = "send_file_to_user"
                override val description = ""
                override val actionClass = AiActionClass.WRITE_CONTENT
                override val parameters = "{}"

                override suspend fun execute(args: Map<String, JsonElement>) = ToolEnvelope.Ok(toolName = name, payload = kotlinx.serialization.json.JsonNull)
            }
        val secret = "这是我的身份证号 110101199001011234"
        val text =
            describeTool(
                tool,
                AiToolCall(id = "c3", name = "send_file_to_user", arguments = "{\"filename\":\"a.txt\",\"content\":\"$secret\"}"),
            )
        assertFalse("正文绝不能上审批卡，实际：$text", text.contains(secret))
        assertTrue("文件名仍应可见，实际：$text", text.contains("a.txt"))
    }
}
