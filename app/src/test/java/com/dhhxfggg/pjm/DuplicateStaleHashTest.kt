package com.dhhxfggg.pjm

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.CabinetCategories
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetScanner
import com.dhhxfggg.pjm.domain.util.CabinetTasks
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 精确查重：过期哈希不得用于分组（端到端，覆盖真实调用点）。
 *
 * 回归目标 —— 一条会直接删掉用户文件的路径：
 *
 * 旧实现的非视频分支是 `entity.contentHash ?: calculateHash(file)`，
 * 只要索引里存过哈希就**永远不重算**，完全不校验磁盘文件是否已变。
 * 场景：文件在磁盘上被替换（迁移恢复、外部工具写入、全量同步未覆盖），
 * 索引仍是旧 MD5。此时查重会把两个内容完全不同的文件分进同一组，
 * 而 [CabinetScanner.DuplicateGroup.recommendedDelete] 默认勾选除最大文件外的全部成员 ——
 * 用户在「清理重复」里点一次确认，就删掉了本不重复的文件。
 *
 * 修复后：只有「大小 + 修改时间都与索引一致」才复用旧哈希，
 * 否则按磁盘真实内容重算，两个文件不再被判重复。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DuplicateStaleHashTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var fileDao: FileDao

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        fileDao = db.fileDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    /**
     * 写一个文件到资源柜并登记，[contentHashOverride] 用来模拟「索引里是过期哈希」。
     * 返回登记后的实体。
     */
    private fun putFile(
        name: String,
        content: ByteArray,
        category: String = CabinetCategories.CAT_TEXTS,
        contentHashOverride: String? = null,
        lastModifiedOverride: Long? = null,
        /** 显式指定**磁盘** mtime；null = 用落盘后的真实 mtime */
        diskLastModified: Long? = null,
    ): FileEntity {
        val dir = CabinetManager.getCategoryDir(context, category).apply { mkdirs() }
        val f = File(dir, name).apply { writeBytes(content) }
        // 显式钉住磁盘 mtime：靠「两次写入的 mtime 恰好不同」来制造「索引与磁盘不一致」
        // 是**依赖时序**的 —— 整套用例满负载跑时，两个文件常落在同一毫秒，
        // 于是索引与磁盘看起来一致，用例随机失败（本机实测过：单跑必过、整套偶挂）。
        diskLastModified?.let { f.setLastModified(it) }
        val size = f.length()
        val lastModified = lastModifiedOverride ?: f.lastModified()
        return FileEntity(
            relativePath = "$category/$name",
            name = name,
            size = size,
            category = category,
            lastModified = lastModified,
            isImage = false,
            extension = name.substringAfterLast('.', ""),
            contentHash = contentHashOverride ?: CabinetScanner.calculateHash(f),
            importedAt = lastModified,
            importedDay = 0,
        )
    }

    @Test
    fun staleHashDoesNotMakeDifferentFilesLookIdentical() =
        runBlocking {
            // 两个内容不同、但大小相同的文本文件。
            val aBytes = "AAAAAAAAAA".toByteArray()
            val bBytes = "BBBBBBBBBB".toByteArray()
            assertEquals("前提：两个文件大小必须相同，才能落进同一 size 桶", aBytes.size, bBytes.size)

            val a = putFile("a.txt", aBytes)
            // b 的索引里塞一个与 a 相同的过期哈希 —— 模拟「磁盘被替换但索引没更新」。
            // 磁盘 mtime 显式设成比索引早 5 秒：这就是「文件被替换」的确定性形态，
            // 不依赖两次写入恰好落在不同毫秒。
            val b =
                putFile(
                    "b.txt",
                    bBytes,
                    contentHashOverride = a.contentHash,
                    lastModifiedOverride = a.lastModified,
                    diskLastModified = a.lastModified - 5_000L,
                )
            fileDao.upsertAll(listOf(a, b))

            val groups = CabinetScanner.findDuplicateFiles(context, fileDao) {}

            assertTrue(
                "内容不同的两个文件绝不能因为索引里的过期哈希被判成重复。" +
                    "旧实现会返回 1 组并建议删除其中一个 —— 那等于删掉用户的真实文件。",
                groups.isEmpty(),
            )
        }

    @Test
    fun genuinelyIdenticalFilesAreStillDetected() =
        runBlocking {
            // 对照组：确认修复没有把「真的重复」也一起漏掉。
            val bytes = "SAME-CONTENT".toByteArray()
            val a = putFile("dup1.txt", bytes)
            val b = putFile("dup2.txt", bytes)
            fileDao.upsertAll(listOf(a, b))

            val groups = CabinetScanner.findDuplicateFiles(context, fileDao) {}
            assertEquals("内容真正相同的两个文件必须仍被识别为重复", 1, groups.size)
            assertEquals(2, groups.first().members.size)
        }

    @Test
    fun hashWritebackSyncsDiskFactsSoNextRoundCanReuse() =
        runBlocking {
            // 防止修复过度（性能倒挂）：入库时 lastModified 写的是 importedAt，
            // 而磁盘 mtime 是临时文件落盘的时间，两者恒差几毫秒。
            // 如果回写哈希时不同步 size/mtime，复用条件永远不成立 ——
            // 每轮查重都要把全部嫌疑文件重读一遍算 MD5，只能等用户手动重建索引才好。
            // 这里断言「一轮之后索引里的 size/mtime 已对齐磁盘」，也就是下一轮必然能复用。
            val bytes = "UNCHANGED".toByteArray()
            // 故意让索引里的 mtime 与磁盘不同（模拟入库路径与磁盘写入的时间差）
            val a = putFile("keep.txt", bytes, lastModifiedOverride = 1L)
            // 同 size 的伙伴，把 keep.txt 拖进查重候选
            val partner = putFile("partner.txt", "ZZZZZZZZZ".toByteArray())
            fileDao.upsertAll(listOf(a, partner))

            val versionBefore = CabinetTasks.currentDataVersion()
            CabinetScanner.findDuplicateFiles(context, fileDao) {}
            assertTrue(
                "回写指纹/磁盘事实后必须 bump 数据版本，否则列表缓存 TTL 内仍显示旧 size",
                CabinetTasks.currentDataVersion() > versionBefore,
            )

            val after = fileDao.findByRelativePath(a.relativePath)!!
            val diskFile = File(CabinetManager.getCategoryDir(context, CabinetCategories.CAT_TEXTS), "keep.txt")
            assertEquals(
                "回写哈希时必须把磁盘 size 一并落库，否则下一轮复用条件永远不成立",
                diskFile.length(),
                after.size,
            )
            assertEquals(
                "回写哈希时必须把磁盘 mtime 一并落库，否则每轮查重都会重算全部 MD5",
                diskFile.lastModified(),
                after.lastModified,
            )
            // 且这一轮之后，同一份索引再次参与查重时其哈希可直接复用
            assertEquals(
                "磁盘事实对齐后，复用判定应成立",
                after.contentHash,
                CabinetScanner.reusableContentHash(after, diskFile.length(), diskFile.lastModified()),
            )
        }
}
