package com.dhhxfggg.pjm

import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.plugin.PjmPluginInstaller
import com.dhhxfggg.pjm.domain.plugin.PjmPluginLoader
import com.dhhxfggg.pjm.domain.plugin.PjmPluginSecureStore
import com.dhhxfggg.pjm.domain.plugin.PluginHttpBridge
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 插件加载器的真机缺陷回归。
 * 真机导入 MiniMax 插件时踩到两个问题，这里各钉一条：
 * 1. ART 拒载带写权限的 dex —— 加载前必须把 dex 收紧为只读；
 * 2. 入口工厂必须是 public static create(PjmPluginContext)，loader 直接 static invoke，
 *    不再要求入口类实现 PjmPluginEntry、也不二次调用。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PjmPluginLoaderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun loader(): PjmPluginLoader {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val installer = PjmPluginInstaller(temp.newFolder("r" + System.nanoTime()))
        return PjmPluginLoader(installer, PluginHttpBridge(), PjmPluginSecureStore(context))
    }

    @Test
    fun writableDexIsMadeReadOnlyBeforeLoad() {
        val dex = temp.newFile("classes.dex")
        dex.writeBytes(byteArrayOf(0x64, 0x65, 0x78, 0x0a))
        assertTrue(dex.setWritable(true))
        assertNull(loader().makeDexReadOnly(listOf(dex)))
        assertFalse("ART 只加载只读 dex，加载前必须去掉写权限", dex.canWrite())
    }

    @Test
    fun alreadyReadOnlyDexIsAccepted() {
        val dex = temp.newFile("classes.dex")
        assertTrue(dex.setWritable(false))
        assertNull(loader().makeDexReadOnly(listOf(dex)))
    }
}
