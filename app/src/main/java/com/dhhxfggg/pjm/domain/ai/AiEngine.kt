package com.dhhxfggg.pjm.domain.ai

/**
 * AI 能力探测：哪些任务本机可以做。
 *
 * 抽象出来而不是直接依赖某个厂商 SDK，是为了让「厂商模型换了」只影响注册表，
 * 不影响任何调用方。
 */
enum class AiTask {
    /** 为文件起一个可读的名字（替代 UUID / 哈希这类机器名） */
    SUGGEST_NAME,

    /** 摘要：长文、章节、笔记 */
    SUMMARIZE,

    /** 改写：润色、纠错、换语气 */
    REWRITE,

    /** 图片描述：给无标题的图片生成可读描述 */
    DESCRIBE_IMAGE,

    /** 翻译 */
    TRANSLATE,

    /** 自由问答 */
    QA,
}

/**
 * 一次 AI 调用请求。
 *
 * 输入用不可变数据类承载，不引用任何 UI 或领域实体：
 * 调用方负责把领域对象（文件、章节）转成请求，提供方只认得请求。
 *
 * @property task 任务类型
 * @property prompt 指令文本
 * @property inputText 文本输入（正文、章节内容）
 * @property inputImage 图片输入的原始字节
 * @property inputMimeType 图片输入的 MIME 类型
 * @property maxOutputChars 输出长度上限，防止一次调用产出超长文本占满内存
 */
data class AiRequest(
    val task: AiTask,
    val prompt: String,
    val inputText: String? = null,
    val inputImage: ByteArray? = null,
    val inputMimeType: String? = null,
    val maxOutputChars: Int = 4096,
) {
    // data class 的 equals/hashCode 对 ByteArray 按引用比较，
    // 会让「内容相同的两张图」判为不等。显式按内容比较。
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AiRequest) return false
        return task == other.task &&
            prompt == other.prompt &&
            inputText == other.inputText &&
            inputMimeType == other.inputMimeType &&
            maxOutputChars == other.maxOutputChars &&
            (inputImage?.contentEquals(other.inputImage) ?: (other.inputImage == null))
    }

    override fun hashCode(): Int {
        var result = task.hashCode()
        result = 31 * result + prompt.hashCode()
        result = 31 * result + (inputText?.hashCode() ?: 0)
        result = 31 * result + (inputMimeType?.hashCode() ?: 0)
        result = 31 * result + maxOutputChars
        result = 31 * result + (inputImage?.contentHashCode() ?: 0)
        return result
    }
}

/**
 * 一次 AI 调用的结果。
 *
 * 三种结局必须分开：**不可用**不是**失败**。
 * 前者表示「这台设备/这个版本没有 AI」，后者表示「有 AI 但这次没成」——
 * 界面上的处理完全不同（前者隐藏入口，后者提示重试）。
 */
sealed class AiResult {
    /** 成功 */
    data class Success(
        val text: String,
        val providerId: String? = null,
    ) : AiResult()

    /** 没有可用的提供方：调用方应当隐藏 AI 相关入口，而不是报错 */
    data class Unavailable(
        val reason: String,
    ) : AiResult()

    /** 有提供方但这次没成（网络、超时、内容审核等） */
    data class Failed(
        val message: String,
        val cause: Throwable? = null,
    ) : AiResult()
}

/**
 * AI 调用入口。
 *
 * 这是应用内**唯一**允许调用 AI 的地方。界面与领域层只依赖本接口，
 * 不直接依赖任何厂商 SDK：将来接入端侧模型（Android 原生 AI）或远端服务，
 * 都只新增一个 [AiProvider] 实现并注册，调用方一行不改。
 *
 * 实现必须是**可用性安全**的：设备不支持、没有模型、没装 Play 服务时，
 * 一律返回 [AiResult.Unavailable] 或 [AiCapabilities] 的不可用状态，
 * 绝不抛异常打断业务流程。
 */
interface AiEngine {
    /**
     * 当前能力快照。
     *
     * 实现可以缓存结果，但必须在提供方注册/失效时能刷新，
     * 否则「注册了提供方却仍然显示不可用」会成为难以排查的问题。
     */
    suspend fun capabilities(): AiCapabilities

    /**
     * 执行一次调用。
     *
     * 永不抛异常：所有失败都以 [AiResult.Failed] 返回。
     */
    suspend fun generate(request: AiRequest): AiResult
}
