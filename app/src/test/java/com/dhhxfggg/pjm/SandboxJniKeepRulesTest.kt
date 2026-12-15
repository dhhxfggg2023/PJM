package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * QuickJS 两组 JNI 入口的 R8 契约守卫。
 *
 * native 方法靠固定符号查找；反射调用的 request 靠固定 GetMethodID 描述符查找。
 * 这些名字在 Kotlin 代码里看不出依赖，一旦被混淆/裁剪，release 版才会炸。
 */
class SandboxJniKeepRulesTest {
    private val rules: String by lazy {
        val file = File("proguard-rules.pro")
        assertTrue("找不到被守卫的源文件：${file.absolutePath}", file.isFile)
        file.readText(Charsets.UTF_8)
    }

    @Test
    fun nativeMethodsAreKeptWithDescriptors() {
        assertTrue(
            "QuickJsEngine 的三个 native 方法必须连同描述符一起保住",
            rules.contains("-keepclasseswithmembernames,includedescriptorclasses class com.dhhxfggg.pjm.domain.sandbox.QuickJsEngine {") &&
                rules.contains("native <methods>;"),
        )
    }

    @Test
    fun hostHttpRequestAndClassNameAreKept() {
        assertTrue(
            "HostHttpBridge 类名必须保留，否则 GetObjectClass/reflection 不再稳定",
            rules.contains("-keep class com.dhhxfggg.pjm.domain.sandbox.HostHttpBridge {") ||
                rules.contains("-keep,includedescriptorclasses class com.dhhxfggg.pjm.domain.sandbox.HostHttpBridge {"),
        )
        assertTrue(
            "request 的四 String 描述符必须原样保留",
            rules.contains("public java.lang.String request(java.lang.String, java.lang.String, java.lang.String, java.lang.String);"),
        )
    }

    @Test
    fun sourceKeepsAlsoAnnotateTheReflectionEntryPoint() {
        val source = File("src/main/java/com/dhhxfggg/pjm/domain/sandbox/QuickJsEngine.kt").readText(Charsets.UTF_8)
        assertTrue("@Keep 注解与 ProGuard 规则互为补充", source.contains("@Keep"))
        assertTrue("request 本身必须带 @Keep", Regex("@Keep\\s+@Suppress[^\\n]*\\n\\s+fun request\\(").containsMatchIn(source))
    }
}
