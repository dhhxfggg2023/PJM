package com.dhhxfggg.pjm.domain.ai.tool

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 能力注册表：能力的**唯一**目录。
 *
 * ### 目录 = 能力清单，不是安全边界
 * 安全边界在闸门（[com.dhhxfggg.pjm.domain.ai.gate.PolicyGate]）：
 * 每个能力声明自己的动作类别，闸门按用户设的策略逐类裁决。
 *
 * 把边界放在「目录里有没有写能力」上就只能整体放行/整体禁止，
 * 做不到「允许改设置、但不许删文件」这种粒度。
 *
 * ### 可注册、可整体注销
 * 能力按 [CapabilityPack] 注册，注销以包为单位：一个包卸掉时，
 * 它注册过的能力**全部**消失，不需要调用方记着自己注册过什么。
 * 这是「卸载必须干净可逆」的落点 —— 漏掉能力的表现是那个包已经卸了但还在被调用。
 *
 * ### 线程安全
 * 内部用 [CopyOnWriteArrayList]：读（每轮对话都要枚举一遍能力清单）远多于写
 * （注册只在启动或装卸时发生），读多写少的场景下这比加锁便宜。
 *
 * ### 启动时允许重复注册
 * 同一个包重复注册是**幂等**的：后一次覆盖前一次。App 重建（进程重启、
 * 配置变更）会重新走一遍注册，此时把它当成错误只会让启动失败。
 * 但两个**不同 id** 的包抢同一个能力名仍然是错误 —— 那说明有两个所有者
 * 在声明同一份事实，注销任何一个都会让另一个的能力凭空消失。
 */
@Singleton
class AiToolRegistry
    @Inject
    constructor() {
        private val packs = CopyOnWriteArrayList<CapabilityPack>()

        /** 已注册的全部能力（按包的注册顺序） */
        fun all(): List<AiTool> = packs.flatMap { it.tools }

        /**
         * 按名字查找能力。
         *
         * 模型报出的名字查不到就说明这个能力不存在（没注册、或已被注销），
         * 执行阶段直接失败 —— 清单是提示，能力边界始终由注册表本身决定。
         */
        fun byName(name: String): AiTool? = all().firstOrNull { it.name == name }

        /**
         * 注册一个能力包。
         *
         * @throws IllegalArgumentException 当另一个包已用同一能力名注册时。
         *   这种情况必须当场失败：两个所有者声明同一个名字，
         *   后注册的会静默顶掉先注册的，而卸载先注册的那个时，
         *   会连带把后注册的能力一起带走 —— 表现为「卸了 A，B 的某个功能也没了」。
         */
        fun register(pack: CapabilityPack) {
            val myNames = pack.tools.map { it.name }.toSet()
            val takenByOthers =
                packs
                    .filter { it.id != pack.id }
                    .flatMap { other -> other.tools.map { other.id to it.name } }
                    .filter { (_, name) -> name in myNames }
            require(takenByOthers.isEmpty()) {
                "能力名已被其它包注册：" +
                    takenByOthers.joinToString { (owner, name) -> "$name（属于 $owner）" }
            }
            // 同 id 重复注册：先摘掉旧的再放新的，保证包内容是最新的那份。
            packs.removeAll { it.id == pack.id }
            packs.add(pack)
        }

        /**
         * 注销一个包及其全部能力。
         *
         * 幂等：包不存在时什么也不做。这让「卸载一个已经卸掉的东西」
         * 不会变成错误 —— 用户连点两次、或恢复流程重跑一遍都会走到这里。
         */
        fun unregister(packId: String) {
            packs.removeAll { it.id == packId }
        }

        /** 已注册的包标识（诊断与测试用） */
        fun packIds(): List<String> = packs.map { it.id }

        /**
         * 供模型看的能力清单（OpenAI 兼容的 tools 字段）。
         *
         * @param include 可选过滤器。**只影响「告诉模型有哪些能力」**，
         *   不影响闸门裁决 —— 被过滤掉的能力即使模型硬报出名字，
         *   也会在 [byName] 查不到，执行阶段直接失败。
         */
        fun toolSpecsJson(include: (AiTool) -> Boolean = { true }): String = buildToolSpecs(all().filter(include))
    }

/**
 * 把能力清单拼成 OpenAI 兼容的 `tools` 数组。
 *
 * ### 为什么是顶层函数而不是实例方法
 * 拼装逻辑本身不依赖「注册表里有哪些能力」——
 * 把它抽出来就能**单独测**「拼出来的 JSON 是不是合法」，
 * 而不用为了测这一个函数去搭一整套 Hilt 依赖。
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
