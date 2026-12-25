package com.dhhxfggg.pjm.ui.viewmodel

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.ArchiveCabinetExtractor
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 资源柜 zip/7z/rar 的手动解压入口，与 .pjm 容器提取分开 */
internal fun FileViewerViewModel.extractArchiveToCabinet(
    entity: FileEntity,
    password: String? = null,
    scope: CoroutineScope = viewModelScope,
) {
    scope.launch {
        if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_EXTRACT)) {
            withContext(Dispatchers.Main) {
                AppNoticeBus.warning(title = getApplication<Application>().getString(R.string.toast_operation_in_progress))
            }
            return@launch
        }
        try {
            val dao =
                dagger.hilt.android.EntryPointAccessors
                    .fromApplication(
                        getApplication<Application>().applicationContext,
                        com.dhhxfggg.pjm.MainApplication.MainAppEntryPoint::class.java,
                    ).fileDao()
            ArchiveCabinetExtractor.extractToCabinet(getApplication(), entity, dao, password)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            PjmLogger.e("FileViewerVM", "解压压缩包失败: ${e.javaClass.simpleName}", e as? Exception)
        } finally {
            CabinetManager.endOperation(CabinetManager.TASK_EXTRACT)
        }
    }
}
