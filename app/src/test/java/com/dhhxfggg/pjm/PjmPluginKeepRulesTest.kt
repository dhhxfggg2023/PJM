package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 动态插件二进制边界的 R8 契约守卫。
 *
 * 插件 DEX 按源码类名实现接口、反射调用入口；release 一旦把这些名字改掉，
 * 只有真机 release 版才会炸。这里把规则与 @Keep 注解同时钉住。
 */
class PjmPluginKeepRulesTest {
    private val rules: String by lazy {
        val file = File("proguard-rules.pro")
        assertTrue(file.isFile)
        file.readText(Charsets.UTF_8)
    }

    @Test
    fun boundaryInterfacesAndHostImplementationAreKept() {
        listOf(
            "PjmPluginEntry",
            "PjmPlugin",
            "PjmPluginContext",
            "PjmStreamSink",
            "PjmPluginHost",
            "PjmPluginLoader",
            "PjmPluginProtocol",
        ).forEach { name ->
            assertTrue(
                "$name 必须出现在 keep 规则中",
                rules.contains("-keep class com.dhhxfggg.pjm.domain.plugin.$name {") ||
                    rules.contains("-keep interface com.dhhxfggg.pjm.domain.plugin.$name {"),
            )
        }
    }

    @Test
    fun stableApiIsAnnotatedWithKeep() {
        val source = File("src/main/java/com/dhhxfggg/pjm/domain/plugin/PjmPluginApi.kt").readText(Charsets.UTF_8)
        listOf("interface PjmPlugin", "interface PjmPluginEntry", "interface PjmPluginContext", "interface PjmStreamSink")
            .forEach { needle ->
                val marker = source.indexOf(needle)
                assertTrue("$needle 不存在", marker >= 0)
                assertTrue("$needle 上方必须有 @Keep", source.lastIndexOf("@Keep", marker) >= 0)
            }
    }
}
