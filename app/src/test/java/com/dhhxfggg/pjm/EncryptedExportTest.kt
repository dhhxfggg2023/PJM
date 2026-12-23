package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.CacheCleanup
import com.dhhxfggg.pjm.domain.util.EncryptedExport
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.AesVersion
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * O4 带密码加密导出回归测试。
 *
 * 旧行为：分享只能把原文件明文发出去，没有带密码加密的选项。
 * 现在：分享菜单并排提供「直接分享」与「导出带密码加密包」，后者用 zip4j 写 AES-256（AE-2）加密 ZIP，
 * 落到 FileProvider 暴露的 encrypted_exports 缓存目录，24 小时 TTL 回收；不触碰 .pjm 容器格式。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EncryptedExportTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val exportDir: File get() = File(context.cacheDir, "encrypted_exports")
    private lateinit var work: File

    @Before
    fun setUp() {
        exportDir.deleteRecursively()
        work = File(context.cacheDir, "enc-export-src-" + System.nanoTime()).apply { mkdirs() }
    }

    @After
    fun tearDown() {
        exportDir.deleteRecursively()
        work.deleteRecursively()
    }

    private fun src(
        name: String,
        text: String,
    ): File = File(work, name).apply { writeText(text, Charsets.UTF_8) }

    @Test
    fun exportCreatesAes256ZipInExposedCacheDirThatOnlySamePasswordCanOpen() =
        runBlocking {
            val doc = src("report.txt", "alpha-secret-body")
            val media = File(work, "clip.mp4").apply { writeBytes(ByteArray(8192) { (it % 251).toByte() }) }
            val password = "s3cret-pass"
            val zip =
                EncryptedExport
                    .export(
                        context = context,
                        entries = listOf(EncryptedExport.Entry(doc, "报告.txt"), EncryptedExport.Entry(media, "clip.mp4")),
                        password = password,
                    ).getOrThrow()
            assertTrue("导出文件必须存在", zip.isFile)
            assertEquals("必须落在 file_paths.xml 暴露的 encrypted_exports 目录", exportDir.absolutePath, zip.parentFile?.absolutePath)
            assertTrue("扩展名应为 .zip：${zip.name}", zip.name.endsWith(".zip"))
            // 明文绝不能出现在密文文件里（STORE + 加密也要真的加密数据）
            val raw = zip.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse("加密包中不得出现明文内容", raw.contains("alpha-secret-body"))

            ZipFile(zip, password.toCharArray()).use { zf ->
                val headers = zf.fileHeaders
                assertEquals("两个条目都必须进包", 2, headers.size)
                assertEquals(setOf("报告.txt", "clip.mp4"), headers.map { it.fileName }.toSet())
                headers.forEach { h ->
                    assertTrue("${h.fileName} 必须加密", h.isEncrypted)
                    assertEquals("必须使用 AES 加密", EncryptionMethod.AES, h.encryptionMethod)
                    assertEquals("必须 AES-256", AesKeyStrength.KEY_STRENGTH_256, h.aesExtraDataRecord?.aesKeyStrength)
                    assertEquals("必须 AE-2（不泄露明文 CRC）", AesVersion.TWO, h.aesExtraDataRecord?.aesVersion)
                }
                val textHeader = headers.first { it.fileName == "报告.txt" }
                val decoded = zf.getInputStream(textHeader).use { it.readBytes().toString(Charsets.UTF_8) }
                assertEquals("alpha-secret-body", decoded)
                val mediaHeader = headers.first { it.fileName == "clip.mp4" }
                val mediaBytes = zf.getInputStream(mediaHeader).use { it.readBytes() }
                assertEquals(8192, mediaBytes.size)
            }

            // 错误密码必须解不开（zip4j 在读取条目时校验 AES 认证）
            val wrong =
                runCatching {
                    ZipFile(zip, "wrong-password".toCharArray()).use { zf ->
                        val header = zf.fileHeaders.first { it.fileName == "报告.txt" }
                        zf.getInputStream(header).use { it.readBytes() }
                    }
                }
            assertTrue("错误密码必须无法解出内容", wrong.isFailure)
        }

    @Test
    fun unsafeAndDuplicateEntryNamesAreSanitizedAndDeduplicated() {
        val names =
            EncryptedExport.uniqueEntryNames(
                listOf("report.txt", "report.txt", "report.txt", "../../etc/passwd", "..\\..\\passwd", ""),
            )
        assertEquals(listOf("report.txt", "report_2.txt", "report_3.txt", "passwd", "passwd_2", "file"), names)
        names.forEach { name ->
            assertFalse("条目名不得含路径分隔符：$name", name.contains('/') || name.contains('\\'))
            assertFalse("条目名不得为 ..：$name", name == ".." || name == ".")
        }
        assertEquals("大小写不敏感去重（Windows 解压不互相覆盖）", listOf("Report.txt", "report_2.txt"), EncryptedExport.uniqueEntryNames(listOf("Report.txt", "report.txt")))
    }

    @Test
    fun exportSanitizesTraversalNamesInsideZip() =
        runBlocking {
            val a = src("a.txt", "first")
            val b = src("b.txt", "second")
            val zip =
                EncryptedExport
                    .export(
                        context,
                        listOf(EncryptedExport.Entry(a, "../../evil/a.txt"), EncryptedExport.Entry(b, "../../evil/a.txt")),
                        "s3cret-pass",
                    ).getOrThrow()
            ZipFile(zip, "s3cret-pass".toCharArray()).use { zf ->
                assertEquals(listOf("a.txt", "a_2.txt"), zf.fileHeaders.map { it.fileName })
            }
        }

    @Test
    fun passwordPolicyRejectsTooShortOrTooLongAndExportLeavesNothing() =
        runBlocking {
            assertEquals(EncryptedExport.PasswordProblem.TooShort, EncryptedExport.validatePassword(""))
            assertEquals(EncryptedExport.PasswordProblem.TooShort, EncryptedExport.validatePassword("12345"))
            assertNull(EncryptedExport.validatePassword("123456"))
            assertNull(EncryptedExport.validatePassword("a".repeat(EncryptedExport.MAX_PASSWORD_LENGTH)))
            assertEquals(
                EncryptedExport.PasswordProblem.TooLong,
                EncryptedExport.validatePassword("a".repeat(EncryptedExport.MAX_PASSWORD_LENGTH + 1)),
            )
            val a = src("a.txt", "content")
            val weak = EncryptedExport.export(context, listOf(EncryptedExport.Entry(a, "a.txt")), "123")
            assertTrue("弱密码必须被拒绝", weak.isFailure)
            val leftovers = exportDir.listFiles()?.toList().orEmpty()
            assertTrue("被拒绝时不得留下任何文件：$leftovers", leftovers.isEmpty())
        }

    @Test
    fun failedExportLeavesNoPartialZipOrTempFile() =
        runBlocking {
            val a = src("a.txt", "content")
            val missing = File(work, "missing.bin")
            val result =
                EncryptedExport.export(
                    context,
                    listOf(EncryptedExport.Entry(a, "a.txt"), EncryptedExport.Entry(missing, "missing.bin")),
                    "s3cret-pass",
                )
            assertTrue("有文件读不到时导出必须失败", result.isFailure)
            val leftovers = exportDir.listFiles()?.toList().orEmpty()
            assertTrue("失败后不得留下半成品或临时文件：$leftovers", leftovers.isEmpty())
        }

    @Test
    fun staleExportsAreReclaimedWhileFreshOnesAreKept() =
        runBlocking {
            val now = System.currentTimeMillis()
            exportDir.mkdirs()
            val stale = File(exportDir, "pjm-encrypted-stale.zip").apply { writeText("stale") }
            stale.setLastModified(now - EncryptedExport.EXPORT_TTL_MS - 60_000L)
            val fresh = File(exportDir, "pjm-encrypted-fresh.zip").apply { writeText("fresh") }
            val a = src("a.txt", "content")
            val out = EncryptedExport.export(context, listOf(EncryptedExport.Entry(a, "a.txt")), "s3cret-pass").getOrThrow()
            assertFalse("超过 24 小时的旧加密包应在下次导出时回收", stale.exists())
            assertTrue("24 小时内可能仍被接收方读取，必须保留", fresh.exists())
            assertTrue(out.exists())

            // 清缓存与导出共用同一套 24h TTL 口径：新鲜的加密包不删，陈旧的才计入可清理占用
            val cacheDir = File(context.cacheDir, "cache-cleanup-enc-" + System.nanoTime()).apply { mkdirs() }
            try {
                val keep =
                    File(cacheDir, "encrypted_exports/fresh.zip").apply {
                        parentFile?.mkdirs()
                        writeText("keep")
                    }
                val old =
                    File(cacheDir, "encrypted_exports/old.zip").apply {
                        parentFile?.mkdirs()
                        writeText("old")
                    }
                old.setLastModified(now - CacheCleanup.SHARED_TTL_MS - 60_000L)
                assertEquals("只统计超过 24 小时的陈旧加密包", old.length(), CacheCleanup.clearableBytes(cacheDir, now))
                CacheCleanup.clear(cacheDir, now)
                assertFalse(old.exists())
                assertTrue("正在分享的新加密包绝不能被清缓存删掉", keep.exists())
            } finally {
                cacheDir.deleteRecursively()
            }
        }

    @Test
    fun exportDirIsExposedToFileProviderAndMenusOfferEncryptedExport() {
        val paths = File("src/main/res/xml/file_paths.xml").readText(Charsets.UTF_8)
        assertTrue("file_paths.xml 必须暴露 encrypted_exports，否则 FileProvider 无法生成分享 URI", paths.contains("path=\"encrypted_exports/\""))

        fun read(path: String) = File("src/main/java/com/dhhxfggg/pjm/$path").readText(Charsets.UTF_8)
        val viewer = read("ui/screen/viewer/FileViewerScreen.kt")
        assertTrue("文件库分享入口必须并排提供直接分享与加密导出", viewer.contains("EncryptedExportDialogs(") && viewer.contains("shareChoiceVisible = true"))
        val shareHost = read("ui/share/EncryptedExportShare.kt")
        assertTrue("弹窗宿主必须同时呈现方式选择与口令输入", shareHost.contains("ShareChoiceDialog(") && shareHost.contains("EncryptedExportPasswordDialog("))
        val discovery = read("ui/screen/discovery/DiscoveryScreen.kt")
        assertTrue("发现页分享菜单必须提供加密导出入口", discovery.contains("R.string.encrypted_export_action") && discovery.contains("EncryptedExportDialogs("))
        val actions = read("ui/share/EncryptedExportShare.kt")
        assertTrue("加密导出必须复用 EncryptedExport 并以 application/zip 打开系统分享", actions.contains("EncryptedExport.export(") && actions.contains("\"application/zip\""))
        val strings = File("src/main/res/values/strings.xml").readText(Charsets.UTF_8)
        val stringsEn = File("src/main/res/values-en/strings.xml").readText(Charsets.UTF_8)
        listOf("share_choice_title", "share_choice_plain", "encrypted_export_action", "encrypted_export_confirm", "encrypted_export_failed").forEach { key ->
            assertTrue("缺中文资源 $key", strings.contains("name=\"$key\""))
            assertTrue("缺英文资源 $key", stringsEn.contains("name=\"$key\""))
        }
    }
}
