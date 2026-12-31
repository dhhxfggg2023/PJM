package com.dhhxfggg.pjm.di

import android.content.Context
import android.content.SharedPreferences
import com.dhhxfggg.pjm.domain.agent.host.HostKvFactory
import com.dhhxfggg.pjm.domain.agent.host.HostKvStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `pjm.kv.*` 的落盘实现：每个插件一个 `sandbox_plugin_kv_<id>` SharedPreferences。
 *
 * 单键 256KB、全插件总容量 1MB 的硬上限在 [HostKvStore] 里；越界写入返回 false，
 * 由总线转成 JS 可读的失败而不是悄悄丢弃。
 */
@Singleton
class AndroidHostKvFactory
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : HostKvFactory {
        override fun forPlugin(pluginId: String): HostKvStore = SharedPrefsHostKv(prefsFor(pluginId))

        internal fun prefsFor(pluginId: String): SharedPreferences = context.applicationContext.getSharedPreferences(PREFS_PREFIX + pluginId, Context.MODE_PRIVATE)

        companion object {
            const val PREFS_PREFIX = "sandbox_plugin_kv_"
        }
    }

/** SharedPreferences 上的受额度约束 KV；每次写入前整表重算容量，不依赖外部记账。 */
internal class SharedPrefsHostKv(
    private val prefs: SharedPreferences,
) : HostKvStore {
    override fun get(key: String): String? = prefs.getString(key, null)

    override fun set(
        key: String,
        value: String,
    ): Boolean {
        if (key.length > HostKvStore.MAX_KEY_CHARS) return false
        val valueBytes = value.toByteArray(Charsets.UTF_8).size
        if (valueBytes > HostKvStore.MAX_VALUE_BYTES) return false
        var total = valueBytes.toLong()
        for ((existingKey, existingValue) in prefs.all) {
            if (existingKey == key) continue
            if (existingValue is String) total += existingValue.toByteArray(Charsets.UTF_8).size
        }
        if (total > HostKvStore.MAX_TOTAL_BYTES) return false
        return prefs.edit().putString(key, value).commit()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}
