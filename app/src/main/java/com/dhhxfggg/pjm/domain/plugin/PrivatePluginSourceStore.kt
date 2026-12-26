package com.dhhxfggg.pjm.domain.plugin

import android.content.Context
import androidx.core.content.edit
import com.dhhxfggg.pjm.domain.util.KeystoreCipher
import org.json.JSONArray
import org.json.JSONObject

/**
 * 私有插件源及其令牌的持久化。
 *
 * 源元数据（owner/repo/label）明文存在 SharedPreferences；PAT 用 AndroidKeyStore
 * AES-GCM 按源 id 单独加密。**密钥库不可用时不落盘、不退回明文**，与
 * [com.dhhxfggg.pjm.domain.sandbox.SandboxCredentialStore] 同一安全契约。
 */
class PrivatePluginSourceStore(
    private val context: Context,
    private val prefsName: String = PREFS,
) {
    private val prefs by lazy {
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    }

    /** 已配置的源（不含令牌） */
    fun sources(): List<PrivatePluginSource> {
        val raw = prefs.getString(KEY_SOURCES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.getJSONObject(i)
                val owner = obj.optString("owner")
                val repo = obj.optString("repo")
                if (PrivatePluginSourceRules.parseRepo("$owner/$repo") == null) return@mapNotNull null
                PrivatePluginSource(
                    id = obj.optString("id"),
                    owner = owner,
                    repo = repo,
                    label = obj.optString("label"),
                )
            }
        }.getOrElse { emptyList() }
    }

    fun find(id: String): PrivatePluginSource? = sources().firstOrNull { it.id == id }

    /**
     * 添加或更新一个源。
     *
     * @return false 表示密钥库不可用或令牌为空，**没有保存**；调用方必须如实告知用户。
     */
    fun save(
        owner: String,
        repo: String,
        token: String,
        label: String = "",
        id: String =
            "src_" +
                java.util.UUID
                    .randomUUID()
                    .toString()
                    .replace("-", ""),
    ): Boolean {
        val parsed = PrivatePluginSourceRules.parseRepo("$owner/$repo") ?: return false
        if (token.isBlank()) return false
        if (!KeystoreCipher.isAvailable()) return false
        val existing = sources().toMutableList()
        val sameRepoIndex =
            existing.indexOfFirst {
                it.owner.equals(parsed.first, ignoreCase = true) &&
                    it.repo.equals(parsed.second, ignoreCase = true)
            }
        // 同一仓库只允许一个源；重复添加时更新既有 id / 令牌，避免列表里堆重复项
        val targetId =
            if (sameRepoIndex >= 0) {
                existing[sameRepoIndex].id
            } else {
                id
            }
        val sealed = KeystoreCipher.seal(aliasOf(targetId), token.trim()) ?: return false
        val updated = PrivatePluginSource(id = targetId, owner = parsed.first, repo = parsed.second, label = label.trim())
        if (sameRepoIndex >= 0) {
            existing[sameRepoIndex] = updated
        } else {
            existing.add(updated)
        }
        prefs.edit {
            putString(KEY_SOURCES, encodeSources(existing))
            putString(tokenKeyOf(targetId), sealed)
        }
        return true
    }

    /** 只给下载器在请求本源 API host 时调用；不进日志、不进 UI 文本。 */
    fun revealToken(sourceId: String): String? {
        val sealed = prefs.getString(tokenKeyOf(sourceId), null) ?: return null
        return KeystoreCipher.open(aliasOf(sourceId), sealed)
    }

    fun remove(id: String) {
        val remaining = sources().filterNot { it.id == id }
        prefs.edit {
            putString(KEY_SOURCES, encodeSources(remaining))
            remove(tokenKeyOf(id))
        }
    }

    private fun encodeSources(list: List<PrivatePluginSource>): String =
        JSONArray()
            .apply {
                list.forEach { s ->
                    put(
                        JSONObject()
                            .put("id", s.id)
                            .put("owner", s.owner)
                            .put("repo", s.repo)
                            .put("label", s.label),
                    )
                }
            }.toString()

    private fun tokenKeyOf(id: String): String = "pps_token_$id"

    private fun aliasOf(id: String): String = "pjm_private_plugin_source_$id"

    private companion object {
        const val PREFS = "pjm_private_plugin_sources"
        const val KEY_SOURCES = "sources"
    }
}
