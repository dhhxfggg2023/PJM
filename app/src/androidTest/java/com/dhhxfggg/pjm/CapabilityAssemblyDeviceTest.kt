package com.dhhxfggg.pjm

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.isSessionGrantable
import dagger.hilt.android.EntryPointAccessors
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
                "get_plugin_spec",
                "list_plugins",
                "install_plugin",
                "run_plugin",
                "list_app_actions",
                "get_app_action",
                "run_app_action",
                "list_cabinet",
                "read_cabinet_file",
                "view_cabinet_image",
                "pick_random_image",
                "rename_cabinet_file",
                "delete_cabinet_file",
                "get_media_info",
                "get_book_summary",
                "send_file_to_user",
                "find_duplicates",
                "delete_duplicates",
                "read_app_log",
                "get_settings",
                "update_setting",
                "web_search",
                "read_web_page",
                "download_url",
            )
        assertEquals("能力清单不完整", expected, names)

        // 每个包都要有主，否则「整包卸载」没有落点
        assertEquals(
            setOf("app_control", "cabinet", "diagnostics", "plugin_authoring", "plugin_run", "settings", "web"),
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

    /**
     * 结构性契约：每个会向外发数据的工具都必须声明 outboundPayload。
     *
     * 出站审查（ChatService.outboundLeakReason）只检查工具声明的载荷。
     * outboundPayload 默认是 null —— 新增一个联网工具忘了声明，
     * 审查就静默失效，用户文件正文照样能被拼进检索词带出去，而没有任何报错。
     *
     * 这条测试枚举**真实装配的全部工具**：只要有一件外发类工具声明不出来，就红。
     * 它守的不是某个工具的行为，而是「这个边界对所有工具都生效」这件事本身。
     */
    @Test
    fun everyOutboundToolDeclaresItsPayload() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val e = entry(context)
        e.capabilityBootstrap().install()

        val outboundClasses =
            setOf(AiActionClass.SEARCH, AiActionClass.DOWNLOAD, AiActionClass.SEND_OUT)
        val probe = "https://probe.example/x"
        // 候选参数名覆盖现存外发工具；新增工具用了别的名字时，这里要跟着补 ——
        // 那正是我们想要的：加外发工具时必须想一遍它的载荷是什么。
        val candidateKeys = listOf("query", "url", "content", "text", "body", "input")

        e.aiToolRegistry().all().filter { it.actionClass in outboundClasses }.forEach { tool ->
            val declared =
                candidateKeys.any { key ->
                    runCatching { tool.outboundPayload(mapOf(key to JsonPrimitive(probe))) }.getOrNull()?.isNotBlank() == true
                }
            assertTrue(
                "外发类工具 " + tool.name + " 没有声明 outboundPayload，出站审查看不见它的载荷",
                declared,
            )
        }
    }

    /**
     * 生产工具级守卫：危险类别的工具绝不能被「本会话不再询问」记住。
     *
     * ActionClassBoundaryTest 钉的是策略映射（DELETE 等类别不可记住），
     * 这条钉的是**实际装配出来的工具**：某个工具如果被人改成声称自己
     * 属于可记住类别，或将来某条链路绕过 isSessionGrantable，这里会红。
     */
    @Test
    fun noDangerousProductionToolIsSessionGrantable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val e = entry(context)
        e.capabilityBootstrap().install()

        val dangerous =
            setOf(
                AiActionClass.SEND_OUT,
                AiActionClass.WRITE_CONTENT,
                AiActionClass.DOWNLOAD,
                AiActionClass.DELETE,
                AiActionClass.SETTINGS,
                AiActionClass.SYSTEM,
            )
        e.aiToolRegistry().all().filter { it.actionClass in dangerous }.forEach { tool ->
            assertFalse(
                "危险工具 " + tool.name + " 不能「本会话不再询问」",
                tool.actionClass.isSessionGrantable,
            )
        }
    }
}
