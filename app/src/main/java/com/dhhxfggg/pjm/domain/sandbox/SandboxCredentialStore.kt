package com.dhhxfggg.pjm.domain.sandbox

import android.content.Context
import androidx.core.content.edit
import com.dhhxfggg.pjm.domain.util.KeystoreCipher

/**
 * 抓取器需要的凭据能力。
 *
 * 抽成接口只为一件事：让「占位符替换」这条安全规则能在 JVM 里被测，
 * 而不用依赖 AndroidKeyStore。生产实现是 [SandboxCredentialStore]。
 */
internal interface CredentialSource {
    /** 取某个主机的明文凭据；只有 [SandboxHttpFetcher] 该调这个 */
    fun reveal(host: String): String?
}

/**
 * 插件凭据槽：按主机保存，脚本与模型都拿不到明文。
 *
 * ### 为什么脚本拿不到明文
 * 「让 AI 自己写网盘解析器」的前提是它能带凭据发请求，但它**不该看见**凭据。
 * 所以凭据只在 [SandboxHttpFetcher] 注入请求头的那一瞬间出现在内存里：
 * 脚本传的是占位符，模型看到的是「已配置/未配置」。
 * 这样即使脚本被注入、日志被打出来、对话被导出，泄的也只是一个主机名。
 *
 * ### 为什么按 host 绑定
 * 一份凭据能发给哪个主机，必须是**存储时就定死**的事实。
 * 若按「插件 id」存，插件 A 的凭据就能被插件 B 发到 B 的服务器；
 * 按 host 存，脚本连错主机时凭据根本不会被附上。
 *
 * ### 密钥不可用时不落盘
 * 与解压密码一致：没有硬件密钥库就不保存，绝不退回明文。
 */
internal class SandboxCredentialStore(
    private val context: Context,
) : CredentialSource {
    private val prefs by lazy {
        context.applicationContext.getSharedPreferences(PREFS_FILE_NAME, Context.MODE_PRIVATE)
    }

    /** 某个主机是否已有凭据（给 UI 与模型看的只有这个布尔值） */
    fun hasCredential(host: String): Boolean = prefs.contains(prefsKeyOf(host))

    /**
     * 保存一个主机的凭据。
     *
     * @return false 表示密钥库不可用、**没有保存** —— 调用方必须把这个事实告诉用户，
     *   不能假装存好了。
     */
    fun save(
        host: String,
        secret: String,
    ): Boolean {
        val normalized = normalizeHost(host) ?: return false
        if (secret.isEmpty()) return false
        if (!KeystoreCipher.isAvailable()) return false
        val sealed = KeystoreCipher.seal(aliasOf(normalized), secret) ?: return false
        prefs.edit { putString(prefsKeyOf(normalized), sealed) }
        return true
    }

    /**
     * 取出某个主机的明文凭据。
     *
     * **只有 [SandboxHttpFetcher] 该调这个**：它把结果直接放进请求头，
     * 不返回给脚本、不写日志。其它调用方拿到明文就等于破坏了这条边界。
     */
    override fun reveal(host: String): String? {
        val normalized = normalizeHost(host) ?: return null
        val stored = prefs.getString(prefsKeyOf(normalized), null) ?: return null
        return KeystoreCipher.open(aliasOf(normalized), stored)
    }

    fun clear(host: String) {
        val normalized = normalizeHost(host) ?: return
        prefs.edit { remove(prefsKeyOf(normalized)) }
    }

    /** 已配置凭据的主机名；给设置页列清单用，不含任何密文或明文 */
    fun configuredHosts(): List<String> =
        prefs
            .all
            .keys
            .mapNotNull { key -> key.removePrefix(PREFIX).takeIf { key.startsWith(PREFIX) } }
            .sorted()

    // ---- 内部实现 ----

    /**
     * 主机名归一化：小写、去端口、去尾部绝对域名点，保留 IPv6 字面量。
     *
     * 插件清单与凭据槽必须使用同一个键：曾有两份实现，一份只去尾点、一份只去端口，
     * 结果带尾点/带端口的写法两边算出不同键，凭据静默不注入。这里是唯一权威实现。
     * `API.Example.com.:443` 与 `api.example.com` 必须是同一个槽，
     * 否则用户按带端口/带点的写法存了凭据，脚本按裸主机名去取，
     * 表现为「明明配了却用不上」，而且没有任何报错。
     */
    internal fun normalizeHost(host: String): String? = normalizeHostKey(host)

    internal fun prefsKeyOf(host: String): String = PREFIX + host

    /** 每个主机一把独立密钥：一处泄漏不影响其它主机 */
    internal fun aliasOf(host: String): String = ALIAS_PREFIX + host

    companion object {
        /**
         * 唯一的主机名归一化实现，插件清单与凭据槽共用。
         * 小写、去端口、去尾部绝对域名点，保留 IPv6 字面量；空串返回 null。
         */
        internal fun normalizeHostKey(host: String): String? {
            val trimmed = host.trim().lowercase()
            if (trimmed.isEmpty()) return null
            val withoutPort =
                when {
                    trimmed.startsWith("[") -> trimmed.substringBefore(']') + "]"
                    trimmed.count { it == ':' } == 1 -> trimmed.substringBefore(':')
                    else -> trimmed
                }
            return withoutPort.removeSuffix(".").takeIf { it.isNotEmpty() }
        }

        internal const val PREFS_FILE_NAME = "sandbox_credentials"
        private const val PREFIX = "cred."
        private const val ALIAS_PREFIX = "pjm_sandbox_cred_"
    }
}
