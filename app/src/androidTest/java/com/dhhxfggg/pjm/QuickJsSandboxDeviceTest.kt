package com.dhhxfggg.pjm

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.domain.sandbox.HostHttpBridge
import com.dhhxfggg.pjm.domain.sandbox.QuickJsEngine
import com.dhhxfggg.pjm.domain.sandbox.SandboxHttpFetcher
import com.dhhxfggg.pjm.domain.sandbox.SandboxHttpPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * QuickJS 沙箱的设备侧门禁：**先证明关得住**。
 *
 * 这里刻意只测「能做什么」和「不能做什么」，不测任何宿主 API ——
 * 宿主 HTTP/凭据是后续版本的事，那些每一类都要单独证明。
 * 本文件的价值在于：如果哪天有人为了「方便」把 Eval intrinsic 装回来、
 * 或者删掉内存/中断限制，这里会红。
 */
@RunWith(AndroidJUnit4::class)
class QuickJsSandboxDeviceTest {
    @Test
    fun evaluatesPureComputation() {
        val result = QuickJsEngine.evaluate("1 + 2")
        assertEquals(QuickJsEngine.Result.Ok("3"), result)
    }

    @Test
    fun supportsStringsRegexAndJson() {
        val source =
            """
            var m = 'a=1&b=2'.match(/b=(\d+)/);
            JSON.stringify({v: m[1], u: '中'.length});
            """.trimIndent()
        val result = QuickJsEngine.evaluate(source)
        assertTrue("result=$result", result is QuickJsEngine.Result.Ok)
        assertEquals("{\"v\":\"2\",\"u\":1}", (result as QuickJsEngine.Result.Ok).value)
    }

    /** eval 与 Function 必须不存在：它们是任意代码执行的入口。 */
    @Test
    fun evalIsNotAvailable() {
        val result = QuickJsEngine.evaluate("typeof eval")
        assertEquals(QuickJsEngine.Result.Ok("undefined"), result)
    }

    @Test
    fun functionConstructorIsNotAvailable() {
        val result = QuickJsEngine.evaluate("typeof Function")
        assertEquals(QuickJsEngine.Result.Ok("undefined"), result)
    }

    /** 没有宿主对象：任何文件/进程/网络入口都应是 undefined。 */
    @Test
    fun noHostObjectsLeak() {
        val names = listOf("require", "process", "Deno", "os", "std", "fs", "fetch", "XMLHttpRequest", "WebSocket")
        names.forEach { name ->
            val result = QuickJsEngine.evaluate("typeof " + name)
            assertEquals("宿主对象泄漏：" + name, QuickJsEngine.Result.Ok("undefined"), result)
        }
    }

    /** 死循环必须被墙钟中断，而不是把应用卡死。 */
    @Test
    fun infiniteLoopIsInterrupted() {
        val started = System.currentTimeMillis()
        val result = QuickJsEngine.evaluate("while (true) {}", timeoutMs = 300)
        val elapsed = System.currentTimeMillis() - started
        assertTrue("result=$result", result is QuickJsEngine.Result.Failure)
        assertEquals(QuickJsEngine.Result.Kind.TIMEOUT, (result as QuickJsEngine.Result.Failure).kind)
        assertTrue("超时后必须很快返回，实际 " + elapsed + "ms", elapsed < 5000)
    }

    /** 内存上限必须生效：无限分配要报错而不是 OOM 杀掉进程。 */
    @Test
    fun memoryLimitIsEnforced() {
        val source = "var a = []; while (true) { a.push(new Array(10000).join('x')); }"
        val result = QuickJsEngine.evaluate(source, timeoutMs = 5000, memoryLimitMb = 2)
        assertTrue("result=$result", result is QuickJsEngine.Result.Failure)
        assertEquals(
            "内存上限触发必须归类为 OOM，而不是普通脚本错误",
            QuickJsEngine.Result.Kind.OOM,
            (result as QuickJsEngine.Result.Failure).kind,
        )
    }

    /**
     * 删除全局 Function 不够：原型链上的 constructor 也是动态代码入口，必须不可用。
     *
     * 注意不能写 `(function(){}).constructor === Function`：全局 Function 也是 undefined，
     * constructor 被置为 undefined 后会得到 `undefined === undefined`（恒 true），造成假警报。
     * 这里直接断言原型属性为 undefined，并尝试调用它或任何函数构造器编译代码（都必须失败）。
     */
    @Test
    fun functionPrototypeConstructorCannotCompileCode() {
        assertEquals(
            "undefined",
            (QuickJsEngine.evaluate("typeof (function(){}).constructor") as QuickJsEngine.Result.Ok).value,
        )
        assertEquals(
            "undefined",
            (QuickJsEngine.evaluate("typeof (function*(){}).constructor") as QuickJsEngine.Result.Ok).value,
        )
        assertEquals(
            "生成器实例的 constructor 只是原型对象本身，不是函数构造器",
            "object",
            (QuickJsEngine.evaluate("typeof (function*(){}).prototype.constructor") as QuickJsEngine.Result.Ok).value,
        )
        assertEquals(
            "沙箱不装 Promise，异步函数无法构造，也不作为动态编译入口",
            "undefined",
            (QuickJsEngine.evaluate("typeof Promise") as QuickJsEngine.Result.Ok).value,
        )
        assertEquals(
            "undefined",
            (QuickJsEngine.evaluate("typeof ({}).constructor.constructor") as QuickJsEngine.Result.Ok).value,
        )
        assertEquals(
            "Function.prototype 的 constructor 已不可写",
            "false",
            (QuickJsEngine.evaluate("String(Object.getOwnPropertyDescriptor(Object.getPrototypeOf(function(){}), 'constructor').writable)") as QuickJsEngine.Result.Ok).value,
        )
        val mustFail =
            listOf(
                "(function(){}).constructor('return 1+1')()",
                "(function(){}).__proto__.constructor('return 1+1')()",
                "(function(){}).constructor.constructor('return 1+1')()",
                "(function*(){}).constructor('yield 1')().next().value",
                "eval('1+1')",
                "(0, eval)('1+1')",
                "({}).constructor.constructor('return 1+1')()",
                "Object.getPrototypeOf(function(){}).constructor('return 1+1')()",
                "Object.getPrototypeOf(function*(){}).constructor('return 1+1')()",
            )
        mustFail.forEach { source ->
            val result = QuickJsEngine.evaluate(source)
            assertTrue("动态编译入口必须报错，实际返回：$source -> $result", result is QuickJsEngine.Result.Failure)
        }
    }

    /** 灾难性回溯正则必须被墙钟中断，而不是长期占住求值线程。 */
    @Test
    fun catastrophicRegexIsInterruptedByDeadline() {
        val started = System.currentTimeMillis()
        val result = QuickJsEngine.evaluate("/(a+)+\$/.test('a'.repeat(30000) + 'b')", timeoutMs = 300)
        val elapsed = System.currentTimeMillis() - started
        assertTrue("result=$result", result is QuickJsEngine.Result.Failure)
        assertEquals(QuickJsEngine.Result.Kind.TIMEOUT, (result as QuickJsEngine.Result.Failure).kind)
        assertTrue("正则超时必须及时返回，实际 " + elapsed + "ms", elapsed < 5000)
    }

    @Test
    fun syntaxErrorIsReported() {
        val result = QuickJsEngine.evaluate("function (")
        assertTrue("result=$result", result is QuickJsEngine.Result.Failure)
        assertEquals(QuickJsEngine.Result.Kind.ERROR, (result as QuickJsEngine.Result.Failure).kind)
    }

    /** 不传 bridge 时脚本里连 http 这个名字都不存在 —— 网络是构造期事实，不是运行期开关。 */
    @Test
    fun httpIsAbsentWithoutBridge() {
        assertEquals(QuickJsEngine.Result.Ok("undefined"), QuickJsEngine.evaluate("typeof http"))
    }

    /** 传了 bridge 才有 http，且是一个带 request 方法的对象。 */
    @Test
    fun httpIsPresentWithBridge() {
        val policy = SandboxHttpPolicy(allowlist = setOf("127.0.0.1"))
        val bridge = HostHttpBridge(SandboxHttpFetcher(policy))
        val result = QuickJsEngine.evaluate("typeof http.request", http = bridge)
        assertEquals(QuickJsEngine.Result.Ok("function"), result)
    }

    /**
     * 端到端：脚本发起一个未授权主机的请求，必须拿到 ok=false。
     *
     * 这条用例证明「判定确实发生在 Kotlin 侧且结果回到了脚本」，
     * 而不是脚本自己以为发成功了。
     */
    @Test
    fun requestToUnauthorizedHostReturnsNotOk() {
        val policy = SandboxHttpPolicy(allowlist = setOf("127.0.0.1"))
        val bridge = HostHttpBridge(SandboxHttpFetcher(policy))
        val script =
            """
            var r = http.request('https://evil.example/x');
            r.ok ? 'ok' : 'blocked';
            """.trimIndent()
        val result = QuickJsEngine.evaluate(script, http = bridge)
        assertEquals(QuickJsEngine.Result.Ok("blocked"), result)
    }

    // M4：不传 capability 时 pjm 整个不存在 —— 宿主能力总线是构造期事实，不是运行期开关。
    @Test
    fun pjmIsAbsentWithoutCapabilityBridge() {
        assertEquals(QuickJsEngine.Result.Ok("undefined"), QuickJsEngine.evaluate("typeof pjm"))
    }

    // M4：传了 capability 才有唯一的 pjm.__call 与整型 hostApiVersion。
    @Test
    fun pjmExposesSingleCallEntryAndHostApiVersion() {
        val bus =
            com.dhhxfggg.pjm.domain.agent.host.HostCapabilityBus(
                pluginId = "device.test",
                permissions = emptyList(),
                platform = com.dhhxfggg.pjm.domain.agent.host.UnavailableHostPlatform,
            )
        val capability =
            com.dhhxfggg.pjm.domain.sandbox
                .HostCapabilityBridge(bus)
                .also { it.beginEvaluation(System.nanoTime() + 5_000_000_000L) }
        try {
            val result = QuickJsEngine.evaluate("typeof pjm.__call + ':' + typeof pjm.hostApiVersion + ':' + pjm.hostApiVersion", capability = capability)
            assertEquals(QuickJsEngine.Result.Ok("function:number:1"), result)
        } finally {
            capability.endEvaluation()
            bus.release()
        }
    }

    // M4：未声明权限的能力调用，Kotlin 侧返回 {ok:false,error}，而不是放行或崩掉。
    @Test
    fun undeclaredCapabilityReturnsPermissionDenied() {
        val bus =
            com.dhhxfggg.pjm.domain.agent.host.HostCapabilityBus(
                pluginId = "device.test",
                permissions = emptyList(),
                platform = com.dhhxfggg.pjm.domain.agent.host.UnavailableHostPlatform,
            )
        val capability =
            com.dhhxfggg.pjm.domain.sandbox
                .HostCapabilityBridge(bus)
        try {
            val script =
                """
                var r = pjm.__call('cabinet.query', {});
                (r.ok === false ? 'denied' : 'allowed') + ':' + r.error;
                """.trimIndent()
            val result = QuickJsEngine.evaluate(script, capability = capability)
            assertTrue("result=$result", result is QuickJsEngine.Result.Ok)
            val text = (result as QuickJsEngine.Result.Ok).value
            assertTrue("未声明权限必须被拒：$text", text.startsWith("denied:") && text.contains("权限不足"))
        } finally {
            bus.release()
        }
    }
}
