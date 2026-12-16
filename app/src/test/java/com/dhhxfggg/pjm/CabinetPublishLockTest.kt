package com.dhhxfggg.pjm

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.IngestionEngine
import com.dhhxfggg.pjm.domain.util.upsertLocked
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 数据一致性回归：入库提交不可被取消误回滚；全量重建与增量发布共用资源柜锁。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CabinetPublishLockTest {
    private lateinit var context: Application
    private lateinit var db: AppDatabase
    private lateinit var dao: FileDao

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        dao = db.fileDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun entity(name: String) =
        FileEntity(
            relativePath = "images/$name",
            name = name,
            size = 1L,
            category = "images",
            lastModified = 1_700_000_000_000L,
            isImage = true,
            extension = "jpg",
            contentHash = null,
        )

    /** Room 可能在提交后抛取消；commitEntities 必须按已提交返回 true，不能诱导调用方 shred。 */
    @Test
    fun cancellationAfterRoomCommitIsTreatedAsCommitted() =
        runBlocking {
            val row = entity("after-commit.jpg")
            val daoThrowingAfterCommit =
                object : FileDao by dao {
                    override suspend fun upsertAll(files: List<FileEntity>) {
                        dao.upsertAll(files)
                        throw CancellationException("simulated cancellation delivered after commit")
                    }
                }
            val committed = IngestionEngine.commitEntities(context, daoThrowingAfterCommit, listOf(row))
            assertTrue("提交后取消必须视为已提交", committed)
            assertEquals("行确实在库中", 1, dao.getFilesByCategoryOnce("images").size)
        }

    /** 提交前任务已被用户取消：不得写库，调用方可以安全回滚磁盘副本。 */
    @Test
    fun cancelledBeforeCommitReturnsFalseWithoutWriting() =
        runBlocking {
            val row = entity("before-commit.jpg")
            val called = AtomicBoolean(false)
            val spy =
                object : FileDao by dao {
                    override suspend fun upsertAll(files: List<FileEntity>) {
                        called.set(true)
                        dao.upsertAll(files)
                    }
                }
            CabinetManager.requestCancelTask(CabinetManager.TASK_STORE)
            try {
                val committed = IngestionEngine.commitEntities(context, spy, listOf(row))
                assertFalse("已请求取消时提交必须返回 false", committed)
                assertFalse("取消后的提交不得写库", called.get())
                assertEquals(0, dao.getFilesByCategoryOnce("images").size)
            } finally {
                CabinetManager.clearProgress(CabinetManager.TASK_STORE)
            }
        }

    /** 全量重建列举目录期间（仍持锁），增量 upsertLocked 必须等待，不能抢先发布后被旧快照覆盖。 */
    @Test
    fun incrementalPublishWaitsForInFlightFullRebuild() =
        runBlocking {
            val imagesDir = CabinetManager.getCategoryDir(context, CabinetManager.CAT_IMAGES)
            imagesDir.mkdirs()
            val listingEntered = CompletableDeferred<Unit>()
            val releaseListing = CompletableDeferred<Unit>()
            var listed = false
            val gated =
                object : FileDao by dao {
                    override suspend fun getFilesByCategoryOnce(category: String): List<FileEntity> {
                        if (!listed && category == CabinetManager.CAT_IMAGES) {
                            listed = true
                            listingEntered.complete(Unit)
                            releaseListing.await()
                        }
                        return dao.getFilesByCategoryOnce(category)
                    }
                }
            val sync = async { CabinetManager.fullSyncDatabase(context, gated) }
            withTimeout(5_000) { listingEntered.await() }
            val publish = async { dao.upsertLocked(entity("during-sync.jpg")) }
            delay(200)
            assertFalse("全量重建未结束前增量发布不得抢先完成", publish.isCompleted)
            releaseListing.complete(Unit)
            withTimeout(5_000) { sync.await() }
            withTimeout(5_000) { publish.await() }
            val rows = dao.getFilesByCategoryOnce("images").map { it.name }
            assertTrue("重建之后增量发布的文件必须留在索引里，实际 $rows", "during-sync.jpg" in rows)
        }
}
