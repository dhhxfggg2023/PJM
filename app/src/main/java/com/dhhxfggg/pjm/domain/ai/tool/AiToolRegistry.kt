package com.dhhxfggg.pjm.domain.ai.tool

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具目录。
 *
 * ### 目录 = 能力清单，不是安全边界
 * 安全边界在闸门（[com.dhhxfggg.pjm.domain.ai.gate.PolicyGate]）：
 * 每个工具声明自己的动作类别，闸门按用户设的策略逐类裁决 ——
 * 静默执行、先问人、或者拒绝。
 *
 * 把边界放在「目录里有没有写工具」上就只能整体放行/整体禁止，
 * 做不到「允许改设置、但不许删文件」这种粒度。
 *
 * ### 为什么目录是**注入**出来的而不是自己 new
 * 工具列表是**一份事实**，它有两个读者：注册表本身，和组装注册表的 DI 模块。
 * 两处各写一份列表，迟早不一致（加了工具忘了改另一处）。
 * 所以列表由 DI 模块组装，注册表只接收它。
 *
 * 目录靠构造注入而不是 Hilt 的集合注入（multibinding）：
 * 工具数量少且固定，multibinding 会为一件事增加三层配置。
 */
@Singleton
class AiToolRegistry
    @Inject
    constructor(
        private val tools: List<AiTool>,
    ) {
        /** 全部已注册工具 */
        fun all(): List<AiTool> = tools

        /** 按名字查找 */
        fun byName(name: String): AiTool? = tools.firstOrNull { it.name == name }

        /**
         * 供模型看的工具清单（OpenAI 兼容的 tools 字段）。
         *
         * @param include 可选过滤器。**只影响「告诉模型有哪些工具」**，
         *   不影响闸门裁决 —— 被过滤掉的工具即使模型硬报出名字，
         *   也会在 `byName` 查不到，执行阶段直接失败。这是有意的：
         *   清单是提示，能力边界始终由注册表本身决定。
         */
        fun toolSpecsJson(include: (AiTool) -> Boolean = { true }): String = buildToolSpecs(tools.filter(include))
    }

/**
 * 把工具清单拼成 OpenAI 兼容的 `tools` 数组。
 *
 * ### 为什么是顶层函数而不是实例方法
 * 拼装逻辑本身不依赖「注册表里有哪些工具」——
 * 把它抽出来就能**单独测**「拼出来的 JSON 是不是合法」，
 * 而不用为了测这一个函数去搭一整套 Hilt 依赖（Room + Context）。
 *
 * 格式错了的失败方式很安静：服务端照样返回 200，
 * 模型只是「不调工具」直接用文字回答 —— 看起来能用，其实功能是坏的。
 */
fun buildToolSpecs(tools: List<AiTool>): String =
    buildJsonArray {
        tools.forEach { tool ->
            add(
                buildJsonObject {
                    put("type", JsonPrimitive("function"))
                    put(
                        "function",
                        buildJsonObject {
                            put("name", JsonPrimitive(tool.name))
                            put("description", JsonPrimitive(tool.description))
                            put("parameters", Json.parseToJsonElement(tool.parameters))
                        },
                    )
                },
            )
        }
    }.toString()
