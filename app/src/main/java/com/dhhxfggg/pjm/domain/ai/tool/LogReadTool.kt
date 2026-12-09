package com.dhhxfggg.pjm.domain.ai.tool

import android.content.Context
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.ToolOutputLimit
import com.dhhxfggg.pjm.domain.ai.textPayload
import com.dhhxfggg.pjm.domain.util.PjmLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 应用日志的只读工具 —— 「AI 自己查错误」的主力。
 *
 * 动作类别是 [AiActionClass.READ_CONTENT]：日志里含文件名与绝对路径，
 * 属于内容而非元数据，所以需要批准。
 *
 * 读的是应用自己的诊断日志（`filesDir/logs/pjm_business.log`）——
 * 崩溃栈、业务异常、任务失败都在里面。
 *
 * ### 路径是**固定**的
 * 工具不接受路径参数 —— 否则模型能让应用去读任意文件
 * （那就是一个「读文件」漏洞）。要读别的文件必须**注册新工具**并过闸门。
 */
@Singleton
class LogReadTool
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : AiTool {
        override val name: String = "read_app_log"

        override val description: String =
            "读取应用诊断日志的末尾若干行。用于排查崩溃、业务异常与任务失败。"

        override val actionClass: AiActionClass = AiActionClass.READ_CONTENT

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "lines" to prop(ToolParameters.Type.INTEGER, "读末尾多少行，默认 100，上限 500"),
                    "keyword" to prop(ToolParameters.Type.STRING, "只保留含该关键字的行（可选）"),
                ),
            )

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val lines =
                args["lines"]
                    ?.let { (it as? JsonPrimitive)?.content?.toIntOrNull() }
                    ?.coerceIn(1, 500)
                    ?: 100
            val keyword =
                args["keyword"]
                    ?.let { (it as? JsonPrimitive)?.content }
                    ?.takeIf { it.isNotBlank() }

            // 读文件是阻塞操作，放到 IO 线程。
            // 这里**不写** `return@withContext` —— 提前返回会让 withContext 的
            // 返回类型推断不出 ToolEnvelope（推断成 Unit），编译器报类型不匹配。
            // 提前返回统一放在下面的私有函数里，那里是普通 return。
            return withContext(Dispatchers.IO) { readLog(lines, keyword) }
        }

        /**
         * 读日志并组装结果。
         *
         * 单独抽出来是为了能**提前返回**：普通函数的 `return` 不会牵扯
         * 协程块的类型推断。
         */
        private fun readLog(
            lines: Int,
            keyword: String?,
        ): ToolEnvelope {
            val file = File(context.applicationContext.filesDir, "logs/pjm_business.log")
            if (!file.exists()) {
                return ToolEnvelope.Ok(
                    toolName = name,
                    payload = textPayload("没有诊断日志文件（应用可能还没写过日志）。"),
                )
            }
            // 读失败要**报错**而不是当成空日志：静默当成空会让模型以为
            // 「没有错误」，而真实原因是读不到。
            val all =
                try {
                    file.readLines()
                } catch (e: Exception) {
                    PjmLogger.w(TAG, "读取日志失败", e)
                    return ToolEnvelope.Error(
                        toolName = name,
                        message = e.javaClass.simpleName,
                    )
                }
            val filtered = if (keyword != null) all.filter { line -> line.contains(keyword) } else all
            val tail = filtered.takeLast(lines)
            if (tail.isEmpty()) {
                return ToolEnvelope.Ok(
                    toolName = name,
                    payload =
                        textPayload(
                            if (keyword != null) {
                                "日志里没有包含「$keyword」的行。"
                            } else {
                                "日志是空的。"
                            },
                        ),
                )
            }

            // 逐行放进数组：结构化载荷，模型伪造不出一个「结构化字段」。
            // 日志里仍可能有外部可控的内容（文件名），
            // 但它落在数组元素里，且整体被边界标记包裹。
            val payload =
                buildJsonObject {
                    put("matchedLines", JsonPrimitive(filtered.size))
                    put(
                        "lines",
                        buildJsonArray {
                            tail.forEach { line -> add(JsonPrimitive(line)) }
                        },
                    )
                }

            return ToolEnvelope.Ok(
                toolName = name,
                // 结构化载荷**按结构**裁剪，不按字符裁 ——
                // 按字符切会把 JSON 切成语法不合法的半截，
                // 模型解析不了就会整段放弃（直接答「我看不到日志」，
                // 而工具其实跑成功了）。clipPayload 会保留合法 JSON，
                // 并用 truncated / notShown 说明还有多少没给。
                payload = ToolOutputLimit.clipPayload(payload),
            )
        }

        companion object {
            private const val TAG = "LogReadTool"
        }
    }
