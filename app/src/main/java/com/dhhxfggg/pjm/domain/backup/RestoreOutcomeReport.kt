package com.dhhxfggg.pjm.domain.backup

import com.dhhxfggg.pjm.R
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray

/** 恢复失败原因的分类枚举（不依赖异常措辞，冷启动弹窗按此展示本地化说明）。 */
enum class RestoreFailureReason {
    BAD_PASSWORD,
    INVALID_FORMAT,
    SCHEMA_TOO_NEW,
    INTEGRITY_FAILED,
    ENTRY_OR_PATH_REJECTED,
    CHECKSUM_MISMATCH,
    IO_ERROR,
    UNKNOWN,
}

/** 一次全量恢复的持久化结论：重启前用 commit() 落盘，冷启动后由 RestoreReportHost 消费展示。 */
data class RestoreReport(
    val success: Boolean,
    val failureReason: RestoreFailureReason? = null,
    val restoredCounts: Map<String, Int> = emptyMap(),
    val rollbackAttempted: Boolean = false,
    val rollbackFailedSteps: List<String> = emptyList(),
    val rollbackBackupRetained: Boolean = false,
)

/** 报告 JSON 编解码：损坏 JSON、未知枚举或异常字段一律容错，绝不抛异常打断恢复/冷启动。 */
internal object RestoreReportCodec {
    private const val KEY_SUCCESS = "success"
    private const val KEY_REASON = "failureReason"
    private const val KEY_COUNTS = "restoredCounts"
    private const val KEY_ROLLBACK_ATTEMPTED = "rollbackAttempted"
    private const val KEY_ROLLBACK_FAILED = "rollbackFailedSteps"
    private const val KEY_ROLLBACK_RETAINED = "rollbackBackupRetained"

    fun encode(report: RestoreReport): String = report.toJson().toString()

    fun decode(raw: String?): RestoreReport? =
        if (raw.isNullOrBlank()) {
            null
        } else {
            runCatching {
                val root = Json.parseToJsonElement(raw) as? JsonObject ?: return null
                val success = (root[KEY_SUCCESS] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: return null
                val reason =
                    (root[KEY_REASON] as? JsonPrimitive)?.content?.let {
                        runCatching { RestoreFailureReason.valueOf(it) }.getOrDefault(RestoreFailureReason.UNKNOWN)
                    }
                val counts =
                    (root[KEY_COUNTS] as? JsonObject)
                        ?.mapNotNull { (key, value) ->
                            (value as? JsonPrimitive)?.intOrNull?.let { key to it }
                        }?.toMap()
                        .orEmpty()
                val steps =
                    (root[KEY_ROLLBACK_FAILED] as? JsonElement)
                        ?.let { element ->
                            runCatching<List<String>> { element.jsonArray.mapNotNull { (it as? JsonPrimitive)?.content } }.getOrDefault(emptyList())
                        }.orEmpty()
                RestoreReport(
                    success = success,
                    failureReason = reason,
                    restoredCounts = counts,
                    rollbackAttempted = (root[KEY_ROLLBACK_ATTEMPTED] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() == true,
                    rollbackFailedSteps = steps,
                    rollbackBackupRetained = (root[KEY_ROLLBACK_RETAINED] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() == true,
                )
            }.getOrNull()
        }

    private fun RestoreReport.toJson(): JsonObject =
        JsonObject(
            buildMap<String, JsonElement> {
                put(KEY_SUCCESS, JsonPrimitive(success))
                failureReason?.let { put(KEY_REASON, JsonPrimitive(it.name)) }
                put(KEY_COUNTS, JsonObject(restoredCounts.mapValues { JsonPrimitive(it.value) }))
                put(KEY_ROLLBACK_ATTEMPTED, JsonPrimitive(rollbackAttempted))
                put(KEY_ROLLBACK_FAILED, JsonArray(rollbackFailedSteps.map { JsonPrimitive(it) }))
                put(KEY_ROLLBACK_RETAINED, JsonPrimitive(rollbackBackupRetained))
            },
        )
}

/** 失败原因映射到本地化文案资源 id；纯 JVM 可断言。 */
internal fun restoreFailureReasonResId(reason: RestoreFailureReason): Int =
    when (reason) {
        RestoreFailureReason.BAD_PASSWORD -> R.string.pjm_restore_report_bad_password
        RestoreFailureReason.INVALID_FORMAT -> R.string.pjm_restore_report_invalid_format
        RestoreFailureReason.SCHEMA_TOO_NEW -> R.string.pjm_restore_report_schema_too_new
        RestoreFailureReason.INTEGRITY_FAILED -> R.string.pjm_restore_report_integrity_failed
        RestoreFailureReason.ENTRY_OR_PATH_REJECTED -> R.string.pjm_restore_report_entry_rejected
        RestoreFailureReason.CHECKSUM_MISMATCH -> R.string.pjm_restore_report_checksum
        RestoreFailureReason.IO_ERROR -> R.string.pjm_restore_report_io_error
        RestoreFailureReason.UNKNOWN -> R.string.pjm_restore_report_unknown
    }

/** 回滚步骤 id 映射到本地化组件名；未知 id 返回 null。 */
internal fun rollbackStepResId(stepId: String): Int? =
    when (stepId) {
        "database" -> R.string.pjm_restore_step_database
        "preferences" -> R.string.pjm_restore_step_preferences
        "memory_archive" -> R.string.pjm_restore_step_memory_archive
        "knowledge" -> R.string.pjm_restore_step_knowledge
        else -> null
    }
