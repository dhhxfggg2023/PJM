package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.tool.GetPluginSpecTool
import com.dhhxfggg.pjm.domain.sandbox.SandboxPlugin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 给 AI 的插件规范必须和校验规则一致。
 *
 * 规范是模型写插件时唯一的依据：少写一条限制，模型就会生成装不上的包；
 * 写错一条限制，模型会绕开本来可用的能力。这里把关键规则逐条钉住。
 */
class PluginSpecTest {
    private val spec get() = SandboxPlugin.AI_SPEC

    @Test
    fun specNamesEveryManifestField() {
        listOf("id", "name", "description", "allow_hosts", "credential_hosts", "script").forEach {
            assertTrue("规范漏了字段 $it", spec.contains(it))
        }
    }

    @Test
    fun specStatesHardLimits() {
        listOf("10 秒", "8MB", "2MB", "10MB", "30 次", "5 跳").forEach {
            assertTrue("规范漏了限制 $it", spec.contains(it))
        }
    }

    @Test
    fun specForbidsDangerousPrimitives() {
        listOf("eval", "Function", "require", "fetch", "Promise").forEach {
            assertTrue("规范没警告 $it", spec.contains(it))
        }
    }

    @Test
    fun specExplainsCredentialPlaceholder() {
        assertTrue(spec.contains("<pjm-credential>"))
        assertTrue("必须警告不要拼接/外带凭据", spec.contains("不要拼接"))
    }

    @Test
    fun specHasRunnableExample() {
        assertTrue("规范必须给完整示例", spec.contains("完整示例"))
        assertTrue("示例要用 http.request", spec.contains("http.request"))
        assertTrue("示例要有 run 入口", spec.contains("function run"))
    }

    @Test
    fun toolReturnsSpec() =
        runBlocking {
            val envelope = GetPluginSpecTool().execute(emptyMap())
            val payload = (envelope as com.dhhxfggg.pjm.domain.ai.ToolEnvelope.Ok).payload.jsonObject
            assertTrue(payload["spec"]?.jsonPrimitive?.content == SandboxPlugin.AI_SPEC)
        }
}
