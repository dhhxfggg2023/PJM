package com.dhhxfggg.pjm.domain.util

/**
 * 接管账本里的「文件身份」。
 *
 * ## 为什么需要它
 *
 * 账本的主键是**路径**（`file:// + 绝对路径`）。路径不是身份：
 * 用户删掉原图之后，用**同一个文件名**再存一张新图，两者的路径完全相同。
 * 于是旧账本行会把这张新图当成「当初那个删不掉的文件」——
 * 目录深扫的自愈分支会直接把它删掉（而它从未进过库），
 * 媒体通道则会因为「已处理」而直接跳过（它永远不会被接管）。
 * 两种都是**直接销毁用户数据**。
 *
 * ## 身份是什么
 *
 * 大小 + 修改时间。两者一起才够：只看大小，改过的文件会撞上；
 * 只看时间，被原样替换的同尺寸文件会撞上。
 *
 * 精度统一到**秒**：媒体库通道拿到的是 MediaStore 的 `DATE_MODIFIED`（本来就是秒），
 * 目录深扫拿到的是 `File.lastModified()`（毫秒）。不统一的话同一文件在两条通道
 * 会算出不同的身份，白白当成两个文件各导入一份。
 */
internal object TakeoverIdentity {
    /**
     * 修改时间的容差（秒）。
     *
     * 文件系统的 mtime 精度不一（有些只到秒，有些到纳秒），
     * MediaStore 记录的又是另一个来源。差 2 秒以内视为同一时刻。
     */
    private const val MTIME_TOLERANCE_SEC = 2L

    /** 身份是否「已知」：老版本账本行没有这两列，取值为 0，表示未知 */
    fun isKnown(
        size: Long,
        lastModifiedSec: Long,
    ): Boolean = size > 0L && lastModifiedSec > 0L

    /**
     * 算出一个文件的身份。
     *
     * @param size 字节数
     * @param lastModifiedMs 修改时间（毫秒）
     */
    fun of(
        size: Long,
        lastModifiedMs: Long,
    ): Identity = Identity(size = size, lastModifiedSec = lastModifiedMs / 1000L)

    /**
     * 算出一个文件的身份（修改时间本来就是秒时用）。
     */
    fun ofSeconds(
        size: Long,
        lastModifiedSec: Long,
    ): Identity = Identity(size = size, lastModifiedSec = lastModifiedSec)

    /**
     * 账本里记录的身份与当前文件是否**是同一个文件**。
     *
     * @param recorded 账本行里记录的身份
     * @param actual 当前磁盘/媒体库上的文件身份
     * @return true 表示确认为同一个文件
     *
     * 身份**未知**时（老账本行）返回 true：没有证据证明它不同，
     * 按「同一个文件」处理以保持既有行为。此时调用方不得据此执行破坏性操作 ——
     * 见 [isKnown]。
     */
    fun sameFile(
        recorded: Identity,
        actual: Identity,
    ): Boolean {
        if (!isKnown(recorded.size, recorded.lastModifiedSec)) return true
        if (recorded.size != actual.size) return false
        return kotlin.math.abs(recorded.lastModifiedSec - actual.lastModifiedSec) <= MTIME_TOLERANCE_SEC
    }

    /** 一个文件的身份 */
    data class Identity(
        val size: Long,
        val lastModifiedSec: Long,
    )
}
