package com.dhhxfggg.pjm.domain.plugin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * GitHub Release 资产列表的纯解析：只挑 `.pjmplugin` 资产，且强制资产来自 HTTPS。
 * 单独抽出来是为了在 JVM 单测里覆盖字段缺失、非插件资产、恶意下载 URL 等场景。
 */
internal object PrivatePluginReleaseParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parseReleases(
        sourceId: String,
        body: String,
        limit: Int = 10,
    ): List<PrivatePluginAsset> {
        val arr = runCatching { json.parseToJsonElement(body).jsonArray }.getOrElse { return emptyList() }
        val out = mutableListOf<PrivatePluginAsset>()
        for (release in arr) {
            val rel = release.jsonObject
            val tag = rel["tag_name"]?.jsonPrimitive?.content.orEmpty()
            val updated = rel["published_at"]?.jsonPrimitive?.content.orEmpty()
            val assets = rel["assets"]?.jsonArray ?: continue
            for (item in assets) {
                val obj = item.jsonObject
                val name = obj["name"]?.jsonPrimitive?.content.orEmpty()
                if (!PrivatePluginSourceRules.isAssetNameAllowed(name)) continue
                val url = obj["browser_download_url"]?.jsonPrimitive?.content.orEmpty()
                if (!url.startsWith("https://")) continue
                val id = obj["id"]?.jsonPrimitive?.content?.toLongOrNull() ?: continue
                val size = obj["size"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
                out.add(
                    PrivatePluginAsset(
                        sourceId = sourceId,
                        tagName = tag,
                        assetId = id,
                        name = name,
                        size = size,
                        updatedAt = updated,
                        downloadUrl = url,
                    ),
                )
            }
            if (out.size >= limit) break
        }
        return out.take(limit)
    }
}
