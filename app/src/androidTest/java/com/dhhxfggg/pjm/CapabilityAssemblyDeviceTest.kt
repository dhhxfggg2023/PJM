package com.dhhxfggg.pjm

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 能力装配的设备测试。
 *
 * ### 为什么这条必须是设备测试
 * 单测用的是手写的假包，绕过了 Hilt。真正会坏的地方在装配：
 * 某个包忘了 `@Binds`、构造依赖解析不到、`@IntoSet` 漏了注解 ——
 * 这些在单测里全都看不见，只会在真机上表现为「AI 没有那个工具」。
 *
 * 所以这里不注入 Hilt 测试替身，而是走**真实的应用入口**
 * （[MainApplication.MainAppEntryPoint]），验证用户实际拿到的能力清单。
 */
@RunWith(AndroidJUnit4::class)
class CapabilityAssemblyDeviceTest {
    private fun entry(context: android.content.Context): MainApplication.MainAppEntryPoint = EntryPointAccessors.fromApplication(context, MainApplication.MainAppEntryPoint::class.java)

    @Test
    fun bootstrap_registersEveryProductionTool() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val e = entry(context)
        e.capabilityBootstrap().install()

        val registry = e.aiToolRegistry()
        val names = registry.all().map { it.name }.toSet()

        // 生产环境的全部能力。少一个都说明某个包的装配断了。
        val expected =
            setOf(
                "list_cabinet",
                "read_cabinet_file",
                "view_cabinet_image",
                "pick_random_image",
                "rename_cabinet_file",
                "delete_cabinet_file",
                "read_app_log",
                "get_settings",
                "update_setting",
                "web_search",
                "read_web_page",
            )
        assertEquals("能力清单不完整", expected, names)

        // 每个包都要有主，否则「整包卸载」没有落点
        assertEquals(
            setOf("cabinet", "diagnostics", "settings", "web"),
            registry.packIds().toSet(),
        )
    }

    @Test
    fun bootstrap_isIdempotent_acrossRepeatedInstall() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val e = entry(context)

        // 进程重建会再跑一遍装配：重复执行不能让能力翻倍
        e.capabilityBootstrap().install()
        val first = e.aiToolRegistry().all().size
        e.capabilityBootstrap().install()
        assertEquals(first, e.aiToolRegistry().all().size)
    }

    @Test
    fun unregisterRemovesWholePack_atRuntime() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val e = entry(context)
        e.capabilityBootstrap().install()

        val registry = e.aiToolRegistry()
        // 卸掉联网包：它的两个能力必须一起消失，别的包不能受影响
        registry.unregister("web")

        assertFalse(registry.packIds().contains("web"))
        assertNull(registry.byName("web_search"))
        assertNull(registry.byName("read_web_page"))
        // 内核能力必须还在 —— 卸插件不能把资源柜一起卸掉
        assertNotNull(registry.byName("list_cabinet"))
    }
}
