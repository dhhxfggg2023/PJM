package com.dhhxfggg.pjm.data.model

import androidx.compose.runtime.Immutable
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 库内文件的索引行，files 表的唯一实体。
 *
 * 一次入库一行；relativePath 是稳定主键（磁盘上的 UUID 文件名），id 自增，
 * 其余索引见 [indices]，按实际查询形态成对设计。
 */
@Entity(
    tableName = "files",
    indices = [
        Index(value = ["relativePath"], unique = true),
        Index(value = ["category"]),
        Index(value = ["contentHash"]),
        // 视频查重按感知指纹分组；与 contentHash 分列后单独建索引
        Index(value = ["perceptualHash"]),
        Index(value = ["lastModified"]),
        // 分类页是 WHERE category=? ORDER BY lastModified DESC，复合索引直接出顺序，免去整分类排序
        Index(value = ["category", "lastModified"]),
        // 随机抽取与键集分页是 WHERE category=? AND id >= ? ORDER BY id，复合索引可直接 seek
        Index(value = ["category", "id"]),
        // 热力图的按天聚合与「可选日期」都是 GROUP BY 入库日 / ORDER BY 入库日，
        // 走本列的单列索引可以按序扫描直接分组，不再对每行求日期表达式
        Index(value = ["importedDay"]),
        // 查重先按 size 分组/IN 过滤；单列索引让 GROUP BY size 走有序扫描并重命中候选行
        Index(value = ["size"]),
        // 软删除过滤必须能走索引前缀，避免常规查询退化成全表扫
        Index(value = ["deletedAt", "category", "lastModified", "id"]),
        Index(value = ["deletedAt", "importedDay"]),
    ],
)
@Immutable
data class FileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val relativePath: String, // 库内相对路径 (UUID格式)
    val name: String, // 原始文件名
    val size: Long, // 字节大小
    val category: String, // 资产分类 (images, videos, bili_videos etc.)
    val lastModified: Long, // 最后修改时间
    val isImage: Boolean, // 快捷识别是否为图片
    val extension: String, // 后缀名
    val contentHash: String?, // MD5 指纹 (延迟计算，用于去重)
    // 视频感知指纹（`fp:时长|宽|高|dHash`），只给视频查重用。
    //
    // ### 为什么必须与 contentHash 分列
    // 这一列曾与 contentHash 共用：查重算完视频感知指纹后**覆盖**掉 MD5，
    // 完整性校验随即再也找不到可比对的 MD5（视频全都变成「未校验」）；
    // 「补建指纹」又把 MD5 写回去，下一轮查重再覆盖成感知指纹 —— 两个写入方
    // 抢同一列，谁最后写谁赢，于是「永远有文件没指纹」且点多少次补建都不会收敛。
    //
    // 现在语义固定：contentHash 只存 MD5，perceptualHash 只存视频感知指纹。
    val perceptualHash: String? = null,
    // 入库时间（毫秒）：与 lastModified（文件自身时间）分开记，命名与统计只用这一列
    val importedAt: Long = 0,
    // 入库日（本地时区，自 1970-01-01 起的天数）：写入时就算好，热力图按天聚合/
    // 取最近日期只按这一列分组排序。此前聚合用 date(COALESCE(...) / 1000, 'unixepoch', 'localtime')，
    // 那是「每行现算」的表达式，任何索引都用不上，四万行要全表扫 + 建临时表。
    // 老行由迁移回填，正常写入路径必须写入非 0 值；0 只会出现在异常数据上，会被计入 1970 分组。
    val importedDay: Int = 0,
    // 回收站软删除：非 null 即处于回收站，物理文件仍留在 pjm_vault/ 原位置不动
    val deletedAt: Long? = null,
    // 入回收站前的原分类，恢复时还原
    val originalCategory: String? = null,
) {
    companion object {
        /**
         * 由「入库时间 / 最后修改时间」算出本地时区的入库日（自 1970-01-01 起的天数）。
         *
         * 与旧查询里 `date(COALESCE(NULLIF(importedAt,0), lastModified)/1000,'unixepoch','localtime')`
         * 取的是同一天：importedAt 为 0 的老数据仍然退回 lastModified，
         * 因此改列不会让既有热力图分桶发生漂移。
         *
         * 用 UTC 偏移手算而不是 Calendar/TimeZone：热力图一次要算几万行，
         * 每行新建 Calendar 的开销明显；这里按系统默认时区在当天的偏移换算即可。
         */
        fun importedDayOf(
            importedAt: Long,
            lastModified: Long,
        ): Int {
            val millis = if (importedAt > 0L) importedAt else lastModified
            val offset =
                java.util.TimeZone
                    .getDefault()
                    .getOffset(millis)
            // 先平移到本地时间再整除：直接对 UTC 毫秒数取整会把 0 点前的文件算到前一天
            return Math
                .floorDiv(millis + offset, 86_400_000L)
                .toInt()
        }
    }
}
