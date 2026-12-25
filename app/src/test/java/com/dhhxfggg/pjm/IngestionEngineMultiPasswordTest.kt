package com.dhhxfggg.pjm

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.ArchiveIngestionRunner
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetPaths
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 多密码重试的隔离性回归测试（#56）。
 *
 * ### 缺陷背景
 * `extractWithRememberedPassword` 逐个试「记住的密码」时，失败的尝试已经通过
 * `onEntry` 把条目写进了实体列表，catch 里只试下一个、不清场。
 * 7z 尤其致命：AES 不校验密码，错误密码解出的乱码能「正常读完」、
 * `digestFileToEntity` 成功入库，之后才因 size 不符抛异常。
 * 于是用户存了 ≥2 个密码、第一个不对时，**乱码文件会和正确解出的文件一起被提交**。
 *
 * ### 本测试钉住的不变量
 * 1. 失败尝试写下的文件必须被物理删除；
 * 2. 失败尝试的实体必须从列表里移除；
 * 3. 后面的候选密码仍能正常命中。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IngestionEngineMultiPasswordTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @org.junit.After
    fun cleanUp() {
        File(CabinetPaths.cabinetRoot(context), CabinetManager.CAT_OTHERS)
            .listFiles()
            ?.filter { it.name.startsWith("garbage-") }
            ?.forEach { it.delete() }
    }

    /** 在资源柜里落一个真实文件，返回对应实体（模拟 digestFileToEntity 的写盘产物） */
    private fun writeEntityFile(name: String): FileEntity {
        val dir = File(CabinetPaths.cabinetRoot(context), CabinetManager.CAT_OTHERS).apply { mkdirs() }
        val file = File(dir, name)
        file.writeBytes(ByteArray(64) { it.toByte() })
        return FileEntity(
            relativePath = CabinetManager.CAT_OTHERS + "/" + name,
            name = name,
            size = file.length(),
            category = CabinetManager.CAT_OTHERS,
            lastModified = System.currentTimeMillis(),
            isImage = false,
            extension = "bin",
            contentHash = null,
        )
    }

    @Test
    fun failedAttemptIsShreddedAndNextCandidateStillWorks() =
        runBlocking {
            val entities = mutableListOf<FileEntity>()
            var usedPassword: String? = null
            var attempt = 0

            val outcome =
                ArchiveIngestionRunner.tryPasswordCandidates(
                    context = context,
                    archiveName = "secret.7z",
                    candidates = listOf("wrongpass", "rightpass"),
                    entities = entities,
                    onAutoPassword = { usedPassword = it },
                ) {
                    attempt++
                    if (attempt == 1) {
                        // 模拟「错误密码解出乱码并已写盘」：写一个实体后报「密码不对」
                        entities.add(writeEntityFile("garbage-first.bin"))
                        throw SevenZipUtils.EncryptedArchiveException("secret.7z")
                    }
                    SevenZipUtils.ExtractOutcome.EXTRACTED
                }

            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertEquals("rightpass", usedPassword)
            assertTrue("失败尝试写下的实体必须从列表里移除", entities.isEmpty())
            assertFalse(
                "失败尝试写下的文件必须被物理删除",
                File(CabinetPaths.cabinetRoot(context), CabinetManager.CAT_OTHERS + "/garbage-first.bin").exists(),
            )
        }

    @Test
    fun lastFailingCandidateIsShreddedBeforeTheErrorIsRaised() =
        runBlocking {
            val entities = mutableListOf<FileEntity>()

            try {
                ArchiveIngestionRunner.tryPasswordCandidates(
                    context = context,
                    archiveName = "secret.7z",
                    candidates = listOf("wrongpass", "wrongpass2"),
                    entities = entities,
                    onAutoPassword = { },
                ) {
                    // 每次尝试都写盘再失败：两次尝试的产物都必须被清掉
                    entities.add(writeEntityFile("garbage-" + it.size + ".bin"))
                    throw SevenZipUtils.EncryptedArchiveException("secret.7z")
                }
                fail("全部候选都失败时必须抛 EncryptedArchiveException 以触发密码弹窗")
            } catch (e: SevenZipUtils.EncryptedArchiveException) {
                assertEquals("secret.7z", e.fileName)
            }
            assertTrue("失败尝试的实体必须全部清空", entities.isEmpty())
            val leftovers =
                File(CabinetPaths.cabinetRoot(context), CabinetManager.CAT_OTHERS)
                    .listFiles()
                    ?.filter { it.name.startsWith("garbage-") }
                    .orEmpty()
            assertTrue("失败尝试写下的文件必须被物理删除，实际残留=$leftovers", leftovers.isEmpty())
        }

    @Test
    fun realEncryptedArchiveFindsTheRightPasswordAmongSeveral() =
        runBlocking {
            val body = "seven zip body"
            val dir = File(context.cacheDir, "multi7z_" + System.nanoTime())
            dir.mkdirs()
            val archive = File(dir, "secret.7z")
            SevenZOutputFile(archive, "rightpass".toCharArray()).use { out ->
                out.setContentCompression(SevenZMethod.LZMA2)
                val e =
                    SevenZArchiveEntry().apply {
                        name = "payload.txt"
                        setSize(body.toByteArray().size.toLong())
                    }
                out.putArchiveEntry(e)
                out.write(body.toByteArray())
                out.closeArchiveEntry()
            }

            val extracted = mutableMapOf<String, String>()
            var usedPassword: String? = null
            val outcome =
                ArchiveIngestionRunner.tryPasswordCandidates(
                    context = context,
                    archiveName = "secret.7z",
                    candidates = listOf("wrongpass", "rightpass"),
                    entities = null,
                    onAutoPassword = { usedPassword = it },
                ) { chars ->
                    SevenZipUtils.extractArchive(
                        context = context,
                        uri = Uri.fromFile(archive),
                        password = chars,
                    ) { name, input -> extracted[name] = input.readBytes().toString(Charsets.UTF_8) }
                }

            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertEquals("rightpass", usedPassword)
            assertTrue("必须解出条目，实际=$extracted", extracted.isNotEmpty())
            assertEquals(body, extracted.values.first())
        }
}
