package com.dhhxfggg.pjm.data.db

/**
 * 「从电脑取回」判重用的轻量投影：只取名字与大小。
 *
 * 用具名投影而非整行 [com.dhhxfggg.pjm.data.model.FileEntity]：单个分类可达数万条，
 * 建 (名字, 大小) 去重集合时不必把 relativePath / contentHash 等字段一并读进内存。
 */
data class NameSize(
    val name: String,
    val size: Long,
)
