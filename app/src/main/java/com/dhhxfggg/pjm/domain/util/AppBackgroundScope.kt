package com.dhhxfggg.pjm.domain.util

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * 领域层后台任务的作用域所有者。
 *
 * 之前领域对象直接引用 `MainApplication.applicationScope`，形成 domain → app 入口的反向依赖，
 * 单测也只能依赖真实 Application 类。作用域本身属于应用进程而非 UI：放在领域层后，
 * 启动流程、调度器与进度卡都依赖同一个对象，不再各自抓全局。
 *
 * 语义保持不变：SupervisorJob + IO 调度器 + 统一的未捕获异常记录（后台任务失败不带走进程）。
 */
internal object AppBackgroundScope {
    val scope: CoroutineScope =
        CoroutineScope(
            SupervisorJob() +
                Dispatchers.IO +
                CoroutineExceptionHandler { _, throwable ->
                    PjmLogger.e("AppScope", "后台任务未捕获异常（已拦截）: ${throwable.javaClass.name}", throwable)
                },
        )
}
