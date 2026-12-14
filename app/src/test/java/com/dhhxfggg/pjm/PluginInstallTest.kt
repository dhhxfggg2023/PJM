package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.InstallPluginTool
import com.dhhxfggg.pjm.domain.ai.tool.isSessionGrantable
import com.dhhxfggg.pjm.domain.sandbox.SandboxPlugin
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * AI 发起安装这条链路的两端：manifest 收不收，审批卡上给不给看。
 *
 * ### 为什么安装入口必须是 SYSTEM 且不可记住
 * 装一个插件 = 往能力清单里加一条「能把字节能发到某个第三方主机」的路。
 * 这一档如果允许「本会话不再询问」或者被「允许修改设置」顺带放行，
 * 用户点过一次「允许改一个设置」之后就等于同意后续任意插件入册 ——
 * 而他批准的其实只是改主题。
 *
 * ### 为什么审批卡要点单独测
 * 参数摘要里 manifest 是一个被截断的 JSON 串，用户从上面读不出任何权限。
 * 卡片上那四行（名字 / 说明 / 可访问 / 凭据）是他唯一的依据，
 * 而这四行是由工具自己拼的 —— 拼错不会编译失败，只会让人在不知情时批准。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PluginInstallTest {
    private val context: Application get() = ApplicationProvider.getApplicationContext()

    private fun tool() = InstallPluginTool(context)

    /** 安装会写登记表：用例之间必须清干净，否则「装上」与「拒绝」互相污染 */
    @After
    fun clearPlugins() {
        val store = SandboxPluginStore(context)
        store.installed().forEach { store.uninstall(it.id) }
    }

    private fun manifest(
        id: String = "net.example.demo",
        hosts: String = "[\"api.example.com\"]",
        creds: String = "[]",
        script: String = "function run(input) { return 'ok'; }",
    ) = """{"id":"$id","name":"示例","description":"读取公开接口","allow_hosts":$hosts,"credential_hosts":$creds,"script":"$script"}"""

    private fun install(raw: String): ToolEnvelope = runBlocking { tool().execute(mapOf("manifest" to JsonPrimitive(raw))) }

    @Test
    fun validManifestIsInstalled() {
        val envelope = install(manifest())
        assertTrue("应安装成功，实际 $envelope", envelope is ToolEnvelope.Ok)
        assertEquals("net.example.demo", SandboxPluginStore(context).find("net.example.demo")?.id)
    }

    /** 重新提交同一个 id 是升级，不是装出第二份。 */
    @Test
    fun sameIdReplacesInsteadOfDuplicating() {
        install(manifest())
        val second = install(manifest(script = "function run(input) { return 'v2'; }"))
        assertTrue("升级应成功，实际 $second", second is ToolEnvelope.Ok)
        val upgraded =
            (second as ToolEnvelope.Ok)
                .payload.jsonObject["upgraded"]
                ?.jsonPrimitive
                ?.content
        assertEquals("第二次必须标成 upgraded", "true", upgraded)
        assertEquals(1, SandboxPluginStore(context).installed().size)
    }

    /** 通配符、越界凭据这类声明在装上之前就要被拒 —— 装上之后它就成了一份真的权限。 */
    @Test
    fun invalidManifestIsNeverPersisted() {
        val wildcard = install(manifest(hosts = "[\"*.example.com\"]"))
        assertTrue("通配符必须被拒，实际 $wildcard", wildcard is ToolEnvelope.Error)

        val strayCredential = install(manifest(creds = "[\"other.example.com\"]"))
        assertTrue("越界凭据必须被拒，实际 $strayCredential", strayCredential is ToolEnvelope.Error)

        assertTrue("失败的安装不能留下任何条目", SandboxPluginStore(context).installed().isEmpty())
    }

    /**
     * 拼错的字段名必须炸掉，不能安静地退化成「不访问网络」。
     *
     * 这是最危险的一种失败：插件装得上、也能跑，但它在审批卡上显示的权限
     * 与它实际（不）具备的能力对不上，用户批准的是一个他以为的范围。
     */
    @Test
    fun unknownFieldIsRejected() {
        val typo =
            """
            {"id":"net.example.demo","name":"示例","description":"x","allow_host":["api.example.com"],"script":"function run(i){return 'ok';}"}
            """.trimIndent()
        assertTrue("拼错的字段名必须被拒，实际 " + install(typo), install(typo) is ToolEnvelope.Error)
    }

    @Test
    fun oversizedManifestIsRejected() {
        val huge = "x".repeat(SandboxPlugin.MAX_MANIFEST_CHARS + 1)
        assertTrue(install(huge) is ToolEnvelope.Error)
    }

    /** 审批卡要点必须把权限摊开；这四行是用户唯一的依据。 */
    @Test
    fun approvalHighlightsExposePermissions() {
        val highlights =
            tool().approvalHighlights(
                mapOf(
                    "manifest" to
                        JsonPrimitive(
                            manifest(hosts = "[\"api.example.com\",\"b.example.com\"]", creds = "[\"api.example.com\"]"),
                        ),
                ),
            )
        val joined = highlights.joinToString("\n")
        assertTrue("要点里要有可访问主机，实际 $joined", joined.contains("api.example.com"))
        assertTrue("第二个主机也要出现", joined.contains("b.example.com"))
        assertTrue("要点里要说清会用凭据，实际 $joined", joined.contains("凭据"))
    }

    /** 「不访问网络」与「我们看不懂」是两件事，不能都显示成一张空表。 */
    @Test
    fun unparseableManifestIsNotShownAsNoNetwork() {
        val highlights = tool().approvalHighlights(mapOf("manifest" to JsonPrimitive("{ not json")))
        val joined = highlights.joinToString("\n")
        assertFalse("解析失败时绝不能显示成「不访问网络」，实际 $joined", joined.contains("不访问网络"))
        assertTrue("必须说清楚它有问题，实际 $joined", joined.contains("不要批准") || joined.contains("有问题"))
    }

    /**
     * 装完之后必须**按同一个 id 找得回来**。
     *
     * 真实执行要 QuickJS（JVM 里没有 native），那条链路在
     * PluginPipelineDeviceTest 里跑通；这里钉的是它前面的那一环：
     * 登记表的键与 manifest 里的 id 一旦不是同一个事实，
     * 「装得上」与「跑得起来」就断成两截，而且没有任何报错。
     */
    @Test
    fun installedPluginIsFoundByItsManifestId() {
        install(manifest(script = "function run(input) { return 'hi:' + input; }"))
        val store = SandboxPluginStore(context)
        val found = store.find("net.example.demo")
        assertTrue("按 manifest 里的 id 找不到插件，说明登记表的键与 id 不是同一份事实", found != null)
        assertEquals("脚本必须原样存回来", "function run(input) { return 'hi:' + input; }", found?.script)
        assertEquals("权限清单必须原样存回来", listOf("api.example.com"), found?.allowHosts)
    }

    /** 闸门归类：安装属于系统级操作，永远逐次确认。 */
    @Test
    fun installIsSystemClassAndNeverRemembered() {
        val t = tool()
        assertEquals(AiActionClass.SYSTEM, t.actionClass)
        assertFalse("安装插件不能被「本会话不再询问」记住", t.actionClass.isSessionGrantable)
    }

    /** 安装不是外发：它不把参数发给任何远端，别误声明成外发载荷。 */
    @Test
    fun installDeclaresNoOutboundPayload() {
        assertNull(tool().outboundPayload(mapOf("manifest" to JsonPrimitive(manifest()))))
    }
}
