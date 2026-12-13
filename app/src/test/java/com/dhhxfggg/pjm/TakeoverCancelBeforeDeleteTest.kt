package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.service.TakeoverScanEngine
import com.dhhxfggg.pjm.domain.service.TakeoverScanEngine.ImportDeleteOutcome
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 接管链路「入库成功 → 删原件」之间的取消保护回归测试。
 *
 * 调用的是生产代码 [TakeoverScanEngine.importThenDeleteOriginal]，而不是在测试里
 * 重新写一遍 `ensureActive()`。旧版测试只启动一个协程再取消它 ——
 * 删掉生产代码里的取消检查，那套测试仍然全绿，等于没有守卫。
 */
class TakeoverCancelBeforeDeleteTest {
    @Test
    fun cancelledAfterImportMustNotDeleteOriginal() =
        runBlocking {
            var imported = false
            var deleted = false
            val job =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    TakeoverScanEngine.importThenDeleteOriginal(
                        import = {
                            imported = true
                            // 模拟取消恰好发生在入库返回之后、删除之前
                            currentCoroutineContext()[Job]?.cancel()
                            true
                        },
                        delete = {
                            deleted = true
                            true
                        },
                    )
                }
            job.join()

            assertTrue("前置条件：入库已经执行", imported)
            assertFalse("取消后不得删除原件（原件与库内副本会同时消失）", deleted)
            assertTrue("取消必须原样抛出，不能被当成入库失败吞掉", job.isCancelled)
        }

    @Test
    fun importFailureMustNotDeleteOriginal() =
        runBlocking {
            var deleted = false
            val outcome =
                TakeoverScanEngine.importThenDeleteOriginal(
                    import = { false },
                    delete = {
                        deleted = true
                        true
                    },
                )

            assertEquals(ImportDeleteOutcome.IMPORT_FAILED, outcome)
            assertFalse("入库失败时原件必须保留", deleted)
        }

    @Test
    fun activeRunDeletesOriginal() =
        runBlocking {
            var deleted = false
            val outcome =
                TakeoverScanEngine.importThenDeleteOriginal(
                    import = { true },
                    delete = {
                        deleted = true
                        true
                    },
                )

            assertEquals(ImportDeleteOutcome.DELETED, outcome)
            assertTrue("未取消时照常删除原件", deleted)
        }
}
