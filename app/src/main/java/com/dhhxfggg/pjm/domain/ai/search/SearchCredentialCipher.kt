package com.dhhxfggg.pjm.domain.ai.search

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.dhhxfggg.pjm.domain.util.PjmLogger
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 搜索服务 Key 的**静态加密**（AndroidKeyStore AES-GCM）。
 *
 * 只加密写入 DataStore 的那一份；解密结果只在内存里活到本次读取为止。
 * 存储格式是 `v1:<ivBase64>.<bodyBase64>`；没有 `v1:` 前缀的值视为旧版明文，
 * 读出时原样使用、下一次写入时自然升级为密文（见 [SearchSettingsStore]）。
 *
 * ### 为什么不用 AiCredentialStore
 * 那个类按**模型档案**存 Key，而搜索是全局一份配置。硬塞一个虚构的档案 id
 * 会把「档案」这个语义弄脏（删档案会连带删搜索 Key，反之亦然）。
 * 所以这里用同一套 Keystore 手法、独立别名。别名一旦发布**不能改**：
 * 改了旧密文就再也解不开，用户会莫名其妙地发现搜索 Key 失效。
 */
internal object SearchCredentialCipher {
    private const val TAG = "SearchCredentialCipher"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "pjm_search_api_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val PREFIX = "v1:"

    /** 密钥库是否可用；不可用时退回明文（并记一次日志），不能让搜索功能直接不可用 */
    val isAvailable: Boolean by lazy {
        runCatching {
            KeyStore.getInstance(KEYSTORE).apply { load(null) }
            true
        }.getOrElse {
            PjmLogger.w(TAG, "密钥库不可用，搜索 Key 将退回明文存储", it)
            false
        }
    }

    /** 这个存储值是不是本类产出的密文（旧数据是明文，没有前缀） */
    fun looksSealed(stored: String): Boolean = stored.startsWith(PREFIX)

    /** 加密；失败时返回 null，由调用方决定退回明文还是丢掉 */
    fun seal(plain: String): String? {
        if (!isAvailable) return null
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val iv = cipher.iv
            val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            PREFIX + Base64.encodeToString(iv, Base64.NO_WRAP) + "." + Base64.encodeToString(body, Base64.NO_WRAP)
        }.getOrElse {
            PjmLogger.w(TAG, "加密搜索 Key 失败", it)
            null
        }
    }

    /** 解密；不是密文或解不开时返回 null（按「没有 Key」处理，不抛给调用方） */
    fun open(stored: String): String? {
        if (!looksSealed(stored)) return null
        if (!isAvailable) return null
        return runCatching {
            val payload = stored.removePrefix(PREFIX)
            val sep = payload.indexOf('.')
            if (sep <= 0) return null
            val iv = Base64.decode(payload.substring(0, sep), Base64.NO_WRAP)
            val body = Base64.decode(payload.substring(sep + 1), Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(body), Charsets.UTF_8)
        }.getOrElse {
            PjmLogger.w(TAG, "解密搜索 Key 失败，按未配置处理", it)
            null
        }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec
                .Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                // 搜索发生在后台，不能要求用户认证
                .setUserAuthenticationRequired(false)
                .build(),
        )
        return generator.generateKey()
    }
}
