package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.tool.AiToolRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 能力装配结构的守卫。
 *
 * ### 防的是什么
 * 装配方式被改回「一个大 `listOf` + 一个多参数函数」时，功能**照样能用**，
 * 测试也全过 —— 坏处要到下一个加能力的人身上才显形（改三处、漏一处、能力静默不生效）。
 * 这类退化没有任何自然反馈，只能靠一条明确的断言钉住。
 *
 * 断言的是**结构**而不是行为：行为已由 [CapabilityRegistryTest] 覆盖，
 * 这里只确认「能力仍然按包登记」。
 */
class CapabilityWiringGuardTest {
    @Test
    fun registry_isDeclaredWithoutToolList() {
        val source = File("src/main/java/com/dhhxfggg/pjm/domain/ai/tool/AiToolRegistry.kt").readText(Charsets.UTF_8)
        // 注册表若重新接受 List<AiTool> 构造参数，就说明装配点又回到了「集中写死列表」
        assertTrue(
            "AiToolRegistry 不应再接受工具列表构造参数：能力必须按包注册",
            !source.contains("private val tools: List<AiTool>"),
        )
        assertTrue(
            "AiToolRegistry 必须提供 register/unregister",
            source.contains("fun register(") && source.contains("fun unregister("),
        )
    }

    @Test
    fun packsAreBoundThroughSetInjection() {
        val source = File("src/main/java/com/dhhxfggg/pjm/di/CapabilityModule.kt").readText(Charsets.UTF_8)
        val boundCount = Regex("@IntoSet").findAll(source).count()
        // 每个 @Binds 都应该同时是 @IntoSet，否则那个包不会进集合
        assertEquals(
            "CapabilityModule 里 @Binds 与 @IntoSet 必须成对出现",
            Regex("@Binds").findAll(source).count(),
            boundCount,
        )
        assertTrue("能力包必须通过集合注入装配", boundCount > 0)
    }

    @Test
    fun registryStartsEmpty_soBootstrapIsTheOnlyPopulator() {
        // 注册表不该自带能力：所有能力都必须经过装配器，否则「装了哪些包」无人记账
        assertEquals(0, AiToolRegistry().all().size)
    }
}
