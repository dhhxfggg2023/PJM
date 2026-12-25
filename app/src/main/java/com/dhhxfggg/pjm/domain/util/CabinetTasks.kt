package com.dhhxfggg.pjm.domain.util

import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 多任务并发进度模型与全局信号中心。
 *
 * - 不同 taskId 的任务可同时进行，各自维护独立进度，界面并行显示多条进度
 * - 同一 taskId 防连点：[tryBeginOperation] 返回 false
 * - 任务可请求取消：进度卡住时由界面中断
 * - 另提供全局刷新与操作结果两类信号
 */
object CabinetTasks {
    // 任务 id：不同 id 可并行且进度条独立，同 id 用于防连点
    const val TASK_DEFAULT = "default"
    const val TASK_DELETE = "delete"

    // 查重是单个任务，同一条进度贯穿四个阶段：拆成两个 taskId 会并排出现两条进度条，
    // 第二条还会从 0 重新起跳
    const val TASK_DUPLICATES = "duplicates"
    const val TASK_SYNC = "sync"
    internal const val AUTO_CLEAR_DELAY_MS = 2500L
    const val TASK_STORE = "store"
    const val TASK_ENCRYPT = "encrypt"
    const val TASK_EXTRACT = "extract"
    const val TASK_BILI_SCAN = "bili_scan"
    const val TASK_BILI_SCAN_MERGED = "bili_scan_merged"
    const val TASK_BILI_IMPORT = "bili_import"
    const val TASK_BILI_IMPORT_MERGED = "bili_import_merged"
    const val TASK_INTEGRITY = "integrity"
    const val TASK_CLEAR_CACHE = "clear_cache"
    const val TASK_CLEAR_LOGS = "clear_logs"
    const val TASK_RESET = "reset"
    const val TASK_RECOVER = "recover"
    const val TASK_INIT = "init"

    private val _operationResults = MutableSharedFlow<OperationResult>(extraBufferCapacity = 16)
    val operationResults = _operationResults.asSharedFlow()

    private val _refreshSignal = MutableSharedFlow<Unit>(replay = 1)
    val refreshSignal = _refreshSignal.asSharedFlow()

    // 并发任务的当前进度列表（模型说明见对象级注释）
    private val _activeTasks = MutableStateFlow<List<OperationTask>>(emptyList())
    val activeTasks = _activeTasks.asStateFlow()

    // 任务取消标志：进度卡住时由界面中断
    private val cancelFlags = ConcurrentHashMap<String, AtomicBoolean>()

    /**
     * 任务 id 的原子占位集合。
     *
     * 不能只以 [_activeTasks] 作为守卫：任务要等第一次 [updateProgress] 才会进入该列表，
     * 「已开始但尚未登记」的窗口里两次触发（双击导出、两条分享同时到达）都能通过守卫，
     * 随后算出相同的目标名与临时名、交叉写同一临时文件，各自主 rename 后其中一份被销毁。
     *
     * 用 `ConcurrentHashMap.putIfAbsent` 原子占位；释放点与任务生命周期一致
     * （[endOperation] 与 [clearProgress]），不引入新的锁死路径。
     */
    private val activeTaskIds = ConcurrentHashMap<String, Boolean>()

    // 每个任务独立的完成态自动清除定时器
    private val autoClearJobs = ConcurrentHashMap<String, Job>()

    /**
     * 正在执行该任务的协程。
     *
     * ### 为什么光有取消标志不够
     * [requestCancelTask] 只是把一个布尔置位，**要靠任务自己在循环里检查**才会生效。
     * 项目里查重、入库这类长循环都检查了，所以取消是灵的；
     * 但完整性校验的循环里只有 `ensureActive()` —— 那是「协程被取消」时才抛的，
     * 而取消标志从来没转成协程取消。结果就是：**完整性校验的取消按钮按了没反应**，
     * 用户看着进度条继续走，以为按钮坏了。
     *
     * 登记实际运行的 Job 之后，[requestCancelTask] 可以直接 `cancel()` 它，
     * 让 `ensureActive()` 立刻抛出 —— 不需要每个任务都自己写一遍标志检查。
     * 已有的标志检查继续有效（两条路径互不冲突：谁先到谁生效）。
     */
    private val runningJobs = ConcurrentHashMap<String, Job>()

    /**
     * 登记任务的协程，让 [requestCancelTask] 能真正中断它。
     *
     * 由任务自己在协程体开头调用。用 `currentCoroutineContext()[Job]` 取，
     * 不要由外部先 `launch` 再登记 —— 那样在「已启动、还没登记」的窗口里
     * 收到的取消请求会丢掉。
     */
    fun registerTaskJob(
        taskId: String,
        job: Job?,
    ) {
        if (job != null) runningJobs[taskId] = job
    }

    /**
     * 请求取消指定任务。
     *
     * 两件事一起做：置标志（供自己检查标志的任务使用）+ 取消已登记的协程
     * （供只写 `ensureActive()` 的任务使用）。
     */
    fun requestCancelTask(taskId: String) {
        cancelFlags.getOrPut(taskId) { AtomicBoolean(false) }.set(true)
        runningJobs[taskId]?.cancel()
    }

    /** 任务是否已被请求取消 */
    fun isTaskCancelled(taskId: String): Boolean = cancelFlags[taskId]?.get() == true

    /** 指定 taskId 是否正在占位执行中（不含已结束仅残留 2.5s 提示的横幅） */
    fun isTaskRunning(taskId: String): Boolean = activeTaskIds.containsKey(taskId)

    /** 清除任务的取消标志（任务重新开始时调用） */
    private fun clearTaskCancel(taskId: String) {
        cancelFlags.remove(taskId)
    }

    /**
     * 尝试开始一个任务。同一 taskId 已有进行中任务时返回 false（防连点），
     * 不同 taskId 允许并发（查重进行中仍可删除文件）。
     *
     * 占位是原子的（见 [activeTaskIds]），并发触发只有一个成功。
     * 调用方必须在所有退出路径上调用 [endOperation] 或 [clearProgress] 释放占位。
     */
    fun tryBeginOperation(taskId: String = "default"): Boolean {
        if (activeTaskIds.putIfAbsent(taskId, true) != null) return false
        clearTaskCancel(taskId) // 重新开始前清掉上一次的取消标志
        return true
    }

    /**
     * 结束/移除一个任务（释放其进度条与占位）。
     *
     * @param keepBanner true 时立即释放占位与取消登记（可马上重试），但保留已处于完成态（progress>=1 或 isError）的横幅，
     * 让它按 updateProgress 排好的 2.5s 定时器自然淡出；false 则连同横幅与定时器一起立即清除。
     */
    fun endOperation(
        taskId: String = "default",
        keepBanner: Boolean = false,
    ) {
        activeTaskIds.remove(taskId)
        if (!keepBanner) autoClearJobs.remove(taskId)?.cancel()
        runningJobs.remove(taskId)
        clearTaskCancel(taskId)
        _activeTasks.update { list ->
            list.filterNot { it.taskId == taskId && (!keepBanner || (it.progress < 1f && !it.isError)) }
        }
    }

    /** 只移除进度横幅，不触碰执行占位 activeTaskIds（供终态自动清理定时器调用） */
    private fun removeBannerOnly(taskId: String) {
        _activeTasks.update { list -> list.filterNot { it.taskId == taskId } }
    }

    /**
     * 当前是否有任何操作在进行（缩略图后台同步等据此让位）。
     *
     * 已占位但**还没首次上报进度**的任务也算在进行中（#31）：
     * 只看 _activeTasks 里的条目是不够的：任务在 tryBeginOperation 占位后、
     * 第一次 updateProgress 之前不在列表里 ——
     * 这个窗口里后台任务会以为「没人占用」，抢着跑同一批 IO。
     */
    val isOperationActive: Boolean
        get() = activeTaskIds.isNotEmpty() || _activeTasks.value.any { it.isActive }

    /**
     * 更新指定任务的进度，任务不存在时自动创建。
     *
     * 进入完成态（progress >= 1、出错或非活跃）后 2.5 秒自动清除该任务，不影响其他任务。
     */
    fun updateProgress(
        progress: Float,
        message: String,
        taskId: String = "default",
        isActive: Boolean = true,
        isError: Boolean = false,
        isIndeterminate: Boolean = false,
        stages: List<Float>? = null,
    ) {
        // stages 为 null 表示沿用该任务上一次的分段边界，调用方只需在任务起步时传一次
        val previous = _activeTasks.value.firstOrNull { it.taskId == taskId }
        val task =
            OperationTask(
                taskId = taskId,
                progress = progress.coerceIn(0f, 1f),
                message = message,
                isActive = isActive,
                isError = isError,
                isIndeterminate = isIndeterminate,
                stages = stages ?: previous?.stages ?: emptyList(),
            )
        _activeTasks.update { list ->
            if (list.any { it.taskId == taskId }) {
                list.map { if (it.taskId == taskId) task else it }
            } else {
                list + task
            }
        }
        val scope = AppBackgroundScope.scope
        if (progress >= 1f || isError || !isActive) {
            // 执行占位（activeTaskIds）只由任务 owner 在 finally 中通过 endOperation / clearProgress 释放。
            // 若在这里提前释放，旧任务在走到 finally 之前的 delay(500) 窗口内，新任务就会抢走占位并被旧任务的 finally 清掉。
            autoClearJobs[taskId]?.cancel()
            autoClearJobs[taskId] =
                scope.launch {
                    delay(AUTO_CLEAR_DELAY_MS)
                    removeBannerOnly(taskId)
                    autoClearJobs.remove(taskId)
                }
        } else {
            autoClearJobs.remove(taskId)?.cancel()
        }
    }

    /** 清除指定任务并释放其占位，不影响其他进行中的任务 */
    fun clearProgress(taskId: String = "default") {
        // 必须同时释放占位：存在只调 clearProgress 而不调 endOperation 的路径，
        // 不释放会让该 taskId 被永久拦住
        activeTaskIds.remove(taskId)
        autoClearJobs.remove(taskId)?.cancel()
        runningJobs.remove(taskId)
        // 取消标志也要清（#30）：此前靠下次 tryBeginOperation 兜底，
        // 但 clearProgress 与 tryBeginOperation 之间若有检查 isTaskCancelled 的逻辑，
        // 就会看到一个「已取消」的旧任务而误判。
        clearTaskCancel(taskId)
        _activeTasks.update { list -> list.filterNot { it.taskId == taskId } }
    }

    /** 数据变更版本号：任何入库/删除/刷新都会 +1，供内存缓存判断是否过期 */
    private val dataVersion = AtomicLong(0)

    fun currentDataVersion(): Long = dataVersion.get()

    /** 数据变更：版本号自增并广播刷新信号 */
    fun triggerRefresh() {
        dataVersion.incrementAndGet()
        _refreshSignal.tryEmit(Unit)
    }

    fun notifyResult(result: OperationResult) {
        _operationResults.tryEmit(result)
    }

    /**
     * 测试专用：清空进程级任务状态。
     *
     * 这些状态是 object 单例，Robolectric 全量跑时不会随单个测试的 Context 重建；
     * 上一个用例留下的取消标志或 active 占位会让下一个用例的入库随机少一条。
     */
    internal fun resetForTest() {
        autoClearJobs.values.forEach { it.cancel() }
        autoClearJobs.clear()
        runningJobs.clear()
        cancelFlags.clear()
        activeTaskIds.clear()
        _activeTasks.value = emptyList()
    }
}
