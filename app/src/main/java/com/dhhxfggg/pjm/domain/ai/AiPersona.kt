package com.dhhxfggg.pjm.domain.ai

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 人格与硬规则的 DataStore：**进程级单例**。
 *
 * 理由与 [com.dhhxfggg.pjm.domain.ai.AiSettings] 一样：
 * DataStore 对同一文件只允许一个活跃实例。
 *
 * 损坏时必须降级成「空人格」而不是崩：人格流被 AI 设置页与聊天装配逻辑读取，
 * 抛出去就是闪退。空人格等价于「用户没写过」，行为上是安全的默认。
 */
private val Context.aiPersonaDataStore by preferencesDataStore(
    name = "ai_persona",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * 一份人格。
 *
 * ### 只有一个提示词字段
 * 曾经分成「说话风格」与「硬性约束」两栏，理由是后者「要编译进闸门、不能进提示词」。
 * 那个理由从未落地：闸门（[com.dhhxfggg.pjm.domain.ai.gate.PolicyGate]）读的是
 * [com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy] 里按**动作类别**开的权限开关，
 * 从头到尾没有读过人格里的任何一条规则 —— 两栏最终都只是拼进 system prompt 的同一段文字。
 *
 * 于是两栏只剩坏处：用户要在两个框里写同一件事、还得自己判断该写哪个框，
 * 而拆开写并不改变模型收到的内容。合成一段提示词，想写什么就写什么。
 *
 * 真正「必须拦住」的操作由闸门的权限开关保证，与提示词无关 ——
 * 那才是确定性规则该待的地方。
 *
 * ### 为什么是「多份人格」而不是「一份人格」
 * 只用一份时，用户想换一种说话方式就只能把原来的覆盖掉 ——
 * 而人格是**手写的、改了很难复原**的东西。多份之后切换只是换一个指针，
 * 和 [AiProviderProfile] 多档案是同一个道理。
 *
 * @property id 唯一标识（生成时给）；[DEFAULT_ID] 保留给「出厂那一份」
 * @property name 用户起的名（列表里靠它区分）
 * @property prompt 提示词：说话风格与约束都写在这里，整段进 system prompt
 */
data class AiPersona(
    val id: String = DEFAULT_ID,
    val name: String = "",
    /** 提示词：说话风格与约束写在同一段里，整段拼进 system prompt */
    val prompt: String = "",
) {
    /** 列表里显示的名字；没起名时退回「未命名」由界面兜底 */
    val displayName: String get() = name.trim()

    /** 是不是「什么都没有」的空人格 */
    val isBlank: Boolean get() = prompt.isBlank()

    companion object {
        /** 出厂那一份人格的 id；老版本的单人格就迁到这里 */
        const val DEFAULT_ID = "default"

        /** 出厂人格：没有任何风格约束 */
        val EMPTY = AiPersona(id = DEFAULT_ID)
    }
}

/**
 * 全部人格 + 「默认用哪一份」的指针。
 *
 * ### 指针为什么必须存在
 * 聊天时总要选一份人格。没有指针的话，每处调用方都要自己决定「用列表第一个」——
 * 而列表顺序会因为新建/删除而变，表现就是「默认人格莫名其妙换了」。
 *
 * @property personas 全部人格，列表顺序即显示顺序
 * @property defaultId 默认人格 id；指向不存在的人格时由 [resolve] 兜底
 */
data class AiPersonaBook(
    val personas: List<AiPersona> = listOf(AiPersona.EMPTY),
    val defaultId: String = AiPersona.DEFAULT_ID,
) {
    /**
     * 解析出实际要用的那份人格。
     *
     * @param overrideId 某一次会话自己指定的人格（见 `chat_sessions.personaId`）；
     *   null 或指向已删除的人格时用默认人格
     */
    fun resolve(overrideId: String? = null): AiPersona =
        personas.firstOrNull { it.id == overrideId }
            ?: personas.firstOrNull { it.id == defaultId }
            ?: personas.firstOrNull()
            ?: AiPersona.EMPTY

    /** 按 id 找；找不到返回 null（界面据此显示「人格已删除」这类状态） */
    fun find(id: String?): AiPersona? = personas.firstOrNull { it.id == id }

    companion object {
        /** 出厂状态：一份空人格，默认就是它 */
        val INITIAL = AiPersonaBook()
    }
}

/**
 * 人格的持久化。
 *
 * ### 存储格式
 * 整个书序列化成**一条 JSON** 存进 DataStore（与 [AiProviderStore] 同理）：
 * 「有哪些人格」和「默认用哪个」有指针关系，拆成多条 key 会出现
 * 「指针指向的人格不存在」的中间态。一条 JSON 改一次写，天然原子。
 *
 * ### 用独立文件
 * 不跟应用设置混在一起 ——「恢复出厂设置」清了应用设置，
 * 不该顺手把用户手写的人格也清掉。
 */
@Singleton
class AiPersonaStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val dataStore get() = context.applicationContext.aiPersonaDataStore

        /** 全部人格 */
        val book: Flow<AiPersonaBook> =
            dataStore.data.map { prefs -> readFrom(prefs) }

        /** 读一次 */
        suspend fun load(): AiPersonaBook = book.first()

        /**
         * 解析实际生效的人格。
         *
         * @param overrideId 会话指定的人格 id
         */
        suspend fun resolve(overrideId: String? = null): AiPersona = load().resolve(overrideId)

        /** 保存整本书 */
        suspend fun save(book: AiPersonaBook) {
            dataStore.edit { prefs ->
                prefs[KEY_BOOK] = AiPersonaCodec.encode(book)
                // 老键写完后清掉：两处同时存在时，下次读到哪个由代码决定，
                // 而「两处都是所有者」正是漂移的来源。
                prefs.remove(KEY_LEGACY_PERSONA)
                prefs.remove(KEY_LEGACY_RULES)
            }
        }

        /**
         * 原子地改整本：**读最新值 → 变换 → 写回**，全在一次 `edit` 事务里。
         *
         * ### 为什么必须有这个，不能「用界面状态当 base 再 save」
         * 这是实测丢掉一份人格的真 bug：ViewModel 里每个写操作都拿
         * `_state.value.book` 当基准，而 `_state` 的初始值是出厂的那一本
         * （**只有 1 份**）。`refresh()` 是异步的 —— 只要它还没跑完就点了
         * 「新建/改名/设为默认」，写回的就是「出厂那 1 份 + 改动的」，
         * **磁盘上已有的其余人格被整本覆盖掉**。
         *
         * 实测现场：磁盘里原本有 Writer 和「未命名」两份，某次写操作后
         * 只剩 Writer —— 用户手写的人格凭空消失，而界面没有任何异常提示。
         *
         * `dataStore.edit` 的回调本身在**最新值**上执行，天然是原子的：
         * 以它为基准做变换，「内存快照过期」这个问题从结构上就不存在了。
         *
         * @param transform 拿到磁盘上最新的一本，返回要写回的一本
         * @return 实际写回的那一本
         */
        suspend fun mutate(transform: (AiPersonaBook) -> AiPersonaBook): AiPersonaBook {
            var result = AiPersonaBook.INITIAL
            dataStore.edit { prefs ->
                val current = readFrom(prefs)
                val next = transform(current)
                result = next
                prefs[KEY_BOOK] = AiPersonaCodec.encode(next)
                prefs.remove(KEY_LEGACY_PERSONA)
                prefs.remove(KEY_LEGACY_RULES)
            }
            return result
        }

        companion object {
            private val KEY_BOOK = stringPreferencesKey("persona_book")

            /** v1 的单人格格式；只读，用于迁移 */
            private val KEY_LEGACY_PERSONA = stringPreferencesKey("persona")
            private val KEY_LEGACY_RULES = stringPreferencesKey("hard_rules")

            /**
             * 从偏好里解出一本。
             *
             * 抽成函数是让 [book] 流与 [mutate] 事务**共用同一套解码规则** ——
             * 两处各写一遍，迟早在老格式迁移上分叉。
             */
            private fun readFrom(prefs: androidx.datastore.preferences.core.Preferences): AiPersonaBook {
                val raw = prefs[KEY_BOOK]
                if (!raw.isNullOrBlank()) {
                    return runCatching { AiPersonaCodec.decode(raw) }.getOrNull() ?: AiPersonaBook.INITIAL
                }
                // 老格式：只有一个 persona 字符串 + hard_rules。
                // 读到就迁进「出厂那一份」，用户的字一个都不丢。
                return AiPersonaCodec.fromLegacy(
                    persona = prefs[KEY_LEGACY_PERSONA].orEmpty(),
                    rules = prefs[KEY_LEGACY_RULES].orEmpty(),
                )
            }
        }
    }

/**
 * 人格书的 JSON 编解码。
 *
 * ### 为什么手写
 * 与 [AiProviderCodec] 同理：字段少，为它引入 `@Serializable` 编译器插件不划算。
 *
 * ### 解码规则
 * 单个条目坏掉时**跳过它**而不是整本失败：整本失败等于用户丢掉全部人格。
 * 全部条目都坏时退回出厂人格（而不是空列表 —— 空列表会让聊天没有 system prompt）。
 */
object AiPersonaCodec {
    private val json = Json { ignoreUnknownKeys = true }

    /** 编码成一段 JSON 文本 */
    fun encode(book: AiPersonaBook): String =
        buildJsonObject {
            put("defaultId", JsonPrimitive(book.defaultId))
            put(
                "personas",
                buildJsonArray {
                    book.personas.forEach { persona ->
                        add(
                            buildJsonObject {
                                put("id", JsonPrimitive(persona.id))
                                put("name", JsonPrimitive(persona.name))
                                put("prompt", JsonPrimitive(persona.prompt))
                            },
                        )
                    }
                },
            )
        }.toString()

    /**
     * 解码。
     *
     * @return 永远是一本可用的书：至少一份人格
     */
    fun decode(raw: String): AiPersonaBook {
        val obj =
            runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                ?: return AiPersonaBook.INITIAL
        val personas =
            (obj["personas"] as? JsonArray)
                ?.mapNotNull { decodePersona(it) }
                .orEmpty()
        if (personas.isEmpty()) return AiPersonaBook.INITIAL
        val defaultId =
            (obj["defaultId"] as? JsonPrimitive)
                ?.content
                ?.takeIf { id -> personas.any { it.id == id } }
                ?: personas.first().id
        return AiPersonaBook(personas = personas, defaultId = defaultId)
    }

    /**
     * 解码一份人格；坏的返回 null（跳过它，保住其余的）。
     *
     * ### 老数据必须合并进一个字段
     * 旧格式有 `persona`（风格）与 `hardRules`（约束，字符串数组）两个字段。
     * 现在只有 `prompt` 一个 —— 解码时把两者合起来，用户写过的字一个都不丢。
     * 约束是逐条列的，合并时保留成条目（`- xxx`），否则原本一句行规则
     * 会变成一段连在一起的话，读起来不再是清单。
     */
    private fun decodePersona(element: JsonElement): AiPersona? {
        val obj = element as? JsonObject ?: return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        // 新格式优先；没有就退回旧的两栏并合并
        val prompt =
            obj.str("prompt")?.takeIf { it.isNotBlank() }
                ?: run {
                    val style = obj.str("persona").orEmpty().trim()
                    val rules =
                        (obj["hardRules"] as? JsonArray)
                            ?.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf(String::isNotEmpty) }
                            .orEmpty()
                    buildString {
                        if (style.isNotEmpty()) append(style)
                        if (rules.isNotEmpty()) {
                            if (isNotEmpty()) append("\n\n")
                            rules.forEach { append("- ").append(it).append('\n') }
                        }
                    }.trim()
                }
        return AiPersona(
            id = id,
            name = obj.str("name").orEmpty(),
            prompt = prompt,
        )
    }

    /**
     * 老格式（单个 persona + 每行一条硬规则）→ 只有一个条目的人格书。
     *
     * 老格式可能两边都空 —— 那就是出厂状态，返回 [AiPersonaBook.INITIAL]。
     */
    fun fromLegacy(
        persona: String,
        rules: String,
    ): AiPersonaBook {
        val trimmed = persona.trim()
        val parsed = rules.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (trimmed.isEmpty() && parsed.isEmpty()) return AiPersonaBook.INITIAL
        val prompt =
            buildString {
                if (trimmed.isNotEmpty()) append(trimmed)
                if (parsed.isNotEmpty()) {
                    if (isNotEmpty()) append("\n\n")
                    parsed.forEach { append("- ").append(it).append('\n') }
                }
            }.trim()
        return AiPersonaBook(
            personas = listOf(AiPersona(id = AiPersona.DEFAULT_ID, name = "", prompt = prompt)),
            defaultId = AiPersona.DEFAULT_ID,
        )
    }

    /** 新建一份人格的 id */
    fun newId(): String = UUID.randomUUID().toString()

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.content
}

/**
 * 把人格拼进 system prompt。
 *
 * 只有一段文字，直接接在基础指令后面，不再分「说话风格 / 硬性约束」两个小节 ——
 * 那两栏本来就是同一份提示词，拆开只会让用户不知道该往哪个框里写。
 */
object PersonaComposer {
    /**
     * 拼 system prompt。
     *
     * @param base 基础指令（应用身份、可用工具、注入防护声明）
     * @param persona 用户设定的人格
     */
    fun compose(
        base: String,
        persona: AiPersona,
    ): String {
        val prompt = persona.prompt.trim()
        if (prompt.isEmpty()) return base
        return base + "\n\n## 说话风格与约束\n" + prompt
    }
}
