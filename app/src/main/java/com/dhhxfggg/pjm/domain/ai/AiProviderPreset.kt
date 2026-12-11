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
 * ### 「预设」与「档案」两层
 * **预设** = 模板，**档案** = 用户在模板基础上配好的一份。
 * 档案**直接拷贝**预设的值，而不是引用预设 ——
 * 引用意味着将来改预设会改掉已有档案，而用户可能已经把地址改过了。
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
    /**
     * 这个服务是否支持「文件直传」：先 `POST /files` 上传解析，再在对话里引用 `file_id`。
     *
     * 目前只有 DeepSeek 的文档明确写了这条路（PDF/Word/PPT/图片），
     * 其余 OpenAI 兼容网关是否实现不确定 —— 不确定就不要替用户打开：
     * 打开了但服务端不支持时，附件会退回「渲染成图片」，用户只会觉得慢。
     */
    val nativeFiles: Boolean = false,
    /** 上传时用的 purpose（DeepSeek 的 PDF 要 `text_recognition`） */
    val filePurpose: String = "user_data",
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
            nativeFiles = nativeFiles,
            filePurpose = filePurpose,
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
                // DeepSeek 官方文档写明：PDF/Word/PPT/图片可先上传解析、再引用 file_id；
                // PDF 用 text_recognition（只抽文字，便宜且不占图片配额）。
                nativeFiles = true,
                filePurpose = "text_recognition",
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
