package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.service.TakeoverDeletePolicy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「接管后删除原件」的回退策略测试。
 *
 * 真实故障：Android 11+ 未授予「所有文件访问」时，`contentResolver.delete()` 会抛
 * SecurityException（需要用户逐次确认），写 IS_TRASHED 同样失败 —— 于是每张被接管的图
 * 都停在 DELETE_FAILED，相册里原件一直在。第三级「特权通道按真实路径删」是唯一的出路。
 *
 * 这里锁定三条行为：
 * 1. 前一级抛异常不能中断后面几级（旧实现用 try 包住一级，异常即整体放弃）；
 * 2. 任一级成功即返回，不重复删除；
 * 3. 全部失败才返回 FAILED。
 */
class TakeoverDeletePolicyTest {
    @Test
    fun directDeleteSucceeds_doesNotTouchLaterLevels() =
        runBlocking {
            var trashCalled = false
            var privilegedCalled = false
            val outcome =
                TakeoverDeletePolicy.attempt(
                    direct = { 1 },
                    trash = {
                        trashCalled = true
                        1
                    },
                    privileged = {
                        privilegedCalled = true
                        true
                    },
                )
            assertEquals(TakeoverDeletePolicy.Outcome.DIRECT, outcome)
            assertFalse("直接删除成功后不应再尝试回收站", trashCalled)
            assertFalse("直接删除成功后不应再尝试特权删除", privilegedCalled)
        }

    @Test
    fun directThrows_fallsBackToTrash() =
        runBlocking {
            val outcome =
                TakeoverDeletePolicy.attempt(
                    direct = { throw SecurityException("User rejected") },
                    trash = { 1 },
                    privileged = { true },
                )
            // 旧实现里这一路异常会直接把整个删除判定为失败
            assertEquals(TakeoverDeletePolicy.Outcome.TRASH, outcome)
            assertTrue(outcome.succeeded)
        }

    @Test
    fun bothMediaStoreLevelsThrow_usesPrivilegedChannel() =
        runBlocking {
            val outcome =
                TakeoverDeletePolicy.attempt(
                    direct = { throw SecurityException("no MANAGE_EXTERNAL_STORAGE") },
                    trash = { throw SecurityException("no MANAGE_EXTERNAL_STORAGE") },
                    privileged = { true },
                )
            assertEquals(TakeoverDeletePolicy.Outcome.PRIVILEGED, outcome)
            assertTrue("特权通道删成功应算删除成功，不能记成 DELETE_FAILED", outcome.succeeded)
        }

    @Test
    fun allLevelsFail_reportsFailed() =
        runBlocking {
            val outcome =
                TakeoverDeletePolicy.attempt(
                    direct = { 0 },
                    trash = { 0 },
                    privileged = { false },
                )
            assertEquals(TakeoverDeletePolicy.Outcome.FAILED, outcome)
            assertFalse(outcome.succeeded)
        }

    @Test
    fun privilegedThrows_doesNotEscape() =
        runBlocking {
            // 特权通道本身也可能抛（IPC 断开、路径越界）：必须收敛成失败而不是让异常冒到调用方
            val outcome =
                TakeoverDeletePolicy.attempt(
                    direct = { 0 },
                    trash = { 0 },
                    privileged = { throw IllegalStateException("binder dead") },
                )
            assertEquals(TakeoverDeletePolicy.Outcome.FAILED, outcome)
        }
}
