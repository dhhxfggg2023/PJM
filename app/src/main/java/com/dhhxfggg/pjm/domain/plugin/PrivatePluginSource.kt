package com.dhhxfggg.pjm.domain.plugin

/**
 * 一个私有插件源：指向 GitHub 私有仓库的 Release 资产。
 *
 * 令牌不在这份公开数据里 —— [PrivatePluginSourceStore] 把它单独用 AndroidKeyStore
 * 加密落盘，只有下载器请求该源的 API host 时才临时取出。
 */
data class PrivatePluginSource(
    val id: String,
    val owner: String,
    val repo: String,
    val label: String = "",
) {
    val displayName: String get() = label.ifBlank { "$owner/$repo" }
}

/** 私有源里一个可安装的插件资产。 */
data class PrivatePluginAsset(
    val sourceId: String,
    val tagName: String,
    val assetId: Long,
    val name: String,
    val size: Long,
    val updatedAt: String,
    val downloadUrl: String,
)

/**
 * 私有源配置校验：owner/repo 只允许 GitHub 合法字符，拒绝把 API host 或路径塞进仓库名。
 * 纯函数，便于 JVM 单测。
 */
internal object PrivatePluginSourceRules {
    private val REPO_NAME = Regex("^[A-Za-z0-9._-]+$")
    private val OWNER_NAME = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38}[A-Za-z0-9])?$")

    fun normalize(input: String): String = input.trim().trim('/')

    fun parseRepo(input: String): Pair<String, String>? {
        val parts = normalize(input).split('/')
        if (parts.size != 2) return null
        val (owner, repo) = parts
        if (!OWNER_NAME.matches(owner) || !REPO_NAME.matches(repo)) return null
        return owner to repo
    }

    fun isAssetNameAllowed(name: String): Boolean = name.endsWith(".pjmplugin", ignoreCase = true) && name.indexOf('/') < 0 && name.indexOf('\\') < 0

    fun apiBase(
        owner: String,
        repo: String,
    ): String = "https://api.github.com/repos/$owner/$repo"
}
