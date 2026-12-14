package com.dhhxfggg.pjm.domain.transfer

import kotlinx.coroutines.flow.StateFlow

/**
 * 应用能力看到的传输服务窄接口。
 *
 * 只暴露「状态 + 开关」，不把 PcLinkClient/令牌/文件索引这些实现细节
 * 放进能力层；测试可以用一个简单的假实现验证 AI 工具的参数与结果。
 */
interface TransferServerControl {
    val state: StateFlow<TransferServerState>

    suspend fun setEnabled(enabled: Boolean): String?
}
