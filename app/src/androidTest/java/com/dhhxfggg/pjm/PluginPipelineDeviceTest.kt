package com.dhhxfggg.pjm

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.tool.InstallPluginTool
import com.dhhxfggg.pjm.domain.ai.tool.ListPluginsTool
import com.dhhxfggg.pjm.domain.ai.tool.RunPluginTool
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginCodec
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 插件全链路：**安装 → 发现 → 运行 → 拿到结果**，全在真实应用进程里跑。
 *
 * ### 为什么这条必须是设备测试
 * 前面各段都验过：manifest 能解析（JVM）、引擎能求值（SandboxPluginDeviceTest）、
 * 能力能装配（CapabilityAssemblyDeviceTest）。但它们合起来能不能用是另一件事 ——
 * 三段之间的接缝（登记表的键、id 的复述、权限从 manifest 派生）全都不在
 * 任何一段的覆盖范围里，而断掉时的表现是「AI 说它装了，但用不了」。
 *
 * ### 覆盖的是什么，不是什么
 * 这里不打真实网络：插件脚本只做纯计算，以及一次**指向未声明主机**的请求。
 * 后者不产生流量（[com.dhhxfggg.pjm.domain.sandbox.SandboxHttpPolicy] 在发请求前就拒了），
 * 所以用例在离线环境下也稳定，而「权限来自声明」这条最关键的性质被真的走过一遍。
 */
@RunWith(AndroidJUnit4::class)
class PluginPipelineDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @After
    fun clearPlugins() {
        val store = SandboxPluginStore(context)
        store.installed().forEach { store.uninstall(it.id) }
    }

    private fun manifest(
        id: String = "net.example.pipeline",
        allowHosts: String = "[]",
        script: String,
    ) = """{"id":"$id","name":"链路测试","description":"验证安装到运行的整条链路","allow_hosts":$allowHosts,"credential_hosts":[],"script":$script}"""

    private fun jsonString(value: String): String = JsonPrimitive(value).toString()

    @Test
    fun installThenListThenRunReturnsResult() {
        val install =
            runBlocking {
                InstallPluginTool(context).execute(
                    mapOf(
                        "manifest" to
                            JsonPrimitive(
                                manifest(script = jsonString("function run(input) { return 'echo:' + input; }")),
                            ),
                    ),
                )
            }
        assertTrue("安装应成功，实际 $install", install is ToolEnvelope.Ok)

        // 第二步：AI 靠 list_plugins 发现刚装的东西，名字必须是同一个 id
        val listed = runBlocking { ListPluginsTool(context).execute(emptyMap()) } as ToolEnvelope.Ok
        val ids = listed.payload.jsonArray.map { it.jsonObject["id"]?.jsonPrimitive?.content }
        assertTrue("list_plugins 里没有刚装的插件，实际 $ids", ids.contains("net.example.pipeline"))

        // 第三步：用清单给出来的 id 去运行 —— 这正是 AI 实际走的路径
        val run =
            runBlocking {
                RunPluginTool(context).execute(
                    mapOf(
                        "id" to JsonPrimitive("net.example.pipeline"),
                        "input" to JsonPrimitive("hello"),
                    ),
                )
            }
        assertTrue("运行应成功，实际 $run", run is ToolEnvelope.Ok)
        val output =
            (run as ToolEnvelope.Ok)
                .payload.jsonObject["output"]
                ?.jsonPrimitive
                ?.content
        assertEquals("插件返回值得原样传回模型", "echo:hello", output)
    }

    /**
     * 权限来自 manifest 而不是运行期：脚本试图访问未声明的主机时被拒绝，
     * 而且这个拒绝是**在发请求之前**发生的（离线环境里也成立）。
     */
    @Test
    fun hostOutsideManifestIsDeniedThroughTheWholePipeline() {
        val script =
            jsonString(
                "function run(input) { var r = http.request('https://not-declared.example/x');" +
                    " return r.ok ? 'leaked' : 'blocked'; }",
            )
        val install =
            runBlocking {
                InstallPluginTool(context).execute(
                    mapOf("manifest" to JsonPrimitive(manifest(allowHosts = "[\"api.example.com\"]", script = script))),
                )
            }
        assertTrue("安装应成功，实际 $install", install is ToolEnvelope.Ok)

        val run =
            runBlocking {
                RunPluginTool(context).execute(mapOf("id" to JsonPrimitive("net.example.pipeline")))
            }
        assertTrue("运行应返回结果而不是报错，实际 $run", run is ToolEnvelope.Ok)
        val output =
            (run as ToolEnvelope.Ok)
                .payload.jsonObject["output"]
                ?.jsonPrimitive
                ?.content
        assertEquals("未声明的主机必须被拒", "blocked", output)
    }

    /**
     * 装完之后 manifest 的**原始文本**必须还能读回来。
     *
     * 曾经这里断过一次：类上标着 @Serializable，但仓库没有序列化编译器插件，
     * 序列化器从未生成 —— 保存与读取都在运行期抛「Serializer not found」，
     * 而当时所有单测只覆盖 validate()，门禁全绿。
     */
    @Test
    fun storedManifestSurvivesARoundTrip() {
        val script = "function run(input) { return 'x'; }"
        runBlocking {
            InstallPluginTool(context).execute(
                mapOf("manifest" to JsonPrimitive(manifest(allowHosts = "[\"api.example.com\"]", script = jsonString(script)))),
            )
        }
        val stored = SandboxPluginStore(context).find("net.example.pipeline")
        assertTrue("读不回来就是登记表坏了", stored != null)
        assertEquals(script, stored?.script)
        assertEquals(listOf("api.example.com"), stored?.allowHosts)

        // 再编一遍必须得到等价的内容（编码器自己也要能往返）
        val again = SandboxPluginCodec.decode(SandboxPluginCodec.encode(stored!!))
        assertTrue("编解码往返失败：$again", again is SandboxPluginCodec.Parsed.Ok)
        assertEquals(stored, (again as SandboxPluginCodec.Parsed.Ok).plugin)
    }
}
