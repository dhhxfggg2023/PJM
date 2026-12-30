package com.dhhxfggg.pjm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.AiCredentialStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * API Key 按档案分槽的行为测试。
 *
 * ### 关于运行环境
 * JVM（Robolectric）里没有 AndroidKeyStore —— 实测 `KeyStore.getInstance("AndroidKeyStore")`
 * 抛 `KeyStoreException: AndroidKeyStore not found`。实现对此的规定是：**宁可不配，
 * 也不明文落盘**，此时整个功能停用。
 *
 * 所以这里验证的是三件**与密钥库无关**的事：
 *  1. 停用时不得写入任何明文；
 *  2. 槽位之间互不串扰（这一条不依赖密钥库也能验）；
 *  3. 清除一个槽位不影响另一个槽位。
 *
 * 真实加解密行为由真机测试覆盖（见 `AiCredentialDeviceTest`）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiCredentialStoreTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun keystoreWorks(): Boolean =
        runCatching {
            java.security.KeyStore
                .getInstance("AndroidKeyStore")
                .apply { load(null) }
            true
        }.getOrDefault(false)

    @Before
    fun reset() {
        AiCredentialStore.clearForProfile(context, "a")
        AiCredentialStore.clearForProfile(context, "b")
    }

    @Test
    fun withoutKeystoreStoreStaysDisabled() {
        if (keystoreWorks()) return // 真机环境走设备测试，这里只约束 JVM
        assertFalse(
            "没有硬件密钥库时必须停用，不能退化成明文存储",
            AiCredentialStore.saveForProfile(context, "a", "secret123"),
        )
        assertEquals("", AiCredentialStore.loadForProfile(context, "a"))
        assertFalse(AiCredentialStore.hasKeyForProfile(context, "a"))
    }

    @Test
    fun nothingIsWrittenToDiskWhenDisabled() {
        if (keystoreWorks()) return
        AiCredentialStore.saveForProfile(context, "a", "TopSecretValue123")
        val raw =
            context
                .getSharedPreferences("ai_credential_store", Context.MODE_PRIVATE)
                .getString("api_key.a", "")
                .orEmpty()
        assertFalse("停用时不得写入任何内容（含明文）", raw.contains("TopSecretValue123"))
        assertTrue("停用时该槽位应当为空", raw.isEmpty())
    }

    @Test
    fun slots_useDistinctStorageKeys() {
        // 槽位隔离是**必须被测**的契约：串了 Key 就等于把云服务的凭据
        // 发给本机模型，或者反过来。
        //
        // 这条在 JVM 里也能测 —— 断言的是**键名与别名**按档案分开，
        // 不依赖真的能不能存进去。
        val keyA = AiCredentialStore.prefsKeyOf("a")
        val keyB = AiCredentialStore.prefsKeyOf("b")
        assertTrue("两个档案不能共用一个键", keyA != keyB)
        assertTrue("键名要带上档案 id", keyA.contains("a") && keyB.contains("b"))

        val aliasA = AiCredentialStore.aliasOf("a")
        val aliasB = AiCredentialStore.aliasOf("b")
        assertTrue("两个档案不能共用一个密钥库别名", aliasA != aliasB)
        assertTrue("别名要带上档案 id", aliasA.contains("a") && aliasB.contains("b"))
    }

    @Test
    fun slots_areIndependent() {
        // 真机（有 AndroidKeyStore）上才能验的：存进去再读出来，互不干扰。
        if (!keystoreWorks()) return
        AiCredentialStore.saveForProfile(context, "a", "key-a")
        AiCredentialStore.saveForProfile(context, "b", "key-b")
        assertEquals("key-a", AiCredentialStore.loadForProfile(context, "a"))
        assertEquals("key-b", AiCredentialStore.loadForProfile(context, "b"))
    }

    @Test
    fun clear_oneSlotDoesNotTouchAnother() {
        if (!keystoreWorks()) return
        AiCredentialStore.saveForProfile(context, "a", "key-a")
        AiCredentialStore.saveForProfile(context, "b", "key-b")
        AiCredentialStore.clearForProfile(context, "a")
        assertEquals("", AiCredentialStore.loadForProfile(context, "a"))
        assertEquals("key-b", AiCredentialStore.loadForProfile(context, "b"))
    }

    @Test
    fun clear_isIdempotent() {
        AiCredentialStore.clearForProfile(context, "a")
        AiCredentialStore.clearForProfile(context, "a")
        assertFalse(AiCredentialStore.hasKeyForProfile(context, "a"))
    }

    @Test
    fun save_writesNonEmptyCiphertext_whenKeystoreAvailable() {
        if (!keystoreWorks()) return
        val key = AiCredentialStore.prefsKeyOf("a")
        assertTrue(AiCredentialStore.saveForProfile(context, "a", "original-key"))
        val raw = context.getSharedPreferences("ai_credential_store", Context.MODE_PRIVATE).getString(key, "")
        assertTrue("密文不得为空串（seal 失败绝不能静默清空槽位）", !raw.isNullOrEmpty())
        assertEquals("original-key", AiCredentialStore.loadForProfile(context, "a"))
    }

    @Test
    fun emptyKeyMeansNoKey() {
        // 空字符串表示「不使用 Key」（本机 Ollama）——
        // 不能当成「配了但 Key 是空的」。
        AiCredentialStore.saveForProfile(context, "a", "   ")
        assertFalse(AiCredentialStore.hasKeyForProfile(context, "a"))
    }
}
