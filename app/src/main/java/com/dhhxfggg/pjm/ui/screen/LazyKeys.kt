package com.dhhxfggg.pjm.ui.screen

// Lazy 列表稳定 key 的唯一实现。
//
// 内容重复时（同一时间戳的重复歌词行、同名同页章节）必须补序号，
// 否则 LazyColumn 会因 key 重复直接抛 IllegalArgumentException。
// 全项目只此一份：各查看器各写一份时，补序号的规则容易只改到其中一处。

internal fun uniqueKeys(bases: List<String>): List<String> {
    val seen = HashMap<String, Int>(bases.size)
    return bases.map { base ->
        val count = (seen[base] ?: 0) + 1
        seen[base] = count
        if (count == 1) base else base + "#" + count
    }
}
