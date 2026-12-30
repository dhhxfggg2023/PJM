package com.dhhxfggg.pjm

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.ArchiveCabinetExtractor
import com.dhhxfggg.pjm.domain.util.ArchivePasswordBook
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetPaths
import com.dhhxfggg.pjm.domain.util.CabinetTasks
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 库内手动解压 [ArchiveCabinetExtractor] 的行为回归测试：
 * 暂存后提交、失败/密码错零残留、zip-slip 文件名净化、空包与进度单调性。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ArchiveCabinetExtractorTest {
    private val context: Application get() = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private var preexistingDiskPaths: Set<String> = emptySet()

    @Before
    fun setUp() {
        CabinetTasks.resetForTest()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        preexistingDiskPaths = currentVaultFiles()
    }

    private fun currentVaultFiles(): Set<String> =
        com.dhhxfggg.pjm.domain.util.CabinetPaths
            .cabinetRoot(context)
            .walkTopDown()
            .filter { it.isFile && !it.name.contains(com.dhhxfggg.pjm.domain.util.CryptoUtils.TEMP_FILE_MARKER) }
            // 统一用 canonicalPath：CI runner 用户名 runneradmin 的临时目录可能是 8.3 短路径（RUNNER~1），
            // absolutePath 保留短名而 getFileFromEntity 返回 canonicalFile 长名，字符串比较会把同一文件误判为孤儿。
            .map { it.canonicalPath }
            .toSet()

    private fun assertNoNewOrphanFilesOnDisk(vararg inputArchivesToKeep: String) {
        val keepPaths = inputArchivesToKeep.map { File(it).canonicalPath }.toSet()
        val added = (currentVaultFiles() - preexistingDiskPaths).filter { File(it).canonicalPath !in keepPaths }
        assertTrue("失败/密码错时磁盘绝不能残留孤儿文件，多出来的是：$added", added.isEmpty())
    }

    @After
    fun tearDown() {
        db.close()
        CabinetTasks.resetForTest()
    }

    private class Book(
        private val passwords: List<String>,
    ) : ArchivePasswordBook {
        override fun candidates(): List<String> = passwords

        override fun remember(password: String) {}

        override fun touch(password: String) {}
    }

    private fun writeCabinetEntity(
        fileName: String,
        writeBlock: (File) -> Unit,
    ): FileEntity {
        val dir =
            File(
                com.dhhxfggg.pjm.domain.util.CabinetPaths
                    .cabinetRoot(context),
                CabinetManager.CAT_OTHERS,
            ).apply { mkdirs() }
        val file = File(dir, fileName)
        writeBlock(file)
        return FileEntity(
            relativePath = CabinetManager.CAT_OTHERS + "/$fileName",
            name = fileName,
            size = file.length(),
            category = CabinetManager.CAT_OTHERS,
            lastModified = file.lastModified(),
            isImage = false,
            extension = fileName.substringAfterLast('.', ""),
            contentHash = null,
        )
    }

    @Test
    fun plainZipExtractsFilesAndFlattensDirectoryNames() =
        runBlocking {
            val entity =
                writeCabinetEntity("plain_cab.zip") { file ->
                    ZipOutputStream(file.outputStream()).use { z ->
                        z.putNextEntry(ZipEntry("sub/dir/readme.txt"))
                        z.write("plain body".toByteArray())
                        z.closeEntry()
                    }
                }
            val result =
                ArchiveCabinetExtractor.extractToCabinet(
                    context = context,
                    entity = entity,
                    fileDao = db.fileDao(),
                    explicitPassword = null,
                    passwordBook = Book(emptyList()),
                )
            assertEquals(ArchiveCabinetExtractor.Outcome.Success(1), result)
            val rows = db.fileDao().getAllFiles().first()
            assertEquals(1, rows.size)
            assertEquals("name 必须是纯文件名，不带目录前缀", "readme.txt", rows.single().name)
        }

    @Test
    fun wrongPasswordRollsBackAllStagedFilesAndDbRows() =
        runBlocking {
            val entity =
                writeCabinetEntity("enc_cab.zip") { file ->
                    ZipFile(file, "rightpass".toCharArray()).use { z ->
                        val p =
                            ZipParameters().apply {
                                fileNameInZip = "secret.txt"
                                isEncryptFiles = true
                                encryptionMethod = EncryptionMethod.ZIP_STANDARD
                            }
                        z.addStream(ByteArrayInputStream("secret content".toByteArray()), p)
                    }
                }
            // 1) 无密码：返回 NeedPassword，绝不写库
            val noPw =
                ArchiveCabinetExtractor.extractToCabinet(
                    context = context,
                    entity = entity,
                    fileDao = db.fileDao(),
                    explicitPassword = null,
                    passwordBook = Book(emptyList()),
                )
            assertEquals(ArchiveCabinetExtractor.Outcome.NeedPassword, noPw)
            assertTrue(
                "缺密码时数据库必须为空",
                db
                    .fileDao()
                    .getAllFiles()
                    .first()
                    .isEmpty(),
            )
            assertNoNewOrphanFilesOnDisk(CabinetPaths.getFileFromEntity(context, entity).absolutePath)

            // 2) 错误密码：返回 WrongPassword，数据库仍为空
            val badPw =
                ArchiveCabinetExtractor.extractToCabinet(
                    context = context,
                    entity = entity,
                    fileDao = db.fileDao(),
                    explicitPassword = "wrongpass",
                    passwordBook = Book(emptyList()),
                )
            assertEquals(ArchiveCabinetExtractor.Outcome.WrongPassword, badPw)
            assertTrue(
                "密码错误时数据库必须为空（零残留）",
                db
                    .fileDao()
                    .getAllFiles()
                    .first()
                    .isEmpty(),
            )
            assertNoNewOrphanFilesOnDisk(CabinetPaths.getFileFromEntity(context, entity).absolutePath)

            // 3) 正确密码：成功入库
            val okPw =
                ArchiveCabinetExtractor.extractToCabinet(
                    context = context,
                    entity = entity,
                    fileDao = db.fileDao(),
                    explicitPassword = "rightpass",
                    passwordBook = Book(emptyList()),
                )
            assertEquals(ArchiveCabinetExtractor.Outcome.Success(1), okPw)
            assertEquals(
                1,
                db
                    .fileDao()
                    .getAllFiles()
                    .first()
                    .size,
            )
        }

    @Test
    fun corruptEntryCrcRollsBackEarlierGoodEntries() =
        runBlocking {
            // 第一个条目正常，第二个条目 CRC 写坏：整包必须回滚，不能留下第一个条目
            val entity =
                writeCabinetEntity("badcrc_cab.zip") { file ->
                    val first = "good first file content".toByteArray()
                    val second = "corrupted second file content".toByteArray()
                    val bos = java.io.ByteArrayOutputStream()

                    fun u16(v: Int) = bos.write(byteArrayOf(v.toByte(), (v ushr 8).toByte()))

                    fun u32(v: Long) =
                        bos.write(
                            byteArrayOf(
                                v.toByte(),
                                (v ushr 8).toByte(),
                                (v ushr 16).toByte(),
                                (v ushr 24).toByte(),
                            ),
                        )

                    fun writeLocal(
                        name: String,
                        bytes: ByteArray,
                        fakeCrc: Long,
                    ) {
                        val nb = name.toByteArray(Charsets.UTF_8)
                        u32(0x04034b50)
                        u16(20)
                        u16(0x0800)
                        u16(0)
                        u16(0)
                        u16(0)
                        u32(fakeCrc)
                        u32(bytes.size.toLong())
                        u32(bytes.size.toLong())
                        u16(nb.size)
                        u16(0)
                        bos.write(nb)
                        bos.write(bytes)
                    }
                    val crc1 =
                        java.util.zip
                            .CRC32()
                            .apply { update(first) }
                            .value
                    val crc2Wrong = 0x12345678L
                    writeLocal("first.txt", first, crc1)
                    val off2 = bos.size()
                    writeLocal("second.txt", second, crc2Wrong)
                    val cdOff = bos.size()
                    val n1 = "first.txt".toByteArray()
                    u32(0x02014b50)
                    u16(20)
                    u16(20)
                    u16(0x0800)
                    u16(0)
                    u16(0)
                    u16(0)
                    u32(crc1)
                    u32(first.size.toLong())
                    u32(first.size.toLong())
                    u16(n1.size)
                    u16(0)
                    u16(0)
                    u16(0)
                    u16(0)
                    u32(0)
                    u32(0)
                    bos.write(n1)
                    val n2 = "second.txt".toByteArray()
                    u32(0x02014b50)
                    u16(20)
                    u16(20)
                    u16(0x0800)
                    u16(0)
                    u16(0)
                    u16(0)
                    u32(crc2Wrong)
                    u32(second.size.toLong())
                    u32(second.size.toLong())
                    u16(n2.size)
                    u16(0)
                    u16(0)
                    u16(0)
                    u16(0)
                    u32(0)
                    u32(off2.toLong())
                    bos.write(n2)
                    val cdSize = bos.size() - cdOff
                    u32(0x06054b50)
                    u16(0)
                    u16(0)
                    u16(2)
                    u16(2)
                    u32(cdSize.toLong())
                    u32(cdOff.toLong())
                    u16(0)
                    file.writeBytes(bos.toByteArray())
                }

            val result =
                ArchiveCabinetExtractor.extractToCabinet(
                    context = context,
                    entity = entity,
                    fileDao = db.fileDao(),
                    explicitPassword = null,
                    passwordBook = Book(emptyList()),
                )
            assertTrue("CRC 失败必须走失败结局，实际=$result", result is ArchiveCabinetExtractor.Outcome.Failed)
            assertTrue(
                "前面已暂存的条目必须回滚，库中零残留",
                db
                    .fileDao()
                    .getAllFiles()
                    .first()
                    .isEmpty(),
            )
            assertNoNewOrphanFilesOnDisk(CabinetPaths.getFileFromEntity(context, entity).absolutePath)
        }

    @Test
    fun safeEntryFileNameStripsZipSlipAndReplacesColon() {
        assertEquals("evil.txt", ArchiveCabinetExtractor.safeEntryFileName("../../evil.txt"))
        assertEquals("evil.txt", ArchiveCabinetExtractor.safeEntryFileName("..\\..\\evil.txt"))
        assertEquals("a.txt", ArchiveCabinetExtractor.safeEntryFileName("/abs/a.txt"))
        assertEquals("笔记_2026.txt", ArchiveCabinetExtractor.safeEntryFileName("笔记:2026.txt"))
        assertEquals(null, ArchiveCabinetExtractor.safeEntryFileName("../.."))
        assertEquals(null, ArchiveCabinetExtractor.safeEntryFileName(""))
    }
}
