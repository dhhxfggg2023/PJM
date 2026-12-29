package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.plugin.PluginIsolationPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S23：隔离进程只能在 Android 8.0+ 用 InMemoryDexClassLoader 装载主进程传入的 DEX；
 * 更低版本没有内存 DEX 装载器、单元测试环境没有真实 Binder 服务，都走主进程直载回退。
 */
class PluginIsolationPolicyTest {
    @Test
    fun isolatedProcessRequiresApi26AndRealDevice() {
        assertFalse(PluginIsolationPolicy.shouldUseIsolatedProcess(sdkInt = 24, robolectric = false))
        assertFalse(PluginIsolationPolicy.shouldUseIsolatedProcess(sdkInt = 25, robolectric = false))
        assertTrue(PluginIsolationPolicy.shouldUseIsolatedProcess(sdkInt = 26, robolectric = false))
        assertTrue(PluginIsolationPolicy.shouldUseIsolatedProcess(sdkInt = 34, robolectric = false))
        assertFalse(PluginIsolationPolicy.shouldUseIsolatedProcess(sdkInt = 34, robolectric = true))
    }

    @Test
    fun onlyNonIsolatedProcessRunsAppOnCreateInitialization() {
        assertTrue(PluginIsolationPolicy.isMainProcess(isolated = false))
        assertFalse("isolatedProcess=true 的 :plugin 进程不得执行 Hilt/数据库/插件扫描等主进程初始化", PluginIsolationPolicy.isMainProcess(isolated = true))
    }
}
