package com.dhhxfggg.pjm

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dhhxfggg.pjm.domain.util.ArchivePasswordStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 解压密码记忆的真机测试：这里才有真正的 AndroidKeyStore。
 *
 * 覆盖 JVM 测不到的部分：AES-GCM 加解密往返、最近使用排序、去重、上限淘汰。
 */
@RunWith(AndroidJUnit4::class)
class ArchivePasswordDeviceTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun reset() {
        ArchivePasswordStore.clear(context)
        ArchivePasswordStore.setEnabled(context, true)
    }

    @Test
    fun keystoreIsAvailableOnDevice() {
        assertTrue("真机上必须有可用的 AndroidKeyStore", ArchivePasswordStore.isEnabled(context))
    }

    @Test
    fun rememberAndReadBack() {
        ArchivePasswordStore.remember(context, "secret123")
        assertEquals(listOf("secret123"), ArchivePasswordStore.candidates(context))
    }

    @Test
    fun passwordIsEncryptedAtRest() {
        ArchivePasswordStore.remember(context, "TopSecretValue123")
        val raw =
            context
                .getSharedPreferences("archive_password_store", Context.MODE_PRIVATE)
                .getString("payloads", "")
                .orEmpty()
        assertFalse("密码不得明文落盘", raw.contains("TopSecretValue123"))
        assertTrue("应当写入密文", raw.isNotEmpty())
    }

    @Test
    fun duplicateIsStoredOnce() {
        ArchivePasswordStore.remember(context, "dup")
        ArchivePasswordStore.remember(context, "dup")
        assertEquals(1, ArchivePasswordStore.size(context))
    }

    @Test
    fun mostRecentFirstAndTouchPromotes() {
        ArchivePasswordStore.remember(context, "older")
        Thread.sleep(5)
        ArchivePasswordStore.remember(context, "newer")
        assertEquals(listOf("newer", "older"), ArchivePasswordStore.candidates(context))
        ArchivePasswordStore.touch(context, "older")
        assertEquals(listOf("older", "newer"), ArchivePasswordStore.candidates(context))
    }

    @Test
    fun entriesCappedAtLimit() {
        repeat(ArchivePasswordStore.MAX_ENTRIES + 5) { ArchivePasswordStore.remember(context, "pwd$it") }
        assertEquals(ArchivePasswordStore.MAX_ENTRIES, ArchivePasswordStore.size(context))
    }

    @Test
    fun disablingKeepsRecords() {
        ArchivePasswordStore.remember(context, "secret123")
        ArchivePasswordStore.setEnabled(context, false)
        assertTrue(ArchivePasswordStore.candidates(context).isEmpty())
        assertEquals(1, ArchivePasswordStore.size(context))
        ArchivePasswordStore.setEnabled(context, true)
        assertEquals(listOf("secret123"), ArchivePasswordStore.candidates(context))
    }
}
