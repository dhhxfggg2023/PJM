package com.dhhxfggg.pjm.ui.viewmodel

import com.dhhxfggg.pjm.domain.ai.backup.AiPackageIo
import java.io.File

/**
 * 授权范围的四个能力域。
 *
 * 单独定义而不是直接传 `when` 分支字符串：调用方（设置页）与状态层
 * 必须对「有哪几档」有一致的认知。散成字符串时，页面里写错一个字
 * 不会编译失败，只会表现为「点了没反应」。
 */
enum class PermissionScope {
    Read,
    Modify,
    Delete,
    Search,
}

/**
 * 一次导入 / 导出的结果。
 *
 * VM 里不放 R.string：文案属于界面层，而这里只需要说清「发生了哪一类事」。
 * [arg] 是可选的数字（导出了几条、合并了几条），由界面决定放在句子的哪里。
 */
data class PackageNotice(
    val kind: Kind,
    val arg: String? = null,
    val failure: AiPackageIo.PackageFailure? = null, // 失败原因（类型化）；界面按语言映射
) {
    enum class Kind {
        EXPORT_EMPTY,
        EXPORT_FAILED,
        IMPORT_INVALID,
        IMPORT_FAILED,
        IMPORT_DONE,
        ARCHIVE_EMPTY,
        ARCHIVE_RESTORED,
        ARCHIVE_RESTORE_FAILED,
        ARCHIVE_CLEARED,
    }
}

/**
 * 一份等待交给系统分享的导出文件。
 *
 * 导出改成了「写进缓存 + 打开系统分享」，而不是让用户先选保存位置：
 * 文件已经写好，界面只需要拿它去拉起 chooser。文件不能放在 VM 之外
 * 临时拼路径，否则分享那一刻文件可能已被清理。
 */
data class ShareRequest(
    val file: File,
    val mimeType: String,
)
