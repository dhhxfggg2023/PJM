package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 维护任务让位闸门的源码级守卫。
 *
 * 查重/完整性/重建索引/清理重复/补指纹都要读全库文件做哈希或比对，
 * 与导入同时跑会让两边都慢数倍。每个重活入口都必须先检查 isOperationActive。
 */
class MaintenanceYieldGuardTest {
    private val source = File("src/main/java/com/dhhxfggg/pjm/ui/viewmodel/CabinetMaintenanceController.kt").readText(Charsets.UTF_8)

    @Test
    fun allHeavyMaintenanceEntriesYieldToActiveOperations() {
        val entries =
            listOf(
                "fun scanForDuplicates()",
                "fun checkIntegrity(",
                "fun syncDatabase(",
                "fun performDeleteDuplicates(",
                "fun computeMissingHashes(",
            )
        entries.forEach { entry ->
            val start = source.indexOf(entry)
            assertTrue("找不到入口 $entry", start >= 0)
            val body = source.substring(start, (start + 1200).coerceAtMost(source.length))
            assertTrue("维护入口 $entry 缺少 isOperationActive 让位闸门", body.contains("CabinetManager.isOperationActive"))
        }
    }
}
