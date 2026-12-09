package com.dhhxfggg.pjm.domain.service

/**
 * 系统删除对话框的结果归类（A-5）。
 *
 * 的事实：`MediaStore.createDeleteRequest` 的结果只给 RESULT_OK，
 * 不携带「实际删了哪几个」的列表；但回调送达时删除已经完成。
 * 因此判定依据是**回查存在性**：已不存在 = 用户批准删除，仍存在 = 用户取消勾选。
 *
 * 不存在判断抛异常时一律按「仍存在」处理：宁可让账本保留一条可重试的失败记录，
 * 也不能把没删掉的文件谎报成 IMPORTED —— 那会让原件永远失去重试机会。
 */
internal object SystemDeleteWriteback {
    data class Result(
        val deleted: List<String>,
        val remaining: List<String>,
    )

    /**
     * @param candidates 本次提交给系统删除框的候选（原始 uri 字符串）
     * @param stillExists 回查函数：true = 文件仍在（用户没删），false = 已删除
     */
    fun partition(
        candidates: List<String>,
        stillExists: (String) -> Boolean,
    ): Result {
        val deleted = mutableListOf<String>()
        val remaining = mutableListOf<String>()
        candidates.forEach { uri ->
            val exists =
                try {
                    stillExists(uri)
                } catch (_: Exception) {
                    true
                }
            if (exists) remaining += uri else deleted += uri
        }
        return Result(deleted = deleted, remaining = remaining)
    }
}
