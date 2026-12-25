package com.dhhxfggg.pjm.domain.util

/** 解压密码本的最小读写接口：便于在 JVM 单测中替换为内存实现 */
internal interface ArchivePasswordBook {
    fun candidates(): List<String>

    fun remember(password: String)

    fun touch(password: String)
}

/** 生产实现：桥接基于 AndroidKeyStore 加密的 [ArchivePasswordStore] */
internal class AndroidArchivePasswordBook(
    private val context: android.content.Context,
) : ArchivePasswordBook {
    override fun candidates(): List<String> = ArchivePasswordStore.candidates(context)

    override fun remember(password: String) = ArchivePasswordStore.remember(context, password)

    override fun touch(password: String) = ArchivePasswordStore.touch(context, password)
}
