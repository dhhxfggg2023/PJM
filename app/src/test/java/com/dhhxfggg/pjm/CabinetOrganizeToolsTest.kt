package com.dhhxfggg.pjm

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.ai.tool.CabinetOrganizeTools
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 整理工具 → 操作账本 → 一键回滚闭环回归测试。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CabinetOrganizeToolsTest {
    private lateinit var db: AppDatabase
    private lateinit var tools: CabinetOrganizeTools

    @Before
    fun setUp() {
        val context: Application = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        tools = CabinetOrganizeTools(db.fileDao(), db.agentDao())
    }

    private suspend fun seed() {
        db.fileDao().upsert(
            FileEntity(relativePath = "p/a.jpg", name = "a.jpg", size = 10, category = "images", lastModified = 1, isImage = true, extension = "jpg", contentHash = null, importedAt = 1, importedDay = 0),
        )
    }

    @Test
    fun moveCategoryAndTrashAreFullyUndoneByOneRollback() =
        runBlocking {
            seed()
            val moved = tools.moveCategory(listOf("p/a.jpg"), "others", "batch-a")
            assertTrue(moved.ok)
            assertEquals("others", db.fileDao().findByRelativePath("p/a.jpg")!!.category)
            val trashed = tools.trash(listOf("p/a.jpg"), "batch-a2")
            assertTrue(trashed.ok)
            assertTrue(db.fileDao().getFilesByCategoryOnce("others").isEmpty())
            assertEquals(1, db.agentDao().trashPage(10, 0).size)
            // 账本分别记录移动与软删除，撤销软删除恢复到 others，再撤销移动回到 images
            assertEquals(1, tools.undo("batch-a2"))
            assertEquals("others", db.fileDao().findByRelativePath("p/a.jpg")!!.category)
            assertEquals(1, tools.undo("batch-a"))
            assertEquals("images", db.fileDao().findByRelativePath("p/a.jpg")!!.category)
            assertNull(db.fileDao().findByRelativePath("p/a.jpg")!!.deletedAt)
        }

    @Test
    fun manageTagsCreatesTagsAndIsJournaled() =
        runBlocking {
            seed()
            val row = db.fileDao().findByRelativePath("p/a.jpg")!!
            val res = tools.manageTags(listOf("p/a.jpg"), listOf("壁纸", "参考"), emptyList(), "batch-t")
            assertTrue(res.ok)
            assertEquals(2, db.agentDao().tagIdsOf(row.id).size)
            assertEquals(2, db.agentDao().allTags().size)
            assertTrue(db.agentDao().itemsOf("batch-t").isNotEmpty())
        }
}
