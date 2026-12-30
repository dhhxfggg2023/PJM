package com.dhhxfggg.pjm.ui.viewmodel

import android.content.Context
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.TransferQueryDao
import com.dhhxfggg.pjm.domain.transfer.PcLinkClient
import com.dhhxfggg.pjm.domain.transfer.TransferDryRun
import com.dhhxfggg.pjm.domain.transfer.TransferIdentityStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 差异预览状态控制器：独立于 [TransferViewModel]，避免主 ViewModel 突破 500 行阈值。 */
class TransferDryRunController(
    private val context: Context,
    private val client: PcLinkClient,
    private val dao: TransferQueryDao?,
    private val identityStore: TransferIdentityStore,
    private val scope: CoroutineScope,
) {
    private val _summary = mutableStateOf<TransferDryRun.Summary?>(null)
    val summary: State<TransferDryRun.Summary?> = _summary
    private val _checking = mutableStateOf(false)
    val checking: State<Boolean> = _checking

    fun preview(
        categories: List<String>,
        dates: List<String>,
        pcFreeBytes: Long,
        onMessage: (String) -> Unit,
    ) = scope.launch {
        _checking.value = true
        onMessage(context.getString(R.string.transfer_checking_pc))
        val result =
            withContext(Dispatchers.IO) {
                runCatching { computeDryRun(context, client, dao, identityStore, categories, dates, pcFreeBytes) }
                    .getOrDefault(TransferDryRun.Summary.UNAVAILABLE)
            }
        _checking.value = false
        _summary.value = result
    }
}
