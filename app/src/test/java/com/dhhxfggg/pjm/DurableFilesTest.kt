package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.DurableFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** 原子文件替换契约：替换失败绝不丢旧正式文件，临时文件保留可恢复 */
class DurableFilesTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun replacesExistingTargetAtomicallyWithUtf8() {
        val target = File(tempDir.root, "archive.jsonl")
        target.writeText("旧内容\n", Charsets.UTF_8)
        DurableFiles.writeAtomically(target, "新内容\n第二行\n")
        assertEquals("新内容\n第二行\n", target.readText(Charsets.UTF_8))
        assertFalse("替换成功后不应残留临时文件", File(tempDir.root, "archive.jsonl.tmp").exists())
    }

    @Test
    fun failureBeforeReplaceKeepsOldTargetIntactAndTempRecoverable() {
        val target = File(tempDir.root, "archive.jsonl")
        target.writeText("旧版完整内容\n", Charsets.UTF_8)
        val simulatedPowerLoss =
            object : DurableFiles.FileOps by DurableFiles.DefaultFileOps {
                override fun replaceTarget(
                    temp: File,
                    target: File,
                ) {
                    // 模拟掉电/被杀：正式文件尚未被替换，新内容只在 temp 中
                    throw IOException("simulated crash before rename")
                }
            }
        try {
            DurableFiles.writeAtomically(target, "残缺的新内容\n", simulatedPowerLoss)
            fail("应把替换失败抛给调用方")
        } catch (_: IOException) {
            // expected
        }
        assertEquals("旧正式文件绝不能丢", "旧版完整内容\n", target.readText(Charsets.UTF_8))
        val temp = File(tempDir.root, "archive.jsonl.tmp")
        assertTrue("临时文件应保留以便诊断/恢复", temp.isFile)
        assertEquals("残缺的新内容\n", temp.readText(Charsets.UTF_8))
    }

    @Test
    fun legacyDeleteThenRenameLosesTargetWhenRenameFails() {
        // 对照证明旧算法（先删正式文件再 rename）在 rename 失败时确实丢数据：
        // 若哪天有人把 writeAtomically 改回先 delete 再改名，上面一条测试立刻变红。
        val target = File(tempDir.root, "legacy.jsonl")
        target.writeText("important old memory\n")
        val temp = File(tempDir.root, "legacy.jsonl.tmp")
        temp.writeText("partial")
        if (target.exists()) target.delete()
        temp.delete() // 模拟 rename 前进程死亡，tmp 也没保住
        assertFalse("旧算法在 delete 与 rename 之间崩溃确实会丢正式文件", target.exists())
    }

    @Test
    fun emptyContentStillReplacesNonEmptyTarget() {
        val target = File(tempDir.root, "archive.jsonl")
        target.writeText("non-empty")
        DurableFiles.writeAtomically(target, "")
        assertTrue(target.isFile)
        assertEquals("", target.readText())
    }
}
