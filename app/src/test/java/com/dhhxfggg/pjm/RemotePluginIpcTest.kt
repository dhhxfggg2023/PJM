package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.DeadObjectException
import android.os.IBinder
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.plugin.PjmPluginHost
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifest
import com.dhhxfggg.pjm.domain.plugin.PjmPluginProtocol
import com.dhhxfggg.pjm.domain.plugin.PjmPluginSecureStore
import com.dhhxfggg.pjm.domain.plugin.PluginHttpBridge
import com.dhhxfggg.pjm.domain.plugin.ipc.IPjmRemoteHost
import com.dhhxfggg.pjm.domain.plugin.ipc.PjmContextBridgeServer
import com.dhhxfggg.pjm.domain.plugin.ipc.RemoteIpcPayload
import com.dhhxfggg.pjm.domain.plugin.ipc.RemotePjmPlugin
import com.dhhxfggg.pjm.domain.plugin.ipc.UiTextWire
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * `:plugin` 独立进程桥接层的契约测试：载荷防穿越、Host 回调桥白名单、
 * 熔断杀远端 PID 不误杀自己、只读连接在主动杀进程后不自动重试、远端 UiText 按主进程语言渲染。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RemotePluginIpcTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val app: Application = ApplicationProvider.getApplicationContext()

    private fun ctx(locale: Locale): Context {
        val cfg = Configuration(app.resources.configuration).apply { setLocale(locale) }
        return app.createConfigurationContext(cfg)
    }

    private val manifest =
        PjmPluginManifest(
            id = "demo.ipc",
            name = "IPC",
            description = "ipc test",
            version = "1",
            entryClass = "pjm.plugin.Entry",
            dexFiles = listOf("classes.dex"),
            allowHosts = listOf("api.allowed.com"),
            capabilities = listOf(PjmPluginManifest.CAPABILITY_AI_PROVIDER),
        )

    private fun host() = PjmPluginHost(manifest, PluginHttpBridge(), PjmPluginSecureStore(app))

    @Test
    fun largePayloadUsesChunkRefWithoutTouchingDisk() {
        val dir = File(temp.root, "ipc").apply { mkdirs() }
        val big = "x".repeat(RemoteIpcPayload.INLINE_LIMIT_BYTES + 1024)
        val ref = RemoteIpcPayload.refForTransport(big)
        assertTrue("超大载荷应走 chunk 引用", RemoteIpcPayload.isChunkedRef(ref))
        assertEquals("载荷编码不得写任何临时文件", 0, dir.listFiles()?.size ?: 0)
        assertEquals(big, RemoteIpcPayload.resolveArgs(ref, RemoteIpcPayload.newArgsSource(big)))
    }

    @Test
    fun smallPayloadIsInlineAndLegacyFileRefIsRejected() {
        val small = "{\"ok\":true}"
        assertEquals(small, RemoteIpcPayload.refForTransport(small))
        assertEquals(small, RemoteIpcPayload.resolveArgs(small, null))

        val outside = File(temp.root, "pjm-ipc-outside.txt").apply { writeText("secret") }
        try {
            RemoteIpcPayload.resolveArgs("file:" + outside.absolutePath, null)
            fail("旧文件引用形式必须拒绝")
        } catch (_: SecurityException) {
            // expected
        }
        assertTrue("被拒绝时不得删除目录外文件", outside.exists())
    }

    @Test
    fun contextBridgeEnforcesHostAllowListAndForwardsEmit() {
        val bridge = PjmContextBridgeServer(host())
        // HTTP 不在白名单的主机必须被拒绝（规则仍在主进程执行）
        val res = bridge.httpRequest("""{"url":"https://evil.example.com/steal"}""")
        val obj = Json.parseToJsonElement(res).jsonObject
        assertTrue("非 allowHosts 主机必须被主进程 HTTP 桥拒绝：$res", obj["error"]?.let { (it as JsonPrimitive).contentOrNull }.orEmpty().contains("白名单"))
        assertEquals(0, (obj["status"] as JsonPrimitive).content.toInt())

        // store 写入在无 Keystore 的测试环境必须拒绝落明文且不抛异常
        assertFalse(bridge.storePut("token", "value"))
        assertNull(bridge.storeGet("token"))
        // 无活跃流时 emit 是无害空操作
        assertEquals("{\"ok\":false}", bridge.emit("""{"type":"text","text":"hi"}"""))
        assertEquals("demo.ipc", bridge.pluginId())
    }

    @Test
    fun killRemoteProcessKillsRemotePidNotSelfAndBlocksAutoRetry() =
        runBlocking {
            val killedPids = mutableListOf<Int>()
            val pid = 42424
            val invocations = AtomicInteger(0)
            val release = CountDownLatch(1)
            val remote =
                object : IPjmRemoteHost.Stub() {
                    override fun remotePid(): Int = pid

                    override fun openPlugin(
                        manifestJson: String,
                        hostBinder: IBinder?,
                        dexFds: Array<ParcelFileDescriptor?>?,
                    ): String = """{"ok":true}"""

                    override fun invokePlugin(
                        pluginId: String,
                        method: String,
                        argsPayload: String,
                        hostBinder: IBinder?,
                    ): String {
                        invocations.incrementAndGet()
                        release.await(2, TimeUnit.SECONDS)
                        throw DeadObjectException("remote died")
                    }

                    override fun readResultChunk(
                        token: String,
                        offset: Int,
                        maxChars: Int,
                    ): String = ""

                    override fun releaseResult(token: String) {}

                    override fun closePlugin(pluginId: String) {}
                }
            val plugin =
                RemotePjmPlugin(
                    context = app,
                    manifest = manifest,
                    host = host(),
                    processKiller = { p -> killedPids += p },
                    remoteConnector = { remote },
                )
            assertNull(plugin.preload())
            val worker =
                async(Dispatchers.Default) {
                    runCatching { plugin.call(PjmPluginProtocol.PLUGIN_CHAT, "{}") }
                }
            // 等远端调用真正开始，再由主进程模拟熔断超时杀进程
            val deadline = System.currentTimeMillis() + 2_000
            while (invocations.get() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(5)
            assertEquals(1, invocations.get())
            plugin.killRemoteProcess()
            release.countDown()
            val result = worker.await()
            assertTrue("被杀进程的调用必须把 DeadObjectException 交给上层熔断，而不是自动重试", result.exceptionOrNull() is DeadObjectException)
            assertEquals("主动熔断杀进程后不得把同一调用重试到新连接", 1, invocations.get())
            assertEquals(listOf(pid), killedPids)
            assertFalse("绝不能 kill 主进程自己", killedPids.contains(android.os.Process.myPid()))
        }

    @Test
    fun crashedRemoteProcessIsReconnectedAndRetriedOnce() =
        runBlocking {
            val opens = AtomicInteger(0)
            val invocations = AtomicInteger(0)
            var failNextWithDead = true
            val remote =
                object : IPjmRemoteHost.Stub() {
                    override fun remotePid(): Int = 5151

                    override fun openPlugin(
                        manifestJson: String,
                        hostBinder: IBinder?,
                        dexFds: Array<ParcelFileDescriptor?>?,
                    ): String {
                        opens.incrementAndGet()
                        return """{"ok":true}"""
                    }

                    override fun invokePlugin(
                        pluginId: String,
                        method: String,
                        argsPayload: String,
                        hostBinder: IBinder?,
                    ): String {
                        invocations.incrementAndGet()
                        if (failNextWithDead) {
                            failNextWithDead = false
                            throw DeadObjectException("plugin process crashed")
                        }
                        return buildJsonObject {
                            put("ok", JsonPrimitive(true))
                            put("result", JsonPrimitive("""{"ok":true,"text":"recovered"}"""))
                        }.toString()
                    }

                    override fun readResultChunk(
                        token: String,
                        offset: Int,
                        maxChars: Int,
                    ): String = ""

                    override fun releaseResult(token: String) {}

                    override fun closePlugin(pluginId: String) {}
                }
            val plugin =
                RemotePjmPlugin(
                    context = app,
                    manifest = manifest,
                    host = host(),
                    processKiller = { },
                    remoteConnector = { remote },
                )
            assertNull(plugin.preload())
            val out = plugin.call(PjmPluginProtocol.PLUGIN_AUTH_STATUS, "{}")
            assertTrue(out.contains("recovered"))
            assertEquals("崩溃后的调用应透明重试一次并成功", 2, invocations.get())
            assertEquals("重连后必须在新进程重新 open 插件", 2, opens.get())
            // 业务返回 ok:false 属于正常结果，绝不重试（否则重复计费）
            val before = invocations.get()
            val businessError =
                object : IPjmRemoteHost.Stub() {
                    override fun remotePid(): Int = 5151

                    override fun openPlugin(
                        manifestJson: String,
                        hostBinder: IBinder?,
                        dexFds: Array<ParcelFileDescriptor?>?,
                    ): String = """{"ok":true}"""

                    override fun invokePlugin(
                        pluginId: String,
                        method: String,
                        argsPayload: String,
                        hostBinder: IBinder?,
                    ): String = """{"ok":false,"error":"quota exceeded"}"""

                    override fun readResultChunk(
                        token: String,
                        offset: Int,
                        maxChars: Int,
                    ): String = ""

                    override fun releaseResult(token: String) {}

                    override fun closePlugin(pluginId: String) {}
                }
            val businessPlugin = RemotePjmPlugin(app, manifest, host(), processKiller = { }, remoteConnector = { businessError })
            assertNull(businessPlugin.preload())
            val err = runCatching { businessPlugin.call(PjmPluginProtocol.PLUGIN_CHAT, "{}") }.exceptionOrNull()
            assertTrue(err?.message.orEmpty().contains("quota exceeded"))
            assertEquals(0, invocations.get() - before)
        }

    @Test
    fun uiTextWireRoundTripsAllFormsAndRendersByMainProcessLocale() {
        val forms =
            listOf(
                UiText.StringResource(R.string.plugin_ui_call_timeout),
                UiText.StringResource(R.string.plugin_ui_plugin_entry_threw, "boom"),
                UiText.Template(R.string.plugin_ui_plugin_entry_threw, UiText.Param.Literal("a%b")),
                UiText.DynamicString("插件原文"),
                UiText.Concat(UiText.StringResource(R.string.plugin_ui_call_timeout), UiText.DynamicString(" / ")),
                UiText.Clamp(UiText.DynamicString("truncate-me"), 4),
                UiText.Join(listOf("a", "b"), R.string.plugin_ui_account_id_empty),
            )
        forms.forEach { original ->
            val decoded = UiTextWire.decode(UiTextWire.encode(original))
            assertEquals("UiText 跨进程往返必须无损：$original", original, decoded)
        }
        val template =
            UiText.Template(
                R.string.plugin_ui_plugin_entry_threw,
                UiText.Param.Nested(UiText.Template(R.string.plugin_ui_plugin_load_failed, UiText.Param.Literal("inner"))),
                UiText.Param.Number(3),
            )
        val decoded = UiTextWire.decode(UiTextWire.encode(template)) as UiText.Template
        assertEquals(template, decoded)
        val nested = (decoded.paramList[0] as UiText.Param.Nested).text
        assertTrue(nested.asString(ctx(Locale.SIMPLIFIED_CHINESE)).contains("插件加载失败：inner"))
        assertFalse(nested.asString(ctx(Locale.ENGLISH)).any { it in '\u4e00'..'\u9fff' })
    }

    @Test
    fun remoteTypedErrorIsRenderedInMainProcessLanguage() =
        runBlocking {
            val typedError =
                object : IPjmRemoteHost.Stub() {
                    override fun remotePid(): Int = 6262

                    override fun openPlugin(
                        manifestJson: String,
                        hostBinder: IBinder?,
                        dexFds: Array<ParcelFileDescriptor?>?,
                    ): String = """{"ok":true}"""

                    override fun invokePlugin(
                        pluginId: String,
                        method: String,
                        argsPayload: String,
                        hostBinder: IBinder?,
                    ): String =
                        buildJsonObject {
                            put("ok", JsonPrimitive(false))
                            put("ui", JsonPrimitive(UiTextWire.encode(UiText.StringResource(R.string.plugin_ui_empty_result))))
                            put("error", JsonPrimitive("fallback"))
                        }.toString()

                    override fun readResultChunk(
                        token: String,
                        offset: Int,
                        maxChars: Int,
                    ): String = ""

                    override fun releaseResult(token: String) {}

                    override fun closePlugin(pluginId: String) {}
                }
            val plugin = RemotePjmPlugin(app, manifest, host(), processKiller = { }, remoteConnector = { typedError })
            assertNull(plugin.preload())
            val e = runCatching { plugin.call(PjmPluginProtocol.PLUGIN_CHAT, "{}") }.exceptionOrNull()
            val ui = (e as? com.dhhxfggg.pjm.domain.plugin.ipc.RemotePluginUiException)?.uiText
            assertNotNull("远端类型化 UiText 必须原样带回主进程", ui)
            assertEquals(ctx(Locale.SIMPLIFIED_CHINESE).getString(R.string.plugin_ui_empty_result), ui!!.asString(ctx(Locale.SIMPLIFIED_CHINESE)))
            assertFalse(ui.asString(ctx(Locale.ENGLISH)).any { it in '\u4e00'..'\u9fff' })
        }

    @Test
    fun remoteLoadFailureReturnsTypedReasonFromPreload() =
        runBlocking {
            val failing =
                object : IPjmRemoteHost.Stub() {
                    override fun remotePid(): Int = 7373

                    override fun openPlugin(
                        manifestJson: String,
                        hostBinder: IBinder?,
                        dexFds: Array<ParcelFileDescriptor?>?,
                    ): String =
                        buildJsonObject {
                            put("ok", JsonPrimitive(false))
                            put("ui", JsonPrimitive(UiTextWire.encode(UiText.Template(R.string.plugin_ui_plugin_entry_threw, UiText.Param.Literal("boom")))))
                        }.toString()

                    override fun invokePlugin(
                        pluginId: String,
                        method: String,
                        argsPayload: String,
                        hostBinder: IBinder?,
                    ): String = """{"ok":false,"error":"unreachable"}"""

                    override fun readResultChunk(
                        token: String,
                        offset: Int,
                        maxChars: Int,
                    ): String = ""

                    override fun releaseResult(token: String) {}

                    override fun closePlugin(pluginId: String) {}
                }
            val plugin = RemotePjmPlugin(app, manifest, host(), processKiller = { }, remoteConnector = { failing })
            val reason = plugin.preload()
            assertNotNull("远端装载失败必须给出原因", reason)
            assertEquals("插件入口抛出异常：boom", reason!!.asString(ctx(Locale.SIMPLIFIED_CHINESE)))
            assertFalse(reason.asString(ctx(Locale.ENGLISH)).any { it in '\u4e00'..'\u9fff' })
            // 装载失败后调用必须立刻失败，不得卡住
            assertTrue(runCatching { plugin.call(PjmPluginProtocol.PLUGIN_AUTH_STATUS, "{}") }.isFailure)
        }

    @Test
    fun remoteOpenHangIsBoundedAndKillsRemoteProcess() =
        runBlocking {
            val killed = mutableListOf<Int>()
            val release = CountDownLatch(1)
            val hanging =
                object : IPjmRemoteHost.Stub() {
                    override fun remotePid(): Int = 8383

                    override fun openPlugin(
                        manifestJson: String,
                        hostBinder: IBinder?,
                        dexFds: Array<ParcelFileDescriptor?>?,
                    ): String {
                        release.await(5, TimeUnit.SECONDS)
                        return """{"ok":true}"""
                    }

                    override fun invokePlugin(
                        pluginId: String,
                        method: String,
                        argsPayload: String,
                        hostBinder: IBinder?,
                    ): String = """{"ok":true,"result":""}"""

                    override fun readResultChunk(
                        token: String,
                        offset: Int,
                        maxChars: Int,
                    ): String = ""

                    override fun releaseResult(token: String) {}

                    override fun closePlugin(pluginId: String) {}
                }
            val plugin =
                RemotePjmPlugin(
                    context = app,
                    manifest = manifest,
                    host = host(),
                    processKiller = { p -> killed += p },
                    openTimeoutMs = 150L,
                    remoteConnector = { hanging },
                )
            val started = System.currentTimeMillis()
            val reason = plugin.preload()
            val elapsed = System.currentTimeMillis() - started
            release.countDown()
            assertNotNull("open 死循环必须有界超时并给出原因", reason)
            assertTrue("open 超时必须及时返回（实际 ${elapsed}ms）", elapsed < 2_000L)
            assertEquals("装载卡死的 :plugin 进程必须被物理杀死", listOf(8383), killed)
            val zh = reason!!.asString(ctx(Locale.SIMPLIFIED_CHINESE))
            val en = reason.asString(ctx(Locale.ENGLISH))
            assertTrue(zh.contains("超时"))
            assertFalse("英文原因不应出现中文：$en", en.any { it in '\u4e00'..'\u9fff' })
        }
}
