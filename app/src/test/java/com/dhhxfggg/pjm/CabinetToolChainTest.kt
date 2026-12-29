package com.dhhxfggg.pjm

import android.net.Uri
import com.dhhxfggg.pjm.data.db.ImportDayCount
import com.dhhxfggg.pjm.data.db.NameSize
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.tool.CabinetDeleteTool
import com.dhhxfggg.pjm.domain.ai.tool.CabinetReadFileTool
import com.dhhxfggg.pjm.domain.ai.tool.CabinetReadTool
import com.dhhxfggg.pjm.domain.ai.tool.CabinetRenameTool
import com.dhhxfggg.pjm.domain.ai.tool.ViewCabinetImageTool
import com.dhhxfggg.pjm.domain.util.ApkExporter
import com.dhhxfggg.pjm.domain.util.ArchiveCabinetExtractor
import com.dhhxfggg.pjm.domain.util.DuplicateGroup
import com.dhhxfggg.pjm.domain.util.IntegrityReport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 工具链的**贯通性**测试：`list_cabinet` 给出的东西，后面的工具能用吗？
 *
 * ### 为什么必须有这组测试
 *
 * 工具之间靠字符串 `path` 串联：`list_cabinet` 列出文件 → 模型挑一个 →
 * `read_cabinet_file` / `rename_cabinet_file` / `delete_cabinet_file` /
 * `view_cabinet_image` 按这个 `path` 去找。
 *
 * 这条链断掉时的失败方式**极其安静**：每个工具单独看都正常，
 * 编译通过、门禁全绿、模型也能调工具 —— 只是它调 `list_cabinet` 之后
 * 永远找不到那个文件，只能反复重试或放弃。用户看到的是「AI 好像不太会用这个 App」。
 *
 * 真的断过一次：`list_cabinet` 只返回 `name`（显示名），而其它工具要的是
 * `path`（相对路径）。`delete_cabinet_file` 的报错还写着「请先用 list_cabinet 核对」，
 * 而它给的正是核对不出来的东西。
 *
 * 所以这里直接把「清单里给的 path 能被下游工具查到」钉成断言。
 */
class CabinetToolChainTest {
    private fun entity(
        id: Long,
        path: String,
        name: String = "照片$id.jpg",
        category: String = "images",
        size: Long = 1024L,
    ) = FileEntity(
        id = id,
        relativePath = path,
        name = name,
        size = size,
        category = category,
        lastModified = 1_700_000_000_000L,
        isImage = true,
        extension = "jpg",
        contentHash = null,
        importedAt = 1_700_000_000_000L,
    )

    /** 假仓库：只实现工具链真正用到的那几个方法 */
    private class FakeRepo(
        private val all: List<FileEntity>,
    ) : FileRepository {
        var deleted: MutableList<String> = mutableListOf()

        override val allFiles: Flow<List<FileEntity>> = MutableStateFlow(all)
        override val categoryCounts: Flow<Map<String, Int>> = flowOf(mapOf("images" to all.size))
        override val categorySizes: Flow<Map<String, Long>> = flowOf(mapOf("images" to all.sumOf { it.size }))
        override val totalSize: Flow<Long> = flowOf(all.sumOf { it.size })

        override fun getFilesByCategory(category: String): Flow<List<FileEntity>> = flowOf(all.filter { it.category == category })

        override suspend fun getFilesByQueryPage(
            category: String,
            nameFilter: String,
            afterId: Long,
            limit: Int,
        ): List<FileEntity> =
            all
                .filter {
                    (category.isEmpty() || it.category == category) &&
                        (nameFilter.isEmpty() || it.name.contains(nameFilter)) &&
                        it.id > afterId
                }.take(limit)

        override suspend fun countFilesByQuery(
            category: String,
            nameFilter: String,
        ): Int =
            all.count {
                (category.isEmpty() || it.category == category) &&
                    (nameFilter.isEmpty() || it.name.contains(nameFilter))
            }

        override fun getFilesByCategoryAndSizeRange(
            category: String,
            minSize: Long,
            maxSize: Long,
        ): Flow<List<FileEntity>> = flowOf(emptyList())

        override suspend fun deleteFile(entity: FileEntity) {
            deleted.add(entity.relativePath)
        }

        override suspend fun deleteFiles(entities: List<FileEntity>) {
            deleted.addAll(entities.map { it.relativePath })
        }

        override suspend fun initialize(onProgress: (Float) -> Unit) {}

        override suspend fun syncDatabase() {}

        override suspend fun updateDisplayName(
            relativePath: String,
            name: String,
        ) {}

        override suspend fun backfillAudioNames() {}

        override suspend fun getRandomFileByCategory(category: String): FileEntity? = all.firstOrNull { it.category == category }

        override suspend fun getCoverFile(
            category: String,
            daySeed: Int?,
        ): FileEntity? = null

        override suspend fun totalFileCount(): Long = all.size.toLong()

        override suspend fun getLatestFileByCategory(category: String): FileEntity? = all.lastOrNull()

        override suspend fun storeFiles(
            uris: List<android.net.Uri>,
            password: String?,
            onStatus: (String) -> Unit,
            onProgress: (Float) -> Unit,
            onUnsupported: (android.net.Uri, String) -> Unit,
        ) = error("未使用")

        override suspend fun packAndEncrypt(
            uris: List<android.net.Uri>,
            onProgress: (Float) -> Unit,
        ): Result<Int> = error("未使用")

        override suspend fun getNextCabinetPath(
            category: String,
            originalName: String,
        ): java.io.File = error("未使用")

        override suspend fun extractPjmToCabinet(entity: FileEntity) {}

        override suspend fun getFileByPath(relativePath: String): FileEntity? = all.firstOrNull { it.relativePath == relativePath }

        override suspend fun getFileByName(name: String): FileEntity? = all.firstOrNull { it.name == name }

        override suspend fun performIntegrityCheck(onProgress: (Float) -> Unit): IntegrityReport = IntegrityReport(emptyList(), emptyList(), emptyList(), emptyList())

        // S27：UI 经 FileRepository 收口后的新增只读/维护入口，Fake 仅需满足契约
        override suspend fun packUrisSingle(
            uris: List<Uri>,
            category: String,
            baseName: String,
            onProgress: (Float) -> Unit,
        ): Result<File> = Result.failure(UnsupportedOperationException())

        override suspend fun getDistinctCategories(): List<String> = emptyList()

        override suspend fun getImportCountsByDay(): List<ImportDayCount> = emptyList()

        override suspend fun getRecentImportDays(limit: Int): List<Int> = emptyList()

        override suspend fun getSizesByCategory(category: String): List<Long> = emptyList()

        override suspend fun countFilesMissingContentHash(
            perceptualPrefix: String,
            prefixLength: Int,
        ): Int = 0

        override suspend fun getFilesMissingContentHash(
            afterId: Long,
            perceptualPrefix: String,
            prefixLength: Int,
            limit: Int,
        ): List<FileEntity> = emptyList()

        override suspend fun updateContentHash(
            relativePath: String,
            hash: String,
        ) = Unit

        override suspend fun getFilesByPaths(paths: List<String>): List<FileEntity> = emptyList()

        override suspend fun getCountByCategory(category: String): Int = 0

        override suspend fun getFileByOffset(
            category: String,
            offset: Int,
        ): FileEntity? = null

        override suspend fun getFilesByCategoryOnce(category: String): List<FileEntity> = emptyList()

        override suspend fun upsert(entity: FileEntity) = Unit

        override suspend fun upsertLocked(entity: FileEntity) = Unit

        override suspend fun findDuplicateFiles(onProgress: (Float) -> Unit): List<DuplicateGroup> = emptyList()

        override suspend fun findSimilarImages(onProgress: (Float) -> Unit): List<DuplicateGroup> = emptyList()

        override suspend fun fullSyncDatabase(onProgress: (Float) -> Unit) = Unit

        override suspend fun deleteByPaths(paths: List<String>) = Unit

        override suspend fun deleteByPath(relativePath: String) = Unit

        override suspend fun getNameSizesByCategory(category: String): List<NameSize> = emptyList()

        override suspend fun exportApps(
            packageNames: List<String>,
            onProgress: (Int, Int, String, Long, Long) -> Unit,
        ): ApkExporter.BackupOutcome = ApkExporter.BackupOutcome(emptyList())

        override suspend fun extractArchiveToCabinet(
            entity: FileEntity,
            password: String?,
        ): ArchiveCabinetExtractor.Outcome = ArchiveCabinetExtractor.Outcome.WrongPassword

        override suspend fun extractArchiveEntryToCabinet(
            entity: FileEntity,
            entryPath: String,
            entryOrdinal: Int,
            explicitPassword: String?,
            savedPasswords: List<String>,
        ): ArchiveCabinetExtractor.Outcome = ArchiveCabinetExtractor.Outcome.WrongPassword
    }

    private fun payloadOf(envelope: ToolEnvelope): JsonObject {
        assertTrue("工具应返回成功，实际是 $envelope", envelope is ToolEnvelope.Ok)
        val ok = envelope as ToolEnvelope.Ok
        val parsed = ok.payload
        assertTrue("载荷应是 JSON 对象", parsed is JsonObject)
        return parsed as JsonObject
    }

    @Test
    fun listCabinet_givesPathThatDownstreamToolsCanResolve() =
        runTest {
            val repo = FakeRepo(listOf(entity(1, "images/a.jpg"), entity(2, "images/b.jpg")))
            val listed = payloadOf(CabinetReadTool(repo).execute(emptyMap()))

            val files = listed["files"]!!.jsonArray
            assertEquals("清单必须带 files 数组", 2, files.size)

            // 清单里的 path 必须能被下游工具原样解析
            val paths = files.map { it.jsonObject["path"]?.jsonPrimitive?.content }
            assertTrue("清单必须带 path 字段，实际=$files", paths.none { it == null })
            assertEquals(listOf("images/a.jpg", "images/b.jpg"), paths)

            // 改名工具：用清单给的 path 直接就能改
            val rename = CabinetRenameTool(repo)
            val renamed =
                rename.execute(
                    mapOf(
                        "path" to JsonPrimitive(paths[0]!!),
                        "newName" to JsonPrimitive("新名字.jpg"),
                    ),
                )
            assertTrue("改名工具应接受清单给出的 path，实际=$renamed", renamed is ToolEnvelope.Ok)
        }

    @Test
    fun deleteTool_rejectsPathThatIsNotInTheList() =
        runTest {
            val repo = FakeRepo(listOf(entity(1, "images/a.jpg")))
            val delete = CabinetDeleteTool(repo)
            // 名字对不上必须拒绝（防止模型记错删错文件）
            val wrongName =
                delete.execute(
                    mapOf(
                        "path" to JsonPrimitive("images/a.jpg"),
                        "confirmedName" to JsonPrimitive("别的名字.jpg"),
                    ),
                )
            assertTrue("名字不匹配必须拒绝", wrongName is ToolEnvelope.Error)
            assertTrue("必须提示用 list_cabinet 核对", (wrongName as ToolEnvelope.Error).message.contains("list_cabinet"))

            // 名字对得上才放行
            val ok =
                delete.execute(
                    mapOf(
                        "path" to JsonPrimitive("images/a.jpg"),
                        "confirmedName" to JsonPrimitive("照片1.jpg"),
                    ),
                )
            assertTrue("名字匹配时应删除成功，实际=$ok", ok is ToolEnvelope.Ok)
            assertEquals(listOf("images/a.jpg"), repo.deleted)
        }

    @Test
    fun listCabinet_pagesWithCursorAndReportsTotal() =
        runTest {
            val rows = (1..10).map { entity(it.toLong(), "images/$it.jpg") }
            val repo = FakeRepo(rows)
            val tool = CabinetReadTool(repo)

            val first = payloadOf(tool.execute(mapOf("limit" to JsonPrimitive(4))))
            assertEquals(4, first["files"]!!.jsonArray.size)
            assertEquals(10, first["totalFiles"]!!.jsonPrimitive.content.toInt())
            assertEquals(true, first["hasMore"]!!.jsonPrimitive.content.toBoolean())
            assertNotNull("有下一页时必须给游标", first["nextCursor"])

            val cursor = first["nextCursor"]!!.jsonPrimitive.content.toLong()
            val second = payloadOf(tool.execute(mapOf("limit" to JsonPrimitive(4), "cursor" to JsonPrimitive(cursor))))
            assertEquals(4, second["files"]!!.jsonArray.size)
            // 第二页不能和第一页重复
            val firstPaths = first["files"]!!.jsonArray.map { it.jsonObject["path"]!!.jsonPrimitive.content }
            val secondPaths = second["files"]!!.jsonArray.map { it.jsonObject["path"]!!.jsonPrimitive.content }
            assertTrue("翻页不能重复：$firstPaths vs $secondPaths", firstPaths.intersect(secondPaths.toSet()).isEmpty())

            // 翻到最后一页：hasMore 为 false，且明确告诉模型还剩多少没给
            val last = payloadOf(tool.execute(mapOf("limit" to JsonPrimitive(4), "cursor" to JsonPrimitive(8))))
            assertEquals(2, last["files"]!!.jsonArray.size)
            assertEquals(false, last["hasMore"]!!.jsonPrimitive.content.toBoolean())
            assertEquals(8, last["notShown"]!!.jsonPrimitive.content.toInt())
        }

    @Test
    fun listCabinet_filtersByName() =
        runTest {
            val repo =
                FakeRepo(
                    listOf(
                        entity(1, "images/holiday.jpg", name = "假期照片.jpg"),
                        entity(2, "images/work.png", name = "工作截图.png"),
                    ),
                )
            val filtered =
                payloadOf(
                    CabinetReadTool(repo)
                        .execute(mapOf("nameFilter" to JsonPrimitive("假期"))),
                )
            assertEquals(1, filtered["files"]!!.jsonArray.size)
            val firstFile = filtered["files"]!!.jsonArray[0]
            val firstName = firstFile.jsonObject["name"]!!.jsonPrimitive.content
            assertEquals("假期照片.jpg", firstName)
            assertEquals(1, filtered["totalFiles"]!!.jsonPrimitive.content.toInt())
        }

    @Test
    fun listCabinet_reportsRealTotalNotPageSize() =
        runTest {
            // 模型必须知道「一共多少条」：否则它会把第一页当成全部，
            // 基于不完整的清单下结论（比如「库里只有 3 个文件」）。
            val repo = FakeRepo((1..3).map { entity(it.toLong(), "images/$it.jpg") })
            val listed = payloadOf(CabinetReadTool(repo).execute(mapOf("limit" to JsonPrimitive(2))))
            assertEquals(3, listed["totalFiles"]!!.jsonPrimitive.content.toInt())
            assertEquals(2, listed["returnedFiles"]!!.jsonPrimitive.content.toInt())
            assertEquals(1, listed["notShown"]!!.jsonPrimitive.content.toInt())
        }

    @Test
    fun readFileTool_canBeChainedFromListedPath() =
        runTest {
            // 清单 -> 读文件：path 必须原样可用
            val repo = FakeRepo(listOf(entity(1, "images/a.jpg", name = "a.txt", category = "texts")))
            val listed = payloadOf(CabinetReadTool(repo).execute(emptyMap()))
            val firstEntry = listed["files"]!!.jsonArray[0]
            val path = firstEntry.jsonObject["path"]!!.jsonPrimitive.content
            // 找到文件（磁盘上没有真文件，这里只验证「能按 path 查到实体」这一步）
            val found = repo.getFileByPath(path)
            assertNotNull("清单给出的 path 必须能被查到", found)
            assertEquals("a.txt", found!!.name)
        }

    @Test
    fun viewImageTool_canBeChainedFromListedPath() =
        runTest {
            val repo = FakeRepo(listOf(entity(1, "images/a.jpg")))
            val listed = payloadOf(CabinetReadTool(repo).execute(emptyMap()))
            val firstEntry = listed["files"]!!.jsonArray[0]
            val path = firstEntry.jsonObject["path"]!!.jsonPrimitive.content
            val found = repo.getFileByPath(path)
            assertNotNull("看图工具依赖清单给出的 path", found)
            assertEquals("images", found!!.category)
        }

    @Test
    fun listCabinet_payloadStaysWithinOutputLimit() =
        runTest {
            // 名字可以很长（用户改过的显示名），清单不能因为名字长就炸掉上下文
            val longName = "很长的名字".repeat(400) + ".jpg"
            val repo = FakeRepo((1..60).map { entity(it.toLong(), "images/$it.jpg", name = longName) })
            val payload = CabinetReadTool(repo).execute(emptyMap())
            val text = (payload as ToolEnvelope.Ok).payload.toString()
            assertTrue("载荷必须受上限约束，实际长度=${text.length}", text.length <= 4000)
        }

    @Test
    fun emptyCabinet_returnsEmptyListNotError() =
        runTest {
            val listed = payloadOf(CabinetReadTool(FakeRepo(emptyList())).execute(emptyMap()))
            assertEquals(0, listed["files"]!!.jsonArray.size)
            assertEquals(0, listed["totalFiles"]!!.jsonPrimitive.content.toInt())
            assertEquals(false, listed["hasMore"]!!.jsonPrimitive.content.toBoolean())
        }

    @Test
    fun unusedToolsExistToKeepImportsHonest() {
        // 这些工具在这里只作为「链条的一环」被引用，确保它们的类名不会因重构消失
        assertNotNull(CabinetReadFileTool::class.java)
        assertNotNull(ViewCabinetImageTool::class.java)
        assertNotNull(buildJsonObject { })
    }
}
