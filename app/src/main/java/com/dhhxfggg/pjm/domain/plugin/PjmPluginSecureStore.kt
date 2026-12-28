package com.dhhxfggg.pjm.domain.plugin

import android.content.Context
import androidx.core.content.edit
import com.dhhxfggg.pjm.domain.util.KeystoreCipher
import com.dhhxfggg.pjm.domain.util.PjmLogger
import java.security.MessageDigest

/**
 * 加解密后端：生产走 [KeystoreCipher]（AndroidKeyStore AES-GCM），测试可注入假实现验证槽位隔离。
 */
interface PluginSecretBackend {
    fun isAvailable(): Boolean

    fun seal(
        alias: String,
        plain: String,
    ): String?

    fun open(
        alias: String,
        payload: String,
    ): String?
}

private object KeystoreSecretBackend : PluginSecretBackend {
    override fun isAvailable(): Boolean = KeystoreCipher.isAvailable()

    override fun seal(
        alias: String,
        plain: String,
    ): String? = KeystoreCipher.seal(alias, plain)

    override fun open(
        alias: String,
        payload: String,
    ): String? = KeystoreCipher.open(alias, payload)
}

/**
 * 插件私有的可写安全存储。
 *
 * ### 与沙箱凭据槽的区别
 * 沙箱凭据按主机只读注入、脚本拿不到明文、也不能写回；这里插件需要**自己续期并写回**
 * token，所以读写都经过插件上下文，由宿主用 KeystoreCipher 加密后落盘。
 * 密钥库不可用时**拒绝写入**（返回 false），绝不退回明文。
 *
 * ### 槽位隔离
 * 每个插件 id 一段独立命名空间；密钥别名由 `插件 id + key` 派生，一个插件读不到另一个插件的值。
 */
class PjmPluginSecureStore(
    context: Context,
    private val backend: PluginSecretBackend = KeystoreSecretBackend,
) {
    private val prefs by lazy {
        context.applicationContext.getSharedPreferences(PREFS_FILE_NAME, Context.MODE_PRIVATE)
    }

    /** 读一个值；不存在、密钥库不可用或解不开都返回 null（按「没有存过」处理）。 */
    fun load(
        pluginId: String,
        key: String,
    ): String? {
        if (!isValidPluginId(pluginId) || !isValidKey(key)) return null
        val alias = aliasOf(pluginId, key)
        val stored = prefs.getString(prefsKey(pluginId, key), null)
        if (stored != null) return backend.open(alias, stored)
        // 长度前缀引入前存的凭据仍在旧键下，直接读会全部「消失」（用户表现为插件登录态丢失）。
        // 密钥别名从没变过，旧密文能用同一别名解开；解开后搬到新键并清掉旧键，完成无感迁移。
        val legacyKey = legacyPrefsKey(pluginId, key)
        val legacy = prefs.getString(legacyKey, null) ?: return null
        val plain = backend.open(alias, legacy) ?: return null
        prefs.edit {
            putString(prefsKey(pluginId, key), legacy)
            remove(legacyKey)
        }
        return plain
    }

    /** 写一个值；密钥库不可用时返回 false 且不落任何东西。 */
    fun save(
        pluginId: String,
        key: String,
        value: String,
    ): Boolean {
        if (!isValidPluginId(pluginId) || !isValidKey(key)) return false
        if (!backend.isAvailable()) {
            PjmLogger.w(TAG, "密钥库不可用，拒绝保存插件私有数据：$pluginId/$key")
            return false
        }
        val sealed = backend.seal(aliasOf(pluginId, key), value) ?: return false
        prefs.edit { putString(prefsKey(pluginId, key), sealed) }
        return true
    }

    /** 删除一个值 */
    fun remove(
        pluginId: String,
        key: String,
    ) {
        if (!isValidPluginId(pluginId) || !isValidKey(key)) return
        prefs.edit { remove(prefsKey(pluginId, key)) }
    }

    /** 某个插件是否存过某个键 */
    fun contains(
        pluginId: String,
        key: String,
    ): Boolean =
        isValidPluginId(pluginId) &&
            isValidKey(key) &&
            (prefs.contains(prefsKey(pluginId, key)) || prefs.contains(legacyPrefsKey(pluginId, key)))

    /** 清空一个插件的全部私有数据（卸载时调用） */
    fun clear(pluginId: String) {
        if (!isValidPluginId(pluginId)) return
        val prefix = prefsKeyPrefix(pluginId)
        val legacyPrefix = "plugin.$pluginId."
        val doomed = prefs.all.keys.filter { it.startsWith(prefix) || it.startsWith(legacyPrefix) }
        if (doomed.isEmpty()) return
        prefs.edit { doomed.forEach { remove(it) } }
    }

    /** 存储键：给测试与诊断用，不含明文 */
    internal fun prefsKey(
        pluginId: String,
        key: String,
    ): String = prefsKeyPrefix(pluginId) + key

    internal fun aliasOf(
        pluginId: String,
        key: String,
    ): String {
        val digest =
            MessageDigest
                .getInstance("SHA-256")
                .digest((pluginId + "\u0000" + key).toByteArray(Charsets.UTF_8))
        return ALIAS_PREFIX + digest.joinToString("") { "%02x".format(it) }.take(24)
    }

    /**
     * prefs 键前缀。
     *
     * 必须带长度前缀：插件 id 与 key 都允许点号，`plugin.net.foo.` 会同时匹配
     * `plugin.net.foo.bar.<key>` 的键（卸载 net.foo 清空 net.foo.bar 的登录态），
     * 而 `("a", "b.c")` 与 `("a.b", "c")` 会拼出同一个键、却用不同的密钥库别名。
     * 用「长度 + 原始串」后两种边界都不可歧义。
     */
    private fun prefsKeyPrefix(pluginId: String): String = "plugin.${pluginId.length}:$pluginId."

    /** 长度前缀引入前的旧键，仅用于把历史凭据迁移到 [prefsKey]。 */
    private fun legacyPrefsKey(
        pluginId: String,
        key: String,
    ): String = "plugin.$pluginId.$key"

    private fun isValidPluginId(pluginId: String): Boolean = PLUGIN_ID.matches(pluginId)

    private fun isValidKey(key: String): Boolean = key.isNotEmpty() && key.length <= MAX_KEY_CHARS && key.none { it == '\u0000' }

    companion object {
        private const val TAG = "PjmPluginSecureStore"
        internal const val PREFS_FILE_NAME = "pjm_plugin_secrets"
        private const val ALIAS_PREFIX = "pjm_plugin_cred_"
        const val MAX_KEY_CHARS = 128
        private val PLUGIN_ID = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")
    }
}
