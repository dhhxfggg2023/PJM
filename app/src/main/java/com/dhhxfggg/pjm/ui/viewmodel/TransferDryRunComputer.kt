package com.dhhxfggg.pjm.ui.viewmodel

import android.content.Context
import com.dhhxfggg.pjm.data.db.TransferQueryDao
import com.dhhxfggg.pjm.domain.transfer.PcLinkClient
import com.dhhxfggg.pjm.domain.transfer.TransferDryRun
import com.dhhxfggg.pjm.domain.transfer.TransferIdentityStore
import com.dhhxfggg.pjm.domain.util.CabinetPaths
import java.io.File

/** 手机端推送差异预览：只读轻量清单 + 向 PC 端查已存在键，404 时平滑降级。 */
internal suspend fun computeDryRun(
    context: Context,
    client: PcLinkClient,
    dao: TransferQueryDao?,
    identityStore: TransferIdentityStore,
    categories: List<String>,
    dates: List<String>,
    pcFreeBytes: Long,
): TransferDryRun.Summary {
    val probe = client.state() ?: return TransferDryRun.Summary.UNAVAILABLE
    val fmt = PcLinkClient.DATE_FORMAT
    val root = CabinetPaths.cabinetRoot(context)
    val epochDays =
        dates.map {
            com.dhhxfggg.pjm.domain.transfer.PushScopePolicy
                .epochDayOfLocalDate(it)
        }
    val items = ArrayList<TransferDryRun.Item>()
    var afterId = 0L
    val pageSize = 1000
    while (true) {
        val rows =
            if (dao == null) {
                emptyList()
            } else {
                when {
                    epochDays.isEmpty() -> dao.pageLightBySelectedCategories(categories, afterId, pageSize)
                    epochDays.size <= 900 -> dao.pageLightBySelectedCategoriesAndDays(categories, epochDays, afterId, pageSize)
                    else -> dao.pageLightBySelectedCategoriesAndRange(categories, epochDays.min(), epochDays.max(), afterId, pageSize)
                }
            }
        if (rows.isEmpty()) break
        for (row in rows) {
            val key = row.category + "|" + TransferIdentityStore.uuidForUpload(row.relativePath, identityStore)
            val exists = File(root, row.relativePath).isFile
            items.add(TransferDryRun.Item(key = key, size = row.size, missingLocally = !exists))
        }
        afterId = rows.last().id
        if (rows.size < pageSize) break
    }
    // 按本次候选 key 流式交集，避免把电脑端全量账本拉进手机内存（S37 原则）
    val byCategory = items.groupBy { it.key.substringBefore('|') }
    val existing = HashSet<String>()
    for ((cat, group) in byCategory) {
        val candidates = group.mapTo(HashSet()) { it.key }
        val reader =
            try {
                client.openGet(
                    com.dhhxfggg.pjm.domain.transfer.PushResumeFilter
                        .scopeQuery(cat, ""),
                )
            } catch (e: Exception) {
                return TransferDryRun.Summary.UNAVAILABLE
            }
        existing.addAll(
            reader.use {
                com.dhhxfggg.pjm.domain.transfer.PushResumeFilter
                    .intersectStream(it, candidates)
            },
        )
    }
    return TransferDryRun.summarize(items, existing, if (probe.free >= 0) probe.free else pcFreeBytes)
}
