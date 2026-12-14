package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.sandbox.SandboxCredentialStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 插件凭据槽的槽位隔离。
 *
 * JVM 里没有 AndroidKeyStore，所以**加密本身测不了**（那是设备测试的事）。
 * 这里钉住的是更容易出错、且不需要密钥库就能验证的契约：
 * 按主机分槽、主机名归一化、密钥库不可用时拒绝落盘。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SandboxCredentialTest {
    private val store: SandboxCredentialStore by lazy {
        SandboxCredentialStore(ApplicationProvider.getApplicationContext<Application>())
    }

    @Test
    fun differentHostsGetDifferentSlots() {
        assertTrue(store.prefsKeyOf("a.example") != store.prefsKeyOf("b.example"))
        assertTrue(store.aliasOf("a.example") != store.aliasOf("b.example"))
    }

    /** 同一主机的不同写法必须落到同一个槽，否则「配了却用不上」且没有报错。 */
    @Test
    fun hostNormalizationCollapsesEquivalentForms() {
        assertEquals("api.example.com", store.normalizeHost("API.Example.COM"))
        assertEquals("api.example.com", store.normalizeHost("  api.example.com  "))
        assertEquals("api.example.com", store.normalizeHost("api.example.com:443"))
        assertEquals("api.example.com", store.normalizeHost("API.example.com:8080"))
    }

    @Test
    fun ipv6HostKeepsBrackets() {
        assertEquals("[::1]", store.normalizeHost("[::1]:443"))
    }

    @Test
    fun blankHostIsRejected() {
        assertNull(store.normalizeHost(""))
        assertNull(store.normalizeHost("   "))
        assertFalse(store.save("", "secret"))
    }

    @Test
    fun emptySecretIsRejected() {
        assertFalse(store.save("api.example.com", ""))
    }

    /**
     * 密钥库不可用时必须拒绝保存，不能退回明文。
     *
     * Robolectric 没有 AndroidKeyStore，正好是「密钥库不可用」的真实环境；
     * 这条用例的价值是钉住「不保存」这个决定，而不是加密本身。
     */
    @Test
    fun saveFailsWhenKeystoreUnavailable() {
        val saved = store.save("api.example.com", "super-secret")
        assertFalse("密钥库不可用时不得保存", saved)
        assertFalse("不能留下任何痕迹", store.hasCredential("api.example.com"))
        assertNull("更不能以任何形式读回", store.reveal("api.example.com"))
    }

    @Test
    fun configuredHostsIsEmptyInitially() {
        assertTrue(store.configuredHosts().isEmpty())
    }
}
