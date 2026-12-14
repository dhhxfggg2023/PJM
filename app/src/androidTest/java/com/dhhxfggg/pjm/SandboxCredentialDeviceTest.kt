package com.dhhxfggg.pjm

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dhhxfggg.pjm.domain.sandbox.SandboxCredentialStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 凭据槽的设备侧门禁：真机上有 AndroidKeyStore，加密才真正跑起来。
 *
 * JVM 里密钥库不可用，只能测「拒绝落盘」；这里测的是另一半 ——
 * 加密确实发生了（落盘值里不含明文）、解密能取回、槽位互不串。
 */
@RunWith(AndroidJUnit4::class)
class SandboxCredentialDeviceTest {
    private val host = "cred-test.example.com"
    private lateinit var store: SandboxCredentialStore

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        store = SandboxCredentialStore(context)
        store.clear(host)
        store.clear("other.example.com")
    }

    @After
    fun tearDown() {
        store.clear(host)
        store.clear("other.example.com")
    }

    @Test
    fun saveAndRevealRoundTrip() {
        val secret = "token-abc-123"
        assertTrue("保存必须成功", store.save(host, secret))
        assertTrue(store.hasCredential(host))
        assertEquals(secret, store.reveal(host))
    }

    /** 落盘值里不能出现明文 —— 这是「加密」这个说法的最低标准。 */
    @Test
    fun storedValueDoesNotContainPlaintext() {
        val secret = "UNIQUE-PLAINTEXT-MARKER-9f3a"
        assertTrue(store.save(host, secret))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("sandbox_credentials", 0)
        val raw = prefs.all.values.joinToString("|")
        assertFalse("落盘值不得含明文，实际：" + raw, raw.contains(secret))
    }

    @Test
    fun hostsDoNotShareCredentials() {
        store.save(host, "secret-a")
        assertNull("另一个主机不得取到凭据", store.reveal("other.example.com"))
    }

    @Test
    fun clearRemovesCredential() {
        store.save(host, "secret-a")
        store.clear(host)
        assertFalse(store.hasCredential(host))
        assertNull(store.reveal(host))
    }

    /** 带端口/大小写的写法必须落到同一个槽。 */
    @Test
    fun hostFormsCollapseToOneSlot() {
        store.save("API.Example.com:443", "secret-b")
        assertEquals("secret-b", store.reveal("api.example.com"))
        store.clear("api.example.com")
    }
}
