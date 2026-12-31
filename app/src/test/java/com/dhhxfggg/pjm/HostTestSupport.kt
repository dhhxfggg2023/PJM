package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.agent.AiWorkspace
import com.dhhxfggg.pjm.domain.agent.host.ArchiveListingOutcome
import com.dhhxfggg.pjm.domain.agent.host.CabinetContent
import com.dhhxfggg.pjm.domain.agent.host.CabinetItem
import com.dhhxfggg.pjm.domain.agent.host.CabinetPage
import com.dhhxfggg.pjm.domain.agent.host.CabinetQueryParams
import com.dhhxfggg.pjm.domain.agent.host.DocOutcome
import com.dhhxfggg.pjm.domain.agent.host.HostCapabilityBus
import com.dhhxfggg.pjm.domain.agent.host.HostEmitter
import com.dhhxfggg.pjm.domain.agent.host.HostKvStore
import com.dhhxfggg.pjm.domain.agent.host.HostNetFetch
import com.dhhxfggg.pjm.domain.agent.host.HostPlatform
import com.dhhxfggg.pjm.domain.agent.host.ImportOutcome
import com.dhhxfggg.pjm.domain.agent.host.KbOutcome
import com.dhhxfggg.pjm.domain.agent.host.NetFetchOutcome
import com.dhhxfggg.pjm.domain.agent.host.OrganizeOutcome
import com.dhhxfggg.pjm.domain.agent.host.pageOfCabinetItems
import java.io.File
import java.nio.file.Files

/** 纯 JVM 内存平台：生产适配器全部委托给 Room/Android，单测用这一份验证总线语义。 */
internal class FakeHostPlatform(
    private val root: File = Files.createTempDirectory("pjm-host-test").toFile(),
) : HostPlatform {
    val items = LinkedHashMap<String, CabinetItem>()
    val contents = HashMap<String, ByteArray>()
    val imports = mutableListOf<ImportOutcome>()
    var nextImport: ImportOutcome = ImportOutcome(ok = true, path = "others/imported.txt", name = "imported.txt", category = "others", size = 3)
    val calls = mutableListOf<String>()
    val kv = HashMap<String, String>()
    private val workspace = AiWorkspace(File(root, "ws"))

    fun addItem(item: CabinetItem) {
        items[item.path] = item
    }

    override suspend fun query(params: CabinetQueryParams): CabinetPage {
        calls += "query"
        val ordered = items.values.mapIndexed { index, item -> (index + 1).toLong() to item }
        return pageOfCabinetItems(ordered, params)
    }

    override suspend fun findByPath(path: String): CabinetItem? = items[path]

    override suspend fun readContent(
        path: String,
        maxBytes: Long,
    ): CabinetContent? {
        calls += "read:$path"
        val bytes = contents[path] ?: return null
        return CabinetContent(name = items[path]?.name ?: path.substringAfterLast('/'), bytes = bytes.take(maxBytes.toInt()).toByteArray())
    }

    override suspend fun importBytes(
        name: String,
        bytes: ByteArray,
        category: String?,
        tags: List<String>,
        skipIfDuplicate: Boolean,
    ): ImportOutcome {
        calls += "import:$name:${bytes.size}:$category:${tags.joinToString(",")}:$skipIfDuplicate"
        val outcome = nextImport.copy(name = name, category = category ?: nextImport.category)
        imports += outcome
        return outcome
    }

    override suspend fun rename(
        path: String,
        newName: String,
    ): OrganizeOutcome {
        calls += "rename:$path:$newName"
        return OrganizeOutcome(ok = true, affected = 1, batchId = "b1")
    }

    override suspend fun moveCategory(
        paths: List<String>,
        category: String,
    ): OrganizeOutcome {
        calls += "move:${paths.joinToString(",")}:$category"
        return OrganizeOutcome(ok = true, affected = paths.size, batchId = "b1", error = null)
    }

    override suspend fun setTags(
        paths: List<String>,
        add: List<String>,
        remove: List<String>,
    ): OrganizeOutcome {
        calls += "tags:${paths.size}:${add.joinToString(",")}:${remove.joinToString(",")}"
        return OrganizeOutcome(ok = false, affected = 0, error = "token=abc")
    }

    override suspend fun trash(paths: List<String>): OrganizeOutcome {
        calls += "trash:${paths.size}"
        return OrganizeOutcome(ok = true, affected = paths.size)
    }

    override suspend fun archiveList(path: String): ArchiveListingOutcome = ArchiveListingOutcome(ok = true, entries = listOf("a.txt", "dir/b.txt"), encrypted = true)

    override suspend fun archiveExtract(
        path: String,
        entries: List<String>,
    ): OrganizeOutcome = OrganizeOutcome(ok = true, affected = if (entries.isEmpty()) 2 else entries.size)

    override suspend fun resolveCabinetFile(path: String): File? = items[path]?.let { File(root, "fake.txt") }

    override suspend fun extractDocText(
        file: File,
        maxChars: Int,
    ): DocOutcome = DocOutcome(ok = true, title = "书", text = "x".repeat(maxChars), truncated = true)

    override suspend fun kbAddDoc(
        title: String,
        content: String,
        source: String,
    ): KbOutcome = KbOutcome(ok = true, id = "doc-1")

    override suspend fun mediaInfo(path: String): Map<String, String> = mapOf("width" to "100", "height" to "50")

    override suspend fun convertImage(
        path: String,
        maxWidth: Int,
        format: String,
        quality: Int,
    ): ByteArray = byteArrayOf(1, 2, 3)

    override fun workspaceFor(pluginId: String): AiWorkspace = workspace

    override fun kvFor(pluginId: String): HostKvStore =
        object : HostKvStore {
            override fun get(key: String): String? = kv[key]

            override fun set(
                key: String,
                value: String,
            ): Boolean {
                kv[key] = value
                return true
            }

            override fun remove(key: String) {
                kv.remove(key)
            }
        }
}

internal object HostTestSupport {
    const val ALL_PERMISSIONS = "net:http,net:credential,cabinet:read_meta,cabinet:read_content,cabinet:write,cabinet:delete,workspace:rw,archive:rw,media:process,kb:write,storage:kv,ui:emit,shizuku:fs"

    fun bus(
        platform: FakeHostPlatform,
        permissions: List<String> = ALL_PERMISSIONS.split(','),
        allowHosts: Set<String> = setOf("api.example.com"),
        dryRun: Boolean = false,
        netFetch: HostNetFetch? = null,
        emit: HostEmitter = HostEmitter.NOOP,
        taint: com.dhhxfggg.pjm.domain.agent.host.TaintSet =
            com.dhhxfggg.pjm.domain.agent.host
                .TaintSet(),
    ): HostCapabilityBus =
        HostCapabilityBus(
            pluginId = "test.plugin",
            permissions = permissions,
            platform = platform,
            allowHosts = allowHosts,
            taint = taint,
            emit = emit,
            dryRun = dryRun,
            netFetch = netFetch,
        )

    fun okFetch(
        status: Int = 200,
        body: String = "<html><a href='x'>hi</a><a href='y'>yo</a></html>",
        contentType: String = "text/html",
        finalUrl: String = "https://api.example.com/file.txt",
    ): HostNetFetch =
        { _, _, _, _, _ ->
            NetFetchOutcome(ok = true, status = status, bytes = body.toByteArray(), contentType = contentType, finalUrl = finalUrl)
        }
}
