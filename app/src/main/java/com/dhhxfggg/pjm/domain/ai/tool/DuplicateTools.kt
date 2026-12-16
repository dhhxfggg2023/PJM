package com.dhhxfggg.pjm.domain.ai.tool

import android.content.Context
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.textPayload
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.DuplicateGroup
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/** 查重与清理重复两个工具共用的口径：一个事实一个所有者。 */
private object DuplicateScanSpec {
    const val SCOPE_EXACT = "exact"
    const val SCOPE_SIMILAR = "similar"
    const val SCOPE_BOTH = "both"
    val SCOPE_VALUES = setOf(SCOPE_EXACT, SCOPE_SIMILAR, SCOPE_BOTH)

    /** 查重要读全库文件算指纹，几万条时远超默认的 120 秒 */
    const val SCAN_TIMEOUT_MS = 300_000L
}

/**
 * 查重：把资源柜里的重复内容找出来报给用户。
 *
 * ### 为什么它和「清理重复」用同一套引擎
 * 界面上那个「清理重复内容」走的是 [CabinetManager.findDuplicateFiles] +
 * [CabinetManager.findSimilarImages]。AI 这条路如果自己写一套判断，
 * 就会出现「界面上说重复、AI 说没有」这种自相矛盾的结果 ——
 * 而用户无法判断该信哪个，只会觉得两边都坏了。
 * 所以这里只做**包装**：同样的分组、同样的推荐保留项。
 *
 * ### 为什么要读内容
 * 精确查重要算 MD5、图片查重要算 dHash，都要读文件字节，
 * 因此动作类别是 [AiActionClass.READ_CONTENT] 而不是只看元数据的 READ_META。
 *
 * ### 为什么分组要截断
 * 一次工具回执会整段进模型上下文。上千个重复组会把上下文吃光，
 * 而模型也没法在一个回答里报完。这里只回前 [MAX_GROUPS] 组并明说还有多少没报。
 */
@Singleton
class FindDuplicatesTool
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val fileDao: FileDao,
    ) : AiTool {
        override val name: String = "find_duplicates"

        override val description: String =
            "在资源柜里查重：找出内容完全相同（含视频指纹）的文件，以及内容相同但分辨率不同的图片。" +
                "只读不改，返回重复分组（每组第一个是建议保留的，其余是可删除的）。" +
                "scope：exact=只查字节相同；similar=只查图片感知重复；both=都查（默认）。" +
                "要给用户清理时，先把本工具的分组结果报给用户，再用 delete_duplicates 删除。"

        override val actionClass: AiActionClass = AiActionClass.READ_CONTENT

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "scope" to prop(ToolParameters.Type.STRING, "exact / similar / both（默认 both）"),
                ),
                required = emptyList(),
            )

        override val timeoutMs: Long = SCAN_TIMEOUT_MS

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val scope = argOf(args, "scope")?.lowercase() ?: "both"
            if (scope !in SCOPE_VALUES) {
                return ToolEnvelope.Error(toolName = name, message = "scope 只能是 exact / similar / both")
            }
            val groups =
                withContext(Dispatchers.IO) {
                    val out = ArrayList<Pair<String, DuplicateGroup>>()
                    if (scope == "exact" || scope == "both") {
                        CabinetManager.findDuplicateFiles(context, fileDao) { }.forEach { out += "exact" to it }
                    }
                    if (scope == "similar" || scope == "both") {
                        CabinetManager.findSimilarImages(context, fileDao) { }.forEach { out += "similar" to it }
                    }
                    out
                }
            if (groups.isEmpty()) {
                return ToolEnvelope.Ok(
                    toolName = name,
                    payload =
                        textPayload(
                            buildJsonObject {
                                put("groups", JsonArray(emptyList()))
                                put("duplicateFiles", JsonPrimitive(0))
                                put("hint", JsonPrimitive("资源柜里没有发现重复内容。"))
                            }.toString(),
                        ),
                )
            }
            // 推荐删除的总数（去重后的路径数）：它就是「清理一下能腾出多少条目」
            val removable = groups.flatMap { it.second.recommendedDelete }.toSet()
            val shown = groups.take(MAX_GROUPS)
            val payload =
                buildJsonObject {
                    put(
                        "groups",
                        buildJsonArray {
                            shown.forEach { (kind, group) -> add(groupJson(kind, group)) }
                        },
                    )
                    put("groupCount", JsonPrimitive(groups.size))
                    put("duplicateFiles", JsonPrimitive(removable.size))
                    if (shown.size < groups.size) {
                        put("truncated", JsonPrimitive(true))
                        put("notShown", JsonPrimitive(groups.size - shown.size))
                    }
                    put(
                        "hint",
                        JsonPrimitive(
                            "每组第一个是建议保留的。要清理就让用户确认，再调 delete_duplicates" +
                                "（它会重新核对分组，不会删掉不重复的文件）。",
                        ),
                    )
                }
            return ToolEnvelope.Ok(toolName = name, payload = textPayload(payload.toString()))
        }

        private fun groupJson(
            kind: String,
            group: DuplicateGroup,
        ) = buildJsonObject {
            put("kind", JsonPrimitive(kind))
            val keep = group.members.firstOrNull()
            keep?.let {
                put(
                    "keep",
                    buildJsonObject {
                        put("name", JsonPrimitive(it.name))
                        put("path", JsonPrimitive(it.relativePath))
                        put("size", JsonPrimitive(it.size))
                    },
                )
            }
            put(
                "remove",
                buildJsonArray {
                    group.members.drop(1).forEach { member ->
                        add(
                            buildJsonObject {
                                put("name", JsonPrimitive(member.name))
                                put("path", JsonPrimitive(member.relativePath))
                                put("size", JsonPrimitive(member.size))
                            },
                        )
                    }
                },
            )
        }

        private companion object {
            const val MAX_GROUPS = 20
            val SCOPE_VALUES get() = DuplicateScanSpec.SCOPE_VALUES
            const val SCAN_TIMEOUT_MS = DuplicateScanSpec.SCAN_TIMEOUT_MS
        }
    }

/**
 * 去重：把**核对过的**重复文件删掉，每组保留一份。
 *
 * ### 为什么不让模型传「删哪些路径」
 * 那等于把「选受害者」的权力交给模型：它可以把任意一个文件写进参数。
 * 这里只让模型选**策略**（查哪一类、最多删几个、要不要先演练），
 * 具体删哪些由 [CabinetManager] 的查重结果决定 —— 与界面上「清理重复内容」
 * 默认勾选的那一批完全一致。
 *
 * ### 三条安全不变量（由结构保证，不靠模型自觉）
 * 1. 只删「查重结果里被标为推荐删除」的文件：没被标过的一个都不动；
 * 2. 每组至少留一份：推荐删除集天然不含保留项，这里再核一次；
 * 3. 单次最多删 [MAX_DELETE] 个：剩下的下次再来，不会一次清空全库。
 *
 * ### 为什么要重新跑一遍查重
 * 模型上一轮拿到的分组可能已经过期（用户中途删了文件、改了库）。
 * 删除前重新核对，宁可多花几秒，也不拿过期的结论去删真实文件。
 * 动作类别是 [AiActionClass.DELETE]：闸门只会给它「每次询问」或「拒绝」，
 * 所以用户总能在批准卡片上看到这次要删多少。
 */
@Singleton
class DeleteDuplicatesTool
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val fileDao: FileDao,
    ) : AiTool {
        override val name: String = "delete_duplicates"

        override val description: String =
            "清理资源柜里的重复文件：重新核对查重结果，每组保留一份，删掉其余。" +
                "scope 同上；dryRun=true 时只报告会删哪些、不真删（不确定时先用它）。" +
                "最多一次删 $MAX_DELETE 个。只能删「查重认定的重复文件」，不能指定删除别的文件。"

        override val actionClass: AiActionClass = AiActionClass.DELETE

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "scope" to prop(ToolParameters.Type.STRING, "exact / similar / both（默认 both）"),
                    "dryRun" to prop(ToolParameters.Type.BOOLEAN, "true = 只报告不删除（默认 false）"),
                ),
                required = emptyList(),
            )

        override val timeoutMs: Long = SCAN_TIMEOUT_MS

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val scope = argOf(args, "scope")?.lowercase() ?: "both"
            if (scope !in SCOPE_VALUES) {
                return ToolEnvelope.Error(toolName = name, message = "scope 只能是 exact / similar / both")
            }
            val dryRun = argOf(args, "dryRun")?.toBooleanStrictOrNull() ?: false

            val groups =
                withContext(Dispatchers.IO) {
                    val out = ArrayList<DuplicateGroup>()
                    if (scope == "exact" || scope == "both") {
                        CabinetManager.findDuplicateFiles(context, fileDao) { }.let { out += it }
                    }
                    if (scope == "similar" || scope == "both") {
                        CabinetManager.findSimilarImages(context, fileDao) { }.let { out += it }
                    }
                    out
                }
            // 保留项绝不能出现在删除集里：两组合并后再剔一次，不依赖引擎「推荐删除」的构造
            val keepers = groups.mapNotNull { it.members.firstOrNull()?.relativePath }.toSet()
            val candidates =
                groups
                    .flatMap { it.recommendedDelete }
                    .toSet()
                    .filterNot { it in keepers }
                    .sorted()
            if (candidates.isEmpty()) {
                return ToolEnvelope.Ok(
                    toolName = name,
                    payload =
                        textPayload(
                            buildJsonObject {
                                put("deleted", JsonPrimitive(0))
                                put("dryRun", JsonPrimitive(dryRun))
                                put("hint", JsonPrimitive("没有可删除的重复文件。"))
                            }.toString(),
                        ),
                )
            }
            val targets = candidates.take(MAX_DELETE)
            val nameByPath =
                groups
                    .flatMap { it.members }
                    .associate { it.relativePath to it.name }
            if (!dryRun) {
                withContext(Dispatchers.IO) {
                    CabinetManager.deleteFiles(context, targets, fileDao)
                    CabinetManager.triggerRefresh()
                }
            }
            val payload =
                buildJsonObject {
                    put("deleted", JsonPrimitive(if (dryRun) 0 else targets.size))
                    put("wouldDelete", JsonPrimitive(if (dryRun) targets.size else 0))
                    put("dryRun", JsonPrimitive(dryRun))
                    put("kept", JsonPrimitive(keepers.size))
                    put(
                        "files",
                        buildJsonArray {
                            targets.forEach { path ->
                                add(
                                    buildJsonObject {
                                        put("path", JsonPrimitive(path))
                                        nameByPath[path]?.let { put("name", JsonPrimitive(it)) }
                                    },
                                )
                            }
                        },
                    )
                    put("remaining", JsonPrimitive((candidates.size - targets.size).coerceAtLeast(0)))
                    put(
                        "hint",
                        JsonPrimitive(
                            if (dryRun) {
                                "这是演练结果，没有删任何文件。用户同意后把 dryRun 去掉再调一次。"
                            } else {
                                "已按重复分组清理，每组保留了一份。"
                            },
                        ),
                    )
                }
            return ToolEnvelope.Ok(toolName = name, payload = textPayload(payload.toString()))
        }

        private companion object {
            const val MAX_DELETE = 200
            const val SCAN_TIMEOUT_MS = DuplicateScanSpec.SCAN_TIMEOUT_MS
            val SCOPE_VALUES get() = DuplicateScanSpec.SCOPE_VALUES
        }
    }

/** 取一个字符串参数；缺省或空串返回 null */
private fun argOf(
    args: Map<String, JsonElement>,
    key: String,
): String? =
    args[key]
        ?.let { (it as? JsonPrimitive)?.content }
        ?.trim()
        ?.takeIf { it.isNotBlank() }
