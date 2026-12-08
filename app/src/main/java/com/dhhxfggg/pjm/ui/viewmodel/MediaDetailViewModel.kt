package com.dhhxfggg.pjm.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.repository.CategoryListCache
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetTasks
import com.dhhxfggg.pjm.domain.util.FileUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 媒体详情页的状态：负责取文件元数据并维护播放状态。
 */
@HiltViewModel
class MediaDetailViewModel
    @Inject
    constructor(
        application: Application,
        private val fileDao: FileDao,
    ) : AndroidViewModel(application) {
        private val _fileEntity = MutableStateFlow<FileEntity?>(null)
        val fileEntity: StateFlow<FileEntity?> = _fileEntity

        /**
         * 加载失败的原因（相对路径查不到文件时非 null）。
         *
         * 查不到时只把 entity 置 null，界面会一直显示 loading 圈 ——
         * 文件已删除或索引缺失时这一屏**永远转圈**，用户既看不到原因也退不出去（#152）。
         */
        private val _loadError = MutableStateFlow<String?>(null)
        val loadError: StateFlow<String?> = _loadError

        /**
         * 同分类的文件（按 lastModified 倒序，与文件库列表一致）。
         * 查看器靠它在左右滑动时切到下一张。
         */
        private val _categoryFiles = MutableStateFlow<List<FileEntity>>(emptyList())
        val categoryFiles: StateFlow<List<FileEntity>> = _categoryFiles

        /**
         * 读取指定相对路径的文件元数据。
         *
         * @param relativePath 相对 pjm_vault 的路径
         */
        fun loadFile(relativePath: String) {
            viewModelScope.launch {
                val entity = fileDao.findByRelativePath(relativePath)
                _fileEntity.value = entity
                // 查不到就是「文件不存在或索引缺失」，必须如实说，
                // 不能让界面一直停在加载圈（#152）
                _loadError.value =
                    if (entity == null) {
                        "文件不存在或已从索引中移除：$relativePath"
                    } else {
                        null
                    }
                val wantsSiblings =
                    entity != null &&
                        (
                            entity.isImage ||
                                FileUtils.isVideoFile(entity.name) ||
                                FileUtils.isAudioFile(entity.name)
                        )
                _categoryFiles.value =
                    if (wantsSiblings && entity != null) {
                        // 优先用分类缓存：否则每打开一张图都要重新查一遍整张表。
                        // 缓存里可能含已被删除的兄弟条目 —— 左右滑会打开不存在的文件，
                        // 因此只保留磁盘上确实还在的条目（#152）。
                        val cached =
                            CategoryListCache.get(entity.category)
                                ?: runCatching {
                                    // 版本号在查询**之前**取：查询期间若发生入库/删除，
                                    // 这批结果就不该被当成新版本的缓存。
                                    val version = CabinetTasks.currentDataVersion()
                                    fileDao.getFilesByCategoryOnce(entity.category).also {
                                        CategoryListCache.put(entity.category, it, version)
                                    }
                                }.getOrDefault(emptyList())
                        cached.filter { sibling ->
                            val file = CabinetManager.getFileFromEntity(getApplication(), sibling)
                            file.exists()
                        }
                    } else {
                        emptyList()
                    }
            }
        }
    }
