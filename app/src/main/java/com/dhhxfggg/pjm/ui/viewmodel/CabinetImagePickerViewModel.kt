package com.dhhxfggg.pjm.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.util.CabinetManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 资源柜选图弹窗的状态层：按主键游标逐页加载图片，不把整个图片库读进内存。
 *
 * 图片很多时（成千上万张），一次性 `getFilesByCategory().first()` 会物化整个分类，
 * 单是实体对象就能占几 MB；这里用键集分页每次只取一页，滚动到底再取下一页。
 */
@HiltViewModel
class CabinetImagePickerViewModel
    @Inject
    constructor(
        private val repository: FileRepository,
    ) : ViewModel() {
        data class UiState(
            val images: List<FileEntity> = emptyList(),
            val loading: Boolean = false,
            /** 本页返回条数小于页大小，说明已经没有更多了 */
            val endReached: Boolean = false,
        )

        private val _state = MutableStateFlow(UiState())
        val state: StateFlow<UiState> = _state.asStateFlow()

        /** 下一页的游标：0 = 从头开始 */
        private var nextAfterId = 0L

        private var loadJob: Job? = null

        init {
            loadMore()
        }

        /** 加载下一页；正在加载或已到尾时忽略 */
        fun loadMore() {
            if (loadJob?.isActive == true || _state.value.endReached) return
            loadJob =
                viewModelScope.launch {
                    _state.update { it.copy(loading = true) }
                    val page =
                        runCatching {
                            repository.getFilesByCategoryPage(CabinetManager.CAT_IMAGES, nextAfterId, PAGE_SIZE)
                        }.getOrDefault(emptyList())
                    if (page.isNotEmpty()) {
                        nextAfterId = page.last().id
                    }
                    _state.update { old ->
                        old.copy(
                            images = old.images + page,
                            loading = false,
                            endReached = page.size < PAGE_SIZE,
                        )
                    }
                }
        }

        companion object {
            private const val PAGE_SIZE = 60
        }
    }
