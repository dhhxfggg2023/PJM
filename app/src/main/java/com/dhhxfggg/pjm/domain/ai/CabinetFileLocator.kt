package com.dhhxfggg.pjm.domain.ai

import android.content.Context
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.CabinetManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 「把库内相对路径换成磁盘上的文件」的入口。
 *
 * ### 为什么要有这一层
 * 聊天附件的内容（文本正文、PDF 渲染页）要在 [ChatService] 里读，
 * 而库内文件的真实路径只有 [CabinetManager] 算得出来 —— 它要 Context。
 * 让服务层持有一个 Context 也能跑，但那样「怎么定位库内文件」这件事就有了
 * 两个所有者：这里一次、`read_cabinet_file` 一次，迟早分叉。
 *
 * 接口只暴露 File，不暴露「路径怎么拼」：路径规则仍然只有 CabinetManager 知道。
 */
interface CabinetFileLocator {
    /** 库内相对路径 → 磁盘文件；索引里没有、或磁盘上不在了，返回 null */
    suspend fun locate(relativePath: String): File?
}

@Singleton
class AndroidCabinetFileLocator
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val fileDao: FileDao,
    ) : CabinetFileLocator {
        override suspend fun locate(relativePath: String): File? {
            val entity: FileEntity = fileDao.findByRelativePath(relativePath) ?: return null
            val file = CabinetManager.getFileFromEntity(context, entity)
            return file.takeIf { it.isFile }
        }
    }
