package com.dhhxfggg.pjm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.plugin.PrivatePluginSourceStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 私有插件源持久化安全契约：
 * JVM（Robolectric）没有 AndroidKeyStore，此时必须拒绝落盘，更不能退化成明文。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrivatePluginSourceStoreTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun keystoreWorks(): Boolean =
        runCatching {
            java.security.KeyStore
                .getInstance("AndroidKeyStore")
                .apply { load(null) }
            true
        }.getOrDefault(false)

    @Test
    fun withoutKeystoreNoSourceOrTokenIsPersisted() {
        if (keystoreWorks()) return
        val store = PrivatePluginSourceStore(context, "pps_test_no_keystore")
        assertFalse(store.save("me", "private-plugins", "github_pat_secret"))
        assertTrue(store.sources().isEmpty())
        val raw = context.getSharedPreferences("pps_test_no_keystore", Context.MODE_PRIVATE).all
        assertFalse(raw.values.any { it is String && it.contains("github_pat_secret") })
    }

    @Test
    fun invalidRepoAndBlankTokenAreRejected() {
        val store = PrivatePluginSourceStore(context, "pps_test_validation")
        assertFalse(store.save("badformat", "", "token"))
        assertFalse(store.save("me", "plugins", "   "))
        assertTrue(store.sources().isEmpty())
    }

    @Test
    fun savedSourceRoundTripsMetadataWithoutToken() {
        if (!keystoreWorks()) return
        val store = PrivatePluginSourceStore(context, "pps_test_roundtrip")
        assertTrue(store.save("me", "private-plugins", "github_pat_secret", "my plugins"))
        val sources = store.sources()
        assertEquals(1, sources.size)
        assertEquals("me" to "private-plugins", sources[0].owner to sources[0].repo)
        assertEquals("my plugins", sources[0].label)
        val raw = context.getSharedPreferences("pps_test_roundtrip", Context.MODE_PRIVATE).all
        assertFalse(raw.values.any { it is String && it.contains("github_pat_secret") })
    }
}
