package com.dhhxfggg.pjm.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.service.VaultService
import com.dhhxfggg.pjm.domain.util.*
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
 * 真正的执行在 [VaultService]，这里只订阅 [VaultManager.operationResults] 做反馈。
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
            ) : CryptoEvent()

            /**
             * 询问是否删除已成功入库的原文件。
             *
             * @param uris 已成功入库的文件 Uri
             */
            data class RequestDeletePermission(
                val uris: List<Uri>,
            ) : CryptoEvent()
        }

        init {
            observeOperationResults()
        }

        private fun observeOperationResults() {
            viewModelScope.launch {
                VaultManager.operationResults.collect { result ->
                    when (result) {
                        is OperationResult.Success -> {
                            when (result.action) {
                                VaultService.ACTION_STORE -> {
                                    // 入库结果的汇总提示：失败数非零时用长提示并列出跳过与失败
                                    if (result.failed > 0) {
                                        android.widget.Toast
                                            .makeText(
                                                app,
                                                app.getString(
                                                    R.string.toast_ingest_summary_failed,
                                                    result.imported,
                                                    result.skipped,
                                                    result.failed,
                                                ),
                                                android.widget.Toast.LENGTH_LONG,
                                            ).show()
                                    } else {
                                        android.widget.Toast
                                            .makeText(
                                                app,
                                                app.getString(R.string.toast_ingest_summary, result.imported, result.skipped),
                                                android.widget.Toast.LENGTH_SHORT,
                                            ).show()
                                    }
                                    // 只有确实入库成功才询问「是否删除原件」，护栏还另有两道（VaultService 与 IngestionEngine）
                                    if (result.imported > 0 && result.uris.isNotEmpty()) {
                                        _events.send(CryptoEvent.RequestDeletePermission(result.uris))
                                    }
                                }
                                VaultService.ACTION_ENCRYPT -> {
                                    android.widget.Toast
                                        .makeText(
                                            app,
                                            app.getString(R.string.toast_encrypt_volumes, result.volumes),
                                            android.widget.Toast.LENGTH_SHORT,
                                        ).show()
                                }
                            }
                        }
                        is OperationResult.Error -> {
                            android.widget.Toast
                                .makeText(app, result.message, android.widget.Toast.LENGTH_SHORT)
                                .show()
                        }
                        is OperationResult.PasswordRequired -> {
                            pendingUris = result.uris
                            _events.send(CryptoEvent.RequestPassword(result.fileName))
                        }
                    }
                }
            }
        }

        /**
         * 把文件加密并移入保险库。
         *
         * @param uris 待入库的文件 Uri
         * @param password 加密密码；为 null 表示等待服务端索要密码
         */
        fun handleStore(
            uris: List<Uri>,
            password: String? = null,
        ) {
            pendingUris = uris
            VaultService.startStore(app, uris, password)
        }

        /**
         * 用用户补上的密码重试上一次入库。
         * 没有待处理的操作时什么也不做。
         *
         * @param password 加密密码
         */
        fun retryWithPassword(password: String) {
            pendingUris?.let { handleStore(it, password) }
        }

        /**
         * 把多个文件打包并加密成单个 .pjm 容器。
         *
         * @param uris 待打包的文件 Uri
         */
        fun handlePackAndEncrypt(uris: List<Uri>) {
            VaultService.startEncrypt(app, uris)
        }
    }
