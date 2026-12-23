package com.dhhxfggg.pjm.domain.plugin

import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiFailureMessages
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * 一个已导入的通用插件包的声明（来自包内 `plugin.json`）。
 *
 * 与 QuickJS 沙箱插件不同：这里的插件提供的是**模型服务**（聊天、模型目录、登录），
 * 因此 manifest 描述的是「这个服务会访问哪些主机、需要什么能力」，
 * 而不是脚本源码。
 *
 * @property id 稳定标识（小写字母/数字/点/下划线/连字符）
 * @property name 显示名
 * @property description 给用户看的说明
 * @property version 插件版本（展示与诊断用）
 * @property entryClass 提供静态 create(PjmPluginContext) 工厂的入口类全名
 * @property dexFiles 包内 DEX 文件名列表（按加载顺序）
 * @property allowHosts 插件可访问的主机白名单（精确匹配，不支持通配符）
 * @property capabilities 声明提供的能力，目前只认 [CAPABILITY_AI_PROVIDER]
 */
data class PjmPluginManifest(
    val id: String,
    val name: String,
    val description: String,
    val version: String,
    val entryClass: String,
    val dexFiles: List<String>,
    val allowHosts: List<String>,
    val capabilities: List<String>,
) {
    /** 是否声明了 AI 模型服务能力 */
    val providesAiProvider: Boolean get() = CAPABILITY_AI_PROVIDER in capabilities

    companion object {
        const val CAPABILITY_AI_PROVIDER = "ai-provider"

        /** id 字符集：小写、数字、点、下划线、连字符；与沙箱插件同一口径 */
        private val ID_PATTERN = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")

        /** 入口类名：Java 二进制名 */
        private val ENTRY_PATTERN = Regex("^[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*$")

        /** DEX 文件名：包内相对路径，只允许安全字符，防目录穿越 */
        private val DEX_PATTERN = Regex("^[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}\\.dex$")

        const val MAX_DESCRIPTION_CHARS = 1024

        /** 校验 manifest 自洽；返回类型化问题列表（空 = 通过），由界面按当前语言解析 */
        fun validate(manifest: PjmPluginManifest): List<UiText> {
            val problems = mutableListOf<UiText>()
            if (!ID_PATTERN.matches(manifest.id)) {
                problems += AiFailureMessages.template(R.string.plugin_manifest_bad_id, AiFailureMessages.lit(manifest.id))
            }
            if (manifest.name.isBlank()) problems += AiFailureMessages.str(R.string.plugin_manifest_missing_name)
            if (manifest.description.isBlank()) {
                problems += AiFailureMessages.str(R.string.plugin_manifest_missing_desc)
            } else if (manifest.description.length > MAX_DESCRIPTION_CHARS) {
                problems += AiFailureMessages.template(R.string.plugin_manifest_desc_too_long, AiFailureMessages.num(MAX_DESCRIPTION_CHARS))
            }
            if (manifest.version.isBlank()) problems += AiFailureMessages.str(R.string.plugin_manifest_missing_version)
            if (!ENTRY_PATTERN.matches(manifest.entryClass)) {
                problems += AiFailureMessages.template(R.string.plugin_manifest_bad_entry, AiFailureMessages.lit(manifest.entryClass))
            }
            if (manifest.dexFiles.isEmpty()) problems += AiFailureMessages.str(R.string.plugin_manifest_empty_dex)
            manifest.dexFiles.filterNot { DEX_PATTERN.matches(it) }.forEach {
                problems += AiFailureMessages.template(R.string.plugin_manifest_bad_dex_name, AiFailureMessages.lit(it))
            }
            val hosts = manifest.allowHosts.map { normalizeHost(it).orEmpty() }
            if (hosts.any { it.isEmpty() }) problems += AiFailureMessages.str(R.string.plugin_manifest_host_empty)
            if (hosts.any { it.contains('*') }) {
                problems += AiFailureMessages.str(R.string.plugin_manifest_host_wildcard)
            }
            hosts.filter { it.isNotEmpty() && !isHostShaped(it) }.forEach { host ->
                problems += AiFailureMessages.template(R.string.plugin_manifest_host_invalid, AiFailureMessages.lit(host))
            }
            if (manifest.capabilities.isEmpty()) problems += AiFailureMessages.str(R.string.plugin_manifest_empty_caps)
            val unknown = manifest.capabilities.filterNot { it == CAPABILITY_AI_PROVIDER }
            if (unknown.isNotEmpty()) problems += AiFailureMessages.template(R.string.plugin_manifest_unknown_caps, AiFailureMessages.lit(unknown.joinToString(", ")))
            return problems
        }

        /** 小写、去端口、去尾部点；空串返回 null */
        fun normalizeHost(raw: String): String? {
            val trimmed = raw.trim().lowercase()
            if (trimmed.isEmpty()) return null
            val withoutPort =
                when {
                    trimmed.startsWith("[") -> trimmed.substringBefore(']') + "]"
                    trimmed.count { it == ':' } == 1 -> trimmed.substringBefore(':')
                    else -> trimmed
                }
            return withoutPort.removeSuffix(".").takeIf { it.isNotEmpty() }
        }

        private fun isHostShaped(host: String): Boolean {
            if (host.contains('/') || host.contains(' ') || host.contains('@')) return false
            if (host.contains(':')) return host.startsWith("[") && host.endsWith("]")
            return host.isNotEmpty()
        }
    }
}

/**
 * `plugin.json` 的编解码：未知字段一律拒绝（拼错字段名不能安静地变成空权限）。
 * 存储格式与包内 manifest 是同一个 JSON。
 */
object PjmPluginManifestCodec {
    private const val F_ID = "id"
    private const val F_NAME = "name"
    private const val F_DESCRIPTION = "description"
    private const val F_VERSION = "version"
    private const val F_ENTRY_CLASS = "entryClass"
    private const val F_DEX_FILES = "dexFiles"
    private const val F_ALLOW_HOSTS = "allowHosts"
    private const val F_CAPABILITIES = "capabilities"
    private val FIELDS = setOf(F_ID, F_NAME, F_DESCRIPTION, F_VERSION, F_ENTRY_CLASS, F_DEX_FILES, F_ALLOW_HOSTS, F_CAPABILITIES)

    sealed interface Parsed {
        data class Ok(
            val manifest: PjmPluginManifest,
        ) : Parsed

        data class Invalid(
            val problem: UiText,
        ) : Parsed
    }

    fun encode(manifest: PjmPluginManifest): String =
        buildJsonObject {
            put(F_ID, JsonPrimitive(manifest.id))
            put(F_NAME, JsonPrimitive(manifest.name))
            put(F_DESCRIPTION, JsonPrimitive(manifest.description))
            put(F_VERSION, JsonPrimitive(manifest.version))
            put(F_ENTRY_CLASS, JsonPrimitive(manifest.entryClass))
            put(F_DEX_FILES, JsonArray(manifest.dexFiles.map(::JsonPrimitive)))
            put(F_ALLOW_HOSTS, JsonArray(manifest.allowHosts.map(::JsonPrimitive)))
            put(F_CAPABILITIES, JsonArray(manifest.capabilities.map(::JsonPrimitive)))
        }.toString()

    fun decode(raw: String): Parsed {
        val text = raw.trim()
        if (text.isEmpty()) return Parsed.Invalid(AiFailureMessages.str(R.string.plugin_manifest_empty))
        val obj =
            runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                ?: return Parsed.Invalid(AiFailureMessages.str(R.string.plugin_manifest_not_object))
        val unknown = obj.keys - FIELDS
        if (unknown.isNotEmpty()) {
            return Parsed.Invalid(AiFailureMessages.template(R.string.plugin_manifest_unknown_fields, AiFailureMessages.lit(unknown.sorted().joinToString(", "))))
        }
        val manifest =
            PjmPluginManifest(
                id = obj.string(F_ID).orEmpty(),
                name = obj.string(F_NAME).orEmpty(),
                description = obj.string(F_DESCRIPTION).orEmpty(),
                version = obj.string(F_VERSION).orEmpty(),
                entryClass = obj.string(F_ENTRY_CLASS).orEmpty(),
                dexFiles = obj.stringList(F_DEX_FILES) ?: return Parsed.Invalid(AiFailureMessages.template(R.string.plugin_manifest_field_not_array, AiFailureMessages.lit(F_DEX_FILES))),
                allowHosts = obj.stringList(F_ALLOW_HOSTS) ?: return Parsed.Invalid(AiFailureMessages.template(R.string.plugin_manifest_field_not_array, AiFailureMessages.lit(F_ALLOW_HOSTS))),
                capabilities = obj.stringList(F_CAPABILITIES) ?: return Parsed.Invalid(AiFailureMessages.template(R.string.plugin_manifest_field_not_array, AiFailureMessages.lit(F_CAPABILITIES))),
            )
        val problems = PjmPluginManifest.validate(manifest)
        if (problems.isNotEmpty()) {
            val sep = AiFailureMessages.str(R.string.plugin_manifest_problem_separator)
            val joined = mutableListOf<UiText>()
            problems.forEachIndexed { index, item ->
                if (index > 0) joined.add(sep)
                joined.add(item)
            }
            return Parsed.Invalid(UiText.Concat(*joined.toTypedArray()))
        }
        return Parsed.Ok(manifest)
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.stringList(key: String): List<String>? {
        val element = this[key] ?: return emptyList()
        val array = element as? JsonArray ?: return null
        return array.map { item ->
            val primitive = item as? JsonPrimitive ?: return null
            if (!primitive.isString) return null
            primitive.content
        }
    }
}
