package com.dhhxfggg.pjm

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.domain.sandbox.SandboxPlugin
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 插件执行链路（需要真实 QuickJS）。
 *
 * JVM 单测只能验 manifest 的自洽性；真正跑脚本要有 native 引擎，
 * 所以「入口约定」与「声明外访问被拒」这两件事必须在这里证明。
 */
@RunWith(AndroidJUnit4::class)
class SandboxPluginDeviceTest {
    private fun plugin(
        script: String,
        allow: List<String> = listOf("api.example.com"),
    ) = SandboxPlugin(
        id = "test",
        name = "测试插件",
        description = "用于测试",
        allowHosts = allow,
        script = script,
    )

    @Test
    fun runsEntryPointAndReturnsValue() {
        val outcome =
            SandboxPluginRunner().run(
                plugin("function run(input) { return 'got:' + input; }"),
                input = "abc",
            )
        // input 以 JSON 字面量传入，脚本里收到的是字符串 abc
        assertEquals(SandboxPluginRunner.Outcome.Ok("got:abc"), outcome)
    }

    /** 脚本没有定义 run 时必须报错，而不是静默返回 undefined。 */
    @Test
    fun missingRunFunctionFailsCleanly() {
        val outcome = SandboxPluginRunner().run(plugin("var x = 1;"))
        assertTrue("outcome=" + outcome, outcome is SandboxPluginRunner.Outcome.Failed)
        assertTrue(
            "要说清楚缺 run，实际 " + (outcome as SandboxPluginRunner.Outcome.Failed).reason,
            outcome.reason.contains("run"),
        )
    }

    /** 声明外的域名访问不到 —— 权限来自 manifest，不是运行期判断。 */
    @Test
    fun hostOutsideManifestIsBlocked() {
        val script =
            """
            function run(input) {
              var r = http.request('https://evil.example/x');
              return r.ok ? 'leaked' : 'blocked';
            }
            """.trimIndent()
        val outcome = SandboxPluginRunner().run(plugin(script))
        assertEquals(SandboxPluginRunner.Outcome.Ok("blocked"), outcome)
    }

    /** 死循环插件必须被墙钟中断，不能把应用卡死。 */
    @Test
    fun runawayPluginIsInterrupted() {
        val outcome =
            SandboxPluginRunner().run(
                plugin("function run(input) { while (true) {} }"),
                timeoutMs = 300,
            )
        assertTrue("outcome=" + outcome, outcome is SandboxPluginRunner.Outcome.Failed)
        assertTrue(
            "应报超时，实际 " + (outcome as SandboxPluginRunner.Outcome.Failed).reason,
            outcome.reason.contains("超时"),
        )
    }
}
