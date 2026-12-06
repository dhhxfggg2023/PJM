package com.dhhxfggg.pjm.domain.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import com.dhhxfggg.pjm.domain.util.PjmLogger
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AI 服务的 API Key 存储。
 *
 * ### 为什么聊天记录明文、Key 加密
 * 两者性质不同：聊天记录是随手留的对话，不是资产 —— 加密的代价是换机/清数据后
 * 历史直接解不开；而 API Key 是**第三方账号凭据**，泄露等于让别人花你的额度。
 *
 * ### 为什么密钥库不可用时的态度是「宁可不配」
 * 密钥库不可用（极老设备/异常 ROM）时 [isAvailable] 为 false，凭据功能停用。
 * 本地 Ollama 场景 key 本来就允许为空，所以这不影响「不填 key 也能用」。
 *
 * ### 为什么 Key **按档案**分开存
 * 每个提供方档案（DeepSeek / 智谱 / 本机模型……）各存各的 Key：
 * 切换服务不会串 Key，删掉一份档案也能精确删掉它的 Key。
 * 一份 Key 存一个槽位，槽位用档案 id 命名。
 *
 * 范式参照 ArchivePasswordStore，但语义更严：那里是「记住解压密码」
 *（增强项，坏了不影响功能），这里是「账号凭据」。
 */
object AiCredentialStore {
    private const val TAG = "AiCredentialStore"
    private const val PREFS = "ai_credential_store"

    private const val KEYSTORE = "AndroidKeyStore"

    /**
     * 密钥库别名的前缀。
     *
     * ### 为什么前缀**不能改**
     * 别名是密钥库里的钥匙标签 —— 改了别名，旧的密文就再也解不开了
     * （用户会莫名其妙地发现自己的 Key 失效）。
     * 这个前缀在功能引入时定下，之后**只增不改**。
     */
    private const val KEY_ALIAS_PREFIX = "pjm_ai_api_key"

    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128

    /** 密钥库是否可用；不可用时凭据功能停用（见类注释） */
    val isAvailable: Boolean by lazy {
        runCatching {
            KeyStore.getInstance(KEYSTORE).apply { load(null) }
            true
        }.getOrElse {
            PjmLogger.w(TAG, "密钥库不可用，AI 凭据功能已停用（不会明文存储）", it)
            false
        }
    }

    /**
     * 保存某个档案的 Key。
     *
     * 空字符串表示「不使用 Key」—— 本地 Ollama 官方明说会忽略 key，
     * 这时就不该判成「不可用」，而是照常发请求、只是不带 Authorization 头。
     *
     * @param profileId 档案 id
     */
    fun saveForProfile(
        context: Context,
        profileId: String,
        apiKey: String,
    ): Boolean {
        if (!isAvailable) return false
        return runCatching {
            val trimmed = apiKey.trim()
            if (trimmed.isEmpty()) {
                prefs(context).edit { remove(prefsKeyOf(profileId)) }
            } else {
                prefs(context).edit { putString(prefsKeyOf(profileId), encrypt(profileId, trimmed)) }
            }
            true
        }.getOrElse {
            PjmLogger.w(TAG, "保存 API Key 失败", it)
            false
        }
    }

    /** 读取某个档案的 Key；未保存或解密失败时返回空串（= 不用 key） */
    fun loadForProfile(
        context: Context,
        profileId: String,
    ): String {
        if (!isAvailable) return ""
        val raw = prefs(context).getString(prefsKeyOf(profileId), null) ?: return ""
        return decrypt(profileId, raw).orEmpty()
    }

    /** 某个档案是否已保存 Key */
    fun hasKeyForProfile(
        context: Context,
        profileId: String,
    ): Boolean = loadForProfile(context, profileId).isNotEmpty()

    /** 清除某个档案的 Key */
    fun clearForProfile(
        context: Context,
        profileId: String,
    ) {
        prefs(context).edit { remove(prefsKeyOf(profileId)) }
    }

    // ---- 内部实现 ----

    /**
     * 档案 id → SharedPreferences 的键名。
     *
     * 内部可见：槽位隔离是**必须被测**的契约（串了 Key 就等于把云服务的
     * 凭据发给本机模型），但 JVM 里没有 AndroidKeyStore、存不进东西，
     * 只能直接断言键名与别名确实按档案分开。
     */
    internal fun prefsKeyOf(profileId: String): String = "api_key.$profileId"

    /** 档案 id → 密钥库别名 */
    internal fun aliasOf(profileId: String): String = "$KEY_ALIAS_PREFIX.$profileId"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun secretKey(profileId: String): SecretKey {
        val alias = aliasOf(profileId)
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec
                .Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                // 不要求用户认证：AI 调用发生在后台，强行要求锁屏密码会让聊天直接不可用
                .setUserAuthenticationRequired(false)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encrypt(
        profileId: String,
        plain: String,
    ): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey(profileId))
        val iv = cipher.iv
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        // iv 长度随实现变化，把它拼在前面，解密时按前缀切开
        return Base64.encodeToString(iv, Base64.NO_WRAP) + "." + Base64.encodeToString(body, Base64.NO_WRAP)
    }

    private fun decrypt(
        profileId: String,
        payload: String,
    ): String? =
        runCatching {
            val sep = payload.indexOf('.')
            if (sep <= 0) return null
            val iv = Base64.decode(payload.substring(0, sep), Base64.NO_WRAP)
            val body = Base64.decode(payload.substring(sep + 1), Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(profileId), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(body), Charsets.UTF_8)
        }.getOrElse {
            // 密钥被清除（用户清除应用数据、换机恢复备份）时解不开，按「没有 Key」处理，
            // 而不是抛给调用方：凭据坏了不该让整个 AI 功能崩掉。
            PjmLogger.w(TAG, "解密 API Key 失败，按未配置处理", it)
            null
        }
}
