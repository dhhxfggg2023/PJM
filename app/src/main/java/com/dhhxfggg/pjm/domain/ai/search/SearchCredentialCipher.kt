package com.dhhxfggg.pjm.domain.ai.search

import com.dhhxfggg.pjm.domain.util.KeystoreCipher

/**
 * 搜索服务 Key 的**静态加密**（AndroidKeyStore AES-GCM）。
 *
 * 只加密写入 DataStore 的那一份；解密结果只在内存里活到本次读取为止。
 * 存储格式是 `v1:<ivBase64>.<bodyBase64>`；没有 `v1:` 前缀的值视为旧版明文，
 * 读出时原样使用、下一次写入时自然升级为密文（见 [SearchSettingsStore]）。
 *
 * 密钥别名固定为 `pjm_search_api_key`，一旦发布不能改（改了旧密文解不开）。
 * 共用原语见 [KeystoreCipher]。
 */
internal object SearchCredentialCipher {
    private const val KEY_ALIAS = "pjm_search_api_key"
    private const val PREFIX = "v1:"

    /** 密钥库是否可用；不可用时退回明文（并记一次日志），不能让搜索功能直接不可用 */
    val isAvailable: Boolean get() = KeystoreCipher.isAvailable()

    /** 这个存储值是不是本类产出的密文（旧数据是明文，没有前缀） */
    fun looksSealed(stored: String): Boolean = stored.startsWith(PREFIX)

    /** 加密；失败时返回 null，由调用方决定退回明文还是丢掉 */
    fun seal(plain: String): String? = KeystoreCipher.seal(KEY_ALIAS, plain)?.let { PREFIX + it }

    /** 解密；不是密文或解不开时返回 null（按「没有 Key」处理，不抛给调用方） */
    fun open(stored: String): String? {
        if (!looksSealed(stored)) return null
        return KeystoreCipher.open(KEY_ALIAS, stored.removePrefix(PREFIX))
    }
}
