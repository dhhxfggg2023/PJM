package com.dhhxfggg.pjm.domain.util

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AndroidKeyStore AES-GCM 的共用原语。
 *
 * ### 为什么抽出来
 * 抽出来之前有四处逐字相同的实现（模型 Key、搜索 Key、解压密码、以及本次新增的
 * 插件凭据），差异只有密钥别名与日志标签。四处各自维护的代价不是代码量，
 * 而是**加固只有一处生效**：某天补一条 IV 长度校验或换一种填充，
 * 只会补在改动者当时看到的那一处，其余三处静默保持旧行为。
 *
 * ### 密钥不可用时宁可不存
 * [isAvailable] 为 false（极老设备、异常 ROM、单元测试环境）时调用方**必须**
 * 拒绝落盘，不能退回明文 —— 那会在用户不知情的情况下降低安全性。
 */
internal object KeystoreCipher {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128

    /** 密钥库是否可用。按别名缓存：可用性与别名无关，但每处调用都在热路径上。 */
    private val availability: Boolean by lazy {
        runCatching {
            KeyStore.getInstance(KEYSTORE).apply { load(null) }
            true
        }.getOrElse {
            PjmLogger.w("KeystoreCipher", "密钥库不可用", it)
            false
        }
    }

    fun isAvailable(): Boolean = availability

    /**
     * 加密。返回 `ivBase64.bodyBase64`；失败返回 null。
     *
     * IV 长度随实现变化，所以拼在密文前面而不是假定 12 字节 ——
     * 假定长度在换 ROM / 换系统版本时会静默解不开。
     */
    fun seal(
        alias: String,
        plain: String,
    ): String? {
        if (!availability) return null
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey(alias))
            val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            Base64.encodeToString(cipher.iv, Base64.NO_WRAP) +
                "." +
                Base64.encodeToString(body, Base64.NO_WRAP)
        }.getOrElse {
            PjmLogger.w("KeystoreCipher", "加密失败 alias=" + alias, it)
            null
        }
    }

    /** 解密。解不开（换机恢复、密钥被清除）返回 null，按「没有存过」处理。 */
    fun open(
        alias: String,
        payload: String,
    ): String? {
        if (!availability) return null
        return runCatching {
            val sep = payload.indexOf('.')
            if (sep <= 0) return null
            val iv = Base64.decode(payload.substring(0, sep), Base64.NO_WRAP)
            val body = Base64.decode(payload.substring(sep + 1), Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(alias), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(body), Charsets.UTF_8)
        }.getOrElse {
            PjmLogger.w("KeystoreCipher", "解密失败 alias=" + alias, it)
            null
        }
    }

    private fun secretKey(alias: String): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec
                .Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                // 不要求用户认证：解密发生在后台服务里（导入、AI 调用），
                // 强行要求锁屏密码会让这些功能在无人值守时直接失败。
                .setUserAuthenticationRequired(false)
                .build(),
        )
        return generator.generateKey()
    }
}
