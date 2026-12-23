package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.plugin.PjmPlugin
import com.dhhxfggg.pjm.domain.plugin.PjmPluginHost
import com.dhhxfggg.pjm.domain.plugin.PjmPluginInstaller
import com.dhhxfggg.pjm.domain.plugin.PjmPluginLoader
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifest
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifestCodec
import com.dhhxfggg.pjm.domain.plugin.PjmPluginProtocol
import com.dhhxfggg.pjm.domain.plugin.PjmPluginProvider
import com.dhhxfggg.pjm.domain.plugin.PjmPluginSecureStore
import com.dhhxfggg.pjm.domain.plugin.PjmPluginWireCodec
import com.dhhxfggg.pjm.domain.plugin.PluginHttpBridge
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.util.Locale

/**
 * 插件链路（编解码、账号/积分/自检、manifest 校验、导入与加载）的用户可见原因：
 * 宿主产生的一律是资源 [UiText]，中文逐字保留原措辞、英文不含中文；插件/异常原文原样透传。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PluginErrorLocalizationTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val app: Application = ApplicationProvider.getApplicationContext()

    private fun ctx(locale: Locale): Context {
        val cfg = Configuration(app.resources.configuration).apply { setLocale(locale) }
        return app.createConfigurationContext(cfg)
    }

    private fun zh(t: UiText): String = t.asString(ctx(Locale.SIMPLIFIED_CHINESE))

    private fun en(t: UiText): String = t.asString(ctx(Locale.ENGLISH))

    private fun assertLocalized(
        expectedZh: String,
        text: UiText,
    ) {
        assertEquals(expectedZh, zh(text))
        val english = en(text)
        assertFalse("英文界面不应出现中文：$english", english.any { it in '\u4e00'..'\u9fff' })
    }

    private val manifest =
        PjmPluginManifest(
            id = "demo.plugin",
            name = "Demo",
            description = "demo plugin",
            version = "1.0.0",
            entryClass = "pjm.plugin.Entry",
            dexFiles = listOf("classes.dex"),
            allowHosts = listOf("api.example.com"),
            capabilities = listOf(PjmPluginManifest.CAPABILITY_AI_PROVIDER),
        )

    private fun provider(reply: String): PjmPluginProvider {
        val fake =
            object : PjmPlugin {
                override fun call(
                    method: String,
                    argsJson: String,
                ): String = reply
            }
        val host = PjmPluginHost(manifest, PluginHttpBridge(), PjmPluginSecureStore(app))
        return PjmPluginProvider("demo.plugin", "Demo", fake, host) { null }
    }

    @Test
    fun codecHostFallbacksAreLocalizedWhilePluginErrorPassesThrough() {
        val badModels = PjmPluginWireCodec.decodeModels("[]").second!!
        assertLocalized("插件返回了无法解析的模型列表", badModels)

        val failModels = PjmPluginWireCodec.decodeModels("""{"ok":false}""").second!!
        assertLocalized("模型列表获取失败", failModels)
        assertEquals(UiText.DynamicString("rate limited"), PjmPluginWireCodec.decodeModels("""{"ok":false,"error":"rate limited"}""").second)

        assertLocalized("插件返回了无法解析的登录状态", PjmPluginWireCodec.decodeAuthStatus("bad").error!!)
        assertLocalized("登录状态读取失败", PjmPluginWireCodec.decodeAuthStatus("""{"ok":false}""").error!!)

        assertLocalized("插件返回了无法解析的设备码", PjmPluginWireCodec.decodeDeviceAuth("bad").second!!)
        assertLocalized("设备码响应缺少 userCode", PjmPluginWireCodec.decodeDeviceAuth("""{"ok":true}""").second!!)
        assertLocalized(
            "设备码响应缺少 verificationUri",
            PjmPluginWireCodec.decodeDeviceAuth("""{"ok":true,"userCode":"AB"}""").second!!,
        )

        assertLocalized("插件返回了无法解析的轮询结果", PjmPluginWireCodec.decodePoll("bad").error!!)
        assertLocalized("轮询失败", PjmPluginWireCodec.decodePoll("""{"ok":false}""").error!!)
    }

    @Test
    fun providerCreditsRemoveAndAuthAreTyped() =
        runBlocking {
            assertEquals(null to UiText.StringResource(R.string.plugin_ui_credits_unsupported), provider("bad json").fetchCredits())
            assertEquals(null to UiText.StringResource(R.string.plugin_ui_credits_invalid_format), provider("""{"ok":true}""").fetchCredits())

            val (okRemove, removeErr) = provider("""{"ok":true}""").removeAccount("  ")
            assertFalse(okRemove)
            assertNotNull(removeErr)
            assertLocalized("账号 id 不能为空", removeErr!!)

            // 插件调用返回空串：属于宿主原因，英文下不残留中文
            val (_, emptyErr) = provider("").removeAccount("acc-1")
            assertNotNull(emptyErr)
            assertLocalized("插件返回了空结果", emptyErr!!)
        }

    @Test
    fun manifestAndInstallerFailuresAreLocalized() {
        val problems =
            PjmPluginManifest.validate(
                manifest.copy(
                    id = "BAD ID",
                    allowHosts = listOf("*.example.com"),
                ),
            )
        assertEquals(2, problems.size)
        for (p in problems) {
            assertFalse(en(p).any { it in '\u4e00'..'\u9fff' })
        }
        assertTrue(zh(problems.first()).contains("id 只能用小写字母"))
        assertTrue(en(problems.first()).contains("BAD ID"))

        val invalid = PjmPluginManifestCodec.decode(PjmPluginManifestCodec.encode(manifest).removeSuffix("}") + ",\"extra\":1}")
        assertTrue(invalid is PjmPluginManifestCodec.Parsed.Invalid)
        val problemText = (invalid as PjmPluginManifestCodec.Parsed.Invalid).problem
        assertTrue(zh(problemText).contains("extra"))
        assertFalse(en(problemText).any { it in '\u4e00'..'\u9fff' })

        val installer = PjmPluginInstaller(temp.newFolder("root" + System.nanoTime()))
        val badZip = installer.installFrom(ByteArrayInputStream("not a zip".toByteArray())) as PjmPluginInstaller.Result.Failed
        assertLocalized("插件包缺少 plugin.json", badZip.reason)
    }

    @Test
    fun loaderMissingDexIsLocalized() {
        val loader =
            PjmPluginLoader(
                PjmPluginInstaller(temp.newFolder("l" + System.nanoTime())),
                PluginHttpBridge(),
                PjmPluginSecureStore(app),
            )
        val failed = loader.load(manifest) as PjmPluginLoader.Loaded.Failed
        assertLocalized("插件文件不完整（DEX 缺失）", failed.reason)
        assertEquals(PjmPluginProtocol.MANIFEST_FILE, "plugin.json")
    }
}
