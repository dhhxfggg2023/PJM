package com.dhhxfggg.pjm.ui.navigation

/**
 * 热力图某档进入文件库时用的大小筛选路由。纯字符串拼装与解析，不依赖 Android。
 *
 * 独立成纯函数的原因：末档没有上限，必须省略 sizeMax 参数；解析侧还要把空串、
 * 非法数字统一归成 null（「清除筛选」按钮是否出现取决于此）。这些规则写在
 * Compose 路由表里无法单测，提出来就能直接断言。
 */
object SizeFilterRoute {
    const val PREFIX = "file_viewer/"

    /**
     * 生成带大小区间的文件库路由。
     *
     * 末档（无上限）不传 sizeMax。
     *
     * 「无上限」的哨兵统一为 [NO_UPPER_BOUND]（#138）：
     * 旧实现只把「等于 Long.MAX_VALUE」当作无上限，这条约定只写在注释里，
     * 任何传 -1L 之类哨兵值的调用方都会拼出 sizeMax=-1，
     * 并被解析成真实上限，筛选结果恒为空。
     * 现在**所有**负值与 Long.MAX_VALUE 都按「无上限」处理。
     */
    fun build(
        encodedCategory: String,
        sizeMin: Long,
        sizeMax: Long,
    ): String {
        val base = PREFIX + encodedCategory + "?sizeMin=" + sizeMin
        return if (sizeMax < 0L || sizeMax >= Long.MAX_VALUE) base else base + "&sizeMax=" + sizeMax
    }

    /** 「无上限」的哨兵值：任何负值与 Long.MAX_VALUE 都表示无上限 */
    const val NO_UPPER_BOUND = Long.MAX_VALUE

    /** 从路由里取出 sizeMin；缺失、空串、非法数字都归一成 null */
    fun parseSizeMin(route: String): Long? = parseParam(route, "sizeMin")

    /** 从路由里取出 sizeMax；缺失、空串、非法数字都归一成 null */
    fun parseSizeMax(route: String): Long? = parseParam(route, "sizeMax")

    /**
     * 解析**单个**参数值（导航参数已经是拆好的字符串）。
     *
     * 与 [parseSizeMin] / [parseSizeMax] 共用同一套规则（#137）：
     * 缺失、空串、非法数字都归一成 null；负值按「无上限」处理。
     * Navigation 里自己写的 toLongOrNull 与本文件并存过，两套规则迟早漂移。
     */
    fun parseSizeValue(raw: String?): Long? =
        raw
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.toLongOrNull()
            ?.takeIf { it >= 0L }

    private fun parseParam(
        route: String,
        name: String,
    ): Long? {
        val query = route.substringAfter('?', "")
        if (query.isEmpty()) return null
        for (part in query.split('&')) {
            val key = part.substringBefore('=', "")
            if (key != name) continue
            return part.substringAfter('=', "").toLongOrNull()
        }
        return null
    }
}
