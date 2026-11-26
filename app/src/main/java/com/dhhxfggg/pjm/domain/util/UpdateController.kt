package com.dhhxfggg.pjm.domain.util

import android.content.Context
import com.dhhxfggg.pjm.MainApplication
import com.dhhxfggg.pjm.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 应用内更新的全局状态机，覆盖检查、下载与安装。
 *
 * 状态与协程都放在进程级作用域 [MainApplication.applicationScope]，界面只观察与展示。
 * 下载流程一旦绑在组合作用域上就会被静默中断，且用户看不到任何提示：
 * - 横幅在 MainActivity 中按后台任务是否为空决定是否组合，出现任务进度时横幅被移除，下载协程随之取消
 * - 旋转屏幕会丢掉 `remember` 中的进度与已开始标志
 * - 设置页的下载绑在 `rememberCoroutineScope()` 上，离开页面即取消
 */
object UpdateController {
    private val _available = MutableStateFlow<UpdateChecker.CheckResult.UpdateAvailable?>(null)

    /** 待展示的可用更新；null 表示无 */
    val available: StateFlow<UpdateChecker.CheckResult.UpdateAvailable?> = _available.asStateFlow()

    private val _downloadProgress = MutableStateFlow<Float?>(null)

    /** 下载进度：null = 未开始；0f..1f = 进行中 */
    val downloadProgress: StateFlow<Float?> = _downloadProgress.asStateFlow()

    private val _dismissed = MutableStateFlow(false)

    /** 用户是否已关闭横幅 */
    val dismissed: StateFlow<Boolean> = _dismissed.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)

    /** 一次性提示文案，由 UI 消费后调用 [consumeMessage] 清空 */
    val message: StateFlow<String?> = _message.asStateFlow()

    private var checkJob: Job? = null
    private var downloadJob: Job? = null

    /** 用户主动 dismiss 掉的版本 tag：只为这一版跳过静默检查，之后发新版仍要提醒 */
    private var dismissedTag: String? = null

    /** 设置页「检查更新」把结果同步给全局状态，横幅与设置页共用同一份数据 */
    fun publishAvailable(update: UpdateChecker.CheckResult.UpdateAvailable) {
        _available.value = update
        _dismissed.value = false
    }

    /**
     * 冷启动后静默检查一次；已有检查在跑、正在下载、或已展示且未被关闭的同一版本时直接返回。
     */
    fun checkOnce(
        context: Context,
        delayMs: Long = 2500,
    ) {
        // 只跳过「已被关闭的同一版本」：若按 _available 是否为空判断，用户关掉横幅后
        // 即使发布了新版本，冷启动检查也再不会发起。新版本会重新检查并重置横幅。
        val shown = _available.value
        if (checkJob?.isActive == true || downloadJob?.isActive == true) return
        if (shown != null && shown.latestVersion == dismissedTag) return
        val appContext = context.applicationContext
        checkJob =
            MainApplication.applicationScope.launch {
                // 延后检查，让首屏先稳定，避免抢占冷启动资源
                delay(delayMs)
                val result = UpdateChecker.checkForUpdate(appContext)
                if (result is UpdateChecker.CheckResult.UpdateAvailable) {
                    _available.value = result
                    _dismissed.value = false
                }
            }
    }

    /** 开始下载并安装；已有下载在跑时直接返回 */
    fun startDownload(context: Context) {
        val update = _available.value ?: return
        if (downloadJob?.isActive == true) return
        val appContext = context.applicationContext
        _downloadProgress.value = 0f
        downloadJob =
            MainApplication.applicationScope.launch {
                val result = UpdateChecker.downloadApk(appContext, update.apkUrl) { p -> _downloadProgress.value = p }
                _downloadProgress.value = null
                when (result) {
                    is UpdateChecker.DownloadResult.Success -> {
                        val ok = UpdateChecker.installApk(appContext, result.apkFile)
                        _dismissed.value = true
                        if (!ok) _message.value = appContext.getString(R.string.msg_update_install_fallback)
                    }
                    is UpdateChecker.DownloadResult.Error -> {
                        _dismissed.value = true
                        _message.value = result.message
                    }
                }
            }
    }

    /** 关闭横幅：记住被关掉的版本并清空 available，避免下次冷启动被旧结果挡住 */
    fun dismiss() {
        dismissedTag = _available.value?.latestVersion
        _dismissed.value = true
        _available.value = null
    }

    /** 界面消费一次性提示后清空，避免重复弹出 */
    fun consumeMessage() {
        _message.value = null
    }
}
