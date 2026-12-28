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
 * S22：本地导入 .pjmplugin 前必须先看清包内容 —— 只读预览不得写盘，且拒绝规则与真正安装一致。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PjmPluginPreviewTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @get:Rule
    val temp = TemporaryFolder()

    private val validManifest =
        PjmPluginManifest(
            id = "demo.plugin",
            name = "演示插件",
            description = "测试包",
            version = "1.2",
            entryClass = "pjm.plugin.Entry",
            dexFiles = listOf("classes.dex"),
            allowHosts = listOf("api.example.com"),
            capabilities = listOf(PjmPluginManifest.CAPABILITY_AI_PROVIDER),
        )

    private val dexBytes: ByteArray = "dex\n035\u0000".toByteArray(Charsets.ISO_8859_1) + ByteArray(64)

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

    @Test
    fun previewReportsManifestAndDexSizeWithoutWritingDisk() {
        val root = temp.newFolder("preview_root")
        val installer = PjmPluginInstaller(root)
        val bytes =
            zipOf(
                PjmPluginProtocol.MANIFEST_FILE to PjmPluginManifestCodec.encode(validManifest).toByteArray(Charsets.UTF_8),
                "classes.dex" to dexBytes,
                "extra.txt" to "ignored".toByteArray(),
            )
        val preview = installer.preview(ByteArrayInputStream(bytes))
        assertTrue("合法包必须预览成功，实际 $preview", preview is PjmPluginInstaller.Preview.Ok)
        val ok = preview as PjmPluginInstaller.Preview.Ok
        assertEquals(validManifest, ok.manifest)
        assertEquals("只统计实际会安装的 DEX 字节", dexBytes.size.toLong(), ok.dexBytes)
        assertEquals("预览不得向插件目录写入任何文件", 0, root.listFiles()?.size ?: 0)
    }

    @Test
    fun previewRejectsBadPackagesWithReadableReason() {
        val installer = PjmPluginInstaller(temp.newFolder("bad_root"))
        val manifestBytes = PjmPluginManifestCodec.encode(validManifest).toByteArray(Charsets.UTF_8)
        val traversal =
            zipOf(
                PjmPluginProtocol.MANIFEST_FILE to manifestBytes,
                "../evil.dex" to dexBytes,
                "classes.dex" to dexBytes,
            )
        val badDex = zipOf(PjmPluginProtocol.MANIFEST_FILE to manifestBytes, "classes.dex" to "not-a-dex".toByteArray())
        val missingManifest = zipOf("classes.dex" to dexBytes)
        listOf("not a zip".toByteArray(), traversal, badDex, missingManifest).forEachIndexed { index, bytes ->
            val preview = installer.preview(ByteArrayInputStream(bytes))
            assertTrue("第 $index 个坏包必须预览失败", preview is PjmPluginInstaller.Preview.Failed)
            val reason = (preview as PjmPluginInstaller.Preview.Failed).reason.asString(context)
            assertTrue("失败原因必须可读（第 $index 个）：$reason", reason.isNotBlank())
        }
    }

    @Test
    fun installStillWritesValidPackageAfterInspectionRefactor() {
        val root = temp.newFolder("install_root")
        val installer = PjmPluginInstaller(root)
        val bytes =
            zipOf(
                PjmPluginProtocol.MANIFEST_FILE to PjmPluginManifestCodec.encode(validManifest).toByteArray(Charsets.UTF_8),
                "classes.dex" to dexBytes,
                "extra.txt" to "ignored".toByteArray(),
            )
        val result = installer.installFrom(ByteArrayInputStream(bytes))
        assertTrue("合法包必须安装成功，实际 $result", result is PjmPluginInstaller.Result.Ok)
        assertEquals(validManifest, installer.find("demo.plugin"))
        assertTrue("未声明的条目不得落盘", !java.io.File(root, "demo.plugin/extra.txt").exists())
    }
}
