package com.dhhxfggg.pjm.domain.agent.host

import com.dhhxfggg.pjm.domain.sandbox.PluginPermission
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 宿主能力总线的方法名常量与权限映射（单一事实来源）。
 *
 * 路由、权限校验都在 Kotlin；native 只转发 `pjm.__call(method, argsJson)`。
 * 没列进 [PERMISSIONS] 的方法一律拒绝（默认关闭）。
 */
internal object HostMethods {
    const val UTILS_URL_RESOLVE = "utils.urlResolve"
    const val UTILS_BASE64_ENCODE = "utils.base64Encode"
    const val UTILS_BASE64_DECODE = "utils.base64Decode"
    const val UTILS_HASH = "utils.hash"
    const val HTML_TEXT = "html.text"
    const val HTML_SELECT = "html.select"
    const val HTML_SELECT_BY_REF = "html.selectByRef"
    const val KV_GET = "kv.get"
    const val KV_SET = "kv.set"
    const val KV_REMOVE = "kv.remove"
    const val CABINET_QUERY = "cabinet.query"
    const val CABINET_IMPORT_URL = "cabinet.importUrl"
    const val CABINET_IMPORT_BATCH = "cabinet.importBatch"
    const val CABINET_IMPORT_FROM_HANDLE = "cabinet.importFromHandle"
    const val CABINET_RENAME = "cabinet.rename"
    const val CABINET_MOVE_CATEGORY = "cabinet.moveCategory"
    const val CABINET_SET_TAGS = "cabinet.setTags"
    const val CABINET_TRASH = "cabinet.trash"
    const val CABINET_READ_CONTENT = "cabinet.read_content"
    const val HTTP_REQUEST_TO_HANDLE = "http.requestToHandle"
    const val WORKSPACE_LIST = "workspace.list"
    const val WORKSPACE_READ_TEXT = "workspace.readText"
    const val WORKSPACE_WRITE_TEXT = "workspace.writeText"
    const val WORKSPACE_DELETE = "workspace.delete"
    const val WORKSPACE_EXPORT_FROM_CABINET = "workspace.exportFromCabinet"
    const val WORKSPACE_IMPORT_TO_CABINET = "workspace.importToCabinet"
    const val ARCHIVE_LIST = "archive.list"
    const val ARCHIVE_EXTRACT = "archive.extract"
    const val MEDIA_INFO = "media.info"
    const val MEDIA_CONVERT_IMAGE = "media.convertImage"
    const val DOC_EXTRACT_TEXT = "doc.extractText"
    const val KB_ADD_DOC = "kb.addDoc"
    const val UI_EMIT_FILE = "ui.emitFile"
    const val UI_PROGRESS = "ui.progress"

    /** 方法 → 必需权限集合；空集合表示纯工具无需权限 */
    val PERMISSIONS: Map<String, Set<String>> =
        mapOf(
            UTILS_URL_RESOLVE to emptySet(),
            UTILS_BASE64_ENCODE to emptySet(),
            UTILS_BASE64_DECODE to emptySet(),
            UTILS_HASH to emptySet(),
            HTML_TEXT to emptySet(),
            HTML_SELECT to emptySet(),
            HTML_SELECT_BY_REF to emptySet(),
            KV_GET to setOf(PluginPermission.STORAGE_KV),
            KV_SET to setOf(PluginPermission.STORAGE_KV),
            KV_REMOVE to setOf(PluginPermission.STORAGE_KV),
            CABINET_QUERY to setOf(PluginPermission.CABINET_READ_META),
            CABINET_READ_CONTENT to setOf(PluginPermission.CABINET_READ_CONTENT),
            HTTP_REQUEST_TO_HANDLE to setOf(PluginPermission.NET_HTTP),
            CABINET_IMPORT_URL to setOf(PluginPermission.NET_HTTP, PluginPermission.CABINET_WRITE),
            CABINET_IMPORT_BATCH to setOf(PluginPermission.NET_HTTP, PluginPermission.CABINET_WRITE),
            CABINET_IMPORT_FROM_HANDLE to setOf(PluginPermission.CABINET_WRITE),
            CABINET_RENAME to setOf(PluginPermission.CABINET_WRITE),
            CABINET_MOVE_CATEGORY to setOf(PluginPermission.CABINET_WRITE),
            CABINET_SET_TAGS to setOf(PluginPermission.CABINET_WRITE),
            CABINET_TRASH to setOf(PluginPermission.CABINET_DELETE),
            WORKSPACE_LIST to setOf(PluginPermission.WORKSPACE_RW),
            WORKSPACE_READ_TEXT to setOf(PluginPermission.WORKSPACE_RW),
            WORKSPACE_WRITE_TEXT to setOf(PluginPermission.WORKSPACE_RW),
            WORKSPACE_DELETE to setOf(PluginPermission.WORKSPACE_RW),
            WORKSPACE_EXPORT_FROM_CABINET to setOf(PluginPermission.WORKSPACE_RW, PluginPermission.CABINET_READ_CONTENT),
            WORKSPACE_IMPORT_TO_CABINET to setOf(PluginPermission.WORKSPACE_RW, PluginPermission.CABINET_WRITE),
            ARCHIVE_LIST to setOf(PluginPermission.ARCHIVE_RW),
            ARCHIVE_EXTRACT to setOf(PluginPermission.ARCHIVE_RW, PluginPermission.CABINET_WRITE),
            MEDIA_INFO to setOf(PluginPermission.MEDIA_PROCESS),
            MEDIA_CONVERT_IMAGE to setOf(PluginPermission.MEDIA_PROCESS, PluginPermission.CABINET_WRITE),
            DOC_EXTRACT_TEXT to setOf(PluginPermission.CABINET_READ_CONTENT),
            KB_ADD_DOC to setOf(PluginPermission.KB_WRITE),
            UI_EMIT_FILE to setOf(PluginPermission.UI_EMIT),
            UI_PROGRESS to setOf(PluginPermission.UI_EMIT),
        )

    fun permissionOf(method: String): Set<String>? = PERMISSIONS[method]
}

/**
 * `pjm.cabinet.query` 参数：强制分页，单页上限 [MAX_PAGE]。
 */
data class CabinetQueryParams(
    val category: String = "",
    val nameContains: String = "",
    val ext: String = "",
    val minSize: Long = 0L,
    val maxSize: Long = Long.MAX_VALUE,
    val limit: Int = DEFAULT_PAGE,
    val cursor: Long = 0L,
) {
    companion object {
        const val MAX_PAGE: Int = 200
        const val DEFAULT_PAGE: Int = 50

        fun parse(args: JsonObject): CabinetQueryParams {
            fun str(key: String): String =
                (args[key] as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                    .orEmpty()
                    .trim()

            fun long(key: String): Long? = (args[key] as? JsonPrimitive)?.longOrNull
            val limit = (long("limit")?.toInt() ?: DEFAULT_PAGE).coerceIn(1, MAX_PAGE)
            val cursor = (long("cursor") ?: 0L).coerceAtLeast(0L)
            val minSize = (long("minSize") ?: 0L).coerceAtLeast(0L)
            val maxSize = long("maxSize") ?: Long.MAX_VALUE
            return CabinetQueryParams(
                category = str("category"),
                nameContains = str("nameContains"),
                ext = str("ext").trimStart('.').lowercase(),
                minSize = minSize,
                maxSize = maxSize,
                limit = limit,
                cursor = cursor,
            )
        }
    }
}

data class CabinetItem(
    val path: String,
    val name: String,
    val category: String,
    val size: Long,
    val ext: String,
    val lastModified: Long,
) {
    /** 扩展名/大小/名称包含三项过滤；生产与内存实现共用同一份判定。 */
    fun matches(params: CabinetQueryParams): Boolean {
        if (params.ext.isNotEmpty() && ext.trimStart('.').lowercase() != params.ext) return false
        if (size < params.minSize || size > params.maxSize) return false
        if (params.nameContains.isNotEmpty() && !name.contains(params.nameContains, ignoreCase = true)) return false
        return true
    }
}

data class CabinetPage(
    val items: List<CabinetItem>,
    val total: Int,
    val nextCursor: String?,
)

/**
 * 对已按 cursor 升序排列的条目做过滤 + 分页。key 是条目在源数据中的游标值（生产为 id）。
 * 返回本页条目与下一页游标；下一页游标是本页最后一条的 id；没有更多时为 null。
 */
internal fun pageOfCabinetItems(
    ordered: List<Pair<Long, CabinetItem>>,
    params: CabinetQueryParams,
): CabinetPage {
    val remaining = ordered.filter { it.first > params.cursor && it.second.matches(params) }
    val page = remaining.take(params.limit)
    val nextCursor = if (remaining.size > page.size) page.lastOrNull()?.first?.toString() else null
    return CabinetPage(items = page.map { it.second }, total = remaining.size, nextCursor = nextCursor)
}

data class CabinetContent(
    val name: String,
    val bytes: ByteArray,
)

data class ImportOutcome(
    val ok: Boolean,
    val path: String? = null,
    val name: String? = null,
    val category: String? = null,
    val size: Long = 0L,
    val duplicate: Boolean = false,
    val error: String? = null,
)

data class OrganizeOutcome(
    val ok: Boolean,
    val affected: Int,
    val batchId: String? = null,
    val error: String? = null,
)

data class ArchiveListingOutcome(
    val ok: Boolean,
    val entries: List<String> = emptyList(),
    val encrypted: Boolean = false,
    val error: String? = null,
)

data class DocOutcome(
    val ok: Boolean,
    val title: String? = null,
    val text: String = "",
    val truncated: Boolean = false,
    val error: String? = null,
)

data class KbOutcome(
    val ok: Boolean,
    val id: String? = null,
    val error: String? = null,
)

internal fun JsonObject.stringArg(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** 接受 JSON 数字或数字字符串的参数（`pjm.*` 门面会把 JS number 直接透传过来）。 */
internal fun JsonObject.longArg(key: String): Long? = (this[key] as? JsonPrimitive)?.content?.trim()?.toLongOrNull()

internal fun JsonObject.intArg(key: String): Int? = (this[key] as? JsonPrimitive)?.content?.trim()?.toIntOrNull()

internal fun JsonObject.stringListArg(key: String): List<String> =
    (this[key] as? JsonArray)
        ?.mapNotNull { item -> (item as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() }
        ?.filter { it.isNotEmpty() }
        .orEmpty()
