package com.dhhxfggg.pjm.domain.ai.tool

import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.util.SettingsManager
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 读取当前设置（只读）。
 *
 * 动作类别是 [AiActionClass.READ_META] —— 设置项的名字与取值不涉及文件内容，
 * 默认放行。有了它，AI 才能回答「我现在是什么主题」「缩放是多少」这类问题。
 *
 * 读回的字段与 [SettingsWriteTool] 可写的键一一对应（见 [AiWritableSettings]），
 * 这样 AI 改完能立刻读到新值，不会出现「能改不能看」的裂缝。
 */
@Singleton
class SettingsReadTool
    @Inject
    constructor(
        private val settingsManager: SettingsManager,
    ) : AiTool {
        override val name: String = "get_settings"

        override val description: String =
            "读取当前应用设置，包括主题、壁纸、缩放、AI 文字缩放、列表视图、入库规则、封面刷新等。"

        override val actionClass: AiActionClass = AiActionClass.READ_META

        override val parameters: String = ToolParameters.empty()

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val s = settingsManager.settings.first()
            val payload =
                buildJsonObject {
                    put("theme", JsonPrimitive(s.theme))
                    put("customBackgroundEnabled", JsonPrimitive(s.isCustomBackgroundEnabled))
                    put(
                        "customBackgroundSet",
                        // 只暴露「有没有设」而不是 URI 本身：URI 可能含用户目录结构
                        JsonPrimitive(!s.customBackgroundUri.isNullOrBlank()),
                    )
                    put("backgroundOpacity", JsonPrimitive(s.backgroundOpacity))
                    put("globalUiScale", JsonPrimitive(s.globalUiScale))
                    put("aiFontScale", JsonPrimitive(s.aiFontScale))
                    put("fileViewMode", JsonPrimitive(s.fileViewMode))
                    put("gridSpanCount", JsonPrimitive(s.gridSpanCount))
                    put("autoDeleteOriginal", JsonPrimitive(s.autoDeleteOriginal))
                    put("archiveAutoExtraction", JsonPrimitive(s.isArchiveAutoExtractionEnabled))
                    put("predictiveBack", JsonPrimitive(s.predictiveBackEnabled))
                    put("discoveryDefaultMode", JsonPrimitive(s.discoveryDefaultMode))
                    put("coverEnabled", JsonPrimitive(s.coverEnabled))
                    put("coverRefresh", JsonPrimitive(s.coverRefresh))
                    put("panelScreenshotRedaction", JsonPrimitive(true))
                    put(
                        "hiddenNavTabs",
                        JsonPrimitive(s.hiddenNavTabs.joinToString(",")),
                    )
                }
            return ToolEnvelope.Ok(toolName = name, payload = payload)
        }
    }

/**
 * 修改设置（写）。
 *
 * 动作类别是 [AiActionClass.SETTINGS] —— **需要用户批准**。
 *
 * ### 白名单只有一个所有者
 * 可写键、取值校验、工具说明全部派生自 [AiWritableSettings]。
 * 这里不再手写 `when` 分派与文案 —— 那两份事实曾与校验逻辑各自漂移。
 */
@Singleton
class SettingsWriteTool
    @Inject
    constructor(
        private val settingsManager: SettingsManager,
    ) : AiTool {
        override val name: String = NAME

        companion object {
            /** 工具名 —— 模型调用它的凭据；改名会让既有会话里的调用失效。 */
            const val NAME = "update_setting"
        }

        override val description: String = AiWritableSettings.description()

        override val actionClass: AiActionClass = AiActionClass.SETTINGS

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "key" to prop(ToolParameters.Type.STRING, "设置键名，见工具说明"),
                    "value" to prop(ToolParameters.Type.STRING, "新值（布尔用 true/false，数值直接写数字）"),
                ),
                required = listOf("key", "value"),
            )

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val key =
                args["key"]
                    ?.let { (it as? JsonPrimitive)?.content }
                    ?.takeIf { it.isNotBlank() }
                    ?: return ToolEnvelope.Error(toolName = name, message = "缺少 key")
            val raw =
                args["value"]
                    ?.let { (it as? JsonPrimitive)?.content }
                    ?: return ToolEnvelope.Error(toolName = name, message = "缺少 value")

            val spec =
                AiWritableSettings.byKey(key)
                    ?: return ToolEnvelope.Error(
                        toolName = name,
                        message = "不支持修改设置项：$key。可改项见工具说明。",
                    )
            return when (val outcome = AiWritableSettings.apply(spec, settingsManager, raw)) {
                is SettingWriteOutcome.Ok ->
                    ToolEnvelope.Ok(
                        toolName = name,
                        payload = buildJsonObject { put("applied", JsonPrimitive(outcome.applied)) },
                    )
                is SettingWriteOutcome.Error -> ToolEnvelope.Error(toolName = name, message = outcome.message)
            }
        }
    }
