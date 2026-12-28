package com.dhhxfggg.pjm.domain.service

/** 后台扫描状态的纯判定：按真实心跳与断档记录给出 verdict，不用猜开关是否生效。 */
internal object TakeoverBackgroundVerdict {
    internal enum class Kind { NONE, OK, BAD }

    internal data class Result(
        val kind: Kind,
        val lastScanAt: Long,
        val ageMin: Int,
        val gapCount: Int,
        val textArguments: List<Any> = emptyList(),
    )

    /** 3 分钟内有过扫描算健康；从无扫描记录算未启动；其余为停摆。 */
    fun evaluate(
        lastScanAt: Long,
        gapCount: Int,
        now: Long = System.currentTimeMillis(),
    ): Result {
        if (lastScanAt <= 0L) return Result(Kind.NONE, 0L, -1, gapCount)
        val ageMin = ((now - lastScanAt) / 60_000L).toInt().coerceAtLeast(0)
        val kind = if (ageMin in 0..3) Kind.OK else Kind.BAD
        return Result(kind, lastScanAt, ageMin, gapCount, listOf(ageMin))
    }
}
