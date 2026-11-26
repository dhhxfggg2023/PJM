package com.dhhxfggg.pjm.data.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 发现页的浏览记录。
 *
 * 独立于 [FileEntity] 主表，避免污染核心资产索引，也不随之重建。
 * 发现页按它实现「没看过的优先」：以 relativePath 为主键，与 FileEntity.relativePath 对应。
 *
 * @property relativePath 库内相对路径，与 FileEntity.relativePath 对应
 * @property viewedAt 最近一次浏览时间（epoch millis）
 */
@Entity(
    tableName = "view_history",
    indices = [Index(value = ["viewedAt"])],
)
data class ViewHistoryEntity(
    @PrimaryKey val relativePath: String,
    val viewedAt: Long,
)
