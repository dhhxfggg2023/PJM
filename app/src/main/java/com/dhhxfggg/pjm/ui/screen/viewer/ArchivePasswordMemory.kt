package com.dhhxfggg.pjm.ui.screen.viewer

import android.content.Context
import com.dhhxfggg.pjm.domain.util.ArchivePasswordStore

/**
 * 压缩包浏览页的**密码记忆**收口。
 *
 * 铁律：只有**确实解开了内容或列出了加密目录**的密码才允许进入 [rememberHit]；
 * 绝不提供「用户刚提交就先存进密码本」的入口——输错的密码一旦进密码本，
 * 之后每次自动解压别的压缩包都会拿它先试一轮，还可能误触发 AutoPasswordUsed 提示。
 *
 * 内部调 [ArchivePasswordStore.remember]（去重 + 挪到队首，且检查「记住密码」总开关是否开启），
 * 不用 `touch`（touch 只提升已在密码本里的条目，用户新输的密码存不进去）。
 */
internal object ArchivePasswordMemory {
    /**
     * 记住一个**已验证解开**的密码；为空表示这次没解开，不该记。
     */
    fun rememberHit(
        context: Context,
        password: String?,
    ) {
        if (password.isNullOrEmpty()) return
        ArchivePasswordStore.remember(context, password)
    }
}
