package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.textPayload
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import com.dhhxfggg.pjm.domain.ai.tool.AiToolRegistry
import com.dhhxfggg.pjm.domain.ai.tool.CapabilityPack
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 能力注册表的契约测试。
 *
 * ### 为什么这些断言属于「正确性」而不只是「行为记录」
 * 注册表是**能力边界本身**：能力在不在目录里 = AI 能不能调到它。
 * 它坏掉的方式全都很安静 —— 名字被覆盖只是某个能力换了实现，
 * 注销漏掉只是某个包卸了但能力还在，都不会有任何报错。
 */
class CapabilityRegistryTest {
    private class Tool(
        override val name: String,
    ) : AiTool {
        override val description: String = "测试工具 $name"

        override val actionClass: AiActionClass = AiActionClass.READ_META

        override val parameters: String = """{"type":"object","properties":{}}"""

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope = ToolEnvelope.Ok(toolName = name, payload = textPayload("ok"))
    }

    private fun pack(
        id: String,
        vararg names: String,
    ): CapabilityPack =
        object : CapabilityPack {
            override val id: String = id

            override val tools: List<AiTool> = names.map { Tool(it) }
        }

    @Test
    fun register_makesToolsVisibleByName() {
        val registry = AiToolRegistry()
        registry.register(pack("a", "t1", "t2"))
        assertEquals(2, registry.all().size)
        assertEquals("t1", registry.byName("t1")?.name)
        assertNull(registry.byName("不存在"))
    }

    @Test
    fun unregister_removesEveryToolOfThatPack() {
        val registry = AiToolRegistry()
        registry.register(pack("a", "t1", "t2"))
        registry.register(pack("b", "t3"))
        registry.unregister("a")
        // 整包注销：t1/t2 都必须消失，且不能误伤 b 的 t3
        assertNull(registry.byName("t1"))
        assertNull(registry.byName("t2"))
        assertEquals("t3", registry.byName("t3")?.name)
        assertEquals(listOf("b"), registry.packIds())
    }

    @Test
    fun unregister_isIdempotent() {
        val registry = AiToolRegistry()
        registry.register(pack("a", "t1"))
        registry.unregister("a")
        // 卸载一个已经卸掉的东西不能变成错误：恢复流程会重跑一遍
        registry.unregister("a")
        assertTrue(registry.all().isEmpty())
    }

    @Test
    fun reRegisterSameId_replacesInsteadOfDuplicating() {
        val registry = AiToolRegistry()
        registry.register(pack("a", "old"))
        registry.register(pack("a", "new"))
        // 进程重建会重走一遍注册，同 id 必须覆盖而不是叠加
        assertEquals(1, registry.all().size)
        assertNull(registry.byName("old"))
        assertEquals("new", registry.byName("new")?.name)
    }

    @Test
    fun twoPacksClaimingSameName_isRejected() {
        val registry = AiToolRegistry()
        registry.register(pack("a", "same"))
        val failed =
            runCatching { registry.register(pack("b", "same")) }.isFailure
        // 两个所有者声明同一个能力名必须当场失败：
        // 否则后注册的静默顶掉先注册的，卸载先注册的会把后注册的能力也一起带走
        assertTrue("能力名冲突必须被拒绝", failed)
        assertEquals(listOf("a"), registry.packIds())
    }
}
