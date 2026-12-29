package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.transfer.PushJobItem
import com.dhhxfggg.pjm.domain.transfer.TransferPushPlanRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 大规模推送计划分批内存上界测试：10 万候选也不一次性装载进内存，且预筛按批去电脑查询。 */
class TransferPushPlanRunnerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun fiftyThousandCandidatesAreStreamedInBoundedBatches() =
        runBlocking {
            val total = 50_000
            var maxPageRequested = 0
            var pagesLoaded = 0
            var maxPrefilterBatch = 0
            var sentCount = 0
            val shared = File(tmp.root, "shared.bin").apply { writeBytes(ByteArray(10)) }
            val r =
                TransferPushPlanRunner.run(
                    pageSize = 1_000,
                    isCancelled = { false },
                    loadPage = { afterId, limit ->
                        maxPageRequested = maxOf(maxPageRequested, limit)
                        if (afterId >= total) {
                            emptyList()
                        } else {
                            pagesLoaded++
                            val n = minOf(limit.toLong(), total - afterId).toInt()
                            (1..n).map { k ->
                                val id = afterId + k
                                val e = FileEntity(id = id, relativePath = "images/$id.jpg", name = "$id.jpg", size = 10L, category = "images", lastModified = id, isImage = true, extension = "jpg", contentHash = null, importedAt = id)
                                PushJobItem(e, shared, "2026-03-01", "$id.jpg", "u$id")
                            }
                        }
                    },
                    filterAlreadyPushed = { batch ->
                        maxPrefilterBatch = maxOf(maxPrefilterBatch, batch.size)
                        // 模拟电脑上已有偶数 id
                        batch.filter { it.uuid.removePrefix("u").toInt() % 2 == 0 }.mapTo(HashSet()) { it.uuid }
                    },
                    transferOne = { item, _, _, onSent ->
                        onSent(10L)
                        sentCount++
                        true
                    },
                    onProgress = { _, _, _, _, _, _, _, _ -> },
                )
            assertTrue(maxPageRequested <= 1_000)
            assertTrue("50,000 个候选必须分多页加载，不能一页读完", pagesLoaded >= 50)
            assertTrue(maxPrefilterBatch <= 1_000)
            assertEquals(total / 2, sentCount)
            assertEquals("偶数 id 在电脑上已有被预筛跳过，只发奇数 id", total / 2, sentCount)
            assertEquals(total / 2, r.alreadyOnPc)
            assertEquals(0, r.fatalCount)
            assertFalse(r.cancelled)
        }
}
