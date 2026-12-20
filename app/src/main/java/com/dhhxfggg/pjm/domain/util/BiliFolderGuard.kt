package com.dhhxfggg.pjm.domain.util

/**
 * B 站已合并视频的整目录删除判定（纯逻辑，可单测）。
 *
 * 整目录删除只允许在一种情况下发生：目录里列出的每一项都属于本轮**已经成功入库**的条目，
 * 或只是合并后残留的 `.m4s` 碎片。
 *
 * 只检查「全是音视频文件」是不够的：同一个缓存目录里可能还放着用户没有勾选的另一部
 * 已合并视频（也是 mp4），按旧口径会被一起递归删除。
 */
internal object BiliFolderGuard {
    /** 合并后残留的碎片（video.m4s / audio.m4s），可以随已导入的成品一起清掉。 */
    fun isFragmentName(name: String): Boolean = name.lowercase().endsWith(".m4s")

    /**
     * 目录内列出的名字是否全部可随本轮导入删除。
     *
     * @param listedNames 目录下实际列出的全部条目名（目录与文件）
     * @param importedNames 本轮已成功入库的条目名
     */
    fun canDeleteWholeFolder(
        listedNames: List<String>,
        importedNames: Set<String>,
    ): Boolean {
        if (listedNames.isEmpty() || importedNames.isEmpty()) return false
        return listedNames.all { name -> name in importedNames || isFragmentName(name) }
    }
}
