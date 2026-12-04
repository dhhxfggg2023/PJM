package com.dhhxfggg.pjm

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.domain.util.CabinetCategories
import com.dhhxfggg.pjm.domain.util.CabinetManager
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
 * 「文本」分类迁移必须同时搬磁盘文件，否则会被下一次全量同步整批回滚。
 *
 * 回归目标：旧迁移只调用 fileDao.updateCategory（只改数据库标签），
 * 而 fullSyncDatabase 是按**目录**重建索引的，category 完全由文件所在目录决定。
 * 于是用户一旦点「重建索引」或触发找回，迁到 texts 的文件会静默回到 others，
 * 而迁移标志已置位、不会再跑第二次 —— 迁移永久失效，用户看到分类里的内容凭空消失。
 *
 * 这里直接断言「迁移后磁盘上确实在 texts 目录」，也就是同步重建时会得到正确分类。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CategoryMigrationTest {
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

    /** 在指定分类目录写一个文件并登记索引，模拟「已入库的旧数据」 */
    private fun putFile(
        category: String,
        name: String,
        content: String = "hello",
    ): File {
        val dir = CabinetManager.getCategoryDir(context, category).apply { mkdirs() }
        val f = File(dir, name).apply { writeBytes(content.toByteArray()) }
        val rel = CabinetManager.getRelativePath(context, f)
        runBlocking {
            fileDao.upsert(
                com.dhhxfggg.pjm.data.model
                    .FileEntity(
                        relativePath = rel,
                        name = name,
                        size = f.length(),
                        category = category,
                        lastModified = f.lastModified(),
                        isImage = false,
                        extension = name.substringAfterLast('.', ""),
                        contentHash = null,
                        importedAt = f.lastModified(),
                        importedDay = 0,
                    ),
            )
        }
        return f
    }

    @Test
    fun migrationMovesFilesOnDiskSoFullSyncKeepsNewCategory() =
        runBlocking {
            val txt = putFile(CabinetCategories.CAT_OTHERS, "note.txt")
            val img = putFile(CabinetCategories.CAT_OTHERS, "photo.jpg")

            val moved =
                CabinetManager.migrateCategoryOnDisk(
                    context = context,
                    fileDao = fileDao,
                    fromCategory = CabinetCategories.CAT_OTHERS,
                    toCategory = CabinetCategories.CAT_TEXTS,
                    shouldMove = { name -> name.endsWith(".txt") },
                )

            assertEquals("应只迁移文本文件", 1, moved)

            val textsDir = CabinetManager.getCategoryDir(context, CabinetCategories.CAT_TEXTS)
            val othersDir = CabinetManager.getCategoryDir(context, CabinetCategories.CAT_OTHERS)

            assertTrue(
                "迁移后文件必须真的位于 texts 目录：全量同步按目录决定 category，" +
                    "留在 others 目录的文件会在下次重建索引时被静默搬回原分类。",
                File(textsDir, txt.name).isFile,
            )
            assertTrue("原目录里不应再留着同名文件", !File(othersDir, txt.name).exists())
            assertTrue("非目标类型的文件必须原地不动", File(othersDir, img.name).isFile)

            // 索引必须跟着走，且 category 已更新 —— 这正是全量同步重建时会读到的值
            val migrated = fileDao.findByRelativePath(CabinetManager.getRelativePath(context, File(textsDir, txt.name)))
            assertEquals(
                "索引的 relativePath 必须指向新位置，且 category 已更新",
                CabinetCategories.CAT_TEXTS,
                migrated?.category,
            )
        }

    @Test
    fun migrationIsIdempotentWhenRunTwice() =
        runBlocking {
            putFile(CabinetCategories.CAT_OTHERS, "note.txt")
            val first =
                CabinetManager.migrateCategoryOnDisk(
                    context = context,
                    fileDao = fileDao,
                    fromCategory = CabinetCategories.CAT_OTHERS,
                    toCategory = CabinetCategories.CAT_TEXTS,
                    shouldMove = { it.endsWith(".txt") },
                )
            val second =
                CabinetManager.migrateCategoryOnDisk(
                    context = context,
                    fileDao = fileDao,
                    fromCategory = CabinetCategories.CAT_OTHERS,
                    toCategory = CabinetCategories.CAT_TEXTS,
                    shouldMove = { it.endsWith(".txt") },
                )
            assertEquals(1, first)
            assertEquals("第二次不应再迁移任何文件（幂等）", 0, second)
        }
}
