package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.transfer.PushJobItem
import com.dhhxfggg.pjm.domain.transfer.TransferPushPlanRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 分页推送进度口径：当前页尚未发送的文件绝不能被预筛提前算作「已完成」，进度必须单调且结束时 done == total。 */
class TransferPushPlanProgressTest {
    @Test
    fun progressDoesNotCountUnsentPresentItemsAtPageStart() =
        runBlocking {
            val shared = File(System.getProperty("java.io.tmpdir"), "pjm-dummy.bin")
            val total = 3000
            val progressEvents = ArrayList<Triple<Int, Int, Int>>() // (done, total, skipped)
            val r =
                TransferPushPlanRunner.run(
                    pageSize = 1000,
                    isCancelled = { false },
                    loadPage = { afterId, limit ->
                        val end = minOf(afterId + limit, total.toLong())
                        ((afterId + 1)..end).map { id ->
                            val e = FileEntity(id = id, relativePath = "images/$id.jpg", name = "$id.jpg", size = 10L, category = "images", lastModified = id, isImage = true, extension = "jpg", contentHash = null, importedAt = id)
                            PushJobItem(e, shared, "2026-03-01", "$id.jpg", "u$id")
                        }
                    },
                    filterAlreadyPushed = { batch ->
                        // 每页前半 500 条已在电脑上（预筛跳过），后半 500 条待发送
                        batch.take(batch.size / 2).mapTo(HashSet()) { it.uuid }
                    },
                    transferOne = { item, _, _, onSent ->
                        onSent(10L)
                        false
                    },
                    onProgress = { d, t, _, sk, _, _, _, _ -> progressEvents.add(Triple(d, t, sk)) },
                )
            // 第 1 页预筛完 500 条后，开始传第 1 个待传文件之前，done 只能是「500（预筛跳过）+ 页内已传数」，绝不能是 1000+d
            val early = progressEvents.filter { it.third <= 500 }.firstOrNull { it.first > 0 }
            if (early != null) {
                assertTrue("早期进度 done=${early.first} 不应把整页未传文件算入（最大不应超过已跳过 500 + 少量页内已传）", early.first <= 510)
            }
            var prevDone = 0
            for (ev in progressEvents) {
                assertTrue("进度 done 必须单调递增：$prevDone -> ${ev.first}", ev.first >= prevDone)
                assertTrue("done 不能超过 total：${ev.first}/${ev.second}", ev.first <= ev.second)
                prevDone = ev.first
            }
            assertEquals(total, r.processedCount)
            assertEquals(1500, r.alreadyOnPc)
            assertEquals(1500, r.pushedCount)
            assertEquals(total, prevDone)
        }
}
