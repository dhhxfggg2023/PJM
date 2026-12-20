package com.dhhxfggg.pjm

import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.plugin.PjmPluginSecureStore
import com.dhhxfggg.pjm.domain.plugin.PluginSecretBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 插件私有 KV 的槽位隔离与「密钥库不可用不落明文」契约。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PjmPluginSecureStoreTest {
    /** 可逆但不安全的假后端：只用来验槽位隔离，绝不在生产启用 */
    private class FakeBackend : PluginSecretBackend {
        override fun isAvailable(): Boolean = true

        override fun seal(
            alias: String,
            plain: String,
        ): String = "sealed:$alias:$plain"

        override fun open(
            alias: String,
            payload: String,
        ): String? = payload.removePrefix("sealed:$alias:")
    }

    private class UnavailableBackend : PluginSecretBackend {
        override fun isAvailable(): Boolean = false

        override fun seal(
            alias: String,
            plain: String,
        ): String? = null

        override fun open(
            alias: String,
            payload: String,
        ): String? = null
    }

    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Before
    fun reset() {
        val store = PjmPluginSecureStore(context, FakeBackend())
        store.clear("plugin.a")
        store.clear("plugin.b")
    }

    @Test
    fun slotsUseDistinctPrefsKeysAndAliases() {
        val store = PjmPluginSecureStore(context, FakeBackend())
        assertNotEquals(store.prefsKey("plugin.a", "token"), store.prefsKey("plugin.b", "token"))
        assertNotEquals(store.aliasOf("plugin.a", "token"), store.aliasOf("plugin.b", "token"))
        assertTrue(store.prefsKey("plugin.a", "token").contains("plugin.a"))
    }

    @Test
    fun valuesDoNotLeakAcrossPlugins() {
        val store = PjmPluginSecureStore(context, FakeBackend())
        assertTrue(store.save("plugin.a", "token", "secret-a"))
        assertTrue(store.save("plugin.b", "token", "secret-b"))
        assertEquals("secret-a", store.load("plugin.a", "token"))
        assertEquals("secret-b", store.load("plugin.b", "token"))
        store.clear("plugin.a")
        assertEquals(null, store.load("plugin.a", "token"))
        assertEquals("secret-b", store.load("plugin.b", "token"))
    }

    @Test
    fun unavailableBackendRefusesWritingAnything() {
        val store = PjmPluginSecureStore(context, UnavailableBackend())
        assertFalse("密钥库不可用必须拒绝写入", store.save("plugin.a", "token", "TopSecretValue123"))
        assertFalse(store.contains("plugin.a", "token"))
        val raw =
            context
                .getSharedPreferences("pjm_plugin_secrets", android.content.Context.MODE_PRIVATE)
                .all
                .values
                .joinToString(" ")
        assertFalse("停用时不得落任何内容（含明文）", raw.contains("TopSecretValue123"))
    }

    @Test
    fun invalidIdentifiersAreIgnored() {
        val store = PjmPluginSecureStore(context, FakeBackend())
        assertFalse(store.save("../escape", "token", "x"))
        assertFalse(store.save("plugin.a", "", "x"))
        assertFalse(store.contains("../escape", "token"))
    }

    @Test
    fun credentialsSavedBeforeLengthPrefixAreMigratedOnRead() {
        val store = PjmPluginSecureStore(context, FakeBackend())
        val legacyKey = "plugin.plugin.a.token"
        val alias = store.aliasOf("plugin.a", "token")
        val prefs = context.getSharedPreferences("pjm_plugin_secrets", android.content.Context.MODE_PRIVATE)
        prefs.edit().putString(legacyKey, FakeBackend().seal(alias, "old-secret")).commit()

        assertEquals(
            "长度前缀引入前存的凭据必须还能读到",
            "old-secret",
            store.load("plugin.a", "token"),
        )
        assertFalse("迁移成功后旧键应被清掉", prefs.contains(legacyKey))
        assertTrue("迁移成功后数据应落在新键", prefs.contains(store.prefsKey("plugin.a", "token")))
    }
}
