package com.dhhxfggg.pjm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.ArchivePasswordStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 解压密码记忆的行为测试。
 *
 * ### 关于运行环境
 * JVM（Robolectric）里没有 AndroidKeyStore —— 实测 `KeyStore.getInstance("AndroidKeyStore")`
 * 抛 `KeyStoreException: AndroidKeyStore not found`。实现对此的规定是：**宁可不记，
 * 也不明文落盘**，此时整个功能停用。因此这里验证的是「停用契约」本身：
 * 不写入、不返回、也不留下明文痕迹。
 *
 * 真实加密/解密/排序行为由真机测试 `ArchivePasswordDeviceTest` 覆盖。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArchivePasswordStoreTest {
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
        ArchivePasswordStore.clear(context)
        ArchivePasswordStore.setEnabled(context, true)
    }

    @Test
    fun withoutKeystoreStoreStaysDisabled() {
        if (keystoreWorks()) return // 真机环境走设备测试，这里只约束 JVM
        assertFalse(
            "没有硬件密钥库时必须停用，不能退化成明文存储",
            ArchivePasswordStore.isEnabled(context),
        )
        ArchivePasswordStore.remember(context, "secret123")
        assertTrue(ArchivePasswordStore.candidates(context).isEmpty())
        assertEquals(0, ArchivePasswordStore.size(context))
    }

    @Test
    fun nothingIsWrittenToDiskWhenDisabled() {
        if (keystoreWorks()) return
        ArchivePasswordStore.remember(context, "TopSecretValue123")
        val raw =
            context
                .getSharedPreferences("archive_password_store", Context.MODE_PRIVATE)
                .getString("payloads", "")
                .orEmpty()
        assertFalse("停用时不得写入任何内容（含明文）", raw.contains("TopSecretValue123"))
        assertTrue("停用时 payloads 应当为空", raw.isEmpty())
    }

    @Test
    fun clearIsIdempotent() {
        ArchivePasswordStore.clear(context)
        ArchivePasswordStore.clear(context)
        assertEquals(0, ArchivePasswordStore.size(context))
    }
}
