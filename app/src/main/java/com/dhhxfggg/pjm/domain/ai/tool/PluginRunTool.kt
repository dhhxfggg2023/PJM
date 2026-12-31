package com.dhhxfggg.pjm.domain.ai.tool

import android.content.Context
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.agent.host.hostPlatformOrNull
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.sandbox.PluginPermission
import com.dhhxfggg.pjm.domain.sandbox.SandboxCredentialStore
import com.dhhxfggg.pjm.domain.sandbox.SandboxHostFactory
import com.dhhxfggg.pjm.domain.sandbox.SandboxPlugin
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginCodec
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginRunner
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginStore
import com.dhhxfggg.pjm.domain.util.UiText
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 运行一个已安装的插件。
 *
 * ### 为什么动作类别是 DOWNLOAD
 * 插件同时具备两种风险：联网（按 manifest 声明的主机发请求）与执行
 * （任意脚本逻辑）。所以取更严的那一档：[AiActionClass.DOWNLOAD] 的裁决
 * 是「联网」与「修改」里更严的一个 —— 用户关掉联网，插件就不可用；
 * 只允许询问时，每次都要确认。
 *
 * 不能选 [AiActionClass.SEARCH]：那类允许「本会话不再询问」，
 * 而插件能带凭据访问第三方主机，静默放行的代价远高于一次普通检索。
 *
 * 也不能选 [AiActionClass.SEND_OUT]：那类是恒定拒绝，插件将永远无法运行。
 *
 * ### 权限来自 manifest，不是运行期判断
 * 主机白名单与凭据范围都由插件的 manifest 决定（见 [SandboxPluginRunner]），
 * 这个工具只负责把「跑哪个插件、传什么参数」转交过去。
 */
@Singleton
class RunPluginTool
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : AiTool {
        override val name: String = "run_plugin"

        override val description: String =
            "运行一个已安装的插件。id 来自 list_plugins；input 是传给插件 run(input) 的 JSON 字符串。" +
                "插件只能访问它安装时声明过的主机。"

        override val actionClass: AiActionClass = AiActionClass.DOWNLOAD

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "id" to prop(ToolParameters.Type.STRING, "插件 id，来自 list_plugins"),
                    "input" to prop(ToolParameters.Type.STRING, "传给插件的参数（JSON 字符串，省略则为 {}）"),
                ),
                required = listOf("id"),
            )

        override val timeoutMs: Long = 30_000L

        /**
         * 插件会把 input 发到它声明的主机，所以 input 就是外发载荷。
         *
         * 少了这条声明，出站审查看不见它 —— 模型可以先把文件正文读进上下文，
         * 再塞进 input 让插件发出去，而「有没有抄文件内容」这一层比对完全失效。
         */
        override fun outboundPayload(args: Map<String, JsonElement>): String? = args["input"]?.let { (it as? JsonPrimitive)?.content }

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val id = args["id"]?.let { (it as? JsonPrimitive)?.content }?.trim().orEmpty()
            if (id.isEmpty()) return ToolEnvelope.Error(toolName = name, message = "缺少 id（插件标识）")

            val plugin =
                SandboxPluginStore(context).find(id)
                    ?: return ToolEnvelope.Error(toolName = name, message = "没有安装这个插件：" + id)
            val input = args["input"]?.let { (it as? JsonPrimitive)?.content } ?: "{}"

            // 插件跑的可能是任意第三方脚本：异常必须收成可读的失败，
            // 而不是让它把整轮对话打断。
            val hostFactory = SandboxHostFactory { hostPlatformOrNull(context) }
            return when (val outcome = SandboxPluginRunner(SandboxCredentialStore(context), hostFactory).run(plugin, input)) {
                is SandboxPluginRunner.Outcome.Ok ->
                    ToolEnvelope.Ok(
                        toolName = name,
                        payload =
                            buildJsonObject {
                                put("id", JsonPrimitive(plugin.id))
                                put("output", JsonPrimitive(outcome.output))
                            },
                    )
                is SandboxPluginRunner.Outcome.Failed ->
                    ToolEnvelope.Error(toolName = name, message = "插件运行失败：" + outcome.reason)
            }
        }
    }

/**
 * 安装一个插件。
 *
 * ### 为什么 AI 能发起安装，却不能自己装上
 * 能力清单里多一个 [RunPluginTool] 就多一条「把字节能发到某个第三方主机」的路，
 * 而这正是用户装应用时最想审视的那类变化。所以写 manifest 交给 AI（它比人快、
 * 也比人会写 JS），**批准权仍然在用户手上**：这个工具归 [AiActionClass.SYSTEM]，
 * 那一档永远逐次确认、不给「本会话不再询问」，也不受「允许修改设置」影响。
 *
 * 于是完整链路是：AI 写 → 审批卡摊开权限清单 → 用户点一次 → 才能运行。
 * 用户看到的主机列表与他批准之后脚本真正能访问的集合是同一份数据，
 * 因为两边都从 [SandboxPlugin.normalizedAllowHosts] 取值。
 *
 * ### 为什么先自检再问人
 * 一份自相矛盾的 manifest 不该占用用户一次注意力。校验放在执行阶段，
 * 审批卡就可能先把一份坏的清单摆到用户面前 —— 他点了允许，然后才看到报错。
 */
@Singleton
class InstallPluginTool
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : AiTool {
        override val name: String = "install_plugin"

        override val description: String =
            "安装一个插件：提交 manifest JSON 文本，用户确认后即可用 run_plugin 调用。" +
                "先用 get_plugin_spec 拿规范。重新提交同一个 id 会覆盖旧插件。"

        override val actionClass: AiActionClass = AiActionClass.SYSTEM

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "manifest" to prop(ToolParameters.Type.STRING, "完整 manifest JSON 文本，字段见 get_plugin_spec"),
                ),
                required = listOf("manifest"),
            )

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val raw = args["manifest"]?.let { (it as? JsonPrimitive)?.content }?.trim().orEmpty()
            if (raw.isEmpty()) return ToolEnvelope.Error(toolName = name, message = "缺少 manifest")

            val plugin =
                when (val parsed = parse(raw)) {
                    is SandboxPluginCodec.Parsed.Invalid ->
                        return ToolEnvelope.Error(toolName = name, message = "manifest 不合法：" + parsed.problem)
                    is SandboxPluginCodec.Parsed.Ok -> parsed.plugin
                }

            val store = SandboxPluginStore(context)
            val upgrading = store.find(plugin.id) != null
            val failure = store.install(plugin)
            if (failure != null) return ToolEnvelope.Error(toolName = name, message = "安装失败：$failure")

            return ToolEnvelope.Ok(
                toolName = name,
                payload =
                    buildJsonObject {
                        put("id", JsonPrimitive(plugin.id))
                        put("name", JsonPrimitive(plugin.name))
                        put("upgraded", JsonPrimitive(upgrading))
                        put(
                            "allowHosts",
                            buildJsonArray { plugin.normalizedAllowHosts().sorted().forEach { add(JsonPrimitive(it)) } },
                        )
                        put(
                            "next",
                            JsonPrimitive("安装完成，现在可以用 run_plugin 调用它；id=" + plugin.id),
                        )
                    },
            )
        }

        /**
         * 审批卡要点：把 manifest 里的**权限**翻成人话。
         *
         * 这里**不信任** manifest 能解析 —— 参数可能根本不是合法 JSON。
         * 解析不了时明说「无法解析」，而不是显示一份空权限表：
         * 空表的意思是「不访问网络」，与「我们看不懂」是两件完全不同的事，
         * 混在一起会让用户在完全不知情的情况下批准。
         */
        override fun approvalHighlights(args: Map<String, JsonElement>): List<String> = approvalHighlightTexts(args).map { plainHighlightText(it) }

        /**
         * 审批卡要点的**本地化版本**：宿主标签走字符串资源，插件名/说明/主机名等
         * 来自 manifest（外部数据）作为模板参数原样保留。相对行数/顺序与旧实现逐行对应。
         */
        override fun approvalHighlightTexts(args: Map<String, JsonElement>): List<UiText> {
            val raw = args["manifest"]?.let { (it as? JsonPrimitive)?.content }.orEmpty()
            val plugin =
                when (val parsed = parse(raw)) {
                    is SandboxPluginCodec.Parsed.Invalid ->
                        return listOf(
                            UiText.Template(R.string.ai_highlight_manifest_invalid, UiText.Param.Literal(parsed.problem)),
                        )
                    is SandboxPluginCodec.Parsed.Ok -> parsed.plugin
                }

            val hosts = plugin.normalizedAllowHosts().sorted()
            val creds = plugin.normalizedCredentialHosts().sorted()
            val previous = SandboxPluginStore(context).find(plugin.id)
            val diff = PluginPermission.diff(previous, plugin)
            val upgradeLines =
                buildList {
                    if (previous == null) {
                        add(UiText.DynamicString("新安装插件 v" + plugin.version))
                    } else {
                        add(UiText.DynamicString("升级安装：" + previous.version + " → " + plugin.version))
                        if (diff.hasExpansion) {
                            add(UiText.DynamicString("升级新增权限（请重点确认）：" + diff.added.joinToString("、")))
                        }
                    }
                }
            return listOf(
                UiText.Template(R.string.ai_highlight_plugin_name, UiText.Param.Literal(plugin.name.ifBlank { plugin.id })),
                UiText.Template(
                    R.string.ai_highlight_plugin_desc,
                    UiText.Param.Nested(
                        if (plugin.description.isBlank()) {
                            UiText.StringResource(R.string.ai_highlight_plugin_desc_empty)
                        } else {
                            UiText.DynamicString(plugin.description)
                        },
                    ),
                ),
                if (hosts.isEmpty()) {
                    UiText.StringResource(R.string.ai_highlight_hosts_none)
                } else {
                    UiText.Template(
                        R.string.ai_highlight_hosts_list,
                        UiText.Param.Nested(UiText.Join(hosts, R.string.ai_highlight_list_separator)),
                    )
                },
                if (creds.isEmpty()) {
                    UiText.StringResource(R.string.ai_highlight_creds_none)
                } else {
                    UiText.Template(
                        R.string.ai_highlight_creds_list,
                        UiText.Param.Nested(UiText.Join(creds, R.string.ai_highlight_list_separator)),
                    )
                },
            ) + upgradeLines
        }

        /** 无 Context 时的纯文本回退（中文标签，与旧输出一致）：给仍按字符串消费的调用方/测试。 */
        private fun plainHighlightText(text: UiText): String =
            when (text) {
                is UiText.DynamicString -> text.value
                is UiText.StringResource -> plainRes(text.resId)
                is UiText.Template -> {
                    var out = plainRes(text.resId)
                    text.paramList.forEachIndexed { index, p ->
                        val prefix = "%" + (index + 1) + "$"
                        val placeholder = Regex(Regex.escape(prefix) + "[sd]").find(out) ?: return@forEachIndexed
                        val value =
                            when (p) {
                                is UiText.Param.Literal -> p.value
                                is UiText.Param.Number -> p.value.toString()
                                is UiText.Param.Nested -> plainHighlightText(p.text)
                            }
                        out = out.replaceRange(placeholder.range, value)
                    }
                    out
                }
                is UiText.Concat -> text.parts.joinToString("") { plainHighlightText(it) }
                is UiText.Clamp -> plainHighlightText(text.inner).take(text.maxChars)
                is UiText.Join -> text.items.joinToString(plainRes(text.separatorRes))
            }

        private fun plainRes(
            @androidx.annotation.StringRes id: Int,
        ): String =
            when (id) {
                R.string.ai_highlight_manifest_invalid -> "manifest 有问题，不要批准：%1\$s"
                R.string.ai_highlight_plugin_name -> "插件：%1\$s"
                R.string.ai_highlight_plugin_desc -> "说明：%1\$s"
                R.string.ai_highlight_plugin_desc_empty -> "（没有写说明）"
                R.string.ai_highlight_hosts_none -> "可访问：不访问网络"
                R.string.ai_highlight_hosts_list -> "可访问：%1\$s"
                R.string.ai_highlight_creds_none -> "可使用凭据：无"
                R.string.ai_highlight_creds_list -> "可使用凭据：%1\$s（会带着已保存的登录信息请求这些站点）"
                R.string.ai_highlight_list_separator -> "、"
                else -> ""
            }

        /**
         * 解析 + 自检。
         *
         * 两个入口（执行与要点）都要这份结论，所以它只有这一份实现：
         * 各写一份遍历逻辑，某天补一条规则就会只补在一处 ——
         * 那时「能装上的」与「审批卡上显示的」就成两份事实了。
         * 规则的真正所有者仍是 [SandboxPluginCodec]，这里不复制任何一条判断。
         */
        private fun parse(raw: String): SandboxPluginCodec.Parsed = SandboxPluginCodec.decode(raw)
    }

/** 列出已安装插件：AI 先用它发现能跑什么，再用 [RunPluginTool] 执行。 */
@Singleton
class ListPluginsTool
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : AiTool {
        override val name: String = "list_plugins"

        override val description: String = "列出已安装的插件及其可访问的主机。要运行某个插件用 run_plugin。"

        override val actionClass: AiActionClass = AiActionClass.READ_META

        override val parameters: String = ToolParameters.empty()

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope =
            ToolEnvelope.Ok(
                toolName = name,
                payload =
                    buildJsonArray {
                        SandboxPluginStore(context).installed().forEach { plugin ->
                            add(
                                buildJsonObject {
                                    put("id", JsonPrimitive(plugin.id))
                                    put("name", JsonPrimitive(plugin.name))
                                    put("description", JsonPrimitive(plugin.description))
                                    put(
                                        "allowHosts",
                                        buildJsonArray {
                                            plugin.allowHosts.forEach { add(JsonPrimitive(it)) }
                                        },
                                    )
                                },
                            )
                        }
                    },
            )
    }

/**
 * 插件能力包：发现、安装、运行。
 *
 * 三个能力放同一个包，是因为它们共用同一个生命周期：
 * 插件登记表被清掉时，这三条路一起失效。拆成两个包会让「装得上但跑不了」
 * 这种半坏状态在装配层面合法化。
 */
@Singleton
class PluginRunPack
    @Inject
    constructor(
        private val listTool: ListPluginsTool,
        private val installTool: InstallPluginTool,
        private val runTool: RunPluginTool,
    ) : CapabilityPack {
        override val id: String = ID

        override val tools: List<AiTool> = listOf(listTool, installTool, runTool)

        companion object {
            const val ID = "plugin_run"
        }
    }
