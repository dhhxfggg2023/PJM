package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import com.dhhxfggg.pjm.domain.ai.tool.AiToolRegistry
import com.dhhxfggg.pjm.domain.ai.tool.CapabilityPack

/**
 * 测试用：把一批工具装进注册表。
 *
 * 注册表只接受 [CapabilityPack]，测试里直接构造单个工具的场景很常见，
 * 每一步都手写一个匿名包会把断言埋进样板代码里。这里统一收口。
 */
fun registryWith(vararg tools: AiTool): AiToolRegistry {
    val registry = AiToolRegistry()
    if (tools.isNotEmpty()) {
        registry.register(
            object : CapabilityPack {
                override val id: String = TEST_PACK_ID

                override val tools: List<AiTool> = tools.toList()
            },
        )
    }
    return registry
}

/** 测试包的 id，与生产包区分开，避免撞名掩盖问题 */
const val TEST_PACK_ID: String = "test"
