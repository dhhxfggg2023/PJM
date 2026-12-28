package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.domain.ai.gate.PolicyGate
import com.dhhxfggg.pjm.domain.ai.tool.AiToolRegistry
import com.dhhxfggg.pjm.domain.ai.tool.isSessionGrantable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.coroutines.cancellation.CancellationException

/**
 * 工具执行协作者：闸门裁决、出站审查、会话授权、审批等待与带超时的执行。
 *
 * 从 ChatService 拆出；ChatService 只负责轮次编排。
 */
internal class ChatToolRunner(
    private val toolRegistry: AiToolRegistry,
    private val sessionGrants: SessionGrants,
    private val approvals: ChatApprovalCoordinator,
    private val outboundGuard: SessionOutboundGuard,
) {
    /**
     * 执行一次被提议的工具调用。
     *
     * **闸门裁决在执行之前**：被拒绝时不执行任何东西，只把拒绝理由回给模型，
     * 让它知道自己没有这个权限、可以改用别的方式回答。
     *
     * 开关即授权：设置页允许了这类操作就静默执行，没有二次确认弹卡。
     * 出站审查用的文件片段由 [outboundGuard] 按会话保存，跨轮有效。
     */
    suspend fun runTool(
        sessionId: String,
        call: AiToolCall,
        gate: PolicyGate,
    ): ToolEnvelope {
        val tool = toolRegistry.byName(call.name)
        if (tool == null) {
            return ToolEnvelope.Error(
                toolName = call.name,
                message = "工具不存在",
            )
        }
        val decision = gate.decide(tool)

        // 出站审查必须在**所有执行路径之前**，而不是只在 Allowed 分支里。
        // 用户批准一张被截断到 120 字的审批卡，不等于同意把文件正文发出去；
        // 本会话已授权也不能跳过这一道。检查放在批准之前：已经注定被拦的操作
        // 不该再打扰用户点一次「允许」。
        val outboundLeak = OutboundLeakDetector.blockReason(call, tool, outboundGuard.fragments(sessionId))
        if (outboundLeak != null) {
            return ToolEnvelope.Denied(toolName = call.name, reason = outboundLeak)
        }

        // 只有这一个执行入口：每个分支都必须经过它，未来新增分支也不会
        // 忘记带上「读到的正文」或漏掉片段采集。
        suspend fun executeAndCollect(): ToolEnvelope {
            val envelope = executeTool(call, tool)
            OutboundLeakDetector.rememberableTexts(tool, envelope).forEach { outboundGuard.remember(sessionId, it) }
            return envelope
        }

        return when (decision) {
            is PolicyGate.Decision.Allowed -> executeAndCollect()

            is PolicyGate.Decision.NeedsApproval -> {
                // 本会话内已授权过同类操作就直接做，不再问。
                // 只有 [AiActionClass.isSessionGrantable] 的类别参与这一档：
                // 删除/系统操作不可逆，写入/设置/下载也会改数据，必须逐次确认。
                val grantKey = if (tool.actionClass.isSessionGrantable) sessionGrantKey(tool, call) else null
                if (grantKey != null && sessionGrants.isGranted(sessionId, grantKey)) {
                    executeAndCollect()
                } else {
                    val approved = approvals.await(sessionId, tool, call)
                    if (!approved) {
                        ToolEnvelope.Denied(
                            toolName = call.name,
                            reason = "用户没有批准这个操作。",
                        )
                    } else {
                        executeAndCollect()
                    }
                }
            }

            is PolicyGate.Decision.Rejected ->
                ToolEnvelope.Denied(
                    toolName = call.name,
                    reason = decision.reason,
                )
        }
    }

    /** 真正执行一个已获准的工具调用 */
    private suspend fun executeTool(
        call: AiToolCall,
        tool: com.dhhxfggg.pjm.domain.ai.tool.AiTool,
    ): ToolEnvelope {
        // 参数解析失败**不能**降级成空参数表。
        //
        // 空参数会让工具报「缺少 path」这种误导性的错，而真实原因是
        // 「流式拼出来的 arguments 不是合法 JSON」（多字节字符被切断就会这样）。
        // 把真实原因回给模型，它下一轮会换个写法；说成「缺少 path」，
        // 它只会换个参数名再试一次。
        val args =
            runCatching {
                Json.parseToJsonElement(call.arguments).jsonObject.toMap()
            }.getOrElse { e ->
                val detail = "${e.javaClass.simpleName}: ${e.message?.take(200)}"
                return ToolEnvelope.Error(
                    toolName = call.name,
                    message = "工具参数不是合法 JSON（可能是流被截断）：$detail",
                )
            }
        return try {
            // ### 工具一律在 IO 线程执行
            // 调用方（`ask`）跑在主线程的协程里，而工具里有文件 IO、数据库查询、
            // `MediaMetadataRetriever` 解码。不切线程时它们全在主线程上跑 ——
            // 一次「查媒体信息」就能卡住一帧甚至整屏。
            // 切线程放在**这一层**而不是要求每个工具自己记得切：漏一个就是一次卡顿，
            // 而漏掉的这类缺陷在门禁里完全看不出来。已经在工具内部切线程的不受影响。
            //
            // 每个工具自己声明上限：读文本与解压缩包不是一个量级，
            // 统一写死要么误杀慢工具，要么让卡死的工具挂几分钟（见 [AiTool.timeoutMs]）。
            withContext(Dispatchers.IO) {
                withTimeout(tool.timeoutMs) { tool.execute(args) }
            }
        } catch (timeout: TimeoutCancellationException) {
            ToolEnvelope.Error(
                toolName = call.name,
                message = "工具「${call.name}」超过 ${tool.timeoutMs / 1000} 秒没有返回，这次调用已放弃。可以换个方式再试。",
            )
        } catch (cancel: CancellationException) {
            // ### 用户按了停止：不能当成「工具执行失败」
            // 曾经这里用 runCatching 一把兜住 —— 取消也被吞成一个错误信封，
            // 循环于是继续往下走：界面上的停止看起来没生效，还会往历史里写
            // 一条假的「工具失败」记录。取消必须原样抛出去。
            throw cancel
        } catch (e: Exception) {
            ToolEnvelope.Error(
                toolName = call.name,
                message = "${e.javaClass.simpleName}: ${e.message}",
            )
        }
    }
}
