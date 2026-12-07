package com.dhhxfggg.pjm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.ArchiveBrowser
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 压缩包**只读浏览**的回归测试（[ArchiveBrowser]）。
 *
 * 这里锁的是三件容易被「看起来能跑」掩盖的事：
 * 1. **层级还原**：多数 zip 不写目录条目，只靠 `a/b/c.txt` 这种扁平路径。
 *    浏览器必须凭路径推导出 `a/`、`a/b/` 两层，否则用户进去只看到一坨文件名；
 * 2. **不透明兜底**：加密包没密码时要给出「需要密码」这个可重试的原因，
 *    而不是「损坏」——后者会把用户引向删包重下；
 * 3. **按需解单个条目**：浏览的全部价值就在于此（不解整包）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArchiveBrowserTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun tempDir(tag: String): File =
        File(context.cacheDir, "${tag}_${System.nanoTime()}").apply {
            mkdirs()
        }

    /** 用 zip4j 造包；[entryNames] 是包内路径，内容取路径本身便于断言 */
    private fun buildZip(
        dir: File,
        entryNames: List<String>,
        password: String? = null,
    ): File {
        val file = File(dir, "sample.zip")
        val zip = if (password != null) ZipFile(file, password.toCharArray()) else ZipFile(file)
        entryNames.forEach { name ->
            val params =
                ZipParameters().apply {
                    fileNameInZip = name
                    if (password != null) {
                        isEncryptFiles = true
                        encryptionMethod = EncryptionMethod.AES
                    }
                }
            zip.addStream(name.toByteArray().inputStream(), params)
        }
        return file
    }

    private fun build7z(
        dir: File,
        entries: Map<String, String>,
    ): File {
        val file = File(dir, "sample.7z")
        SevenZOutputFile(file).use { out ->
            out.setContentCompression(SevenZMethod.LZMA2)
            entries.forEach { (name, body) ->
                val bytes = body.toByteArray()
                out.putArchiveEntry(
                    SevenZArchiveEntry().apply {
                        this.name = name
                        setSize(bytes.size.toLong())
                    },
                )
                out.write(bytes)
                out.closeArchiveEntry()
            }
        }
        return file
    }

    private fun okEntries(listing: ArchiveBrowser.Listing): List<ArchiveBrowser.ArchiveEntry> {
        assertTrue("期望 Listing.Ok，实际=$listing", listing is ArchiveBrowser.Listing.Ok)
        return (listing as ArchiveBrowser.Listing.Ok).entries
    }

    @Test
    fun listsFlatZipEntryNames() {
        val zip =
            buildZip(
                tempDir("flat"),
                listOf("a.txt", "b.jpg", "notes/c.md", "notes/deep/d.png"),
            )
        val entries = okEntries(ArchiveBrowser.list(zip))
        val paths = entries.map { it.path }.toSet()
        assertEquals(setOf("a.txt", "b.jpg", "notes/c.md", "notes/deep/d.png"), paths)
    }

    @Test
    fun childEntriesSynthesizesMissingDirectories() {
        // 关键用例：这些条目里没有一个显式的目录条目，
        // 根目录仍必须列出 a.txt / b.jpg 两个文件 + notes 一个目录。
        val zip =
            buildZip(
                tempDir("synth"),
                listOf("a.txt", "b.jpg", "notes/c.md", "notes/deep/d.png"),
            )
        val entries = okEntries(ArchiveBrowser.list(zip))

        val root = ArchiveBrowser.childEntries(entries, "")
        assertEquals(listOf("notes", "a.txt", "b.jpg"), root.map { it.name })
        assertTrue("notes 必须是目录", root.first().isDirectory)
        assertEquals("notes/", root.first().path)

        val notes = ArchiveBrowser.childEntries(entries, "notes")
        assertEquals(listOf("deep", "c.md"), notes.map { it.name })

        val deep = ArchiveBrowser.childEntries(entries, "notes/deep")
        assertEquals(listOf("d.png"), deep.map { it.name })
        assertFalse(deep.first().isDirectory)
        assertEquals("d.png", deep.first().name)
    }

    @Test
    fun childEntriesDeduplicatesRealAndSyntheticDirectory() {
        // 显式写了 notes/ 目录条目，同时又有 notes/c.md —— 两种来源都指向同一个目录，
        // 不去重就会在列表里出现两个 notes。
        val zip = buildZip(tempDir("dup"), listOf("notes/", "notes/c.md", "notes/"))
        val entries = okEntries(ArchiveBrowser.list(zip))
        val root = ArchiveBrowser.childEntries(entries, "")
        assertEquals(listOf("notes"), root.map { it.name })
    }

    @Test
    fun childEntriesIgnoresSiblingWithSharedPrefix() {
        // "ab.txt" 不能因为前缀匹配被算进 "a" 目录：这个 bug 会让人进目录后文件消失。
        val zip = buildZip(tempDir("prefix"), listOf("ab.txt", "a/x.txt"))
        val entries = okEntries(ArchiveBrowser.list(zip))
        val root = ArchiveBrowser.childEntries(entries, "")
        assertEquals(listOf("a", "ab.txt"), root.map { it.name })
        assertEquals(listOf("x.txt"), ArchiveBrowser.childEntries(entries, "a").map { it.name })
    }

    @Test
    fun childEntriesOfLeafDirectoryIsEmpty() {
        val zip = buildZip(tempDir("leaf"), listOf("a/x.txt"))
        val entries = okEntries(ArchiveBrowser.list(zip))
        assertTrue(ArchiveBrowser.childEntries(entries, "a/x.txt").isEmpty())
    }

    @Test
    fun extractsSingleZipEntryWithoutUnpackingOthers() {
        val dir = tempDir("extract")
        val zip = buildZip(dir, listOf("a.txt", "nested/big.bin"))
        val out = File(dir, "out.txt")
        assertEquals(ArchiveBrowser.ExtractResult.Ok, ArchiveBrowser.extractEntry(zip, "a.txt", out))
        assertEquals("a.txt", out.readText())

        // 解第二个条目：证明每次都是独立按需读，不依赖上一轮状态
        val out2 = File(dir, "out2.bin")
        assertEquals(ArchiveBrowser.ExtractResult.Ok, ArchiveBrowser.extractEntry(zip, "nested/big.bin", out2))
        assertEquals("nested/big.bin", out2.readText())
    }

    @Test
    fun extractMissingEntryFailsAndLeavesNoFile() {
        val dir = tempDir("missing")
        val zip = buildZip(dir, listOf("a.txt"))
        val out = File(dir, "nope.txt")
        assertEquals(ArchiveBrowser.ExtractResult.Failed, ArchiveBrowser.extractEntry(zip, "nope.txt", out))
        assertFalse("失败必须不留半截文件", out.exists())
    }

    @Test
    fun encryptedZipStillListsEntriesWithoutPassword() {
        // 关键行为：数据加密的 zip（最常见的那种）文件名是**明文**，
        // 因此不给密码也必须能列出目录 —— 文件管理器就是这么做的。
        // 旧实现用 zip4j 的 isEncrypted 提前拦截，直接把这类包拒之门外，
        // 用户连里面有几个文件都看不到。
        val zip = buildZip(tempDir("enclist"), listOf("secret.txt", "docs/a.md"), password = "s3cret")
        val listing = ArchiveBrowser.list(zip)
        assertTrue("数据加密的 zip 必须仍能列目录，实际=$listing", listing is ArchiveBrowser.Listing.Ok)
        val ok = listing as ArchiveBrowser.Listing.Ok
        assertEquals(setOf("secret.txt", "docs/a.md"), ok.entries.map { it.path }.toSet())
        assertTrue("必须标记为加密，界面据此在点开时索要密码", ok.encrypted)
    }

    @Test
    fun encryptedEntryWithoutPasswordReportsNeedPassword() {
        // 「需要密码」与「已损坏」是两条完全不同的用户出路：
        // 前者让用户输密码，后者让用户重下。混在一起等于把用户带错方向。
        val dir = tempDir("encneed")
        val zip = buildZip(dir, listOf("secret.txt"), password = "s3cret")
        val out = File(dir, "secret-out.txt")
        val result = ArchiveBrowser.extractEntry(zip, "secret.txt", out)
        assertEquals(
            "无密码解加密条目必须报告需要密码，实际=$result",
            ArchiveBrowser.ExtractResult.NeedPassword,
            result,
        )
        assertFalse("没解出来就不该留下半截文件", out.exists())
    }

    @Test
    fun wrongPasswordAlsoReportsNeedPassword() {
        val dir = tempDir("encwrong")
        val zip = buildZip(dir, listOf("secret.txt"), password = "s3cret")
        val out = File(dir, "out.txt")
        assertEquals(
            ArchiveBrowser.ExtractResult.NeedPassword,
            ArchiveBrowser.extractEntry(zip, "secret.txt", out, password = "wrong"),
        )
    }

    @Test
    fun savedPasswordIsTriedWithoutPrompting() {
        // 密码本的核心价值：同一个包第二次浏览不该再问一遍密码
        val dir = tempDir("encsaved")
        val zip = buildZip(dir, listOf("secret.txt"), password = "s3cret")
        val out = File(dir, "out.txt")
        val hits = mutableListOf<String>()
        val result =
            ArchiveBrowser.extractEntryWithSavedPassword(
                archive = zip,
                entryPath = "secret.txt",
                target = out,
                explicitPassword = null,
                savedPasswords = listOf("other", "s3cret"),
                onPasswordHit = { hits += it },
            )
        assertEquals(ArchiveBrowser.ExtractResult.Ok, result)
        assertEquals("secret.txt", out.readText())
        assertEquals("命中后必须上报，界面据此把密码挪到队首", listOf("s3cret"), hits)
    }

    @Test
    fun savedPasswordMissFallsBackToNeedPassword() {
        // 密码本里都是错的时候，要如实报告「需要密码」，而不是「文件坏了」
        val dir = tempDir("encmiss")
        val zip = buildZip(dir, listOf("secret.txt"), password = "s3cret")
        val out = File(dir, "out.txt")
        val result =
            ArchiveBrowser.extractEntryWithSavedPassword(
                archive = zip,
                entryPath = "secret.txt",
                target = out,
                explicitPassword = null,
                savedPasswords = listOf("a", "b"),
            )
        assertEquals(ArchiveBrowser.ExtractResult.NeedPassword, result)
    }

    @Test
    fun unencryptedEntryWorksWithEmptyPasswordBook() {
        // **回归用例**：修复前的 extractEntryWithSavedPassword 在「密码本为空」时
        // 直接返回 Failed，根本不尝试无密码解压 —— 于是未加密的包被报成
        // 「解不出这个文件：可能已损坏」。实测就是这样：上一版能打开，加了密码本反而打不开。
        val dir = tempDir("plainbook")
        val zip = buildZip(dir, listOf("plain.txt"))
        val out = File(dir, "out.txt")
        val result =
            ArchiveBrowser.extractEntryWithSavedPassword(
                archive = zip,
                entryPath = "plain.txt",
                target = out,
                explicitPassword = null,
                savedPasswords = emptyList(),
            )
        assertEquals(ArchiveBrowser.ExtractResult.Ok, result)
        assertEquals("plain.txt", out.readText())
    }

    @Test
    fun unencryptedEntryIgnoresWrongSavedPasswords() {
        // 密码本里有无关的密码时，未加密的条目仍要能直接打开 ——
        // 不能因为"有密码可试"就先拿错密码去开一个不需要密码的文件
        val dir = tempDir("plainwithmiss")
        val zip = buildZip(dir, listOf("plain.txt"))
        val out = File(dir, "out.txt")
        var hit: String? = null
        val result =
            ArchiveBrowser.extractEntryWithSavedPassword(
                archive = zip,
                entryPath = "plain.txt",
                target = out,
                explicitPassword = null,
                savedPasswords = listOf("wrong-a", "wrong-b"),
                onPasswordHit = { hit = it },
            )
        assertEquals(ArchiveBrowser.ExtractResult.Ok, result)
        assertEquals("plain.txt", out.readText())
        // 没有用到任何密码，就不得上报命中（否则会把错密码当成有效密码记住）
        assertEquals(null, hit)
    }

    @Test
    fun encryptedZipWithPasswordListsAndExtracts() {
        val dir = tempDir("encok")
        val zip = buildZip(dir, listOf("secret.txt"), password = "s3cret")
        val entries = okEntries(ArchiveBrowser.list(zip, password = "s3cret"))
        assertEquals(listOf("secret.txt"), entries.map { it.path })

        val out = File(dir, "secret-out.txt")
        assertEquals(ArchiveBrowser.ExtractResult.Ok, ArchiveBrowser.extractEntry(zip, "secret.txt", out, password = "s3cret"))
        assertEquals("secret.txt", out.readText())
    }

    @Test
    fun listsAndExtractsSevenZip() {
        val dir = tempDir("7z")
        val file = build7z(dir, mapOf("readme.md" to "hello 7z", "docs/a.txt" to "nested"))
        val entries = okEntries(ArchiveBrowser.list(file))
        assertEquals(setOf("readme.md", "docs/a.txt"), entries.map { it.path }.toSet())

        val root = ArchiveBrowser.childEntries(entries, "")
        assertEquals(listOf("docs", "readme.md"), root.map { it.name })

        val out = File(dir, "readme-out.md")
        assertEquals(ArchiveBrowser.ExtractResult.Ok, ArchiveBrowser.extractEntry(file, "readme.md", out))
        assertEquals("hello 7z", out.readText())
    }

    @Test
    fun unsupportedExtensionAndMissingFileFailCleanly() {
        val dir = tempDir("bad")
        val tar = File(dir, "plain.tar").apply { writeText("not really a tar") }
        assertTrue(ArchiveBrowser.list(tar) is ArchiveBrowser.Listing.Failed)
        assertTrue(ArchiveBrowser.list(File(dir, "absent.zip")) is ArchiveBrowser.Listing.Failed)
    }

    @Test
    fun corruptZipFailsWithoutThrowing() {
        // 损坏的 zip 必须变成可展示的 Failed，绝不能把异常抛到界面线程上。
        val dir = tempDir("corrupt")
        val broken = File(dir, "broken.zip").apply { writeBytes(ByteArray(512) { 0x41 }) }
        val listing = ArchiveBrowser.list(broken)
        assertTrue("损坏包必须返回 Failed，实际=$listing", listing is ArchiveBrowser.Listing.Failed)
    }

    @Test
    fun entryNameAndParentPath() {
        ArchiveBrowser.ArchiveEntry("photos/2024/a.jpg", 10, false).let {
            assertEquals("a.jpg", it.name)
            assertEquals("photos/2024", it.parentPath)
        }
        ArchiveBrowser.ArchiveEntry("a.jpg", 10, false).let {
            assertEquals("a.jpg", it.name)
            assertEquals("", it.parentPath)
        }
        // 目录条目常以 / 结尾：名字不许带着斜杠
        ArchiveBrowser.ArchiveEntry("photos/2024/", 0, true).let {
            assertEquals("2024", it.name)
            assertEquals("photos", it.parentPath)
        }
    }

    @Test
    fun backslashPathsAreNormalizedSoHierarchySurvives() {
        // 实测缺陷：Windows 上的工具（.NET Compress-Archive 等）会把 `\` 原样写进 zip 条目名。
        // 不归一化的话整棵树退化成平铺一层，用户看到 `chapters\chapter1.txt` 这种串。
        val dir = tempDir("backslash")
        val file = File(dir, "win.zip")
        val zip = ZipFile(file)
        listOf("chapters\\chapter1.txt", "chapters\\extra\\note.txt", "readme.md").forEach { name ->
            zip.addStream(
                name.toByteArray().inputStream(),
                ZipParameters().apply { fileNameInZip = name },
            )
        }

        val entries = okEntries(ArchiveBrowser.list(file))
        assertEquals("readme.md", entries.first { it.path == "readme.md" }.path)
        val root = ArchiveBrowser.childEntries(entries, "")
        assertEquals(listOf("chapters", "readme.md"), root.map { it.name })
        assertEquals(
            listOf("extra", "chapter1.txt"),
            ArchiveBrowser.childEntries(entries, "chapters").map { it.name },
        )
        assertEquals(
            listOf("note.txt"),
            ArchiveBrowser.childEntries(entries, "chapters/extra").map { it.name },
        )

        // 取字节时必须反查到真实条目名（包里存的仍是 `\`），不能拿归一化名直接查
        val out = File(dir, "chapter1.txt")
        assertEquals("归一化路径必须仍能解出内容", ArchiveBrowser.ExtractResult.Ok, ArchiveBrowser.extractEntry(file, "chapters/chapter1.txt", out))
        assertEquals("chapters\\chapter1.txt", out.readText())
    }
}
