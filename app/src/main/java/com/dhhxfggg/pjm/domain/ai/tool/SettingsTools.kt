package com.dhhxfggg.pjm.domain.ai.tool

import com.dhhxfggg.pjm.data.model.Settings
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
 * 默认放行。有了它，AI 才能回答「我现在是什么主题」「缩放是多少」这类问题，
 * 而不是只能改不能看。
 */
@Singleton
class SettingsReadTool
    @Inject
    constructor(
        private val settingsManager: SettingsManager,
    ) : AiTool {
        override val name: String = "get_settings"

        override val description: String =
            "读取当前应用设置，包括主题、壁纸、缩放、列表视图、入库规则等。"

        override val actionClass: AiActionClass = AiActionClass.READ_META

        override val parameters: String = """{"type":"object","properties":{}}"""

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val s = settingsManager.settings.first()
            val payload =
                buildJsonObject {
                    put("theme", JsonPrimitive(s.theme))
                    put("dynamicColor", JsonPrimitive(s.isDynamicColorEnabled))
                    put("customBackgroundEnabled", JsonPrimitive(s.isCustomBackgroundEnabled))
                    put(
                        "customBackgroundSet",
                        // 只暴露「有没有设」而不是 URI 本身：URI 可能含用户目录结构
                        JsonPrimitive(!s.customBackgroundUri.isNullOrBlank()),
                    )
                    put("backgroundOpacity", JsonPrimitive(s.backgroundOpacity))
                    put("globalUiScale", JsonPrimitive(s.globalUiScale))
                    put("fileViewMode", JsonPrimitive(s.fileViewMode))
                    put("gridSpanCount", JsonPrimitive(s.gridSpanCount))
                    put("autoDeleteOriginal", JsonPrimitive(s.autoDeleteOriginal))
                    put("archiveAutoExtraction", JsonPrimitive(s.isArchiveAutoExtractionEnabled))
                    put("predictiveBack", JsonPrimitive(s.predictiveBackEnabled))
                    put("discoveryDefaultMode", JsonPrimitive(s.discoveryDefaultMode))
                    put("coverEnabled", JsonPrimitive(s.coverEnabled))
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
 * 这是「AI 能操作 PJM」最直接的一类能力：换壁纸、切主题、调缩放。
 *
 * ### 为什么参数是一个键值而不是一堆具名参数
 * 设置项有十几种，逐个具名参数会让 schema 极长且每加一项都要改工具。
 * 用 (key, value) 中间层后，**键名白名单**由代码强制 ——
 * 模型只能改白名单里的键，不能借这个口子写任意偏好。
 */
@Singleton
class SettingsWriteTool
    @Inject
    constructor(
        private val settingsManager: SettingsManager,
    ) : AiTool {
        override val name: String = "update_setting"

        override val description: String =
            "修改一项应用设置。key 必须是白名单里的键，value 类型必须匹配。" +
                "可改：theme(system/light/dark)、dynamicColor(bool)、" +
                "customBackgroundEnabled(bool)、backgroundOpacity(0..1)、" +
                "globalUiScale(0.5..3)、fileViewMode(grid/list)、gridSpanCount(1..6)、" +
                "autoDeleteOriginal(bool)、archiveAutoExtraction(bool)、predictiveBack(bool)、" +
                "discoveryDefaultMode(bili_videos/images/videos/audios)、coverEnabled(bool)。"

        override val actionClass: AiActionClass = AiActionClass.SETTINGS

        override val parameters: String =
            """{"type":"object","properties":{"key":{"type":"string","description":"设置键名"},"value":{"type":"string","description":"新值（布尔用 true/false，数值直接写数字）"}},"required":["key","value"]}"""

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

            val applied =
                when (key) {
                    Settings.KEY_THEME -> {
                        val v = raw.trim()
                        if (v !in setOf("system", "light", "dark")) {
                            return ToolEnvelope.Error(toolName = name, message = "theme 只接受 system / light / dark")
                        }
                        settingsManager.updateStringSetting(SettingsManager.KEY_THEME, v)
                        "theme=$v"
                    }
                    Settings.KEY_DYNAMIC_COLOR -> {
                        val v = raw.toBooleanStrictOrNull() ?: return boolError(key)
                        settingsManager.updateBooleanSetting(SettingsManager.KEY_DYNAMIC_COLOR, v)
                        "dynamicColor=$v"
                    }
                    Settings.KEY_CUSTOM_BACKGROUND_ENABLED -> {
                        val v = raw.toBooleanStrictOrNull() ?: return boolError(key)
                        settingsManager.updateBooleanSetting(SettingsManager.KEY_CUSTOM_BACKGROUND_ENABLED, v)
                        "customBackgroundEnabled=$v"
                    }
                    Settings.KEY_BACKGROUND_OPACITY -> {
                        val v =
                            raw.toFloatOrNull()?.takeIf { it in 0f..1f }
                                ?: return ToolEnvelope.Error(toolName = name, message = "backgroundOpacity 必须是 0..1")
                        settingsManager.updateFloatSetting(SettingsManager.KEY_BACKGROUND_OPACITY, v)
                        "backgroundOpacity=$v"
                    }
                    Settings.KEY_GLOBAL_UI_SCALE -> {
                        val v =
                            raw.toFloatOrNull()?.takeIf { it in 0.5f..3f }
                                ?: return ToolEnvelope.Error(toolName = name, message = "globalUiScale 必须在 0.5..3")
                        settingsManager.updateFloatSetting(SettingsManager.KEY_GLOBAL_UI_SCALE, v)
                        "globalUiScale=$v"
                    }
                    Settings.KEY_FILE_VIEW_MODE -> {
                        val v = raw.trim()
                        if (v !in setOf("grid", "list")) {
                            return ToolEnvelope.Error(toolName = name, message = "fileViewMode 只接受 grid / list")
                        }
                        settingsManager.updateStringSetting(SettingsManager.KEY_FILE_VIEW_MODE, v)
                        "fileViewMode=$v"
                    }
                    Settings.KEY_GRID_SPAN_COUNT -> {
                        val v =
                            raw.toIntOrNull()?.takeIf { it in 1..6 }
                                ?: return ToolEnvelope.Error(toolName = name, message = "gridSpanCount 必须是 1..6")
                        settingsManager.updateIntSetting(SettingsManager.KEY_GRID_SPAN_COUNT, v)
                        "gridSpanCount=$v"
                    }
                    Settings.KEY_AUTO_DELETE_ORIGINAL -> {
                        val v = raw.toBooleanStrictOrNull() ?: return boolError(key)
                        settingsManager.updateBooleanSetting(SettingsManager.KEY_AUTO_DELETE_ORIGINAL, v)
                        "autoDeleteOriginal=$v"
                    }
                    Settings.KEY_ARCHIVE_AUTO_EXTRACTION -> {
                        val v = raw.toBooleanStrictOrNull() ?: return boolError(key)
                        settingsManager.updateBooleanSetting(SettingsManager.KEY_ARCHIVE_AUTO_EXTRACTION, v)
                        "archiveAutoExtraction=$v"
                    }
                    Settings.KEY_PREDICTIVE_BACK -> {
                        val v = raw.toBooleanStrictOrNull() ?: return boolError(key)
                        settingsManager.updateBooleanSetting(SettingsManager.KEY_PREDICTIVE_BACK, v)
                        "predictiveBack=$v"
                    }
                    Settings.KEY_DISCOVERY_DEFAULT_MODE -> {
                        val v = raw.trim()
                        if (v !in setOf("bili_videos", "images", "videos", "audios")) {
                            return ToolEnvelope.Error(toolName = name, message = "discoveryDefaultMode 取值非法")
                        }
                        settingsManager.updateStringSetting(SettingsManager.KEY_DISCOVERY_DEFAULT_MODE, v)
                        "discoveryDefaultMode=$v"
                    }
                    Settings.KEY_COVER_ENABLED -> {
                        val v = raw.toBooleanStrictOrNull() ?: return boolError(key)
                        settingsManager.updateBooleanSetting(SettingsManager.KEY_COVER_ENABLED, v)
                        "coverEnabled=$v"
                    }
                    else ->
                        return ToolEnvelope.Error(
                            toolName = name,
                            message = "不支持修改设置项：$key。可改项见工具说明。",
                        )
                }

            return ToolEnvelope.Ok(
                toolName = name,
                payload = buildJsonObject { put("applied", JsonPrimitive(applied)) },
            )
        }

        private fun boolError(key: String): ToolEnvelope.Error = ToolEnvelope.Error(toolName = name, message = "$key 必须是 true 或 false")
    }
