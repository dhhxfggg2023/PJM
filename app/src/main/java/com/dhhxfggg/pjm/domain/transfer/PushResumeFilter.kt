package com.dhhxfggg.pjm.domain.transfer

import com.dhhxfggg.pjm.data.model.FileEntity
import java.io.Reader
import java.net.URLEncoder
import java.util.Date

/**
 * 续传计划：发送前先向电脑端查询「本次候选范围」内已有的文件键（category|uuid），只把未传过的放进本批。
 *
 * 内存安全（S37）：电脑上的文件以后可能比手机多得多，绝不再把电脑全量账本 7 万~几十万条一次性
 * `readText()` 拉进手机建 JSONArray。现在按本次候选键做流式交集（缓冲读 Reader，只把「既在候选集里、
 * 又出现在电脑响应里」的少量键放进结果集）；且优先按目录/范围查询 `/api/pc/pushed?cat=...&date=...`，
 * 不让电脑为每次预筛扫描全盘几万次 stat。旧电脑端无该查询参数时回退无参数接口 + 流式交集。
 */
object PushResumeFilter {
    fun keyOf(
        entity: FileEntity,
        store: TransferIdentityStore? = null,
    ): String = entity.category + "|" + TransferIdentityStore.uuidForUpload(entity.relativePath, store)

    fun pendingKeys(
        keys: List<String>,
        pushedOnPc: Set<String>?,
    ): List<String> = if (pushedOnPc == null) keys else keys.filterNot { it in pushedOnPc }

    fun scopeQuery(
        cat: String,
        date: String,
    ): String {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        val q = "/api/pc/pushed?cat=" + enc(cat)
        return if (date.isBlank()) q else q + "&date=" + enc(date)
    }

    /** 流式读取 JSON 字符串数组，只收集出现在 candidates 中的元素；其余直接跳过不驻留内存。 */
    fun intersectStream(
        reader: Reader,
        candidates: Set<String>,
    ): Set<String> {
        if (candidates.isEmpty()) return emptySet()
        val hits = HashSet<String>()
        val sb = StringBuilder(64)
        var inString = false
        var escape = false
        while (true) {
            val ch = reader.read()
            if (ch < 0) break
            val c = ch.toChar()
            if (inString) {
                if (escape) {
                    if (sb.length < 512) sb.append(unescapeChar(c))
                    escape = false
                } else if (c == '\\') {
                    escape = true
                } else if (c == '"') {
                    val token = sb.toString()
                    if (token in candidates) hits.add(token)
                    inString = false
                    sb.setLength(0)
                } else {
                    // 超长异常键截断收集，绝不因脏数据膨胀内存
                    if (sb.length < 512) sb.append(c)
                }
            } else if (c == '"') {
                inString = true
                sb.setLength(0)
            }
        }
        return hits
    }

    private fun unescapeChar(c: Char): Char =
        when (c) {
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            '"' -> '"'
            '\\' -> '\\'
            '/' -> '/'
            else -> c
        }

    /** 小工具：拉取与 candidates 相交的电脑端已传键；失败返回 null 表示回退由电脑裁决。 */
    fun fetchPushedSubset(
        candidates: Set<String>,
        fetch: () -> String,
    ): Set<String>? {
        if (candidates.isEmpty()) return emptySet()
        return runCatching { fetch().reader().use { intersectStream(it, candidates) } }.getOrNull()
    }

    /**
     * 对一批候选 key（category|uuid）向电脑查询哪些已传过：按候选涉及的分类（最多 7 个）请求
     * `/api/pc/pushed?cat=<cat>`，流式读取且只收集落在当前批候选集（≤pageSize）里的键。
     * 无论电脑上有几十万还是几百万文件、无论用户选了哪些日期，手机内存里的交集集合都不超过候选批大小。
     */
    fun intersectRemotePushedByCategory(
        client: PcLinkClient,
        batch: List<PushJobItem>,
    ): Set<String>? {
        if (batch.isEmpty()) return emptySet()
        val candidatesByCat = HashMap<String, MutableSet<String>>()
        val keyByUuid = HashMap<String, String>()
        for (item in batch) {
            val cat = item.entity.category
            val key = cat + "|" + item.uuid
            candidatesByCat.getOrPut(cat) { HashSet() }.add(key)
            keyByUuid[item.uuid] = key
        }
        val matchedKeys = HashSet<String>()
        for ((cat, candidates) in candidatesByCat) {
            val partial =
                runCatching {
                    client.openGet(scopeQuery(cat, "")).use { reader -> intersectStream(reader, candidates) }
                }.getOrNull()
            if (partial == null) {
                // 老版电脑工具可能忽略 cat 参数返回全量：流式交集依然只保留候选键，内存安全
                val fallback = runCatching { client.openGet("/api/pc/pushed").use { reader -> intersectStream(reader, candidates) } }.getOrNull()
                if (fallback == null) return null
                matchedKeys.addAll(fallback)
            } else {
                matchedKeys.addAll(partial)
            }
        }
        val result = HashSet<String>(matchedKeys.size.coerceAtLeast(4))
        for ((uuid, key) in keyByUuid) if (key in matchedKeys) result.add(uuid)
        return result
    }

    /** 兼容旧签名：按传入集合做流式交集（仅用于小规模测试/回退） */
    fun intersectRemotePushed(
        client: PcLinkClient,
        candidateKeysByScope: Map<Pair<String, String>, Set<String>>,
    ): Set<String>? {
        val allCandidates = HashSet<String>()
        candidateKeysByScope.values.forEach { allCandidates.addAll(it) }
        if (allCandidates.isEmpty()) return emptySet()
        return runCatching { client.openGet("/api/pc/pushed").use { reader -> intersectStream(reader, allCandidates) } }.getOrNull()
    }

    fun pending(
        client: PcLinkClient,
        all: List<FileEntity>,
        dates: List<String> = emptyList(),
        store: TransferIdentityStore? = null,
    ): List<FileEntity> {
        val filtered =
            all.filter { entity ->
                val stamp = entity.importedAt.takeIf { it > 0 } ?: entity.lastModified
                val day = PcLinkClient.DATE_FORMAT.format(Date(stamp))
                dates.isEmpty() || day in dates
            }
        val byScope = LinkedHashMap<Pair<String, String>, MutableSet<String>>()
        for (e in filtered) {
            val stamp = e.importedAt.takeIf { it > 0 } ?: e.lastModified
            val day = PcLinkClient.DATE_FORMAT.format(Date(stamp))
            byScope.getOrPut(e.category to day) { HashSet() }.add(keyOf(e, store))
        }
        val pushed = intersectRemotePushed(client, byScope) ?: return filtered
        return filtered.filterNot { keyOf(it, store) in pushed }
    }
}
