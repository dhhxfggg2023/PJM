package com.dhhxfggg.pjm

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.TakeoverJobEntity
import com.dhhxfggg.pjm.data.model.TakeoverStatus
import com.dhhxfggg.pjm.domain.util.TakeoverIdentity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 接管账本的**文件身份**。
 *
 * ## 为什么这组断言必须有
 *
 * 账本主键是路径，而路径不是身份：用户删掉原图后用**同一个文件名**再存一张新图，
 * 两者路径完全相同。旧账本行会把新图当成「当初那个删不掉的原文件」——
 * 目录深扫的自愈分支会直接把它删掉，而它从未进过库，用户永远找不回来。
 *
 * v16→17 迁移加了 `size` / `lastModified` 两列来堵这个洞。
 * 本测试锁住两件事：
 *  1. 身份判定本身的行为（含「身份未知」这个危险分支）；
 *  2. **状态流转不得清零身份** —— 曾经有一次 `updateStatus` 把两列无条件写 0，
 *     于是每次状态变化都把账本打回「身份未知」，洞被重新打开。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TakeoverIdentityTest {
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

    // ---- 身份判定本身 ----

    @Test
    fun sameSizeAndTime_isSameFile() {
        val recorded = TakeoverIdentity.Identity(size = 100L, lastModifiedSec = 1_000L)
        val actual = TakeoverIdentity.Identity(size = 100L, lastModifiedSec = 1_000L)
        assertTrue(TakeoverIdentity.sameFile(recorded, actual))
    }

    @Test
    fun differentSize_isNotSameFile() {
        val recorded = TakeoverIdentity.Identity(size = 100L, lastModifiedSec = 1_000L)
        val actual = TakeoverIdentity.Identity(size = 200L, lastModifiedSec = 1_000L)
        assertFalse(TakeoverIdentity.sameFile(recorded, actual))
    }

    @Test
    fun sameSizeButFarApartInTime_isNotSameFile() {
        // 同尺寸但相隔很久：用户用同名存了另一张图
        val recorded = TakeoverIdentity.Identity(size = 100L, lastModifiedSec = 1_000L)
        val actual = TakeoverIdentity.Identity(size = 100L, lastModifiedSec = 9_999L)
        assertFalse(TakeoverIdentity.sameFile(recorded, actual))
    }

    @Test
    fun mtimeWithinTolerance_isSameFile() {
        // 文件系统 mtime 精度不一，2 秒内视为同一时刻
        val recorded = TakeoverIdentity.Identity(size = 100L, lastModifiedSec = 1_000L)
        val actual = TakeoverIdentity.Identity(size = 100L, lastModifiedSec = 1_002L)
        assertTrue(TakeoverIdentity.sameFile(recorded, actual))
    }

    @Test
    fun unknownIdentity_isNotKnown() {
        // 老账本行（迁移前）两列都是 0
        assertFalse(TakeoverIdentity.isKnown(size = 0L, lastModifiedSec = 0L))
        assertFalse(TakeoverIdentity.isKnown(size = 100L, lastModifiedSec = 0L))
        assertFalse(TakeoverIdentity.isKnown(size = 0L, lastModifiedSec = 1_000L))
        assertTrue(TakeoverIdentity.isKnown(size = 100L, lastModifiedSec = 1_000L))
    }

    @Test
    fun unknownIdentity_sameFileIsTrue_butCallersMustNotDelete() {
        // 身份未知 → sameFile 恒 true（「无法证明不同」）。
        // 这个 true 只允许用来「不跳过」，**不允许**用来执行删除。
        val recorded = TakeoverIdentity.Identity(size = 0L, lastModifiedSec = 0L)
        val actual = TakeoverIdentity.Identity(size = 999L, lastModifiedSec = 4_242L)
        assertTrue(TakeoverIdentity.sameFile(recorded, actual))
        // 调用方据此必须走 isKnown 判断：身份未知 → 不可执行破坏性删除
        assertFalse(TakeoverIdentity.isKnown(recorded.size, recorded.lastModifiedSec))
    }

    @Test
    fun of_millisecondsAreConvertedToSeconds() {
        // 媒体库给的是秒，磁盘给的是毫秒；不统一会让同一文件在两条通道算出两个身份
        val fromMs = TakeoverIdentity.of(size = 100L, lastModifiedMs = 1_000_500L)
        assertEquals(1_000L, fromMs.lastModifiedSec)
        assertEquals(100L, fromMs.size)
    }

    // ---- 账本写入：状态流转不得清零身份 ----

    @Test
    fun register_storesIdentity() =
        runBlocking {
            val dao = db.takeoverJobDao()
            dao.register(
                TakeoverJobEntity(
                    uri = "file:///storage/id.jpg",
                    status = TakeoverStatus.PENDING,
                    size = 1234L,
                    lastModified = 5678L,
                ),
            )
            val row = dao.findByUri("file:///storage/id.jpg")
            assertEquals(1234L, row?.size)
            assertEquals(5678L, row?.lastModified)
        }

    @Test
    fun statusTransition_keepsIdentity() =
        runBlocking {
            // 这条是回归护栏：updateStatus 曾经把 size/lastModified 无条件写 0，
            // 于是任何一次状态流转都把账本打回「身份未知」，
            // 目录深扫的自愈分支随即把同名的新文件当成旧文件删掉。
            val dao = db.takeoverJobDao()
            dao.register(
                TakeoverJobEntity(
                    uri = "file:///storage/keep.jpg",
                    status = TakeoverStatus.PENDING,
                    size = 4321L,
                    lastModified = 8765L,
                ),
            )
            dao.updateStatus("file:///storage/keep.jpg", TakeoverStatus.IMPORTED)
            val row = dao.findByUri("file:///storage/keep.jpg")
            assertEquals(TakeoverStatus.IMPORTED, row?.status)
            assertEquals("身份列不得被状态流转清零", 4321L, row?.size)
            assertEquals("身份列不得被状态流转清零", 8765L, row?.lastModified)
            assertTrue(TakeoverIdentity.isKnown(row!!.size, row.lastModified))
        }

    @Test
    fun repeatedStatusTransitions_keepIdentity() =
        runBlocking {
            // 真实链路是连续多次流转：PENDING → IMPORT_FAILED → IMPORTED → DELETE_FAILED
            val dao = db.takeoverJobDao()
            dao.register(
                TakeoverJobEntity(
                    uri = "file:///storage/multi.jpg",
                    status = TakeoverStatus.PENDING,
                    size = 555L,
                    lastModified = 666L,
                ),
            )
            dao.updateStatus("file:///storage/multi.jpg", TakeoverStatus.IMPORT_FAILED)
            dao.updateStatus("file:///storage/multi.jpg", TakeoverStatus.IMPORTED)
            dao.updateStatus("file:///storage/multi.jpg", TakeoverStatus.DELETE_FAILED)
            val row = dao.findByUri("file:///storage/multi.jpg")
            assertEquals(555L, row?.size)
            assertEquals(666L, row?.lastModified)
        }

    @Test
    fun reRegister_doesNotResetIdentity() =
        runBlocking {
            // register 会再跑一次 updateStatusWithIdentity，
            // 但必须带上原身份，不能用默认值 0 覆盖回去
            val dao = db.takeoverJobDao()
            val job =
                TakeoverJobEntity(
                    uri = "file:///storage/re.jpg",
                    status = TakeoverStatus.PENDING,
                    size = 777L,
                    lastModified = 888L,
                )
            dao.register(job)
            dao.register(job)
            val row = dao.findByUri("file:///storage/re.jpg")
            assertEquals(777L, row?.size)
            assertEquals(888L, row?.lastModified)
        }
}
