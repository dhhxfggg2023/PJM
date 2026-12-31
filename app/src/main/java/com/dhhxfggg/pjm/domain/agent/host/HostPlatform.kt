package com.dhhxfggg.pjm.domain.agent.host

import com.dhhxfggg.pjm.domain.agent.AiWorkspace
import com.dhhxfggg.pjm.domain.ai.OutboundLeakDetector

/**
 * 宿主能力总线（`pjm.*`）的平台适配接口。
 *
 * 总线本身只做权限校验、参数解析、句柄与额度控制、出站防泄露；
 * 真正的查库/入库/解压/解析全部委托给既有实现（FileRepository、CabinetManager、
 * ArchiveBrowser、BookLoader、KnowledgeStore…），是薄适配层，不重抄业务逻辑。
 * 纯 JVM 单测用内存实现替换本接口，生产用 [com.dhhxfggg.pjm.di.AndroidHostPlatform]。
 */

data class NetFetchOutcome(
    val ok: Boolean,
    val status: Int = 0,
    val bytes: ByteArray? = null,
    val contentType: String? = null,
    val finalUrl: String? = null,
    val error: String? = null,
)

interface HostPlatform {
    /** `pjm.cabinet.query`：强制分页（limit 上限由总线控制）。 */
    suspend fun query(params: CabinetQueryParams): CabinetPage

    suspend fun findByPath(path: String): CabinetItem?

    /** 读取资源柜内文件内容（最多 [maxBytes] 字节）。 */
    suspend fun readContent(
        path: String,
        maxBytes: Long,
    ): CabinetContent?

    /** 把一段字节入库；[name] 已由总线消毒过。 */
    suspend fun importBytes(
        name: String,
        bytes: ByteArray,
        category: String?,
        tags: List<String>,
        skipIfDuplicate: Boolean,
    ): ImportOutcome

    suspend fun rename(
        path: String,
        newName: String,
    ): OrganizeOutcome

    suspend fun moveCategory(
        paths: List<String>,
        category: String,
    ): OrganizeOutcome

    suspend fun setTags(
        paths: List<String>,
        add: List<String>,
        remove: List<String>,
    ): OrganizeOutcome

    suspend fun trash(paths: List<String>): OrganizeOutcome

    /** 列出资源柜内压缩包条目。 */
    suspend fun archiveList(path: String): ArchiveListingOutcome

    /** 解压资源柜内压缩包到资源柜；[entries] 为空表示全部。 */
    suspend fun archiveExtract(
        path: String,
        entries: List<String>,
    ): OrganizeOutcome

    /** 资源柜文件转成工作区可用的本地文件（只读）。 */
    suspend fun resolveCabinetFile(path: String): java.io.File?

    /** 文档正文抽取（生产走 BookLoader）；返回文本即可。 */
    suspend fun extractDocText(
        file: java.io.File,
        maxChars: Int,
    ): DocOutcome

    suspend fun kbAddDoc(
        title: String,
        content: String,
        source: String,
    ): KbOutcome

    suspend fun mediaInfo(path: String): Map<String, String>

    /** 转码图片并返回新字节（生产走 BitmapFactory/ImageBytes，纯逻辑测试可替身）。 */
    suspend fun convertImage(
        path: String,
        maxWidth: Int,
        format: String,
        quality: Int,
    ): ByteArray?

    fun workspaceFor(pluginId: String): AiWorkspace

    fun kvFor(pluginId: String): HostKvStore
}

/** `importUrl` / `importBatch` / `http.requestToHandle` 共用的网络出口签名。 */
internal typealias HostNetFetch = suspend (url: String, method: String, headers: Map<String, String>, body: String?, timeoutMs: Long) -> NetFetchOutcome

/**
 * 没有平台适配器时的占位实现（例如设备测试里直接构造 `SandboxPluginRunner()`）：
 * `pjm.utils.*` / `pjm.html.*` 这些纯工具照常可用，任何需要资源柜/工作区/KV 的调用
 * 都明确返回「当前运行没有宿主平台适配器」，而不是悄悄假装成功。
 */
internal object UnavailableHostPlatform : HostPlatform {
    private fun denied(): Nothing = throw HostCallException("当前运行没有宿主平台适配器")

    override suspend fun query(params: CabinetQueryParams): CabinetPage = denied()

    override suspend fun findByPath(path: String): CabinetItem? = denied()

    override suspend fun readContent(
        path: String,
        maxBytes: Long,
    ): CabinetContent? = denied()

    override suspend fun importBytes(
        name: String,
        bytes: ByteArray,
        category: String?,
        tags: List<String>,
        skipIfDuplicate: Boolean,
    ): ImportOutcome = denied()

    override suspend fun rename(
        path: String,
        newName: String,
    ): OrganizeOutcome = denied()

    override suspend fun moveCategory(
        paths: List<String>,
        category: String,
    ): OrganizeOutcome = denied()

    override suspend fun setTags(
        paths: List<String>,
        add: List<String>,
        remove: List<String>,
    ): OrganizeOutcome = denied()

    override suspend fun trash(paths: List<String>): OrganizeOutcome = denied()

    override suspend fun archiveList(path: String): ArchiveListingOutcome = denied()

    override suspend fun archiveExtract(
        path: String,
        entries: List<String>,
    ): OrganizeOutcome = denied()

    override suspend fun resolveCabinetFile(path: String): java.io.File? = denied()

    override suspend fun extractDocText(
        file: java.io.File,
        maxChars: Int,
    ): DocOutcome = denied()

    override suspend fun kbAddDoc(
        title: String,
        content: String,
        source: String,
    ): KbOutcome = denied()

    override suspend fun mediaInfo(path: String): Map<String, String> = denied()

    override suspend fun convertImage(
        path: String,
        maxWidth: Int,
        format: String,
        quality: Int,
    ): ByteArray? = denied()

    override fun workspaceFor(pluginId: String): AiWorkspace = denied()

    override fun kvFor(pluginId: String): HostKvStore = denied()
}

/** 为每个插件创建私有 KV 存储（`sandbox_plugin_kv_<id>`）；生产实现是 SharedPreferences。 */
interface HostKvFactory {
    fun forPlugin(pluginId: String): HostKvStore
}

/** 单插件私有 KV 存储；生产实现限制总额 1MB。 */
interface HostKvStore {
    fun get(key: String): String?

    fun set(
        key: String,
        value: String,
    ): Boolean

    fun remove(key: String)

    companion object {
        const val MAX_KEY_CHARS: Int = 128
        const val MAX_VALUE_BYTES: Int = 256 * 1024
        const val MAX_TOTAL_BYTES: Int = 1024 * 1024
    }
}

/**
 * 一次任务内的 tainted 集合：`pjm.cabinet.read_content` 读到的正文摘要记在这里，
 * 随后任何出站（`http.request` / `cabinet.importUrl` / `importBatch`）都先过一遍比对。
 * 比对规则与既有出站审查共用 [OutboundLeakDetector]，不另写一套。
 */
internal class TaintSet {
    private val protectedTexts = LinkedHashSet<String>()

    val size: Int get() = protectedTexts.size

    fun record(text: String) {
        recordNormalized(listOf(text))
    }

    /**
     * 按原始文本记受保护摘要：逐行归一化后长度达到
     * [OutboundLeakDetector.SHORT_LINE_MIN] 的行都进集合，长行按窗口、短行按整段命中。
     */
    fun recordNormalized(texts: List<String>) {
        for (raw in texts) {
            for (line in raw.lines()) {
                val normalized = OutboundLeakDetector.normalize(line)
                if (normalized.length >= OutboundLeakDetector.SHORT_LINE_MIN) protectedTexts.add(normalized)
            }
        }
    }

    fun hasAny(): Boolean = protectedTexts.isNotEmpty()

    /** 与既有出站审查共用 [OutboundLeakDetector.containsProtected]，不另写一套比对规则。 */
    fun leaks(outbound: String): Boolean = protectedTexts.isNotEmpty() && OutboundLeakDetector.containsProtected(outbound, protectedTexts.toList())

    fun clear() = protectedTexts.clear()
}
