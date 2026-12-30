package com.dhhxfggg.pjm.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

/** 漫画/图集阅读进度：键为压缩包相对路径，纳入 .pjmbak 备份。 */
@Entity(tableName = "comic_progress")
data class ComicProgressEntity(
    @PrimaryKey val relativePath: String,
    val pageIndex: Int,
    val mode: String,
    val direction: String,
    val updatedAt: Long,
)
