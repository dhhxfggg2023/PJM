package com.dhhxfggg.pjm.domain.ai

/**
 * 提供方预设：一键导入的模板。
 *
 * ### 为什么要预设
 * 用户第一次用 AI 时，面对的是「服务地址」这种**只有厂商文档里才有的信息**。
 * 让他自己去查文档再手填，容易错（漏了 `/v4`、多了 `/v1`、地址带不带尾斜杠）。
 *
 * 预设把「地址 + 常用模型名 + 去哪拿 Key」打包成一个选项，
 * 点一下就填好，只剩填 Key 这一步。
 *
 * 借鉴 AstrBot 的 `ProviderMetaData.default_config_tmpl` ——
 * 那边给每个适配器一份默认配置模板，WebUI 据此渲染表单。
 *
 * ### 「来源」与「实例」两层
 * AstrBot 把 provider 分成**来源**（适配器模板）与**实例**（用户配好的一份）。
 * 本项目的预设 = 来源，档案 = 实例。
 *
 * 差别：AstrBot 的实例可以**引用**任意来源；本项目的档案**直接拷贝**预设的值 ——
 * 因为「引用」意味着将来改预设会改掉已有档案，而用户可能已经把地址改过了。
 * 拷贝一份更符合直觉，也少一层间接。
 */
data class AiProviderPreset(
    /** 预设 id（稳定标识，落库用） */
    val id: String,
    /** 显示名 */
    val name: String,
    /** 服务地址 */
    val baseUrl: String,
    /** 建议的模型名（**不是**保证可用 —— 服务商随时会改） */
    val suggestedModel: String,
    /** 是否需要 API Key */
    val requiresApiKey: Boolean = true,
    /** 去哪拿 Key —— 界面做成可点的链接 */
    val apiKeyUrl: String? = null,
    /** 备注（显示在预设下面） */
    val note: String? = null,
) {
    /** 用这个预设新建一份档案 */
    fun toProfile(id: String): AiProviderProfile =
        AiProviderProfile(
            id = id,
            name = name,
            // presetId 记的是**预设**的 id —— 档案 id 是另一回事（UUID）。
            // 写成档案 id 的话，界面就找不到预设了：「要不要 Key」「去哪拿 Key」
            // 全都问不出来。
            presetId = this.id,
            baseUrl = baseUrl,
            models = listOfNotNull(suggestedModel.ifBlank { null }).map { AiModelEntry(it) },
            currentModelId = suggestedModel,
            enabled = true,
        )
}

/**
 * 预设清单。
 *
 * ### 地址与模型名的来源
 * 都是**官方文档**上的值（2026-12 核对）：
 *  - DeepSeek：`https://api.deepseek.com`，模型 `deepseek-flash` / `deepseek-v4-pro`
 *    （注意：老的 `deepseek-chat` 已退役，官方建议用 `deepseek-flash`）；
 *    官方有 `GET /models`，可拉取当前可用的模型名。
 *  - 智谱：`https://open.bigmodel.cn/api/paas/v4`，模型 `glm-5.4`；
 *  - 月之暗面：`https://api.moonshot.cn/v1`，模型 `kimi-k2-turbo-preview`；
 *  - OpenAI：`https://api.openai.com/v1`，模型 `gpt-4o-mini`；
 *  - Ollama：`http://127.0.0.1:11434/v1`，**有** `/v1/models`（可拉本机已装的模型）。
 *
 * ### 为什么**模型名只是「建议」**
 * 服务商随时会下线/改名模型名（DeepSeek 就刚换过一轮）。
 * 所以预设里的模型名是**默认值**，不是承诺 ——
 * 新建档案后会**立刻自动识别**真实列表并自动选中（见 [AiModelCatalog]），
 * 用户基本不用关心这里写的默认值是什么。
 *
 * ### 为什么地址**不自动补** `/v1` 或 `/v4`
 * 每家的路径规则不同（DeepSeek 压根不要 `/v1`，智谱要 `/v4`）。
 * 自动补必然错一半 —— 所以预设里写**完整正确**的地址，一字不改。
 */
object AiProviderPresets {
    /** 全部预设 */
    val all: List<AiProviderPreset> =
        listOf(
            AiProviderPreset(
                id = "deepseek",
                name = "DeepSeek",
                baseUrl = "https://api.deepseek.com",
                suggestedModel = "deepseek-flash",
                apiKeyUrl = "https://platform.deepseek.com/api_keys",
                note = "国产模型，价格低",
            ),
            AiProviderPreset(
                id = "zhipu",
                name = "智谱 GLM",
                baseUrl = "https://open.bigmodel.cn/api/paas/v4",
                suggestedModel = "glm-5.4",
                apiKeyUrl = "https://bigmodel.cn/usercenter/proj-mgmt/apikeys",
                note = "国产模型，支持深度思考",
            ),
            AiProviderPreset(
                id = "moonshot",
                name = "月之暗面 Kimi",
                baseUrl = "https://api.moonshot.cn/v1",
                suggestedModel = "kimi-k2-turbo-preview",
                apiKeyUrl = "https://platform.moonshot.cn/console/api-keys",
                note = "长上下文见长",
            ),
            AiProviderPreset(
                id = "openai",
                name = "OpenAI",
                baseUrl = "https://api.openai.com/v1",
                suggestedModel = "gpt-4o-mini",
                apiKeyUrl = "https://platform.openai.com/api-keys",
                note = "需网络可达",
            ),
            AiProviderPreset(
                id = "ollama",
                name = "本机 Ollama",
                baseUrl = "http://127.0.0.1:11434/v1",
                suggestedModel = "qwen3",
                requiresApiKey = false,
                note = "不联网、不需要 Key，端口按实际安装改",
            ),
            AiProviderPreset(
                id = "lmstudio",
                name = "本机 LM Studio",
                baseUrl = "http://127.0.0.1:1234/v1",
                suggestedModel = "",
                requiresApiKey = false,
                note = "LM Studio 默认端口 1234，不需要 Key",
            ),
            AiProviderPreset(
                id = "custom",
                name = "自定义",
                baseUrl = "",
                suggestedModel = "",
                requiresApiKey = false,
                note = "任何 OpenAI 兼容接口",
            ),
        )

    /** 按 id 找预设 */
    fun byId(id: String): AiProviderPreset? = all.firstOrNull { it.id == id }
}
