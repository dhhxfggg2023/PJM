package com.dhhxfggg.pjm.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 「应用接管」里被接管的第三方应用。
 *
 * 存在即启用：不设单独的开关字段。用户加入即接管，移除即停止，
 * 从而不存在「开关开着但列表里没有」的矛盾状态。
 *
 * @property packageName 包名（主键，同一个应用只会有一行）
 * @property displayName 加入时的应用名快照；应用改名或卸载后仍可显示，不会变成空白行
 * @property addedAt     加入时间（列表排序用，先加的在前）
 */
@Entity(tableName = "managed_apps")
data class ManagedAppEntity(
    @PrimaryKey val packageName: String,
    val displayName: String,
    // 默认值放在主构造里时，copy() 会**静默刷新**这个时间戳（#22）：
    // 任何一次 copy(displayName = ...) 都会把「加入时间」改成当前时刻，
    // 列表排序随之错乱（先加的排到后面）。
    // 改成次构造 + 显式默认值：copy() 不会重跑次构造，原值原样保留。
    val addedAt: Long,
) {
    constructor(
        packageName: String,
        displayName: String,
    ) : this(packageName, displayName, System.currentTimeMillis())
}
