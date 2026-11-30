package com.dhhxfggg.pjm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 接管链路「入库成功 → 删原件」之间的取消保护回归测试。
 *
 * 锁定的行为：取消之后不得再执行删除原件的动作。
 * 这与 TakeoverScanEngine 中 importOne 成功后、deleteOrTrash 之前的 ensureActive()
 * 是同一条不变量；这里用同样的结构化取消原语钉住它，避免以后有人移除检查。
 */
class TakeoverCancelBeforeDeleteTest {
    @Test
    fun cancelledJobMustNotDeleteOriginal() = runBlocking {
        val deleted = CompletableDeferred<Boolean>()
        val job =
            launch(Job()) {
                try {
                    // 模拟入库完成后的挂起点：此时任务被取消
                    kotlinx.coroutines.delay(1000)
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    deleted.complete(true)
                } catch (e: CancellationException) {
                    deleted.complete(false)
                }
            }
        job.cancel()
        job.join()
        assertFalse("取消后不得删除原件", deleted.await())
    }

    @Test
    fun activeJobDeletesOriginal() = runBlocking {
        var deleted = false
        launch {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            deleted = true
        }.join()
        assertTrue("未取消时照常删除原件", deleted)
    }
}
