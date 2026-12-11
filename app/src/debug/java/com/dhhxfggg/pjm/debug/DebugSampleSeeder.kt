package com.dhhxfggg.pjm.debug

import android.content.Context
import com.dhhxfggg.pjm.MainApplication
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.upsertAllLocked
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * **只在调试版存在**：把打包进 `assets/samples/` 的示例文件灌进资源柜。
 *
 * ### 为什么它不在 main 源码集里
 * 「一键填充测试数据」是开发期的脚手架，不是产品功能。放在 `src/debug/` 之后，
 * release 变体编译的是 `src/release/` 里的空实现 —— **产物里根本没有这段代码**，
 * 也没有那些示例文件（assets 同样只在 debug 里）。
 * 这比 `if (BuildConfig.DEBUG)` 强一档：后者只是运行时不执行，代码与素材仍在包里，
 * 一次误判（或反射调用）就能在正式版触发。
 *
 * ### 为什么走 `digestFileToEntity`
 * 它是「名字 + 流 → 实体」的唯一出口（分类、命名、指纹、入库时间都在里面）。
 * 自己往 `pjm_vault` 里丢文件再手写数据库行会绕开这些规则，
 * 结果是库里有文件但分类错误、没有指纹、热力图掉进 1970 分组 —— 那样的「示例数据」
 * 反而会把真实缺陷掩盖掉。
 */
internal object DebugSampleSeeder {
    private const val TAG = "DebugSampleSeeder"

    /** 示例文件在 assets 里的目录 */
    private const val ASSET_DIR = "samples"

    /**
     * 灌入全部示例文件，返回成功条数。
     *
     * 已存在同名文件时**不跳过**（资源柜本来就允许重名，物理名带 UUID）：
     * 重复灌入会产生两组重复文件，正好可以用来验「查找重复」。
     */
    suspend fun seed(context: Context): Int =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val dao =
                EntryPointAccessors
                    .fromApplication(app, MainApplication.MainAppEntryPoint::class.java)
                    .fileDao()
            val names =
                runCatching {
                    app.assets
                        .list(ASSET_DIR)
                        ?.toList()
                        .orEmpty()
                }.getOrDefault(emptyList())
            if (names.isEmpty()) {
                PjmLogger.w(TAG, "assets/$ASSET_DIR 为空，没有可灌入的示例文件")
                return@withContext 0
            }
            val entities = mutableListOf<FileEntity>()
            names.forEach { name ->
                val entity =
                    runCatching {
                        app.assets.open("$ASSET_DIR/$name").use { input ->
                            CabinetManager.digestFileToEntity(app, name, input)
                        }
                    }.getOrNull()
                        ?.getOrNull()
                if (entity != null) {
                    entities += entity
                } else {
                    PjmLogger.w(TAG, "示例文件入库失败: $name")
                }
            }
            if (entities.isNotEmpty()) {
                dao.upsertAllLocked(entities)
                CabinetManager.triggerRefresh()
            }
            PjmLogger.i(TAG, "示例数据灌入完成: ${entities.size}/${names.size}")
            entities.size
        }
}
