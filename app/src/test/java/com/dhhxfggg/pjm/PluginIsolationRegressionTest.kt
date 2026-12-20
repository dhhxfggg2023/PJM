package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.plugin.PjmPluginHost
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifest
import com.dhhxfggg.pjm.domain.plugin.PjmPluginSecureStore
import com.dhhxfggg.pjm.domain.plugin.PluginHttpBridge
import com.dhhxfggg.pjm.domain.plugin.PluginSecretBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 通用插件宿主的回归：
 * 1. 流式接收者按调用隔离（并发流不互相覆盖、先结束者不误清后者的 sink）；
 * 2. 私有安全存储的键带长度前缀，id 含点号时不串前缀、不撞键。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PluginIsolationRegressionTest {
    private fun manifest(id: String) =
        PjmPluginManifest(
            id = id,
            name = "Test",
            description = "test",
            version = "1",
            entryClass = "pjm.plugin.Entry",
            dexFiles = listOf("classes.dex"),
            allowHosts = listOf("api.example.com"),
            capabilities = listOf(PjmPluginManifest.CAPABILITY_AI_PROVIDER),
        )

    @Test
    fun concurrentStreamRegistrationsAreIsolated() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val host = PjmPluginHost(manifest("plugin.a"), PluginHttpBridge(), PjmPluginSecureStore(context))
        val first = mutableListOf<String>()
        val second = mutableListOf<String>()
        val reg1 = host.beginStream { first.add(it) }
        val reg2 = host.beginStream { second.add(it) }
        host.emit("event-1")
        assertEquals(listOf("event-1"), first)
        assertEquals(listOf("event-1"), second)
        // 先结束的调用只移除自己：后者的接收者必须还在
        host.endStream(reg1)
        host.emit("event-2")
        assertEquals("已结束的调用不能再收到增量", listOf("event-1"), first)
        assertEquals(listOf("event-1", "event-2"), second)
        host.endStream(reg2)
        assertEquals("{\"ok\":false}", host.emit("event-3"))
    }

    private class FakeBackend : PluginSecretBackend {
        override fun isAvailable(): Boolean = true

        override fun seal(
            alias: String,
            plain: String,
        ): String = alias + "|" + plain

        override fun open(
            alias: String,
            payload: String,
        ): String? = if (payload.startsWith(alias + "|")) payload.substringAfter("|") else null
    }

    @Test
    fun dottedPluginIdsDoNotCollideOrOverlapInSecureStore() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val store = PjmPluginSecureStore(context, FakeBackend())
        assertTrue(store.save("net.foo", "token", "outer-secret"))
        assertTrue(store.save("net.foo.bar", "token", "inner-secret"))
        // 卸载 net.foo 不能清掉 net.foo.bar 的登录态
        store.clear("net.foo")
        assertNull(store.load("net.foo", "token"))
        assertEquals("inner-secret", store.load("net.foo.bar", "token"))
        // ("a", "b.c") 与 ("a.b", "c") 必须是不同的存储键
        assertTrue(store.save("a", "b.c", "v1"))
        assertTrue(store.save("a.b", "c", "v2"))
        assertEquals("v1", store.load("a", "b.c"))
        assertEquals("v2", store.load("a.b", "c"))
        assertFalse(store.prefsKey("a", "b.c") == store.prefsKey("a.b", "c"))
    }
}
