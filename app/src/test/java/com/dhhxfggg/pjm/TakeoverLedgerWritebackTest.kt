package com.dhhxfggg.pjm

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.TakeoverJobEntity
import com.dhhxfggg.pjm.data.model.TakeoverStatus
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 接管账本回写：系统授权删除成功后，`DELETE_FAILED` 行必须改回 `IMPORTED`。
 *
 * 真实故障：用户点通知、在系统框里确认删除，文件确实没了，但设置页仍显示
 * 「N 个文件删不掉」—— 删除发生在 Activity 侧，后台扫描引擎不知道，
 * 账本要等 7 天后才被 pruneFinished 清掉，用户以为删除没生效。
 *
 * 同时锁定：回写只动 DELETE_FAILED，不能把 IMPORT_FAILED 之类误改成成功。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TakeoverLedgerWritebackTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun deleteFailed_becomesImported() =
        runBlocking {
            val dao = db.takeoverJobDao()
            dao.register(TakeoverJobEntity(uri = "file:///storage/a.jpg", status = TakeoverStatus.DELETE_FAILED))
            dao.updateStatusByUris(
                uris = listOf("file:///storage/a.jpg"),
                fromStatus = TakeoverStatus.DELETE_FAILED,
                status = TakeoverStatus.IMPORTED,
            )
            assertEquals(TakeoverStatus.IMPORTED, dao.findByUri("file:///storage/a.jpg")?.status)
        }

    @Test
    fun importFailed_isNotTouched() =
        runBlocking {
            // 只删原文件不能让「入库失败」看起来像成功：那会掩盖真正的导入问题
            val dao = db.takeoverJobDao()
            dao.register(TakeoverJobEntity(uri = "file:///storage/b.jpg", status = TakeoverStatus.IMPORT_FAILED))
            dao.updateStatusByUris(
                uris = listOf("file:///storage/b.jpg"),
                fromStatus = TakeoverStatus.DELETE_FAILED,
                status = TakeoverStatus.IMPORTED,
            )
            assertEquals(TakeoverStatus.IMPORT_FAILED, dao.findByUri("file:///storage/b.jpg")?.status)
        }

    @Test
    fun unknownKey_affectsNothing() =
        runBlocking {
            val dao = db.takeoverJobDao()
            dao.register(TakeoverJobEntity(uri = "file:///storage/c.jpg", status = TakeoverStatus.DELETE_FAILED))
            dao.updateStatusByUris(
                uris = listOf("file:///storage/other.jpg"),
                fromStatus = TakeoverStatus.DELETE_FAILED,
                status = TakeoverStatus.IMPORTED,
            )
            assertEquals(TakeoverStatus.DELETE_FAILED, dao.findByUri("file:///storage/c.jpg")?.status)
        }
}
