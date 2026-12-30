package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.agent.AiWorkspace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** AiWorkspace 路径边界与读写配额纯 JVM 单测（计入 JaCoCo 覆盖率）。 */
class AgentSafetyBaseTest {
    private fun tempRoot(tag: String): File =
        File(System.getProperty("java.io.tmpdir"), "pjm_ws_$tag").apply {
            deleteRecursively()
            mkdirs()
        }

    @Test
    fun workspaceReadsWritesAndListsInItsOwnDirectory() {
        val root = tempRoot("rw")
        try {
            val ws = AiWorkspace.forJob(root, "job-1")
            ws.writeText("sub/a.txt", "hello")
            assertEquals("hello", ws.readText("sub/a.txt"))
            assertEquals(listOf("sub"), ws.list())
            assertEquals(listOf("a.txt"), ws.list("sub"))
            assertTrue(ws.delete("sub/a.txt"))
            assertNull(ws.readText("sub/a.txt"))
            assertFalse(ws.delete(""))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun workspaceRejectsTraversalAbsolutePathsAndBadIds() {
        val root = tempRoot("guard")
        try {
            val ws = AiWorkspace.forJob(root, "plugin.ok")
            for (bad in listOf("../escape.txt", "a/../../escape.txt", "/etc/passwd", "C:\\secret.txt")) {
                try {
                    ws.resolve(bad)
                    fail("必须拒绝越界路径：$bad")
                } catch (e: IllegalArgumentException) {
                    assertTrue(e.message!!.contains("非法") || e.message!!.contains("越界"))
                }
            }
            for (badId in listOf("../evil", "a/b", "id with space")) {
                try {
                    AiWorkspace.forJob(root, badId)
                    fail("必须拒绝非法工作区标识：$badId")
                } catch (e: IllegalArgumentException) {
                    assertTrue(e.message!!.contains("非法"))
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun workspaceEnforcesEntryQuota() {
        val root = tempRoot("quota")
        try {
            val ws = AiWorkspace(root, maxEntryBytes = 8)
            try {
                ws.writeText("big.txt", "0123456789")
                fail("超过配额必须失败")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message!!.contains("配额"))
            }
            assertNull(ws.readText("big.txt"))
        } finally {
            root.deleteRecursively()
        }
    }
}
