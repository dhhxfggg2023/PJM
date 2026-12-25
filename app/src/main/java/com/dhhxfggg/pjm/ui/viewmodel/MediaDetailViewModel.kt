package com.dhhxfggg.pjm.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.repository.CategoryListCache
import com.dhhxfggg.pjm.domain.util.AppBackgroundScope
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.ArchiveCabinetExtractor
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetTasks
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * 媒体详情加载失败的类型化原因：ViewModel 只说「哪一类失败、带什么数据」，
 * 界面按当前语言从字符串资源取文案。
 */
sealed interface MediaLoadError {
    /** 索引里查不到这条相对路径（文件已删除或从未入库） */
    data class Missing(
        val relativePath: String,
    ) : MediaLoadError
}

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
        private val _loadError = MutableStateFlow<MediaLoadError?>(null)
        val loadError: StateFlow<MediaLoadError?> = _loadError

        /**
         * 同分类的文件（按 lastModified 倒序，与文件库列表一致）。
         * 查看器靠它在左右滑动时切到下一张。
         */
        private val _categoryFiles = MutableStateFlow<List<FileEntity>>(emptyList())
        val categoryFiles: StateFlow<List<FileEntity>> = _categoryFiles

        /**
         * 读取指定相对路径的文件元数据。
         *
         * ### 为什么整段都在 IO 线程
         * 这里做三件重活：两次数据库查询（其中一次是**整分类**查询）、
         * 以及对整个分类逐条 `File.exists()` 的磁盘 stat。
         * 后者在几万条的分类里是几万次 stat —— 放在默认的 Main 调度器上，
         * 表现就是「打开一张图片，界面先僵住一下」，越大的分类卡得越明显。
         * 最后的赋值回到主线程：StateFlow 的订阅读者在界面上。
         *
         * @param relativePath 相对 pjm_vault 的路径
         */
        fun loadFile(relativePath: String) {
            viewModelScope.launch {
                val loaded =
                    withContext(Dispatchers.IO) {
                        val entity = fileDao.findByRelativePath(relativePath)
                        val wantsSiblings =
                            entity != null &&
                                (
                                    entity.isImage ||
                                        FileUtils.isVideoFile(entity.name) ||
                                        FileUtils.isAudioFile(entity.name)
                                )
                        val siblings =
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
                        entity to siblings
                    }
                val (entity, siblings) = loaded
                _fileEntity.value = entity
                // 查不到就是「文件不存在或索引缺失」，必须如实说，
                // 不能让界面一直停在加载圈（#152）
                _loadError.value =
                    if (entity == null) {
                        MediaLoadError.Missing(relativePath)
                    } else {
                        null
                    }
                _categoryFiles.value = siblings
            }
        }

        /**
         * 把库内压缩包整包解压到资源柜（跑在应用级后台作用域：离开本页不会打断解压导致半途状态）。
         *
         * @param onNeedPassword 仅在「缺密码或密码错误」时于主线程回调（参数为是否密码错误），UI 据此就地弹/保留密码框。
         */
        fun extractArchiveToCabinet(
            entity: FileEntity,
            password: String?,
            onNeedPassword: (wrongPassword: Boolean) -> Unit,
        ) {
            val app = getApplication<Application>()
            launchExtract(app, entity.name) {
                val outcome = ArchiveCabinetExtractor.extractToCabinet(app, entity, fileDao, password)
                if (outcome == ArchiveCabinetExtractor.Outcome.NeedPassword) {
                    withContext(Dispatchers.Main) { onNeedPassword(false) }
                } else if (outcome == ArchiveCabinetExtractor.Outcome.WrongPassword) {
                    withContext(Dispatchers.Main) { onNeedPassword(true) }
                }
            }
        }

        /** 把库内压缩包里的**单个条目**解压到资源柜（不可预览分支入口） */
        fun extractArchiveEntryToCabinet(
            entity: FileEntity,
            entryPath: String,
            entryOrdinal: Int,
            password: String?,
            onNeedPassword: (wrongPassword: Boolean) -> Unit,
        ) {
            val app = getApplication<Application>()
            launchExtract(app, entity.name) {
                val outcome =
                    ArchiveCabinetExtractor.extractSingleEntryToCabinet(
                        context = app,
                        entity = entity,
                        entryPath = entryPath,
                        entryOrdinal = entryOrdinal,
                        fileDao = fileDao,
                        explicitPassword = password,
                        savedPasswords =
                            com.dhhxfggg.pjm.domain.util.ArchivePasswordStore
                                .candidates(app),
                    )
                if (outcome == ArchiveCabinetExtractor.Outcome.NeedPassword) {
                    withContext(Dispatchers.Main) { onNeedPassword(false) }
                } else if (outcome == ArchiveCabinetExtractor.Outcome.WrongPassword) {
                    withContext(Dispatchers.Main) { onNeedPassword(true) }
                }
            }
        }

        private fun launchExtract(
            app: Application,
            archiveName: String,
            block: suspend () -> Unit,
        ) {
            AppBackgroundScope.scope.launch {
                if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_EXTRACT)) {
                    withContext(Dispatchers.Main) {
                        AppNoticeBus.warning(app.getString(com.dhhxfggg.pjm.R.string.toast_operation_in_progress))
                    }
                    return@launch
                }
                // 登记运行中的 Job：用户在进度卡上点「取消」才能真正中断协程
                CabinetManager.registerTaskJob(
                    CabinetManager.TASK_EXTRACT,
                    kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job],
                )
                try {
                    block()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    PjmLogger.e("MediaDetailVM", "解压失败: $archiveName", e as? Exception)
                } finally {
                    // 立即释放占位（可以马上重试），但保留 finish() 刚写好的完成/失败横幅让 2.5s 自动淡出
                    CabinetManager.endOperation(CabinetManager.TASK_EXTRACT, keepBanner = true)
                }
            }
        }
    }
