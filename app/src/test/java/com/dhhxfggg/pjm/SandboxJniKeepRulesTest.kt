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

    @Test
    fun hostCapabilityCallAndClassNameAreKept() {
        assertTrue(
            "HostCapabilityBridge 类名必须保留，GetObjectClass/GetMethodID 才稳定",
            rules.contains("-keep,includedescriptorclasses class com.dhhxfggg.pjm.domain.sandbox.HostCapabilityBridge {"),
        )
        assertTrue(
            "call 的两 String 描述符必须原样保留（M4 单点转发）",
            rules.contains("public java.lang.String call(java.lang.String, java.lang.String);"),
        )
        val cpp = File("src/main/cpp/quickjs_bridge.cpp").readText(Charsets.UTF_8)
        assertTrue("native 侧必须安装唯一通用入口 __call（不能按 API 各写一个 JNI 函数）", cpp.contains("\"__call\""))
        assertTrue("native 侧必须按固定描述符查 call", cpp.contains("\"(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;\""))
        assertTrue("native 必须暴露 pjm.hostApiVersion", cpp.contains("\"hostApiVersion\""))
        val bridge = File("src/main/java/com/dhhxfggg/pjm/domain/sandbox/HostCapabilityBridge.kt").readText(Charsets.UTF_8)
        assertTrue("call 本身必须带 @Keep", Regex("@Keep\\s+@Suppress[^\\n]*\\n\\s+fun call\\(").containsMatchIn(bridge))
    }

    /**
     * 动态代码生成硬封堵源码契约（无需设备，在每次 gate4 单测里守护）。
     *
     * 历史教训：b98f0cc 把 Function.prototype.constructor 改成 undefined，但没跑设备测试，
     * 而旧断言 (function(){}).constructor === Function 因全局 Function 也是 undefined 而恒真，
     * 造成设备门禁假失败。这里把三层防护钉在 C++ 源码上，并禁止测试里再写这种恒真比较。
     */
    @Test
    fun nativeSandboxBlocksDynamicCodeGeneration() {
        val qjsSource = File("src/main/cpp/quickjs/quickjs.c").readText(Charsets.UTF_8)
        val ctorStart = qjsSource.indexOf("static JSValue js_function_constructor(")
        assertTrue("quickjs.c 中应存在 js_function_constructor", ctorStart >= 0)
        val ctorHead = qjsSource.substring(ctorStart, minOf(qjsSource.length, ctorStart + 600))
        assertTrue(
            "js_function_constructor 必须在任何字符串编译逻辑之前无条件抛 TypeError",
            ctorHead.contains("return JS_ThrowTypeError(ctx, \"dynamic code generation is disabled\");") &&
                ctorHead.indexOf("return JS_ThrowTypeError") < ctorHead.indexOf("string_buffer_init"),
        )

        val bridgeSource = File("src/main/cpp/quickjs_bridge.cpp").readText(Charsets.UTF_8)
        assertTrue("bridge 必须隐藏全局 eval", bridgeSource.contains("\"eval\", JS_UNDEFINED"))
        assertTrue("bridge 必须隐藏全局 Function", bridgeSource.contains("\"Function\", JS_UNDEFINED"))
        assertTrue(
            "bridge 必须把所有函数/生成器原型的 constructor 锁死为不可写 undefined",
            bridgeSource.contains("Object.defineProperty(p, 'constructor', { value: undefined, writable: false, configurable: false })") &&
                bridgeSource.contains("Object.getPrototypeOf(function*(){})"),
        )

        val deviceTest = File("src/androidTest/java/com/dhhxfggg/pjm/QuickJsSandboxDeviceTest.kt").readText(Charsets.UTF_8)
        val codeLines =
            deviceTest
                .lineSequence()
                .map { it.trim() }
                .filter { !it.startsWith("//") && !it.startsWith("*") && !it.startsWith("/*") }
                .toList()
        assertTrue(
            "设备测试代码不得使用 .constructor === Function（两者均为 undefined 会恒真误报）",
            codeLines.none { it.contains(".constructor === Function") },
        )
    }
}
