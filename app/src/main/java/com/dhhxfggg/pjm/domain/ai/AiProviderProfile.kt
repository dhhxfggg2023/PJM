package com.dhhxfggg.pjm.domain.ai

import androidx.compose.runtime.Immutable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/**
 * 一个 AI 提供方档案下的**一个模型**。
 *
 * ### 为什么模型是独立条目，而不是一个字符串
 * 模型名由**厂商**维护，随时会改、会退役；
 * 而一个服务下常有多个模型，用户想用哪个是**选择**，不是配置。
 *
 * 更重要的是：**不同模型的思考能力不同**。
 * 有的模型根本没有思考这个概念（传 `reasoning_effort` 会 400），
 * 有的支持 3 档，有的支持 7 档。
 * 所以「思考强度」必须挂在**模型**上，不能挂在服务上 ——
 * 否则用户给不支持思考的模型开了思考，调用直接失败。
 *
 * @property id 模型名（就是请求体里 `model` 字段的值）
 * @property displayName 服务端给的好看名字；没有时界面显示 [id]
 * @property supportedEfforts 服务端声明支持的思考档位；空 = 没声明
 * @property reasoningEffort 用户选的思考强度；null 表示**不发送**这个参数
 * @property contextWindow 服务端声明的上下文窗口（token）；null = 没声明。
 *   只用来算「已占用上下文」的百分比 —— 没声明就不显示百分比，
 *   绝不猜一个数字：猜小了会让用户在还很宽裕时就开新会话，猜大了则相反。
 * @property supportsVision 服务端声明这个模型能读图；null = 没声明。
 *   只影响「允不允许发图」，不影响文字对话。
 *
 * ### 为什么标 @Immutable（O11）
 * 这个类直接出现在模型列表的 Composable 参数里。`supportedEfforts: List<…>`
 * 在编译器眼里不稳定（`List` 是接口，无法证明元素不可变），
 * 于是整份档案被判成 `Unstable`，模型列表每帧都要重组一遍。
 * 这里所有字段都是 `val`、且 `List` 只由本模块构造后不再修改 ——
 * 标注 @Immutable 是**如实声明**，不是关闭检查。
 */
@Immutable
data class AiModelEntry(
    val id: String,
    val displayName: String? = null,
    val supportedEfforts: List<AiReasoningEffort> = emptyList(),
    val reasoningEffort: AiReasoningEffort? = null,
    val contextWindow: Int? = null,
    val supportsVision: Boolean? = null,
) {
    /** 界面上显示的名字 */
    val label: String get() = displayName?.takeIf { it.isNotBlank() } ?: id

    /** 是否完整 —— 模型名不能为空 */
    val isComplete: Boolean get() = id.isNotBlank()
}

/**
 * 服务端返回的模型里，哪些**不能用来聊天**。
 *
 * ### 为什么需要这个判断
 * 同一个 `/models` 接口会连**非聊天模型**一起列出来：
 * 本机 Ollama 装了 `text-embedding-nomic-embed-text-v1.5`，
 * OpenAI 有 `dall-e-3` / `whisper-1` / `text-embedding-3-small`。
 *
 * 自动选模型时如果随手选了第一个，很可能选中一个**只能做嵌入**的模型 ——
 * 聊天请求会返回一个跟「模型选错了」毫不相干的报错，
 * 用户根本猜不到是自己选了个嵌入模型。
 *
 * 所以自动挑选时优先**排除**这些致用的模型。
 * 它们仍留在列表里可手动选（用户可能就是想确认一下会怎样），
 * 只是不会被**自动**选中。
 */
internal fun isChatModelId(id: String): Boolean {
    // 先排除向量模型：isChatModelId 的标记表只列了常见的非聊天模型，
    // 不包含 gte- / e5- / jina- / voyage- 这些 embedding 家族。
    // 两套判断各写一份时，自动选聊天模型会选中向量模型（请求直接失败）。
    if (isEmbeddingModelId(id)) return false
    val name = id.lowercase()
    val nonChatMarkers =
        listOf(
            "embed",
            "rerank",
            "whisper",
            "tts",
            "moderation",
            "dall-e",
            "stable-diffusion",
            "bge-",
            "clip",
        )
    return nonChatMarkers.none { name.contains(it) }
}

/**
 * 名字看起来是**向量（embedding）模型**的 id。
 *
 * ### 为什么不能只看 isChatModelId
 * isChatModelId 排除了 whisper、tts、dall-e 等所有非聊天模型，
 * 但语义检索只要 embedding；把语音模型列进「向量模型」里同样是错的。
 *
 * ### 为什么只能按名字猜
 * OpenAI 兼容的 /models 只回模型 id，不声明能力。真正能不能算向量，
 * 只有调用 /embeddings 才知道。所以这里只用于**默认过滤**，
 * 界面必须保留「显示全部模型」的出口：命名不规范的向量模型仍要选得到。
 */
internal fun isEmbeddingModelId(id: String): Boolean {
    val name = id.lowercase()
    val markers =
        listOf(
            "embed",
            "bge-",
            "gte-",
            "e5-",
            "jina-",
            "voyage-",
            "cohere-embed",
            "nomic-embed",
            "mxbai-embed",
        )
    return markers.any { name.contains(it) }
}

/**
 * 一个 AI 提供方的档案。
 *
 * ### 为什么是「档案」而不是「一个配置」
 * 只存一份配置（地址 + 模型名 + Key）时，换一个服务就要把上一个覆盖掉，
 * 而且 Key 与地址是**绑在一起**的（换地址时 Key 要不要一起换？说不清）。
 *
 * 分成档案后，每个服务（DeepSeek / 智谱 / 本机 Ollama……）各存一份，
 * 切换只是**改一个「当前用哪个」的指针**，不丢任何配置。
 * [presetId] 记录这份档案来自哪个预设模板。
 *
 * ### Key **不在**这里
 * API Key 进 [AiCredentialStore]（AndroidKeyStore 加密），**按档案 id 分开存**。
 * 这样切换服务不会串 Key，删一份档案也能精确删掉它的 Key。
 *
 * @property id 唯一标识（生成时给）
 * @property name 用户给这份档案起的名字（默认取预设名）
 * @property presetId 来自哪个预设（见 [AiProviderPreset]）；「自定义」为自定义
 * @property baseUrl 服务地址
 * @property models 该服务下已知的模型（**自动识别**得来，见 [AiModelCatalog]）
 * @property currentModelId 当前使用的模型 id
 * @property enabled 是否启用（停用的档案不参与挑选）
 *
 * ### 为什么标 @Immutable（O11）
 * 与 [AiModelEntry] 同一个理由：`models: List<AiModelEntry>` 让整份档案被判成
 * `Unstable`，而它正是模型服务列表每一行的参数。归档之后列表行在
 * 「只是别的档案变了」时能整行跳过重组。字段全是 `val`，`models` 只在
 * `copy()` 时整体替换，不存在原地修改。
 */
@Immutable
data class AiProviderProfile(
    val id: String,
    val name: String,
    val presetId: String,
    val baseUrl: String,
    val models: List<AiModelEntry> = emptyList(),
    val currentModelId: String = "",
    val enabled: Boolean = true,
    /**
     * 这个服务支持「文件直传」（先上传拿 `file_id`，再在对话里引用）。
     *
     * 默认为 false：不是所有 OpenAI 兼容网关都实现了 `/files`，
     * 而一旦打开、服务端又不支持，附件就会退回「渲染成图片」那条路（不会报错）。
     * 由预设决定（DeepSeek 打开），用户不必自己判断。
     */
    val nativeFiles: Boolean = false,
    /**
     * 上传文件时用的 `purpose`。
     *
     * DeepSeek 的 PDF 要 `text_recognition`（只抽文字，便宜、不占图片配额）；
     * 纯文本类文件用 `user_data`（不计费）。OpenAI 一律 `user_data`。
     * 值不对时服务端会 400，所以它跟着预设走，而不是让用户填。
     */
    val filePurpose: String = "user_data",
) {
    /** 当前使用的模型条目 */
    val currentModel: AiModelEntry?
        get() = models.firstOrNull { it.id == currentModelId }

    /** 当前模型名（请求体里的 `model` 值） */
    val currentModelName: String get() = currentModelId

    /** 是否有地址（能去拉模型列表） */
    val hasBaseUrl: Boolean get() = baseUrl.isNotBlank()

    /**
     * 这份档案由哪个宿主插件提供；不是插件档案时为 null。
     *
     * 插件档案用 `presetId = "plugin:<插件 id>"` 标记，没有 baseUrl / API Key ——
     * 登录、续期、模型目录都由插件自己负责。
     */
    val pluginId: String?
        get() =
            presetId
                .takeIf { it.startsWith(PLUGIN_PRESET_PREFIX) }
                ?.removePrefix(PLUGIN_PRESET_PREFIX)
                ?.takeIf { it.isNotBlank() }

    /** 是否由宿主插件提供（登录与模型目录走插件协议，而不是 OpenAI 兼容 HTTP） */
    val isPluginProfile: Boolean get() = pluginId != null

    /**
     * 是否配置完整 —— 普通档案缺地址或没选模型就不能用；
     * 插件档案没有服务地址，只要有可用模型就完整。
     */
    val isComplete: Boolean get() = (hasBaseUrl || isPluginProfile) && currentModelName.isNotBlank()

    /** 显示用的名字；用户没起名时退回预设名，再退回 id */
    val displayName: String get() = name.ifBlank { presetId.ifBlank { id } }

    companion object {
        /** 插件档案的 presetId 前缀；后接插件 id */
        const val PLUGIN_PRESET_PREFIX = "plugin:"
    }
}

/**
 * 提供方档案的 JSON 编解码。
 *
 * ### 为什么单独一个文件
 * 档案的存储格式是**实现细节** —— 界面的列表与选取逻辑都不该关心它是
 * 「一条 JSON」还是「每个档案一个 key」。抽出来之后，
 * 将来要换存储方式（比如改成 Room 表）只改这一处。
 *
 * ### 为什么手写而不用 `kotlinx.serialization` 的 `@Serializable`
 * 档案只有几个字段，而 `@Serializable` 会引入编译器插件与注解 ——
 * 为这点字段加一层插件不划算。仓库里已有的序列化用法也是手写
 * `buildJsonObject`（见 [AiToolRegistry]）。
 */
object AiProviderCodec {
    private val json = Json { ignoreUnknownKeys = true }

    /** 编码成一段 JSON 文本 */
    fun encode(profiles: List<AiProviderProfile>): String =
        buildJsonArray {
            profiles.forEach { profile ->
                add(
                    buildJsonObject {
                        put("id", JsonPrimitive(profile.id))
                        put("name", JsonPrimitive(profile.name))
                        put("presetId", JsonPrimitive(profile.presetId))
                        put("baseUrl", JsonPrimitive(profile.baseUrl))
                        put("currentModelId", JsonPrimitive(profile.currentModelId))
                        put("enabled", JsonPrimitive(profile.enabled))
                        // 只有真支持文件直传的服务才写这两个字段：
                        // 写 false/默认值会让「老档案没有这个能力」与
                        // 「明确关掉了」混在一起，升级后行为会变。
                        if (profile.nativeFiles) {
                            put("nativeFiles", JsonPrimitive(true))
                            put("filePurpose", JsonPrimitive(profile.filePurpose))
                        }
                        put(
                            "models",
                            JsonArray(
                                profile.models.map { model ->
                                    buildJsonObject {
                                        put("id", JsonPrimitive(model.id))
                                        model.displayName?.takeIf { it.isNotBlank() }?.let {
                                            put("displayName", JsonPrimitive(it))
                                        }
                                        // 支持的档位也存：它是**服务端声明的**事实，
                                        // 不缓存的话下次打开界面在拉取完成前
                                        // 会以为这个模型不支持任何档位。
                                        if (model.supportedEfforts.isNotEmpty()) {
                                            put(
                                                "supportedEfforts",
                                                JsonArray(model.supportedEfforts.map { JsonPrimitive(it.wire) }),
                                            )
                                        }
                                        // 只在真设了档位时写字段 —— 写空串会让
                                        // 「不发送」与「设了但值为空」两种状态混在一起。
                                        model.reasoningEffort?.let {
                                            put("reasoningEffort", JsonPrimitive(it.wire))
                                        }
                                        // 上下文窗口同样缓存：它是服务端声明的事实，
                                        // 不缓存的话每次重启都要重拉一次模型列表才知道占用率。
                                        model.contextWindow?.takeIf { it > 0 }?.let {
                                            put("contextWindow", JsonPrimitive(it))
                                        }
                                        // 能不能读图同理：这是能力声明，缓存下来
                                        // 才能在没有网络时仍然正确地禁掉「发图」入口。
                                        model.supportsVision?.let {
                                            put("supportsVision", JsonPrimitive(it))
                                        }
                                    }
                                },
                            ),
                        )
                    },
                )
            }
        }.toString()

    /**
     * 解码。
     *
     * ### 为什么**跳过**坏档案而不是整体失败
     * 整个列表是一条 JSON —— 有一条档案的字段坏了（手改过文件、
     * 版本升级遗留字段），如果整体抛异常，用户会**丢掉所有档案**。
     * 跳过坏的那条、保留其余的，损失最小。
     *
     * ### 为什么兼容旧的 `model` 字段
     * 档案列表是本机的配置，升级上来的用户可能只有旧格式。
     * 旧格式只有一个 `model` 字符串 —— 把它当成「只有一个模型的列表」读进来，
     * 用户升级后配置还在，不用重新填一遍。
     */
    fun decode(raw: String): List<AiProviderProfile> {
        val array =
            runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull() ?: return emptyList()
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            // 每个字段都单独兜住：字段值类型不对（手改过文件、版本升级遗留）
            // 时只丢那一个字段，不能连累整条档案。
            val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val models =
                obj["models"]
                    ?.let { it as? JsonArray }
                    ?.mapNotNull { decodeModel(it) }
                    .orEmpty()
            val currentModelId =
                obj.str("currentModelId").orEmpty().ifBlank {
                    // 旧格式：只有一个 model 字符串 → 视为「只有一个模型的列表」
                    obj.str("model").orEmpty()
                }
            AiProviderProfile(
                id = id,
                name = obj.str("name").orEmpty(),
                presetId = obj.str("presetId").orEmpty(),
                baseUrl = obj.str("baseUrl").orEmpty(),
                models = models,
                currentModelId = currentModelId,
                enabled = obj["enabled"]?.let { (it as? JsonPrimitive)?.booleanOrNull } ?: true,
                nativeFiles = obj["nativeFiles"]?.let { (it as? JsonPrimitive)?.booleanOrNull } ?: false,
                filePurpose = obj.str("filePurpose")?.takeIf { it.isNotBlank() } ?: "user_data",
            )
        }
    }

    /** 解码一个模型条目；坏的跳过 */
    private fun decodeModel(element: JsonElement): AiModelEntry? {
        // 更早的格式里 models 是字符串数组 —— 当成「只有名字」的条目读，
        // 而不是整条丢掉。丢掉等于让用户重选一遍模型。
        (element as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }?.let { return AiModelEntry(it) }
        val obj = element as? JsonObject ?: return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val efforts =
            (obj["supportedEfforts"] as? JsonArray)
                ?.mapNotNull { it.strOrNull()?.let { wire -> AiReasoningEffort.fromWire(wire) } }
                .orEmpty()
        return AiModelEntry(
            id = id,
            displayName = obj.str("displayName")?.takeIf { it.isNotBlank() },
            supportedEfforts = efforts,
            reasoningEffort = AiReasoningEffort.fromWire(obj.str("reasoningEffort")),
            contextWindow =
                (obj["contextWindow"] as? JsonPrimitive)
                    ?.content
                    ?.toIntOrNull()
                    ?.takeIf { it > 0 },
            supportsVision = (obj["supportsVision"] as? JsonPrimitive)?.booleanOrNull,
        )
    }

    /** 取一个字符串字段；值不是字符串时返回 null（而不是抛） */
    private fun JsonObject.str(key: String): String? = this[key].strOrNull()

    private fun JsonElement?.strOrNull(): String? = (this as? JsonPrimitive)?.content
}
