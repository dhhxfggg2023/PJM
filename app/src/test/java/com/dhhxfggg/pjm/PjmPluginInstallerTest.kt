package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.plugin.PjmPluginInstaller
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifest
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifestCodec
import com.dhhxfggg.pjm.domain.plugin.PjmPluginProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 插件包导入的白名单与防穿越守卫。
 * 只认根目录普通文件名 + 合法 DEX 头，坏包不留半成品。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PjmPluginInstallerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @get:Rule
    val temp = TemporaryFolder()

    private val validManifest =
        PjmPluginManifest(
            id = "demo.plugin",
            name = "演示",
            description = "测试包",
            version = "1",
            entryClass = "pjm.plugin.Entry",
            dexFiles = listOf("classes.dex"),
            allowHosts = listOf("api.example.com"),
            capabilities = listOf(PjmPluginManifest.CAPABILITY_AI_PROVIDER),
        )

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray =
        ByteArrayOutputStream().use { out ->
            ZipOutputStream(out).use { zip ->
                entries.forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            out.toByteArray()
        }

    private fun install(bytes: ByteArray): PjmPluginInstaller.Result = PjmPluginInstaller(temp.newFolder("r" + System.nanoTime())).installFrom(ByteArrayInputStream(bytes))

    @Test
    fun validPackageInstallsAndUninstalls() {
        val root = temp.newFolder("root")
        val installer = PjmPluginInstaller(root)
        val dex = "dex\n035\u0000".toByteArray(Charsets.ISO_8859_1) + ByteArray(64)
        val bytes =
            zipOf(
                PjmPluginProtocol.MANIFEST_FILE to PjmPluginManifestCodec.encode(validManifest).toByteArray(Charsets.UTF_8),
                "classes.dex" to dex,
                "extra.txt" to "ignored".toByteArray(),
            )
        val result = installer.installFrom(ByteArrayInputStream(bytes))
        assertTrue(result is PjmPluginInstaller.Result.Ok)
        assertEquals(validManifest, installer.find("demo.plugin"))
        assertTrue(!java.io.File(root, "demo.plugin/extra.txt").exists())
        assertTrue(installer.uninstall("demo.plugin"))
        assertEquals(null, installer.find("demo.plugin"))
    }

    @Test
    fun badZipAndMissingManifestAreRejected() {
        assertTrue(install("not a zip".toByteArray()) is PjmPluginInstaller.Result.Failed)
        assertTrue(
            install(zipOf("classes.dex" to "dex\n035\u0000".toByteArray(Charsets.ISO_8859_1))) is PjmPluginInstaller.Result.Failed,
        )
    }

    @Test
    fun pathTraversalEntryIsRejected() {
        val bytes =
            zipOf(
                PjmPluginProtocol.MANIFEST_FILE to PjmPluginManifestCodec.encode(validManifest).toByteArray(Charsets.UTF_8),
                "../evil.dex" to "dex\n035\u0000".toByteArray(Charsets.ISO_8859_1),
                "classes.dex" to "dex\n035\u0000".toByteArray(Charsets.ISO_8859_1),
            )
        assertTrue("路径穿越条目必须拒装", install(bytes) is PjmPluginInstaller.Result.Failed)
    }

    @Test
    fun nonDexHeaderIsRejected() {
        val bytes =
            zipOf(
                PjmPluginProtocol.MANIFEST_FILE to PjmPluginManifestCodec.encode(validManifest).toByteArray(Charsets.UTF_8),
                "classes.dex" to "not-a-dex".toByteArray(),
            )
        val result = install(bytes)
        assertTrue("非 DEX 头必须拒装", result is PjmPluginInstaller.Result.Failed)
        assertTrue((result as PjmPluginInstaller.Result.Failed).reason.asString(context).contains("DEX"))
    }
}
