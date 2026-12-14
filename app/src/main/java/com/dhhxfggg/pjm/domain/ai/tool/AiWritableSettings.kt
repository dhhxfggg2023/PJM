package com.dhhxfggg.pjm.domain.ai.tool

import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.util.SettingsManager

/**
 * AI 可写设置的**唯一清单**。
 *
 * ### 为什么收成一个所有者
 * 同一份白名单原来散在三处：`SettingsWriteTool` 的 `when` 分派、它的 `description`
 * 文案、以及 `SettingsToolsScopeTest` 里的集合。加一个设置要同步改三处，漏一处
 * 不会编译失败 —— 表现是「UI 能改、AI 不能改」或「工具说能改、实际改不了」，
 * 正是那种门禁全绿却与承诺不符的暗伤。
 *
 * 这份清单就是白名单本身：校验、文案、测试都从它派生，不再有第二份事实。
 * 有意**不**收录的设置（目录授权、隐藏页签、会删文件的开关）仍由测试显式守住。
 */
internal sealed class AiWritableSetting(
    val key: String,
    val hint: String,
) {
    /** 把字符串参数校验成带类型的值；校验失败返回 null */
    abstract fun parse(raw: String): Any?

    /** 参数写错时给用户/模型看的说明 */
    abstract fun describeRequirement(): String
}

internal class BoolSetting(
    key: String,
    hint: String,
) : AiWritableSetting(key, hint) {
    override fun parse(raw: String): Any? = raw.toBooleanStrictOrNull()

    override fun describeRequirement(): String = "true 或 false"
}

internal class FloatSetting(
    key: String,
    hint: String,
    private val min: Float,
    private val max: Float,
) : AiWritableSetting(key, hint) {
    override fun parse(raw: String): Any? = raw.toFloatOrNull()?.takeIf { it in min..max && it.isFinite() }

    override fun describeRequirement(): String = "$min..$max"
}

internal class IntSetting(
    key: String,
    hint: String,
    private val min: Int,
    private val max: Int,
) : AiWritableSetting(key, hint) {
    override fun parse(raw: String): Any? = raw.toIntOrNull()?.takeIf { it in min..max }

    override fun describeRequirement(): String = "$min..$max"
}

internal class EnumSetting(
    key: String,
    hint: String,
    private val values: Set<String>,
) : AiWritableSetting(key, hint) {
    override fun parse(raw: String): Any? = raw.trim().takeIf { it in values }

    override fun describeRequirement(): String = values.sorted().joinToString("/")
}

/** 一次写入的结果；避免用返回值同时表示错误与成功文本。 */
internal sealed interface SettingWriteOutcome {
    data class Ok(
        val applied: String,
    ) : SettingWriteOutcome

    data class Error(
        val message: String,
    ) : SettingWriteOutcome
}

internal object AiWritableSettings {
    /** 顺序稳定：这份清单也会拼进工具说明，作为每轮重发的前缀。 */
    val all: List<AiWritableSetting> =
        listOf(
            EnumSetting(Settings.KEY_THEME, "主题", setOf("system", "light", "dark")),
            BoolSetting(Settings.KEY_CUSTOM_BACKGROUND_ENABLED, "是否启用自定义背景"),
            FloatSetting(Settings.KEY_BACKGROUND_OPACITY, "背景不透明度", 0f, 1f),
            FloatSetting(Settings.KEY_GLOBAL_UI_SCALE, "全局界面缩放", 0.5f, 3f),
            FloatSetting(Settings.KEY_AI_FONT_SCALE, "AI 板块文字缩放", 0.85f, 1.6f),
            EnumSetting(Settings.KEY_FILE_VIEW_MODE, "文件视图", setOf("grid", "list")),
            IntSetting(Settings.KEY_GRID_SPAN_COUNT, "网格列数", 1, 6),
            BoolSetting(Settings.KEY_AUTO_DELETE_ORIGINAL, "入库后删除原件"),
            BoolSetting(Settings.KEY_ARCHIVE_AUTO_EXTRACTION, "压缩包自动提取"),
            BoolSetting(Settings.KEY_PREDICTIVE_BACK, "预测性返回手势"),
            EnumSetting(
                Settings.KEY_DISCOVERY_DEFAULT_MODE,
                "发现页默认分类",
                setOf("bili_videos", "images", "videos", "audios"),
            ),
            BoolSetting(Settings.KEY_COVER_ENABLED, "首页库封面"),
            EnumSetting(Settings.KEY_COVER_REFRESH, "封面刷新节奏", setOf("daily", "each")),
        )

    private val byKey: Map<String, AiWritableSetting> = all.associateBy { it.key }

    fun byKey(key: String): AiWritableSetting? = byKey[key]

    /** 拼进工具说明；范围/枚举都来自清单本身，不会再和校验逻辑漂移。 */
    fun description(): String =
        "修改一项应用设置。key 与 value 一起校验，可改：" +
            all.joinToString("、") { "${it.key}(${it.hint}：${it.describeRequirement()})" }

    /** 校验并落库；写库仍走 SettingKeys 表驱动的 updateByName。 */
    suspend fun apply(
        spec: AiWritableSetting,
        settingsManager: SettingsManager,
        raw: String,
    ): SettingWriteOutcome {
        val value =
            spec.parse(raw) ?: return SettingWriteOutcome.Error(
                "${spec.key} 必须是 ${spec.describeRequirement()}（收到：$raw）",
            )
        return if (settingsManager.updateByName(spec.key, value)) {
            SettingWriteOutcome.Ok("${spec.key}=$value")
        } else {
            SettingWriteOutcome.Error("写入失败：${spec.key}")
        }
    }
}
