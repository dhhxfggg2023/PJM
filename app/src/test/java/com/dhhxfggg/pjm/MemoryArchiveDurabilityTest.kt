package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.memory.MemoryArchive
import com.dhhxfggg.pjm.domain.ai.memory.MemoryEntry
import com.dhhxfggg.pjm.domain.util.DurableFiles
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/** 记忆冷库掉电/崩溃耐久性：替换阶段任何失败都不能让旧冷库丢失 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MemoryArchiveDurabilityTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    private fun entry(
        id: String,
        text: String,
    ) = MemoryEntry(
        id = id,
        text = text,
        importance = 5,
        createdAt = 1_000L,
        useCount = 0,
        lastUsedAt = 0L,
        pinned = false,
    )

    @After
    fun tearDown() {
        MemoryArchive.fileOpsForTest = null
        runBlocking { MemoryArchive.clear(context) }
    }

    @Test
    fun legacyApi24To25BranchDoesNotDeleteTargetBeforeReplacing() {
        val dir = context.filesDir
        val target = java.io.File(dir, "legacy_api_target.txt")
        val temp = java.io.File(dir, "legacy_api_target.txt.tmp")
        try {
            target.writeText("old")
            temp.writeText("new")
            DurableFiles.replaceWithLegacyPosixForTest(temp, target)
            assertEquals("new", target.readText())
        } finally {
            target.delete()
            temp.delete()
        }
    }

    @Test
    fun restoreKeepsOldArchiveWhenAtomicReplaceFails() =
        runBlocking {
            MemoryArchive.clear(context)
            MemoryArchive.append(context, listOf(entry("a", "喜欢喝咖啡"), entry("b", "偏好中文")))
            assertEquals(2, MemoryArchive.count(context))

            MemoryArchive.fileOpsForTest =
                object : DurableFiles.FileOps by DurableFiles.DefaultFileOps {
                    override fun replaceTarget(
                        temp: java.io.File,
                        target: java.io.File,
                    ): Unit = throw IOException("crash during rename")
                }
            try {
                MemoryArchive.restore(context) { emptyList() }
                fail("replace 抛错时 restore 必须把失败抛出来，不能报成功")
            } catch (_: IOException) {
                // expected
            }
            assertEquals("替换失败时旧冷库条数必须原样保留", 2, MemoryArchive.count(context))
            assertEquals(listOf("喜欢喝咖啡", "偏好中文"), MemoryArchive.read(context).map { it.text })
        }

    @Test
    fun restoreReplacesExistingArchiveWithoutNeedingToDeleteTargetFirst() =
        runBlocking {
            MemoryArchive.clear(context)
            MemoryArchive.append(context, listOf(entry("a", "旧一"), entry("b", "旧二")))
            var deleteSeen = false
            // 让正式文件处于「被占用不可删」状态模拟 rename 前不删旧文件：
            // 正确实现走原子覆盖，不调用 File.delete()，因此不会有任何窗口让文件消失。
            MemoryArchive.fileOpsForTest =
                object : DurableFiles.FileOps by DurableFiles.DefaultFileOps {
                    override fun replaceTarget(
                        temp: java.io.File,
                        target: java.io.File,
                    ) {
                        assertTrue("执行 rename 前正式文件必须仍然存在", target.isFile)
                        DurableFiles.DefaultFileOps.replaceTarget(temp, target)
                        deleteSeen = true
                    }
                }
            val restored = MemoryArchive.restore(context) { entries -> entries.take(1) }
            assertEquals(2, restored)
            assertTrue(deleteSeen)
            assertEquals(listOf("旧一"), MemoryArchive.read(context).map { it.text })
        }
}
