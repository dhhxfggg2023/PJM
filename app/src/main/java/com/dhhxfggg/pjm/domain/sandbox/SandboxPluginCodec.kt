package com.dhhxfggg.pjm.domain.sandbox

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * 插件 manifest 的 JSON 编解码：安装时读的那份文本与登记表里存的那份是同一个格式。
 *
 * ### 为什么手写而不用 `@Serializable`
 * 这个仓库没有引入 kotlinx 序列化编译器插件（见 `AiProviderCodec` / `AiPersonaCodec`
 * 的说明：为几个字段加一层编译器插件不划算）。曾经 [SandboxPlugin] 上标着
 * `@Serializable`，但因为没有插件，序列化器根本没被生成过 ——
 * 表现是保存与读取都在运行期抛「Serializer not found」，
 * 而单测只覆盖了 [SandboxPlugin.validate]，门禁全绿。
 *
 * 手写的第二个好处是**未知字段的处理可以逐字段决定**，而不是被插件一次性定死。
 *
 * ### 未知字段一律拒绝
 * 反序列化时遇到不认识的键就整体失败。看起来更宽容的做法（忽略未知键）后果是：
 * 模型把 `allow_hosts` 拼成 `allow_host` 时不会报错，插件静静地变成
 * 「不访问网络」—— 用户在审批卡上看到的是一份不完整的权限清单，
 * 而他以为那就是全部。拼错必须在**装的这一刻**炸掉。
 */
object SandboxPluginCodec {
    /** manifest 字段集合的唯一来源：encode / decode / 未知字段校验都从这里派生。 */
    private const val F_ID = "id"
    private const val F_NAME = "name"
    private const val F_DESCRIPTION = "description"
    private const val F_ALLOW_HOSTS = "allow_hosts"
    private const val F_CREDENTIAL_HOSTS = "credential_hosts"
    private const val F_SCRIPT = "script"
    private const val F_VERSION = "version"
    private const val F_PERMISSIONS = "permissions"
    private const val F_MATCH_URLS = "match_urls"
    private const val F_INPUT_SCHEMA = "input_schema"
    private const val F_TIMEOUT_MS = "timeout_ms"
    private const val F_MIN_HOST_API = "min_host_api"
    private val FIELDS =
        setOf(
            F_ID,
            F_NAME,
            F_DESCRIPTION,
            F_ALLOW_HOSTS,
            F_CREDENTIAL_HOSTS,
            F_SCRIPT,
            F_VERSION,
            F_PERMISSIONS,
            F_MATCH_URLS,
            F_INPUT_SCHEMA,
            F_TIMEOUT_MS,
            F_MIN_HOST_API,
        )

    sealed interface Parsed {
        data class Ok(
            val plugin: SandboxPlugin,
        ) : Parsed

        /** [problem] 是给人看的一句话；调用方直接展示即可 */
        data class Invalid(
            val problem: String,
        ) : Parsed
    }

    /** 编码成一段 JSON 文本（登记表与 manifest 共用这一种形状） */
    fun encode(plugin: SandboxPlugin): String =
        buildJsonObject {
            put(F_ID, JsonPrimitive(plugin.id))
            put(F_NAME, JsonPrimitive(plugin.name))
            put(F_DESCRIPTION, JsonPrimitive(plugin.description))
            put(F_ALLOW_HOSTS, JsonArray(plugin.allowHosts.map(::JsonPrimitive)))
            put(F_CREDENTIAL_HOSTS, JsonArray(plugin.credentialHosts.map(::JsonPrimitive)))
            put(F_SCRIPT, JsonPrimitive(plugin.script))
            put(F_VERSION, JsonPrimitive(plugin.version))
            put(F_PERMISSIONS, JsonArray(plugin.permissions.map(::JsonPrimitive)))
            put(F_MATCH_URLS, JsonArray(plugin.matchUrls.map(::JsonPrimitive)))
            plugin.inputSchema?.let { put(F_INPUT_SCHEMA, JsonPrimitive(it)) }
            put(F_TIMEOUT_MS, JsonPrimitive(plugin.timeoutMs))
            put(F_MIN_HOST_API, JsonPrimitive(plugin.minHostApi))
        }.toString()

    /**
     * 解码 + 自检。
     *
     * 解析成功还不够：形状对不代表声明自洽。装一个插件的代价全部集中在
     * 用户点确认的那一次，所以这里把结构错误与语义错误合成同一份结论 ——
     * 否则用户会先装上一个插件，再在运行期发现声明根本取不到。
     */
    fun decode(raw: String): Parsed {
        val text = raw.trim()
        if (text.isEmpty()) return Parsed.Invalid("manifest 是空的")
        if (text.length > SandboxPlugin.MAX_MANIFEST_CHARS) {
            return Parsed.Invalid("manifest 过长（" + text.length + " 字符，上限 " + SandboxPlugin.MAX_MANIFEST_CHARS + "）")
        }
        val obj =
            runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                ?: return Parsed.Invalid("manifest 必须是 JSON 对象")

        val unknown = obj.keys - FIELDS
        if (unknown.isNotEmpty()) {
            return Parsed.Invalid("manifest 里有不认识的字段：" + unknown.sorted().joinToString("、") + "（字段名拼错了？）")
        }

        val plugin =
            SandboxPlugin(
                id = obj.string(F_ID).orEmpty(),
                name = obj.string(F_NAME).orEmpty(),
                description = obj.string(F_DESCRIPTION).orEmpty(),
                allowHosts = obj.stringList(F_ALLOW_HOSTS) ?: return Parsed.Invalid("$F_ALLOW_HOSTS 必须是字符串数组"),
                credentialHosts = obj.stringList(F_CREDENTIAL_HOSTS) ?: return Parsed.Invalid("$F_CREDENTIAL_HOSTS 必须是字符串数组"),
                script = obj.string(F_SCRIPT).orEmpty(),
                version = obj.string(F_VERSION) ?: "1.0.0",
                permissions = obj.stringList(F_PERMISSIONS, default = listOf(PluginPermission.NET_HTTP)) ?: return Parsed.Invalid("$F_PERMISSIONS 必须是字符串数组"),
                matchUrls = obj.stringList(F_MATCH_URLS) ?: return Parsed.Invalid("$F_MATCH_URLS 必须是字符串数组"),
                inputSchema = obj.string(F_INPUT_SCHEMA),
                timeoutMs = obj.int(F_TIMEOUT_MS) ?: SandboxHttpPolicy.RUN_TIMEOUT_MS,
                minHostApi = obj.int(F_MIN_HOST_API) ?: 1,
            )
        val problems = plugin.validate()
        if (problems.isNotEmpty()) return Parsed.Invalid(problems.joinToString("；"))
        return Parsed.Ok(plugin)
    }

    /**
     * 读一个字符串字段。
     *
     * 存在但不是字符串时返回 null 会被调用方当成「没写」，所以这里直接把
     * 非字符串一律当成缺失处理 —— 后续的 [SandboxPlugin.validate] 会以
     * 「缺少 X」报出来，比抛一个类型异常更好读。
     */
    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

    /** 读字符串数组：缺失按 [default]；存在但不是字符串数组时返回 null（调用方必须报错） */
    private fun JsonObject.stringList(
        key: String,
        default: List<String> = emptyList(),
    ): List<String>? {
        val element = this[key] ?: return default
        val array = element as? JsonArray ?: return null
        return array.map { item ->
            val primitive = item as? JsonPrimitive ?: return null
            if (!primitive.isString) return null
            primitive.content
        }
    }
}
