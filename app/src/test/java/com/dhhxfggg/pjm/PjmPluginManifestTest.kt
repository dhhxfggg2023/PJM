package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifest
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifestCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * 通用插件 manifest 的编解码与校验守卫。
 *
 * manifest 是宿主唯一信任的声明：字段名拼错不能安静地退化成「空权限」，
 * 越界的 id / dex 文件名 / 主机白名单也不能放过去。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PjmPluginManifestTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    private fun localized(locale: Locale): Context {
        val cfg = Configuration(app.resources.configuration).apply { setLocale(locale) }
        return app.createConfigurationContext(cfg)
    }

    private val valid =
        PjmPluginManifest(
            id = "demo.plugin",
            name = "演示插件",
            description = "一个仅用于测试的通用插件",
            version = "1.0.0",
            entryClass = "pjm.plugin.Entry",
            dexFiles = listOf("classes.dex"),
            allowHosts = listOf("api.example.com"),
            capabilities = listOf(PjmPluginManifest.CAPABILITY_AI_PROVIDER),
        )

    @Test
    fun validManifestRoundTrips() {
        val parsed = PjmPluginManifestCodec.decode(PjmPluginManifestCodec.encode(valid))
        assertTrue("合法 manifest 必须解析成功：$parsed", parsed is PjmPluginManifestCodec.Parsed.Ok)
        assertEquals(valid, (parsed as PjmPluginManifestCodec.Parsed.Ok).manifest)
        assertTrue(PjmPluginManifest.validate(valid).isEmpty())
    }

    @Test
    fun unknownFieldIsRejected() {
        val raw = PjmPluginManifestCodec.encode(valid).removeSuffix("}") + ",\"allowHostz\":[]}"
        val parsed = PjmPluginManifestCodec.decode(raw)
        assertTrue("未知字段必须被拒绝，不能静默变成空权限", parsed is PjmPluginManifestCodec.Parsed.Invalid)
        val problem = (parsed as PjmPluginManifestCodec.Parsed.Invalid).problem
        assertTrue(problem.asString(localized(Locale.SIMPLIFIED_CHINESE)).contains("allowHostz"))
        assertTrue(problem.asString(localized(Locale.ENGLISH)).contains("allowHostz"))
    }

    @Test
    fun malformedJsonIsRejected() {
        assertTrue(PjmPluginManifestCodec.decode("") is PjmPluginManifestCodec.Parsed.Invalid)
        assertTrue(PjmPluginManifestCodec.decode("[]") is PjmPluginManifestCodec.Parsed.Invalid)
        assertTrue(PjmPluginManifestCodec.decode("{") is PjmPluginManifestCodec.Parsed.Invalid)
    }

    @Test
    fun validateRejectsUnsafeIdsDexAndHosts() {
        val problems =
            PjmPluginManifest
                .validate(
                    valid.copy(
                        id = "../escape",
                        entryClass = "bad-name",
                        dexFiles = listOf("../evil.dex"),
                        allowHosts = listOf("https://api.example.com/v1", "*"),
                        capabilities = listOf("file-system"),
                    ),
                ).map { it.asString(localized(Locale.SIMPLIFIED_CHINESE)) }
        assertTrue("非法 id 必须被拦", problems.any { it.contains("id ") })
        assertTrue("非法入口类名必须被拦", problems.any { it.contains("entryClass") })
        assertTrue("带路径的 dex 名必须被拦", problems.any { it.contains("dexFiles") })
        assertTrue("带协议/通配符的主机必须被拦", problems.any { it.contains("allowHosts") && it.contains("通配符") })
        assertTrue("未知能力必须被拦", problems.any { it.contains("capabilities") })
    }

    @Test
    fun hostNormalizationStripsPortAndTrailingDot() {
        assertEquals("api.example.com", PjmPluginManifest.normalizeHost("API.Example.COM.:443"))
        assertEquals("[::1]", PjmPluginManifest.normalizeHost("[::1]:8080"))
        assertEquals(null, PjmPluginManifest.normalizeHost("  "))
    }
}
