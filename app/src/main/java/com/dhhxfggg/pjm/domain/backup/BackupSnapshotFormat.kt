package com.dhhxfggg.pjm.domain.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * `.pjmbak` 内部快照包的格式契约（O12）。
 *
 * 内部包是一个 **UTF-8 zip**（尚未加密码），固定包含：
 * - `manifest.json`：格式标识、版本、schema 版本、各域计数与条目 SHA-256；
 * - `database/pjm_app_database.db`：与在线库同一时刻的 Room 一致性快照；
 * - `preferences/<name>.preferences_pb`：经过**凭据剥离**的 DataStore 文件；
 * - `files/memory_archive.jsonl`：记忆冷库；
 * - `knowledge/<docId>.txt`：知识库正文。
 *
 * 绝不包含任何 AndroidKeyStore 密文或明文 API Key。
 */
object BackupSnapshotFormat {
    const val FORMAT = "pjm.backup"
    const val VERSION = 1
    const val MANIFEST_ENTRY = "manifest.json"
    const val ROOM_DB_ENTRY = "database/pjm_app_database.db"
    const val ARCHIVE_ENTRY = "files/memory_archive.jsonl"
    const val CREDENTIALS_ENTRY = "credentials.json"
    const val PREFERENCES_PREFIX = "preferences/"
    const val KNOWLEDGE_PREFIX = "knowledge/"
    const val PREFERENCES_SUFFIX = ".preferences_pb"

    /**
     * 允许进入快照的 DataStore 文件白名单（**显式列出**，新增 DataStore 默认不入包）。
     *
     * 白名单本身就是安全边界：以后某个新 DataStore 如果存了凭据，
     * 只要没有在这里显式登记并通过凭据审查，就绝不会被自动打包带走。
     */
    val ALLOWED_DATASTORES: List<String> =
        listOf(
            "app_settings",
            "ai_memory",
            "ai_memory_candidates",
            "session_digests",
            "ai_persona",
            "ai_providers",
            "ai_knowledge",
            "ai_task_models",
            "ai_embedding",
            "ai_policy",
            "ai_tools",
            "chat_context_budget",
            "ai_search", // 非密钥配置会保留；`api_key` 键在采集时被强制剔除
        )

    /** DataStore 中绝不入包的键名（小写包含匹配 + 精确匹配双保险） */
    val FORBIDDEN_PREFERENCE_KEY_TOKENS =
        listOf("api_key", "token", "secret", "password", "credential", "cookie", "keystore")

    fun isForbiddenPreferenceKey(keyName: String): Boolean {
        val lower = keyName.lowercase()
        return FORBIDDEN_PREFERENCE_KEY_TOKENS.any { it in lower }
    }

    /**
     * 校验 zip 条目名是否允许出现在快照里：
     * - 拒绝绝对路径、盘符、`..`、反斜杠、控制字符、目录条目；
     * - 只放行 `manifest.json`、`database/<唯一库>`、`preferences/<白名单>`、`files/memory_archive.jsonl`、`knowledge/<安全id>.txt`。
     */
    fun isAllowedEntryName(name: String): Boolean {
        if (name.isEmpty() || name.length > 200) return false
        if (name.startsWith("/") || name.startsWith("\\") || name.contains("\\")) return false
        if (name.contains("..") || ':' in name || '\u0000' in name) return false
        if (name.endsWith("/") || name.endsWith("-wal") || name.endsWith("-shm") || name.endsWith("-journal")) return false
        if (name == MANIFEST_ENTRY || name == ROOM_DB_ENTRY || name == ARCHIVE_ENTRY || name == CREDENTIALS_ENTRY) return true
        if (name.startsWith(PREFERENCES_PREFIX) && name.endsWith(PREFERENCES_SUFFIX)) {
            val store = name.removePrefix(PREFERENCES_PREFIX).removeSuffix(PREFERENCES_SUFFIX)
            return store in ALLOWED_DATASTORES
        }
        if (name.startsWith(KNOWLEDGE_PREFIX) && name.endsWith(".txt")) {
            val base = name.removePrefix(KNOWLEDGE_PREFIX).removeSuffix(".txt")
            return base.isNotEmpty() && base.length <= 80 && base.all { it.isLetterOrDigit() || it == '-' || it == '_' }
        }
        return false
    }

    /** 快照的清单（用于展示包摘要与解包后的逐项完整性核对） */
    data class Manifest(
        val format: String,
        val version: Int,
        val createdAt: Long,
        val roomSchemaVersion: Int,
        val appVersionName: String,
        val counts: Map<String, Int>,
        /** 条目相对路径 → 解压后字节的 SHA-256（十六进制） */
        val entrySha256: Map<String, String>,
    )

    fun encodeManifest(m: Manifest): String =
        buildJsonObject {
            put("format", JsonPrimitive(m.format))
            put("version", JsonPrimitive(m.version))
            put("createdAt", JsonPrimitive(m.createdAt))
            put("roomSchemaVersion", JsonPrimitive(m.roomSchemaVersion))
            put("appVersionName", JsonPrimitive(m.appVersionName))
            put("counts", buildJsonObject { m.counts.forEach { (k, v) -> put(k, JsonPrimitive(v)) } })
            put("entrySha256", buildJsonObject { m.entrySha256.forEach { (k, v) -> put(k, JsonPrimitive(v)) } })
        }.toString()

    fun decodeManifest(raw: String): Manifest? =
        runCatching {
            val root = Json.parseToJsonElement(raw) as? JsonObject ?: return null
            val format = (root["format"] as? JsonPrimitive)?.contentOrNull ?: return null
            if (format != FORMAT) return null
            val version = (root["version"] as? JsonPrimitive)?.intOrNull ?: return null
            if (version != VERSION) return null
            val createdAt = (root["createdAt"] as? JsonPrimitive)?.longOrNull ?: 0L
            val schema = (root["roomSchemaVersion"] as? JsonPrimitive)?.intOrNull ?: return null
            val appVersion = (root["appVersionName"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val counts =
                (root["counts"] as? JsonObject)
                    ?.mapNotNull { (k, v) ->
                        (v as? JsonPrimitive)?.intOrNull?.let { k to it }
                    }?.toMap()
                    .orEmpty()
            val hashes =
                (root["entrySha256"] as? JsonObject)
                    ?.mapNotNull { (k, v) ->
                        val hex = (v as? JsonPrimitive)?.contentOrNull
                        if (isAllowedEntryName(k) && hex != null && hex.matches(Regex("[0-9a-f]{64}"))) k to hex else null
                    }?.toMap()
                    .orEmpty()
            Manifest(format, version, createdAt, schema, appVersion, counts, hashes)
        }.getOrNull()
}
