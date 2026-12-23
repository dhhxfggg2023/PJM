package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 一次「拉模型列表」的结果。
 *
 * ### 为什么不是「空列表 = 失败」
 * 失败与「服务端确实一个模型都没有」不能都返回空列表，界面只能笼统地说
 * 「没能识别模型，请检查地址或 Key」—— 而真正的原因常常是 **HTTP 401**，
 * 用户看到的提示里连「Key」这个词都只是「可能之一」：
 * 他刚填完 Key，不会想到是 Key 的问题。
 *
 * 把失败**分类**带回来，界面就能给出可执行的下一步：
 * 401 → 「Key 无效或未保存」；连不上 → 「地址不对或服务没启动」。
 */
sealed interface ModelFetchResult {
    /** 拉到了（可能为空列表：服务端确实没模型） */
    data class Success(
        val models: List<AiDiscoveredModel>,
    ) : ModelFetchResult

    /** 地址为空：请求根本没发出去 */
    data object BlankUrl : ModelFetchResult

    /** 服务端明确回了非 2xx；[code] 是状态码 */
    data class HttpError(
        val code: Int,
    ) : ModelFetchResult

    /** 连不上 / 超时 / 地址非法（用户手打错了，或输入法把 http:// 转成全角） */
    data class Unreachable(
        val detail: UiText?,
    ) : ModelFetchResult

    /** 通了，但响应不是能解析的模型列表 */
    data object Unparsable : ModelFetchResult
}

/**
 * 从服务端 `/models` 拉到的一个模型。
 *
 * ### 为什么不止有名字
 * OpenAI 官方接口只回 `{"id":"..."}`，但**网关类服务**（LM Studio、
 * 各种中转网关）会额外声明：
 *  - `name`：给人看的名字（`id` 常常是 `buddy/deepseek-v4.1-flash` 这种带前缀的串，
 *    直接显示给用户看很碍眼）；
 *  - `reasoning.openai_efforts`：这个模型**实际支持**的思考档位。
 *
 * 第二条含金量最高：档位是**逐模型**不同的 —— 有的只支持 `high`，
 * 有的支持七档。让用户从七档里瞎选，选错了服务端直接 400，
 * 而报错信息里根本看不出是档位问题。服务端既然声明了支持哪些，
 * 就只让用户在这几个里选。
 *
 * @property id 请求体里 `model` 字段的值
 * @property displayName 给人看的名字；服务端没给时为 null
 * @property supportedEfforts 服务端声明支持的档位；空表示「没声明」（不是「不支持」）
 * @property defaultEffort 服务端声明的默认档位
 * @property contextWindow 服务端声明的上下文窗口（token）；null = 没声明，界面就不显示占用率
 * @property supportsVision 服务端声明这个模型能读图；null = 没声明
 */
data class AiDiscoveredModel(
    val id: String,
    val displayName: String? = null,
    val supportedEfforts: List<AiReasoningEffort> = emptyList(),
    val defaultEffort: AiReasoningEffort? = null,
    val contextWindow: Int? = null,
    val supportsVision: Boolean? = null,
) {
    /** 转成档案里的模型条目 */
    fun toEntry(): AiModelEntry =
        AiModelEntry(
            id = id,
            displayName = displayName,
            supportedEfforts = supportedEfforts,
            contextWindow = contextWindow,
            supportsVision = supportsVision,
        )
}

/**
 * 拉取服务端的模型列表。
 *
 * ### 为什么需要它
 * 模型名由**厂商**维护，随时会改、会退役，手填的名字迟早失效。
 * 让用户手填模型名，等于让他去查厂商文档，而且下次厂商改名又要重填。
 *
 * OpenAI 兼容协议都有 `GET {base_url}/models`。
 * 拉一次，用户从列表里选 —— 既不会写错，也不会过时。
 *
 * ### 拉不到怎么办
 * **降级成手填**，不报错。
 * 理由：模型列表是**便利功能**，不是功能本身 ——
 * 有些服务不实现 `/models`，有些自建网关只认 `/chat/completions`。
 * 为了一个便利功能让整页不可用，是本末倒置。
 */
@Singleton
class AiModelCatalog
    @Inject
    constructor() {
        private val client =
            OkHttpClient
                .Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build()

        /**
         * 拉取模型列表。
         *
         * @param baseUrl 服务地址
         * @param apiKey API Key；为空则不发 Authorization 头（本机 Ollama 场景）
         * @return 分类结果；**不抛异常** —— 调用方据此给出可执行的提示
         */
        suspend fun fetch(
            baseUrl: String,
            apiKey: String? = null,
        ): ModelFetchResult =
            withContext(Dispatchers.IO) {
                if (baseUrl.isBlank()) return@withContext ModelFetchResult.BlankUrl
                // 整段（**包括建请求**）都包在 runCatching 里：
                // `Request.Builder().url(...)` 遇到非法地址（用户手打错了、
                // 或输入法把 http:// 转成了全角字符）会**直接抛**，
                // 而它是普通异常，在协程里抛出就一路冒到 Main 变成崩溃。
                // 拉取模型列表是便利功能，输错地址不该把 App 弄挂。
                runCatching {
                    val request =
                        Request
                            .Builder()
                            .url(baseUrl.trimEnd('/') + "/models")
                            .apply {
                                if (!apiKey.isNullOrBlank()) {
                                    header("Authorization", "Bearer " + apiKey)
                                }
                            }.get()
                            .build()
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            PjmLogger.w(TAG, "拉取模型列表失败：HTTP ${response.code}")
                            return@use ModelFetchResult.HttpError(response.code)
                        }
                        val body = response.body?.string().orEmpty()
                        val models = parseModels(body)
                        // 「解析成功但没有模型」要和「解析失败」分开：
                        // 前者是服务端的真实回答（这个服务确实没有可列出的模型），
                        // 后者是响应形状不对。混在一起会让「空列表」永远说不清原因。
                        if (models.isEmpty() && !looksLikeModelList(body)) {
                            ModelFetchResult.Unparsable
                        } else {
                            ModelFetchResult.Success(models)
                        }
                    }
                }.getOrElse {
                    PjmLogger.w(TAG, "拉取模型列表失败（地址或网络不可用）", it)
                    ModelFetchResult.Unreachable(it.message?.let(UiText::DynamicString))
                }
            }

        /**
         * 响应体是否**确实**是一个模型列表（哪怕里面一个模型都没有）。
         *
         * 判据是「有 `data` 或 `models` 字段」而不是「解析结果非空」：
         * `{"data":[]}` 与 `{"models":[]}` 都是合法的「没有模型」，
         * 而 `<html>502</html>`、`{"error":...}` 不是。后者不该被当成「服务端没模型」。
         */
        internal fun looksLikeModelList(body: String): Boolean =
            runCatching {
                val root = Json.parseToJsonElement(body).jsonObject
                root.containsKey("data") || root.containsKey("models")
            }.getOrDefault(false)

        /**
         * 解析 OpenAI 兼容的模型列表响应。
         *
         * 兼容三种形状：
         *  - `{"data":[{"id":"gpt-4o"}]}` —— OpenAI 标准；
         *  - `{"data":[{"id":"...","name":"...","reasoning":{"openai_efforts":[...]}}]}` —— 网关的富元数据；
         *  - `{"models":["a","b"]}` —— 一些自建网关的形状。
         *
         * 单条解析失败只丢那一条：网关多返回一个我们没见过的字段
         * 就拉不到任何模型，是把便利功能做成了故障点。
         */
        internal fun parseModels(body: String): List<AiDiscoveredModel> =
            runCatching {
                val root = Json.parseToJsonElement(body).jsonObject
                val data = root["data"] as? JsonArray
                if (data != null) {
                    data.mapNotNull { parseEntry(it) }
                } else {
                    (root["models"] as? JsonArray)
                        ?.mapNotNull { element -> element.stringOrNull()?.takeIf { it.isNotBlank() } }
                        ?.map { AiDiscoveredModel(it) }
                        .orEmpty()
                }
            }.getOrElse {
                PjmLogger.w(TAG, "解析模型列表失败", it)
                emptyList()
            }

        /** 解析 `data` 数组里的一项 */
        private fun parseEntry(element: JsonElement): AiDiscoveredModel? {
            // 有些网关的 data 直接是字符串数组
            element.stringOrNull()?.takeIf { it.isNotBlank() }?.let { return AiDiscoveredModel(it) }
            val obj = element as? JsonObject ?: return null
            val id = obj["id"]?.stringOrNull()?.takeIf { it.isNotBlank() } ?: return null
            val reasoning = obj["reasoning"] as? JsonObject
            val efforts =
                (reasoning?.get("openai_efforts") as? JsonArray)
                    ?.mapNotNull { AiReasoningEffort.fromWire(it.stringOrNull()) }
                    .orEmpty()
                    .distinct()
            return AiDiscoveredModel(
                id = id,
                displayName = obj["name"]?.stringOrNull()?.takeIf { it.isNotBlank() },
                supportedEfforts = efforts,
                defaultEffort = AiReasoningEffort.fromWire(reasoning?.get("default")?.stringOrNull()),
                // 上下文窗口是**可选的**富元数据：OpenAI 官方 /models 不返回它，
                // 只有网关类服务会声明。拿不到就留 null，界面据此不显示占用率 ——
                // 猜一个数字（比如一律当 8k / 128k）会在长上下文模型上严重误导。
                contextWindow = obj["context_window"]?.intOrNull()?.takeIf { it > 0 },
                // 输入模态：网关用 `input: ["text","image"]` 声明。
                // 这是「这个模型能不能看图」的**服务端事实**，界面据此决定
                // 要不要允许发图 —— 发一张给纯文本模型只会 400。
                supportsVision = parseSupportsVision(obj),
            )
        }

        /**
         * 解析「能不能读图」。
         *
         * 三种形状都要认：
         *  - `{"input": ["text","image"]}` —— 网关常见；
         *  - `{"architecture": {"input_modalities": ["text","image"]}}` —— Ollama 风格；
         *  - 都没声明 → null（**不知道**，界面按「允许尝试」处理而不是直接禁掉）。
         */
        private fun parseSupportsVision(obj: JsonObject): Boolean? {
            val direct =
                (obj["input"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.content?.lowercase() }
            if (direct != null) return "image" in direct
            val arch =
                ((obj["architecture"] as? JsonObject)?.get("input_modalities") as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.content?.lowercase() }
            if (arch != null) return "image" in arch
            return null
        }

        companion object {
            private const val TAG = "AiModelCatalog"
        }
    }

/** 取字符串值；不是字符串时返回 null（而不是抛） */
private fun JsonElement.stringOrNull(): String? = (this as? JsonPrimitive)?.content

/** 取整数值；不是整数时返回 null（而不是抛） */
private fun JsonElement.intOrNull(): Int? = (this as? JsonPrimitive)?.content?.toIntOrNull()
