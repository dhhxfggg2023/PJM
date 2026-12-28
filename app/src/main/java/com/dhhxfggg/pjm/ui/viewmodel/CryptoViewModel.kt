package com.dhhxfggg.pjm.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.service.CabinetService
import com.dhhxfggg.pjm.domain.util.*
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 加解密相关操作的界面状态。
 *
 * @param isProcessing 是否有操作正在进行，用于禁用重复触发
 */
@Immutable
data class CryptoUiState(
    val isProcessing: Boolean = false,
)

/**
 * 加解密入口：分发入库、打包加密等操作，并把结果转成事件或提示。
 *
 * 真正的执行在 [CabinetService]，这里只订阅 [CabinetManager.operationResults] 做反馈。
 */
@HiltViewModel
class CryptoViewModel
    @Inject
    constructor(
        private val app: Application,
    ) : AndroidViewModel(app) {
        // 一次性消费的事件通道，而非 replay=1 的 SharedFlow：
        // · 未被消费的事件留在通道缓冲区里 —— 冷启动时 handleIntent 早于 setContent 建立订阅也不会丢；
        // · 事件消费即出队 —— Activity 重建不会重放上一条删除或密码请求（replay=1 会重放）。
        private val _events = Channel<CryptoEvent>(capacity = Channel.UNLIMITED)

        /**
         * 需要界面介入的事件流；每个事件只会被消费一次。
         */
        val events: Flow<CryptoEvent> = _events.receiveAsFlow()

        private val _uiState = MutableStateFlow(CryptoUiState())

        /**
         * 加解密操作的界面状态。
         */
        val uiState = _uiState.asStateFlow()

        private var pendingUris: List<Uri>? = null

        /**
         * 等用户输入密码的文件队列。
         *
         * 批量分享多个加密包时，入库引擎会为每个包各发一次 PasswordRequired。
         * 用单个字段保存的话，第二个事件直接覆盖第一个 —— 弹框写着文件 A，
         * 用户输完密码重试的却是文件 B，A 既不重试也不报错，等于被静默丢弃。
         */
        private val passwordQueue = PasswordRetryQueue()

        /**
         * 加解密过程中需要界面响应的事件。
         */
        sealed class CryptoEvent {
            /**
             * 请求用户输入密码。
             *
             * @param fileName 触发本次请求的文件名，用于文案提示
             */
            data class RequestPassword(
                val fileName: String,
                val isWrongPassword: Boolean = false,
            ) : CryptoEvent()

            /**
             * 询问是否删除已成功入库的原文件。
             *
             * @param uris 已成功入库的文件 Uri
             */
            data class RequestDeletePermission(
                val uris: List<Uri>,
            ) : CryptoEvent()

            /**
             * 本次解压自动套用了保存过的密码。
             *
             * 必须让用户看到：否则加密包自己解开了，用户会以为文件本来就没密码。
             *
             * @param fileName 压缩包名
             * @param passwordLength 命中的密码长度（不暴露密码本身）
             */
            data class SavedPasswordUsed(
                val fileName: String,
                val passwordLength: Int,
            ) : CryptoEvent()
        }

        init {
            observeOperationResults()
        }

        private fun observeOperationResults() {
            viewModelScope.launch {
                CabinetManager.operationResults.collect { result ->
                    when (result) {
                        is OperationResult.Success -> {
                            when (result.action) {
                                CabinetService.ACTION_STORE -> {
                                    // 入库结果的汇总提示：失败数非零时用长提示并列出跳过与失败
                                    // 走应用内提示而不是系统 Toast：系统 Toast 的字体与圆角
                                    // 不受主题控制，和整体界面风格不一致。
                                    if (result.failed > 0) {
                                        AppNoticeBus.post(
                                            AppNoticeBus.Notice(
                                                title =
                                                    app.getString(
                                                        R.string.toast_ingest_summary_failed,
                                                        result.imported,
                                                        result.skipped,
                                                        result.failed,
                                                    ),
                                                tone = AppNoticeBus.Tone.Warning,
                                                durationMs = AppNoticeBus.WARNING_DURATION_MS,
                                            ),
                                        )
                                    } else {
                                        AppNoticeBus.post(
                                            AppNoticeBus.Notice(
                                                title = app.getString(R.string.toast_ingest_summary, result.imported, result.skipped),
                                                tone = AppNoticeBus.Tone.Success,
                                            ),
                                        )
                                    }
                                    // 只有确实入库成功才询问「是否删除原件」，护栏还另有两道（CabinetService 与 IngestionEngine）
                                    if (result.imported > 0 && result.uris.isNotEmpty()) {
                                        _events.send(CryptoEvent.RequestDeletePermission(result.uris))
                                    }
                                }
                                CabinetService.ACTION_ENCRYPT -> {
                                    AppNoticeBus.success(
                                        title = app.getString(R.string.toast_encrypt_volumes, result.volumes),
                                    )
                                }
                            }
                        }
                        is OperationResult.Error -> {
                            val tone = operationErrorTone(result)
                            AppNoticeBus.post(AppNoticeBus.Notice(title = result.message, tone = tone))
                        }
                        is OperationResult.AutoPasswordUsed -> {
                            // 走应用内提示，不弹系统通知：与整体视觉一致，且不打扰通知栏。
                            // 标为 Important：紧随其后的「导入完成：成功 N」是通用汇总，
                            // 若让它顶掉这条，用户就看不到「密码被自动套用」这个关键信息。
                            AppNoticeBus.post(
                                AppNoticeBus.Notice(
                                    title = app.getString(R.string.notice_saved_password_title),
                                    detail =
                                        app.getString(
                                            R.string.notice_saved_password_used,
                                            result.fileName,
                                            result.passwordLength,
                                        ),
                                    tone = AppNoticeBus.Tone.Info,
                                    durationMs = AppNoticeBus.WARNING_DURATION_MS,
                                    priority = AppNoticeBus.Priority.Important,
                                ),
                            )
                        }
                        is OperationResult.PasswordRequired -> {
                            // 先把这一批文件都排进队列（同一批可能有多个加密包），
                            // 只有队列空闲时才弹框；后续文件在用户逐个确认后依次提示。
                            var shouldPrompt = false
                            result.uris.forEach { uri ->
                                if (passwordQueue.enqueue(uri, result.fileName, result.isWrongPassword)) shouldPrompt = true
                            }
                            if (shouldPrompt) {
                                val head = passwordQueue.peek()
                                if (head != null) _events.send(CryptoEvent.RequestPassword(head.fileName, head.isWrongPassword))
                            }
                        }
                    }
                }
            }
        }

        /**
         * 把文件加密并移入资源柜。
         *
         * @param uris 待入库的文件 Uri
         * @param password 加密密码；为 null 表示等待服务端索要密码
         */
        fun handleStore(
            uris: List<Uri>,
            password: String? = null,
        ) {
            pendingUris = uris
            CabinetService.startStore(app, uris, password)
        }

        private val retryGate =
            com.dhhxfggg.pjm.domain.util.RetryLaunchGate<Pair<Uri, String>>(
                onLaunch = { (uri, pwd) ->
                    pendingUris = listOf(uri)
                    CabinetService.startStore(app, listOf(uri), pwd)
                },
            )

        /**
         * 用用户补上的密码重试上一次入库（遇到上一个入库仍在跑时先排队等待占位释放，绝不丢弃）。
         * 没有待处理的操作时什么也不做。
         *
         * @param password 加密密码
         */
        fun retryWithPassword(password: String) {
            val entry = passwordQueue.takeForRetry() ?: return
            // 不在提交密码的瞬间立刻启动 Service：若上一个入库任务仍在占着 TASK_STORE（例如
            // 用户连续快速确认多个加密包的密码），CabinetService.tryBeginOperation 会失败并丢弃本次请求，
            // 而条目已从 passwordQueue 移除 —— 文件就被静默丢掉了。统一交给 drain 协程等占位释放后再启动。
            retryGate.enqueue(viewModelScope, entry.uri to password) {
                CabinetTasks.isTaskRunning(CabinetTasks.TASK_STORE)
            }
            // 还有别的文件在等密码：接着提示下一个，用户不必再手动分享一次
            val next = passwordQueue.peek()
            if (next != null) {
                _events.trySend(CryptoEvent.RequestPassword(next.fileName, next.isWrongPassword))
            } else {
                notifySkippedPasswordsIfAny()
            }
        }

        /**
         * 用户关闭了密码框：丢掉当前文件，并接着提示下一个待解压的加密包。
         */
        fun dismissPasswordPrompt() {
            if (passwordQueue.cancelCurrent()) {
                val next = passwordQueue.peek()
                if (next != null) _events.trySend(CryptoEvent.RequestPassword(next.fileName, next.isWrongPassword))
            } else {
                // 整批密码框到此结束：清掉「等待输入密码」残留横幅，并一次性告知累计放弃了多少个文件
                if (!CabinetTasks.isTaskRunning(CabinetTasks.TASK_STORE)) {
                    CabinetManager.clearProgress(CabinetTasks.TASK_STORE)
                }
                notifySkippedPasswordsIfAny()
            }
        }

        private fun notifySkippedPasswordsIfAny() {
            val skipped = passwordQueue.drainSkippedCount()
            if (skipped > 0) AppNoticeBus.warning(app.getString(R.string.toast_archive_password_skipped, skipped))
        }

        /**
         * 把多个文件打包并加密成单个 .pjm 容器。
         *
         * @param uris 待打包的文件 Uri
         */
        fun handlePackAndEncrypt(uris: List<Uri>) {
            CabinetService.startEncrypt(app, uris)
        }
    }

/** 用户主动取消不是错误，用中性 Info 提示；真正的失败才用 Warning。 */
internal fun operationErrorTone(result: com.dhhxfggg.pjm.domain.util.OperationResult.Error): AppNoticeBus.Tone = if (result.cancelled) AppNoticeBus.Tone.Info else AppNoticeBus.Tone.Warning
