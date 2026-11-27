package com.dhhxfggg.pjm.domain.util

/**
 * 应用内更新包的签名信任判定（纯逻辑，便于单测）。
 *
 * 原来的实现只做一件事：下载到的 APK 证书集合 ⊆ 已安装包的证书集合。
 * 这挡得住「GitHub 上被人换了包」，但挡不住**已安装包本身被换掉**的情形 ——
 * 设备上如果装了同包名的伪造版（部分 ROM 的「应用克隆」、被 root 环境下的替换），
 * 那么「与已安装签名一致」就自动成立，等于把信任根交给了当前安装的那一份。
 *
 * 这里再加一层：证书摘要必须同时命中代码里**内置的指纹白名单**。
 * 两者取交集后仍为空则拒绝安装。
 */
internal object UpdateSignaturePolicy {
    /**
     * 正式证书的 SHA-256 指纹（小写十六进制，无冒号）。
     *
     * 来自 `apksigner verify --print-certs` 的 `Signer #1 certificate SHA-256 digest`。
     * 轮换密钥时必须同时更新这里，否则新包会被自己的更新检查拒绝。
     */
    private val RELEASE_SIGNER_SHA256 =
        setOf("f1e9ce5d429ba20404b165d8cc68bbe965c693548fea4e6a9ed0a81f6291c3cf")

    /**
     * 调试证书的 SHA-256 指纹。
     *
     * debug 构建同样会走这条更新通道（开发时自测安装包），只放正式证书会让 debug 版
     * 永远装不上自己下载的包。调试证书固定为本仓库这台机器的 debug.keystore；
     * 换机器构建时 debug 证书会变，此时只影响 debug 版的自更新，不影响正式版。
     */
    private val DEBUG_SIGNER_SHA256 =
        setOf("170296dd3d86f47db12e4d8e1c11622e35c130349ce3b298f0e5d558d5643629")

    /** 内置可信指纹全集（正式 + 调试） */
    val PINNED_SHA256: Set<String> get() = RELEASE_SIGNER_SHA256 + DEBUG_SIGNER_SHA256

    /**
     * 下载包是否可以安装。
     *
     * @param archiveDigests 下载到的 APK 的签名证书摘要
     * @param installedDigests 当前已安装包的签名证书摘要（含密钥轮换历史）
     * @param pinned 内置白名单；默认用 [PINNED_SHA256]
     */
    fun isTrusted(
        archiveDigests: Set<String>,
        installedDigests: Set<String>,
        pinned: Set<String> = PINNED_SHA256,
    ): Boolean {
        if (archiveDigests.isEmpty() || installedDigests.isEmpty()) return false
        // 两条约束同时成立才放行：
        // 1. 每张证书都在内置白名单里（防止信任根跟着被替换的安装包走）；
        // 2. 每张证书都在已安装包的证书集合里（与系统安装器的一致性要求对齐）。
        return archiveDigests.all { it.lowercase() in pinned } &&
            archiveDigests.all { it in installedDigests }
    }
}
