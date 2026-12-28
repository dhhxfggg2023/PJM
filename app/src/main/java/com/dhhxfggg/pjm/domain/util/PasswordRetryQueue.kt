package com.dhhxfggg.pjm.domain.util

import android.net.Uri

/**
 * 「等用户输入密码」的待办队列。
 *
 * 背景：批量分享多个加密压缩包时，[IngestionEngine] 对**每个**加密条目
 * 各发一次 PasswordRequired。只用一个 pendingUris 字段的话，第二个事件会把第一个覆盖掉：
 * 弹框提示的是「文件 A 已加密」，用户输完密码后实际重试的却是文件 B，
 * 文件 A 既不重试也不报错，等于被静默丢弃。
 *
 * 这里把待办文件按到达顺序排队，每次只让界面显示一个密码框；
 * 用户确认后只重试队首那一个文件，失败会重新入队，成功即出队。
 */
internal class PasswordRetryQueue {
    /** 一个等待密码的文件 */
    data class Entry(
        val uri: Uri,
        val fileName: String,
        val isWrongPassword: Boolean = false,
    )

    private val queue = ArrayDeque<Entry>()

    /** 界面上是否已经有一个密码框在等用户输入；同一时刻只允许一个 */
    private var dialogOutstanding = false

    /** 自上次汇报以来用户放弃输入密码的文件数，供整批交互结束时统一告知 */
    private var skippedCount = 0

    /** 排队中的文件数 */
    val size: Int get() = queue.size

    /** 队首文件；没有待办时为 null */
    fun peek(): Entry? = queue.firstOrNull()

    /**
     * 登记一个需要密码的文件。
     *
     * 若同一 URI 已在队列中且本次 [isWrongPassword] 为 true，就地更新该条目的错误标志，
     * 让已经弹出的或稍后弹出的密码框都能识别出这是「密码错误重试」而非首次索要。
     *
     * @return true 表示现在应当弹出密码框（此前没有待办、也没有未关闭的密码框）
     */
    fun enqueue(
        uri: Uri,
        fileName: String,
        isWrongPassword: Boolean = false,
    ): Boolean {
        // 同一个 URI 只排一次：重试失败会再次走到这里，重复入队会让用户反复输入同一文件
        val existingIndex = queue.indexOfFirst { it.uri == uri }
        if (existingIndex < 0) {
            queue.addLast(Entry(uri, fileName, isWrongPassword))
        } else if (isWrongPassword) {
            queue[existingIndex] = queue[existingIndex].copy(isWrongPassword = true)
        }
        if (dialogOutstanding) return false
        dialogOutstanding = true
        return true
    }

    /**
     * 用户提交了密码：取走队首并释放「有密码框」的占用。
     *
     * @return 需要重试的文件；队列为空时为 null
     */
    fun takeForRetry(): Entry? {
        dialogOutstanding = false
        return queue.removeFirstOrNull()
    }

    /**
     * 用户取消了密码框：丢到这个文件，并释放占用。
     *
     * @return true 表示还有别的文件在等密码，应当接着提示下一个
     */
    fun cancelCurrent(): Boolean {
        dialogOutstanding = false
        if (queue.removeFirstOrNull() != null) skippedCount++
        if (queue.isEmpty()) return false
        dialogOutstanding = true
        return true
    }

    /** 取走并清零累计放弃输入密码的文件数（用于一批密码框结束时一次性提示，避免逐个刷屏或漏报） */
    fun drainSkippedCount(): Int {
        val n = skippedCount
        skippedCount = 0
        return n
    }

    /** 清空全部待办（例如用户放弃整批导入） */
    fun clear() {
        queue.clear()
        dialogOutstanding = false
        skippedCount = 0
    }
}
