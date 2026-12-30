package com.dhhxfggg.pjm.data.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** 自由标签：与系统单值 category 正交，不破坏原有分类逻辑。 */
@Entity(
    tableName = "tags",
    indices = [Index(value = ["name"], unique = true)],
)
data class TagEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val colorHex: String? = null,
    val createdAt: Long,
)

/** 文件 ↔ 标签多对多关联。 */
@Entity(
    tableName = "file_tags",
    primaryKeys = ["fileId", "tagId"],
    indices = [Index(value = ["tagId"])],
)
data class FileTagEntity(
    val fileId: Long,
    val tagId: Long,
)
