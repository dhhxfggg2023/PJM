package com.dhhxfggg.pjm.ui.screen.viewer

import android.content.Context
import com.dhhxfggg.pjm.domain.util.ArchivePasswordStore

/**
 * 压缩包浏览页的**密码记忆**收口。
 *
 * ### 为什么单独拎出来
 *
 * 浏览页有两条要密码的路径，它们都必须把「用户刚输入的密码」记进密码本：
 *
 * 1. **整包加密头**（连文件名都是密的）：目录列不出来 → 弹密码框；
 * 2. **数据加密**（文件名明文、只有内容加密）：点开某个条目 → 弹密码框。
 *
 * 旧实现里这两条都只写进 Composable 的局部状态变量，**从不调用 remember**：
 * 路径 1 只有赋值；路径 2 只调 `touch` —— 而 `touch` 的语义是
 * 「把**已在密码本里**的密码挪到队首」，用户刚手输的密码根本不在密码本里，
 * touch 什么也没做。结果就是「记住解压密码」这个功能在浏览路径上等于没有。
 *
 * ### 为什么用 remember 而不是 touch
 *
 * `remember` 会**新增**（去重 + 挪到队首），`touch` 只提升已存在的。
 * 而且 `remember` 会检查「功能是否开启」，`touch` 不检查 ——
 * 用 touch 会在用户关闭「记住密码」之后仍然写盘。
 */
internal object ArchivePasswordMemory {
    /**
     * 记住一个**确实解开了内容**的密码（条目级路径：命中已有密码或用户手输的密码）。
     *
     * @param password 命中的密码；为空表示这次没解开，不该记
     */
    fun rememberHit(
        context: Context,
        password: String?,
    ) {
        if (password.isNullOrEmpty()) return
        ArchivePasswordStore.remember(context, password)
    }

    /**
     * 记住用户**主动输入**的密码（整包加密头路径）。
     *
     * 这里不校验密码对不对：整包加密头的密码输入框是用户唯一的入口，
     * 若因为「试错」而不记录，用户每打开一次这个包都要重输一遍 ——
     * 代价远大于「下次多试一次错密码」。
     */
    fun rememberTyped(
        context: Context,
        password: String,
    ) {
        if (password.isEmpty()) return
        ArchivePasswordStore.remember(context, password)
    }
}
