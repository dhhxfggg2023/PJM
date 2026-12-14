package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.GetAppActionTool
import com.dhhxfggg.pjm.domain.ai.tool.ListAppActionsTool
import com.dhhxfggg.pjm.domain.ai.tool.RunAppActionTool
import com.dhhxfggg.pjm.domain.capability.AppAction
import com.dhhxfggg.pjm.domain.capability.AppActionDescriptor
import com.dhhxfggg.pjm.domain.capability.AppActionRegistry
import com.dhhxfggg.pjm.domain.capability.AppActionResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 应用能力目录与 AI 工具：发现、读状态、执行走同一份注册表。 */
class AppActionToolsTest {
    private class FakeAction(
        override val descriptor: AppActionDescriptor,
        private val state: JsonElement = JsonPrimitive("state"),
    ) : AppAction {
        var lastArgs: Map<String, JsonElement>? = null

        override suspend fun read(): JsonElement = state

        override suspend fun execute(args: Map<String, JsonElement>): AppActionResult {
            lastArgs = args
            return AppActionResult.Ok("done", state)
        }
    }

    private fun descriptor(
        id: String,
        readOnly: Boolean = false,
    ) = AppActionDescriptor(
        id = id,
        title = id,
        description = id,
        parameters = """{"type":"object","properties":{}}""",
        readOnly = readOnly,
        actionClass = if (readOnly) AiActionClass.READ_META else AiActionClass.SETTINGS,
    )

    @Test
    fun listReturnsRegisteredActions() =
        runBlocking {
            val registry = AppActionRegistry(setOf(FakeAction(descriptor("b")), FakeAction(descriptor("a"))))
            val result = ListAppActionsTool(registry).execute(emptyMap())
            assertTrue("result=$result", result is ToolEnvelope.Ok)
            val text = (result as ToolEnvelope.Ok).payload.toString()
            assertTrue(text.contains("\"id\":\"a\""))
            assertTrue(text.contains("\"id\":\"b\""))
        }

    @Test
    fun getReadsStateWithoutExecuting() =
        runBlocking {
            val action = FakeAction(descriptor("x"), buildJsonObject { put("running", JsonPrimitive(true)) })
            val registry = AppActionRegistry(setOf(action))
            val result = GetAppActionTool(registry).execute(mapOf("id" to JsonPrimitive("x")))
            assertTrue("result=$result", result is ToolEnvelope.Ok)
            val text = (result as ToolEnvelope.Ok).payload.toString()
            assertTrue(text.contains("\"running\":true"))
            assertEquals(null, action.lastArgs)
        }

    @Test
    fun runPassesParsedArgumentsToAction() =
        runBlocking {
            val action = FakeAction(descriptor("x"))
            val registry = AppActionRegistry(setOf(action))
            val result =
                RunAppActionTool(registry).execute(
                    mapOf(
                        "id" to JsonPrimitive("x"),
                        "arguments" to JsonPrimitive("""{"enabled":true}"""),
                    ),
                )
            assertTrue("result=$result", result is ToolEnvelope.Ok)
            assertEquals(JsonPrimitive(true), action.lastArgs?.get("enabled"))
        }

    @Test
    fun readOnlyActionIsNotRunnable() =
        runBlocking {
            val registry = AppActionRegistry(setOf(FakeAction(descriptor("ro", readOnly = true))))
            val result = RunAppActionTool(registry).execute(mapOf("id" to JsonPrimitive("ro")))
            assertTrue("result=$result", result is ToolEnvelope.Error)
        }

    @Test
    fun duplicateIdFailsFast() {
        val duplicate =
            runCatching {
                AppActionRegistry(setOf(FakeAction(descriptor("dup")), FakeAction(descriptor("dup"))))
            }
        assertTrue("重复 id 必须在构造期失败", duplicate.isFailure)
    }
}
