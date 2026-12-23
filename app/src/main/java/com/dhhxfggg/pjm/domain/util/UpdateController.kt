package com.dhhxfggg.pjm.domain.util

import android.content.Context
import com.dhhxfggg.pjm.R
import kotlinx.coroutines.CancellationException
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

    private val _message = MutableStateFlow<UiText?>(null)

    /** 一次性提示（可延迟本地化），由 UI 消费后调用 [consumeMessage] 清空 */
    val message: StateFlow<UiText?> = _message.asStateFlow()

    private var checkJob: Job? = null
    private var downloadJob: Job? = null

    /** 用户主动关闭横幅时持久化的版本 tag：只为这一版跳过静默检查，之后发新版仍要提醒。 */
    private const val KEY_DISMISSED_TAG = "dismissed_tag"

    /** 进程内已隐藏的版本 tag（含 8 秒自动淡出）：只在本进程内阻止重复展示，不落盘 */
    private var hiddenTag: String? = null

    private fun persistedDismissedTag(context: Context): String? = prefs(context).getString(KEY_DISMISSED_TAG, null)

    /**
     * 用户点过「跳过此次更新」的版本 tag（**持久化**）。
     *
     * ### 为什么按 tag 相等判断，而不是比版本大小
     * 「跳过此次」的语义是「这一次别烦我」，不是「以后所有更新都别提醒」。
     * 用相等判断，下一个版本 tag 一变就重新提示；而比较大小要自己实现版本号排序
     * （`v2.2.10` 与 `v2.2.9` 按字符串比是反的），一旦写错就会出现
     * 「跳过这一版之后，更高的版本反而再也不提示」——比不提示更糟。
     */
    private const val PREFS = "pjm_update"
    private const val KEY_SKIPPED_TAG = "skipped_tag"

    /** 已跳过的版本 tag；null = 没有跳过任何版本 */
    fun skippedTag(context: Context): String? = prefs(context).getString(KEY_SKIPPED_TAG, null)

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)

    /**
     * 跳过**这一次**更新：记住这个 tag，横幅与冷启动检查都不再提示它。
     *
     * 下一个版本 tag 不同，照常提示 —— 这条是产品要求：
     * 「不再提示」不能变成一个把以后所有更新都吞掉的开关。
     */
    fun skipThisVersion(context: Context) {
        val tag = _available.value?.latestVersion ?: return
        prefs(context)
            .edit()
            .putString(KEY_SKIPPED_TAG, tag)
            .apply()
        _dismissed.value = true
        _available.value = null
    }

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
        val appContext = context.applicationContext
        if (checkJob?.isActive == true || downloadJob?.isActive == true) return
        val shown = _available.value
        if (shown != null && shown.latestVersion == hiddenTag) return
        checkJob =
            AppBackgroundScope.scope.launch {
                // 延后检查，让首屏先稳定，避免抢占冷启动资源
                delay(delayMs)
                val result = UpdateChecker.checkForUpdate(appContext)
                if (result is UpdateChecker.CheckResult.UpdateAvailable) {
                    // 用户点过「跳过此次更新」或手动关闭过横幅的那一版不再提示（只是这一版）。
                    // 关闭记录持久化：只放内存的话杀进程后 dismissed 变回 null，每次冷启动又弹同一版。
                    if (result.latestVersion == skippedTag(appContext)) return@launch
                    if (result.latestVersion == persistedDismissedTag(appContext)) return@launch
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
        val block = downloadForTest
        downloadJob =
            AppBackgroundScope.scope.launch {
                try {
                    val result =
                        (block ?: { ctx, url, onProgress -> UpdateChecker.downloadApk(ctx, url, onProgress) })(
                            appContext,
                            update.apkUrl,
                        ) { p -> _downloadProgress.value = p }
                    when (result) {
                        is UpdateChecker.DownloadResult.Success -> {
                            val ok = UpdateChecker.installApk(appContext, result.apkFile)
                            _dismissed.value = true
                            if (!ok) _message.value = UiText.StringResource(R.string.msg_update_install_fallback)
                        }
                        is UpdateChecker.DownloadResult.Error -> {
                            _dismissed.value = true
                            _message.value = result.message
                        }
                    }
                } catch (cancel: CancellationException) {
                    // 用户主动取消：不弹失败提示，不把横幅关掉；断点留给下次续传。
                    throw cancel
                } finally {
                    _downloadProgress.value = null
                }
            }
    }

    /** 取消正在进行的更新下载；没有下载时无操作。已下载部分与断点元数据保留，供下次续传。 */
    fun cancelDownload() {
        downloadJob?.cancel()
        _downloadProgress.value = null
    }

    /** 当前是否有下载任务在跑 */
    fun isDownloading(): Boolean = downloadJob?.isActive == true

    /**
     * 供测试注入下载协程体：默认调用 [UpdateChecker.downloadApk]；
     * 测试用它把「取消后状态清理」与真实网络隔离，避免依赖在线服务。
     */
    internal var downloadForTest: (suspend (Context, String, (Float) -> Unit) -> UpdateChecker.DownloadResult)? = null

    /** 测试专用：清除所有内存状态（避免用例间串扰） */
    internal fun resetForTest() {
        checkJob?.cancel()
        downloadJob?.cancel()
        checkJob = null
        downloadJob = null
        downloadForTest = null
        hiddenTag = null
        _available.value = null
        _downloadProgress.value = null
        _dismissed.value = false
        _message.value = null
    }

    /** 仅在本进程内隐藏横幅（8 秒自动淡出用）：不落盘，下次冷启动仍会提醒这一版 */
    fun dismiss() {
        hiddenTag = _available.value?.latestVersion
        _dismissed.value = true
        _available.value = null
    }

    /** 用户手动关闭横幅：持久记住被关掉的版本，下次冷启动不再提醒同一版（发新版仍提醒） */
    fun dismissByUser(context: Context) {
        val tag = _available.value?.latestVersion
        if (tag != null) {
            prefs(context).edit().putString(KEY_DISMISSED_TAG, tag).apply()
        }
        hiddenTag = tag
        _dismissed.value = true
        _available.value = null
    }

    /** 界面消费一次性提示后清空，避免重复弹出 */
    fun consumeMessage() {
        _message.value = null
    }
}
