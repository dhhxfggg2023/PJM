package com.dhhxfggg.pjm.domain.ai.digest

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.dhhxfggg.pjm.domain.util.contextScopedDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.aiTaskModelDataStore by contextScopedDataStore(
    name = "ai_task_models",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * 「后台任务用哪个模型」的那一份配置。
 *
 * ### 为什么必须单独配，不能默认用对话模型
 * 摘要、巩固这类任务会在用户看不见的地方产生请求。默认拿对话模型去跑，
 * 等于让「聊一句」和「后台整理一次」共用同一个模型与同一份账单，
 * 而用户从来没同意过第二件事。手机上的主流做法就是：**显式选定，而且默认关**。
 *
 * @property digestEnabled 长对话自动摘要的开关（默认关：关着时一次请求都不发）
 * @property digestProviderId 摘要用的服务档案 id；null = 没选
 * @property digestModelId 摘要用的模型 id；null = 没选
 * @property consolidateEnabled 从对话里整理记忆候选的开关（默认关）
 * @property consolidateProviderId 整理用的服务档案 id；null = 没选
 * @property consolidateModelId 整理用的模型 id；null = 没选
 * @property moodEnabled 自动判断用户语气的开关（默认关）
 * @property moodProviderId 判断心情用的服务档案 id；null = 没选
 * @property moodModelId 判断心情用的模型 id；null = 没选
 */
data class AiTaskModelSettings(
    val digestEnabled: Boolean = false,
    val digestProviderId: String? = null,
    val digestModelId: String? = null,
    val consolidateEnabled: Boolean = false,
    val consolidateProviderId: String? = null,
    val consolidateModelId: String? = null,
    val moodEnabled: Boolean = false,
    val moodProviderId: String? = null,
    val moodModelId: String? = null,
) {
    /**
     * 是否**真的**可以跑。
     *
     * 三个条件缺一不可：开关打开、服务档案选好、模型选好。
     * 只打开开关却没选模型时，界面要能说清「还差一步」，
     * 而不是静默地什么都不做（那种表现看起来像功能坏了）。
     */
    val digestReady: Boolean
        get() = digestEnabled && !digestProviderId.isNullOrBlank() && !digestModelId.isNullOrBlank()

    /** 整理记忆的三个条件；与摘要各自独立，可以只开一个 */
    val consolidateReady: Boolean
        get() =
            consolidateEnabled &&
                !consolidateProviderId.isNullOrBlank() &&
                !consolidateModelId.isNullOrBlank()

    /** 自动判断心情的三个条件 */
    val moodReady: Boolean
        get() = moodEnabled && !moodProviderId.isNullOrBlank() && !moodModelId.isNullOrBlank()
}

/**
 * 后台任务模型的持久化。
 *
 * 与其它 AI 配置分开一个文件而不是塞进授权范围：它们是不同的所有者
 * （一个是「能不能做」，一个是「用谁做」），合在一起会让任一侧的写入
 * 都重写另一侧的值。
 */
@Singleton
class AiTaskModelStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val dataStore get() = context.applicationContext.aiTaskModelDataStore

        val settings: Flow<AiTaskModelSettings> =
            dataStore.data.map { prefs ->
                AiTaskModelSettings(
                    digestEnabled = prefs[KEY_DIGEST_ENABLED] ?: false,
                    digestProviderId = prefs[KEY_DIGEST_PROVIDER]?.takeIf { it.isNotBlank() },
                    digestModelId = prefs[KEY_DIGEST_MODEL]?.takeIf { it.isNotBlank() },
                    consolidateEnabled = prefs[KEY_CONSOLIDATE_ENABLED] ?: false,
                    consolidateProviderId = prefs[KEY_CONSOLIDATE_PROVIDER]?.takeIf { it.isNotBlank() },
                    consolidateModelId = prefs[KEY_CONSOLIDATE_MODEL]?.takeIf { it.isNotBlank() },
                    moodEnabled = prefs[KEY_MOOD_ENABLED] ?: false,
                    moodProviderId = prefs[KEY_MOOD_PROVIDER]?.takeIf { it.isNotBlank() },
                    moodModelId = prefs[KEY_MOOD_MODEL]?.takeIf { it.isNotBlank() },
                )
            }

        suspend fun load(): AiTaskModelSettings = settings.first()

        /** 整份写回；一次编辑只落一次盘，避免「开关写了、模型没写」的中间态 */
        suspend fun save(next: AiTaskModelSettings) {
            dataStore.edit { prefs ->
                prefs[KEY_DIGEST_ENABLED] = next.digestEnabled
                if (next.digestProviderId.isNullOrBlank()) {
                    prefs.remove(KEY_DIGEST_PROVIDER)
                } else {
                    prefs[KEY_DIGEST_PROVIDER] = next.digestProviderId
                }
                if (next.digestModelId.isNullOrBlank()) {
                    prefs.remove(KEY_DIGEST_MODEL)
                } else {
                    prefs[KEY_DIGEST_MODEL] = next.digestModelId
                }
                prefs[KEY_CONSOLIDATE_ENABLED] = next.consolidateEnabled
                if (next.consolidateProviderId.isNullOrBlank()) {
                    prefs.remove(KEY_CONSOLIDATE_PROVIDER)
                } else {
                    prefs[KEY_CONSOLIDATE_PROVIDER] = next.consolidateProviderId
                }
                if (next.consolidateModelId.isNullOrBlank()) {
                    prefs.remove(KEY_CONSOLIDATE_MODEL)
                } else {
                    prefs[KEY_CONSOLIDATE_MODEL] = next.consolidateModelId
                }
                prefs[KEY_MOOD_ENABLED] = next.moodEnabled
                if (next.moodProviderId.isNullOrBlank()) {
                    prefs.remove(KEY_MOOD_PROVIDER)
                } else {
                    prefs[KEY_MOOD_PROVIDER] = next.moodProviderId
                }
                if (next.moodModelId.isNullOrBlank()) {
                    prefs.remove(KEY_MOOD_MODEL)
                } else {
                    prefs[KEY_MOOD_MODEL] = next.moodModelId
                }
            }
        }

        private companion object {
            val KEY_DIGEST_ENABLED = booleanPreferencesKey("digest_enabled")
            val KEY_DIGEST_PROVIDER = stringPreferencesKey("digest_provider")
            val KEY_DIGEST_MODEL = stringPreferencesKey("digest_model")
            val KEY_CONSOLIDATE_ENABLED = booleanPreferencesKey("consolidate_enabled")
            val KEY_CONSOLIDATE_PROVIDER = stringPreferencesKey("consolidate_provider")
            val KEY_CONSOLIDATE_MODEL = stringPreferencesKey("consolidate_model")
            val KEY_MOOD_ENABLED = booleanPreferencesKey("mood_enabled")
            val KEY_MOOD_PROVIDER = stringPreferencesKey("mood_provider")
            val KEY_MOOD_MODEL = stringPreferencesKey("mood_model")
        }
    }
