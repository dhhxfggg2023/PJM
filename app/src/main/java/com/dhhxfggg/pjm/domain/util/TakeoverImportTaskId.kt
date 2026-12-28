package com.dhhxfggg.pjm.domain.util

/** 接管后台导入的独立进度与取消任务 id：与用户手动导入的 [CabinetTasks.TASK_STORE] 严格隔离。 */
internal object TakeoverImportTaskId {
    const val ID = "takeover_import"
}
