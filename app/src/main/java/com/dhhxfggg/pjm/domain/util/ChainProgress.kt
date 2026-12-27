package com.dhhxfggg.pjm.domain.util

/**
 * 同一条操作链路内多个动作的进度映射（纯 Kotlin，无 Android 依赖）。
 *
 * [bounds] 是各动作的累计完成边界（升序，最后一项固定为 1f），第 i 个动作占
 * `(bounds[i-1], bounds[i]]` 这一段。传入当前动作序号与该动作自身的完成度
 * [local]，即可得到整条链路的加权总进度：已完成动作的整段自然填满，当前动作只填自己那一段，
 * 后续动作保持为空。**最后一个动作没有真正完成（local < 1）时绝不返回 1f。**
 */
internal object ChainProgress {
    /** 规范化阶段边界：裁剪到 [0, 1]，去掉不递增的项，并保证以 1f 收尾。 */
    fun normalize(bounds: List<Float>): List<Float> {
        val result = mutableListOf<Float>()
        bounds.forEach { raw ->
            val v = raw.coerceIn(0f, 1f)
            if (result.isEmpty()) {
                if (v > 0f) result.add(v)
            } else if (v > result.last()) {
                result.add(v)
            }
        }
        if (result.isEmpty() || result.last() < 1f) result.add(1f)
        return result
    }

    /**
     * 第 [stageIndex] 个动作完成 [local] 时整条链路的总进度。
     * 越界的阶段序号被夹到首/尾；local 被夹到 0..1。
     */
    fun at(
        bounds: List<Float>,
        stageIndex: Int,
        local: Float,
    ): Float {
        val stages = normalize(bounds)
        val index = stageIndex.coerceIn(0, stages.lastIndex)
        val start = if (index == 0) 0f else stages[index - 1]
        val end = stages[index]
        val fraction = local.coerceIn(0f, 1f)
        return (start + (end - start) * fraction).coerceIn(0f, 1f)
    }

    /**
     * 单调推进器：同一个任务里多个线程（并发 URI、密码重试、回调线程）各自上报时，
     * 进度只增不减；进入后面的动作意味着前面的动作已经完成。
     *
     * 与纯函数 [at] 的唯一区别：**只有 [complete] 才会返回 1f**。即使最后一个动作被误报到 1，
     * 未宣告完成前也最多停在 `1f - UNFINISHED_EPSILON`，从机制上杜绝「先满 100% 后面还有动作」。
     */
    class Tracker(
        bounds: List<Float>,
    ) {
        val stages: List<Float> = normalize(bounds)
        private val lock = Any()
        private var stageIndex = 0
        private var local = 0f
        private var completed = false

        fun report(
            stage: Int,
            fraction: Float,
        ): Float =
            synchronized(lock) {
                if (!completed) {
                    val index = stage.coerceIn(0, stages.lastIndex)
                    val value = fraction.coerceIn(0f, 1f)
                    when {
                        index > stageIndex -> {
                            stageIndex = index
                            local = value
                        }
                        index == stageIndex && value > local -> local = value
                    }
                }
                currentLocked()
            }

        /** 只有整条链路所有动作都真正完成时才调用。 */
        fun complete(): Float =
            synchronized(lock) {
                completed = true
                stageIndex = stages.lastIndex
                local = 1f
                1f
            }

        fun progress(): Float = synchronized(lock) { currentLocked() }

        fun currentStage(): Int = synchronized(lock) { stageIndex }

        private fun currentLocked(): Float {
            if (completed) return 1f
            val start = if (stageIndex == 0) 0f else stages[stageIndex - 1]
            val end = stages[stageIndex]
            val raw = start + (end - start) * local
            return if (stageIndex == stages.lastIndex) raw.coerceAtMost(1f - UNFINISHED_EPSILON) else raw.coerceIn(0f, 1f)
        }

        private companion object {
            const val UNFINISHED_EPSILON = 0.0005f
        }
    }
}
