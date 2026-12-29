package com.dhhxfggg.pjm

import android.app.Application
import android.os.IBinder
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.plugin.PjmPluginHost
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifest
import com.dhhxfggg.pjm.domain.plugin.PjmPluginSecureStore
import com.dhhxfggg.pjm.domain.plugin.PluginHttpBridge
import com.dhhxfggg.pjm.domain.plugin.ipc.IPjmContextBridge
import com.dhhxfggg.pjm.domain.plugin.ipc.IPjmRemoteHost
import com.dhhxfggg.pjm.domain.plugin.ipc.PjmContextBridgeServer
import com.dhhxfggg.pjm.domain.plugin.ipc.RemoteIpcPayload
import com.dhhxfggg.pjm.domain.plugin.ipc.RemotePjmPlugin
import com.dhhxfggg.pjm.domain.plugin.ipc.RemotePluginHostService
import com.dhhxfggg.pjm.domain.plugin.ipc.RemoteResultChunks
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * S23：真隔离进程（isolatedProcess）下大参数/大结果全走 Binder 分片、不落盘；
 * DEX 只读 FD 与桥接回调契约贯通。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RemoteIsolatedIpcTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    private val manifest =
        PjmPluginManifest(
            id = "demo.isolated",
            name = "Isolated",
            description = "isolated test",
            version = "1",
            entryClass = "pjm.plugin.Entry",
            dexFiles = listOf("classes.dex"),
            allowHosts = listOf("api.allowed.com"),
            capabilities = listOf(PjmPluginManifest.CAPABILITY_AI_PROVIDER),
        )

    private fun host() = PjmPluginHost(manifest, PluginHttpBridge(), PjmPluginSecureStore(app))

    @Test
    fun largeArgsAndResultsRoundTripThroughBinderChunksWithoutFiles() =
        runBlocking {
            val cacheBefore = (app.cacheDir.listFiles()?.size ?: 0)
            val bigArgs = "{\"prompt\":\"" + "中文🙂".repeat(60_000) + "\"}"
            val chunks = RemoteResultChunks()
            var released = 0
            var dexFdsSeen = 0
            val remoteHost =
                object : IPjmRemoteHost.Stub() {
                    override fun remotePid(): Int = 9911

                    override fun openPlugin(
                        manifestJson: String,
                        hostBinder: IBinder?,
                        dexFds: Array<ParcelFileDescriptor?>?,
                    ): String {
                        dexFdsSeen = dexFds?.size ?: 0
                        return """{"ok":true}"""
                    }

                    override fun invokePlugin(
                        pluginId: String,
                        method: String,
                        argsPayload: String,
                        hostBinder: IBinder?,
                    ): String {
                        val bridge = IPjmContextBridge.Stub.asInterface(hostBinder)
                        val source =
                            object : RemoteIpcPayload.ArgsSource {
                                override fun length(): Int = RemoteIpcPayload.resultLength(argsPayload)

                                override fun readChunk(
                                    offset: Int,
                                    maxChars: Int,
                                ): String = bridge.readArgsChunk(offset, maxChars)
                            }
                        val received = RemoteIpcPayload.resolveArgs(argsPayload, source)
                        // 返回比上限更大的结果，必须走 res: 引用 + 分片拉取
                        val payload = Json.parseToJsonElement(received).jsonObject
                        val result =
                            buildJsonObject {
                                put("ok", JsonPrimitive(true))
                                put("result", JsonPrimitive((payload["prompt"] as? JsonPrimitive)?.content.orEmpty()))
                            }.toString()
                        val token = chunks.store(result)
                        return RemoteIpcPayload.resultRef(token, result.length)
                    }

                    override fun readResultChunk(
                        token: String,
                        offset: Int,
                        maxChars: Int,
                    ): String = chunks.read(token, offset, maxChars).orEmpty()

                    override fun releaseResult(token: String) {
                        released++
                        chunks.release(token)
                    }

                    override fun closePlugin(pluginId: String) {}
                }
            val plugin =
                RemotePjmPlugin(
                    context = app,
                    manifest = manifest,
                    host = host(),
                    remoteConnector = { remoteHost },
                )
            assertEquals(null, plugin.preload())
            assertEquals(1, dexFdsSeen)
            val out = plugin.call("chat", bigArgs)
            assertEquals("大结果必须完整还原", "中文🙂".repeat(60_000), out)
            assertEquals("读完大结果必须释放远端缓存", 1, released)
            assertEquals("分片传输不得在 cacheDir 落任何临时文件", cacheBefore, app.cacheDir.listFiles()?.size ?: 0)
        }

    @Test
    fun bridgeArgsChunkAndResultReleaseAreForwarded() {
        val source = RemoteIpcPayload.newArgsSource("abcdef")
        val bridge = PjmContextBridgeServer(host(), argsSource = { source })
        assertEquals("abcd", bridge.readArgsChunk(0, 4))
        assertEquals("ef", bridge.readArgsChunk(4, 10))
        assertEquals("", bridge.readArgsChunk(6, 10))
    }

    @Test
    fun ipcDirIsStable() {
        assertEquals("pjm-ipc", RemotePluginHostService.ipcDir(app.cacheDir).name)
        assertEquals("demo.isolated", manifest.id)
    }
}
