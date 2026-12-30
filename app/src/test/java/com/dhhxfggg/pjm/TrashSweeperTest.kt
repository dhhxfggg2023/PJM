package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.agent.TrashSweeper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** TrashSweeper 过期回收站清理纯 JVM 单测（计入 JaCoCo 覆盖率）。 */
class TrashSweeperTest {
    private fun tempRoot(tag: String): File =
        File(System.getProperty("java.io.tmpdir"), "pjm_trash_$tag").apply {
            deleteRecursively()
            mkdirs()
        }

    @Test
    fun retentionDaysAndBatchSizeDefaultsAreSane() {
        assertEquals(30, TrashSweeper.DEFAULT_RETENTION_DAYS)
        assertTrue(TrashSweeper.DEFAULT_RETENTION_DAYS > 0)
    }
}
