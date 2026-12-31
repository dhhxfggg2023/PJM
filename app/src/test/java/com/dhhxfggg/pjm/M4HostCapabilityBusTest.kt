package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.agent.host.CabinetItem
import com.dhhxfggg.pjm.domain.agent.host.CabinetQueryParams
import com.dhhxfggg.pjm.domain.agent.host.HandleTable
import com.dhhxfggg.pjm.domain.agent.host.HostCapabilityBus
import com.dhhxfggg.pjm.domain.agent.host.HostEmitter
import com.dhhxfggg.pjm.domain.agent.host.HostKvStore
import com.dhhxfggg.pjm.domain.agent.host.HostMethods
import com.dhhxfggg.pjm.domain.agent.host.HostNetFetch
import com.dhhxfggg.pjm.domain.agent.host.NetFetchOutcome
import com.dhhxfggg.pjm.domain.agent.host.TaintSet
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** M4 宿主能力总线纯 JVM 单测：权限拒绝、参数校验、句柄、KV、干跑与各命名空间主路径。 */
class M4HostCapabilityBusTest {
    private fun call(
        bus: HostCapabilityBus,
        method: String,
        args: String = "{}",
    ): kotlinx.serialization.json.JsonObject = Json.parseToJsonElement(bus.dispatch(method, args)).jsonObject

    private fun ok(
        bus: HostCapabilityBus,
        method: String,
        args: String = "{}",
    ): kotlinx.serialization.json.JsonObject = okPrim(bus, method, args).jsonObject

    private fun okPrim(
        bus: HostCapabilityBus,
        method: String,
        args: String = "{}",
    ): kotlinx.serialization.json.JsonElement {
        val root = call(bus, method, args)
        assertEquals("应成功：$method -> $root", true, root["ok"]?.jsonPrimitive?.content?.toBooleanStrict())
        return root["result"]!!
    }

    private fun error(
        bus: HostCapabilityBus,
        method: String,
        args: String = "{}",
    ): String {
        val root = call(bus, method, args)
        assertEquals("应失败：$method -> $root", false, root["ok"]?.jsonPrimitive?.content?.toBooleanStrict())
        return root["error"]?.jsonPrimitive?.content.orEmpty()
    }

    @Test
    fun unknownMethodAndBadJsonAreRejected() {
        val platform = FakeHostPlatform()
        val bus = HostTestSupport.bus(platform)
        assertTrue(error(bus, "cabinet.hardDelete").contains("未知的宿主能力"))
        assertTrue(error(bus, "utils.base64Encode", "{broken").contains("参数不是合法 JSON"))
        assertTrue(error(bus, "utils.base64Encode", "[1,2]").contains("参数必须是 JSON 对象"))
    }

    @Test
    fun everyPermissionIsDeniedWhenManifestDeclaresNothing() {
        val platform = FakeHostPlatform()
        val bus = HostTestSupport.bus(platform, permissions = emptyList())
        val gated = HostMethods.PERMISSIONS.filterValues { it.isNotEmpty() }.keys
        assertTrue("权限映射表不能为空", gated.size >= 20)
        for (method in gated) {
            val reason = error(bus, method)
            assertTrue("$method 应因权限被拒，实际：$reason", reason.contains("权限不足"))
        }
        assertTrue("没有权限时不得触碰平台适配器", platform.calls.isEmpty())
        // 无权限的纯工具照常可用
        assertEquals(JsonPrimitive("aGk="), okPrim(bus, HostMethods.UTILS_BASE64_ENCODE, "{\"text\":\"hi\"}"))
    }

    @Test
    fun partialPermissionIsStillDenied() {
        val platform = FakeHostPlatform()
        val bus = HostTestSupport.bus(platform, permissions = listOf("net:http"))
        assertTrue(error(bus, HostMethods.CABINET_IMPORT_URL).contains("cabinet:write"))
        assertTrue(error(bus, HostMethods.CABINET_QUERY).contains("cabinet:read_meta"))
    }

    @Test
    fun utilityMethodsWorkOffline() {
        val bus = HostTestSupport.bus(FakeHostPlatform())
        assertEquals("https://api.example.com/a/b", okPrim(bus, HostMethods.UTILS_URL_RESOLVE, "{\"base\":\"https://api.example.com/a/\",\"rel\":\"b\"}").jsonPrimitive.content)
        assertTrue(error(bus, HostMethods.UTILS_URL_RESOLVE, "{\"base\":\"not a url\",\"rel\":\"b\"}").contains("不是合法的"))
        assertEquals("aGk=", okPrim(bus, HostMethods.UTILS_BASE64_ENCODE, "{\"text\":\"hi\"}").jsonPrimitive.content)
        assertEquals("hi", okPrim(bus, HostMethods.UTILS_BASE64_DECODE, "{\"text\":\"aGk=\"}").jsonPrimitive.content)
        assertTrue(error(bus, HostMethods.UTILS_BASE64_DECODE, "{\"text\":\"!!!notbase64\"}").contains("Base64"))
        assertTrue(error(bus, HostMethods.UTILS_BASE64_ENCODE, "{}").contains("缺少 text"))
        val sha = okPrim(bus, HostMethods.UTILS_HASH, "{\"text\":\"abc\"}").jsonPrimitive.content
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha)
        assertEquals("900150983cd24fb0d6963f7d28e17f72", okPrim(bus, HostMethods.UTILS_HASH, "{\"text\":\"abc\",\"algorithm\":\"md5\"}").jsonPrimitive.content)
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", okPrim(bus, HostMethods.UTILS_HASH, "{\"text\":\"abc\",\"algorithm\":\"sha1\"}").jsonPrimitive.content)
        assertTrue(error(bus, HostMethods.UTILS_HASH, "{\"text\":\"abc\",\"algorithm\":\"crc\"}").contains("不支持的哈希算法"))
    }

    @Test
    fun htmlToolsParseOfflineAndCapNodes() {
        val bus = HostTestSupport.bus(FakeHostPlatform())
        val html = "<html><body><p>Hello <b>World</b></p><a href='https://x.example' title='t'>link</a></body></html>"
        val text = okPrim(bus, HostMethods.HTML_TEXT, buildJsonObject { put("html", html) }.toString()).jsonPrimitive.content
        assertTrue(text.contains("Hello World"))
        val selected =
            ok(
                bus,
                HostMethods.HTML_SELECT,
                buildJsonObject {
                    put("html", html)
                    put("selector", "a")
                }.toString(),
            ).jsonObject
        val item = selected["items"]!!.jsonArray.single().jsonObject
        assertEquals("link", item["text"]!!.jsonPrimitive.content)
        assertEquals("https://x.example", item["attrs"]!!.jsonObject["href"]!!.jsonPrimitive.content)
        assertTrue(item["html"]!!.jsonPrimitive.content.contains("<a"))
        // 超过 500 个节点只返回前 500 并标记 truncated
        val many = "<ul>" + (1..620).joinToString("") { "<li>$it</li>" } + "</ul>"
        val big =
            ok(
                bus,
                HostMethods.HTML_SELECT,
                buildJsonObject {
                    put("html", many)
                    put("selector", "li")
                }.toString(),
            ).jsonObject
        assertEquals(com.dhhxfggg.pjm.domain.agent.host.HostTextTools.MAX_NODES, big["items"]!!.jsonArray.size)
        assertEquals(true, big["truncated"]!!.jsonPrimitive.content.toBooleanStrict())
        assertTrue(error(bus, HostMethods.HTML_SELECT, "{\"html\":\"<p>a</p>\",\"selector\":\"   \"}").contains("selector 不合法"))
        assertTrue(error(bus, HostMethods.HTML_SELECT, "{\"html\":\"<p>a</p>\",\"selector\":\"p[\"}").contains("selector 语法错误"))
        assertTrue(error(bus, HostMethods.HTML_SELECT, "{\"html\":\"x\"}").contains("selector 不合法"))
        assertTrue(error(bus, HostMethods.HTML_TEXT, "{}").contains("缺少 html"))
        assertTrue(error(bus, HostMethods.HTML_TEXT, buildJsonObject { put("html", "x".repeat(300 * 1024)) }.toString()).contains("超过单次解析上限"))
    }

    @Test
    fun kvHonorsPermissionDryRunAndKeys() {
        val platform = FakeHostPlatform()
        val bus = HostTestSupport.bus(platform)
        assertEquals("null", okPrim(bus, HostMethods.KV_GET, "{\"key\":\"a.b\"}").toString())
        assertEquals(true, okPrim(bus, HostMethods.KV_SET, "{\"key\":\"a.b\",\"value\":\"v\"}").jsonPrimitive.content.toBooleanStrict())
        assertEquals("v", okPrim(bus, HostMethods.KV_GET, "{\"key\":\"a.b\"}").jsonPrimitive.content)
        okPrim(bus, HostMethods.KV_REMOVE, "{\"key\":\"a.b\"}")
        assertEquals(null, platform.kv["a.b"])
        assertTrue(error(bus, HostMethods.KV_GET, "{\"key\":\"bad key\"}").contains("KV 键不合法"))
        assertTrue(error(bus, HostMethods.KV_SET, "{\"key\":\"k\"}").contains("缺少 value"))
        val huge =
            buildJsonObject {
                put("key", "k")
                put("value", "x".repeat(HostKvStore.MAX_VALUE_BYTES + 1))
            }.toString()
        assertTrue(error(bus, HostMethods.KV_SET, huge).contains("超过单键上限"))
        val dry = HostTestSupport.bus(platform, dryRun = true)
        okPrim(dry, HostMethods.KV_SET, "{\"key\":\"k\",\"value\":\"v\"}")
        assertEquals(listOf("wouldKvSet"), dry.dryRunActions)
        assertEquals(null, platform.kv["k"])
    }

    @Test
    fun cabinetQueryPagesWithCursorAndValidatesFilters() {
        val platform = FakeHostPlatform()
        platform.addItem(CabinetItem("a.pdf", "alpha.pdf", "others", 100, "pdf", 1))
        platform.addItem(CabinetItem("b.jpg", "beta.jpg", "images", 5000, "jpg", 2))
        platform.addItem(CabinetItem("c.pdf", "gamma.pdf", "others", 2000, "pdf", 3))
        val bus = HostTestSupport.bus(platform)
        val first = ok(bus, HostMethods.CABINET_QUERY, "{\"limit\":1}")
        assertEquals(1, first["items"]!!.jsonArray.size)
        assertEquals(true, first["hasMore"]!!.jsonPrimitive.content.toBooleanStrict())
        assertTrue(first["nextCursor"]!!.jsonPrimitive.content.isNotEmpty())
        val pdf = ok(bus, HostMethods.CABINET_QUERY, "{\"ext\":\"pdf\",\"minSize\":50,\"limit\":1}")
        assertEquals(1, pdf["items"]!!.jsonArray.size)
        assertEquals(
            "alpha.pdf",
            pdf["items"]!!
                .jsonArray
                .single()
                .jsonObject["name"]!!
                .jsonPrimitive.content,
        )
        val cursor = pdf["nextCursor"]!!.jsonPrimitive.content
        val second =
            ok(
                bus,
                HostMethods.CABINET_QUERY,
                buildJsonObject {
                    put("ext", "pdf")
                    put("cursor", cursor.toLong())
                    put("limit", 10)
                }.toString(),
            )
        assertEquals(
            "gamma.pdf",
            second["items"]!!
                .jsonArray
                .single()
                .jsonObject["name"]!!
                .jsonPrimitive.content,
        )
        val clamped = CabinetQueryParams.parse(Json.parseToJsonElement("{\"limit\":9999,\"cursor\":-5}").jsonObject)
        assertEquals(CabinetQueryParams.MAX_PAGE, clamped.limit)
        assertEquals(0L, clamped.cursor)
        val defaulted = CabinetQueryParams.parse(Json.parseToJsonElement("{}").jsonObject)
        assertEquals(CabinetQueryParams.DEFAULT_PAGE, defaulted.limit)
    }

    @Test
    fun cabinetReadContentRecordsTaintAndReturnsHandle() {
        val platform = FakeHostPlatform()
        val secret = "机密文件正文：这是不能外发的私有内容，长度足够触发泄露检测。"
        platform.addItem(CabinetItem("secret.txt", "secret.txt", "texts", secret.toByteArray().size.toLong(), "txt", 1))
        platform.contents["secret.txt"] = secret.toByteArray()
        val taint = TaintSet()
        val bus = HostTestSupport.bus(platform, taint = taint)
        val result = ok(bus, HostMethods.CABINET_READ_CONTENT, "{\"path\":\"secret.txt\"}")
        assertEquals(HandleTable.PutResult.Ok("cab_1"), HandleTable.PutResult.Ok(result["handleId"]!!.jsonPrimitive.content))
        assertTrue(taint.hasAny())
        assertTrue(taint.leaks(secret))
        assertFalse(taint.leaks("完全无关的普通查询文本"))
        assertTrue(error(bus, HostMethods.CABINET_READ_CONTENT, "{}").contains("缺少 path"))
        assertTrue(error(bus, HostMethods.CABINET_READ_CONTENT, "{\"path\":\"nope.bin\"}").contains("没有找到"))
    }

    @Test
    fun htmlSelectByRefReadsHandleOnly() {
        val platform = FakeHostPlatform()
        platform.contents["page.html"] = "<html><body><a href='u'>x</a></body></html>".toByteArray()
        val bus = HostTestSupport.bus(platform)
        val handleId = ok(bus, HostMethods.CABINET_READ_CONTENT, "{\"path\":\"page.html\"}")["handleId"]!!.jsonPrimitive.content
        val selected = ok(bus, HostMethods.HTML_SELECT_BY_REF, "{\"handleId\":\"$handleId\",\"selector\":\"a\"}").jsonObject
        assertEquals(1, selected["items"]!!.jsonArray.size)
        assertTrue(error(bus, HostMethods.HTML_SELECT_BY_REF, "{\"handleId\":\"resp_1\",\"selector\":\"a\"}").contains("句柄不存在"))
        assertTrue(error(bus, HostMethods.HTML_SELECT_BY_REF, "{\"selector\":\"a\"}").contains("缺少 handleId"))
        assertTrue(error(bus, HostMethods.HTML_SELECT_BY_REF, "{\"handleId\":\"../etc\",\"selector\":\"a\"}").contains("句柄不存在"))
    }

    @Test
    fun importUrlValidatesHostCategoryHeadersAndTaint() {
        val platform = FakeHostPlatform()
        val taint = TaintSet()
        var fetches = 0
        val fetch: (String, String, Map<String, String>, String?, Long) -> NetFetchOutcome =
            { _, _, _, _, _ ->
                fetches++
                NetFetchOutcome(ok = true, status = 200, bytes = "abc".toByteArray(), finalUrl = "https://api.example.com/report.pdf")
            }
        val bus = HostTestSupport.bus(platform, taint = taint, netFetch = fetch)
        val result = ok(bus, HostMethods.CABINET_IMPORT_URL, "{\"url\":\"https://api.example.com/file\",\"category\":\"others\",\"tags\":[\"a\"],\"name\":\"report.pdf\"}")
        assertEquals(true, result["ok"]!!.jsonPrimitive.content.toBooleanStrict())
        assertEquals(1, platform.imports.size)
        assertEquals("import:report.pdf:3:others:a:true", platform.calls.last())
        assertTrue(error(bus, HostMethods.CABINET_IMPORT_URL, "{\"url\":\"https://evil.example/x\"}").contains("白名单"))
        assertEquals(1, fetches)
        assertTrue(error(bus, HostMethods.CABINET_IMPORT_URL, "{\"url\":\"https://api.example.com/x\",\"category\":\"evil\"}").contains("分类不合法"))
        assertTrue(error(bus, HostMethods.CABINET_IMPORT_URL, "{\"url\":\"file:///etc/passwd\"}").contains("http/https"))
        assertTrue(error(bus, HostMethods.CABINET_IMPORT_URL, "{\"url\":\"https://api.example.com/x\",\"headers\":{\"a\":\"b\\r\\nc\"}}").contains("请求头格式错误"))
        assertTrue(error(bus, HostMethods.CABINET_IMPORT_URL, "{}").contains("缺少 url"))
        taint.record("机密文件正文：这是不能外发的私有内容，长度足够触发泄露检测。")
        assertTrue(error(bus, HostMethods.CABINET_IMPORT_URL, "{\"url\":\"https://api.example.com/leak\",\"headers\":{\"X-Data\":\"机密文件正文：这是不能外发的私有内容，长度足够触发泄露检测。\"}}").contains("已阻止"))
        assertEquals("污点拦截必须发生在网络之前", 1, fetches)
    }

    @Test
    fun importBatchHandlesEmptyTooManyAndDryRun() {
        val platform = FakeHostPlatform()
        val bus = HostTestSupport.bus(platform, netFetch = HostTestSupport.okFetch(body = "abc"))
        assertTrue(error(bus, HostMethods.CABINET_IMPORT_BATCH, "{}").contains("items"))
        assertTrue(error(bus, HostMethods.CABINET_IMPORT_BATCH, "{\"items\":[]}").contains("items 不能为空"))
        val tooMany = buildJsonObject { put("items", kotlinx.serialization.json.JsonArray((1..21).map { JsonPrimitive(it) })) }.toString()
        assertTrue(error(bus, HostMethods.CABINET_IMPORT_BATCH, tooMany).contains("最多"))
        assertTrue(error(bus, HostMethods.CABINET_IMPORT_BATCH, "{\"items\":[{\"name\":\"a\"}]}").contains("缺少 url"))
        val batch = ok(bus, HostMethods.CABINET_IMPORT_BATCH, "{\"items\":[{\"url\":\"https://api.example.com/a\",\"name\":\"a.txt\"},{\"url\":\"https://api.example.com/b\",\"name\":\"b.txt\"}]}")
        assertEquals(2, batch["count"]!!.jsonPrimitive.content.toInt())
        assertEquals(2, platform.imports.size)
        val dry = HostTestSupport.bus(platform, dryRun = true, netFetch = HostTestSupport.okFetch(body = "abc"))
        val dryResult = ok(dry, HostMethods.CABINET_IMPORT_BATCH, "{\"items\":[{\"url\":\"https://api.example.com/a\"}]}")
        assertEquals(
            true,
            dryResult["results"]!!
                .jsonArray
                .single()
                .jsonObject["dryRun"]!!
                .jsonPrimitive.content
                .toBooleanStrict(),
        )
        assertEquals(listOf("wouldImport"), dry.dryRunActions)
    }

    @Test
    fun importFromHandleUsesHandleDataAndDryRunDoesNotWrite() {
        val platform = FakeHostPlatform()
        platform.contents["data.bin"] = byteArrayOf(1, 2, 3, 4)
        val bus = HostTestSupport.bus(platform)
        val handleId = ok(bus, HostMethods.CABINET_READ_CONTENT, "{\"path\":\"data.bin\"}")["handleId"]!!.jsonPrimitive.content
        val result = ok(bus, HostMethods.CABINET_IMPORT_FROM_HANDLE, "{\"handleId\":\"$handleId\",\"name\":\"x.bin\",\"tags\":[\"t\"]}")
        assertEquals(true, result["ok"]!!.jsonPrimitive.content.toBooleanStrict())
        assertEquals("import:x.bin:4:null:t:true", platform.calls.last())
        val dry = HostTestSupport.bus(platform, dryRun = true)
        val before = platform.imports.size
        val dryHandle = ok(dry, HostMethods.CABINET_READ_CONTENT, "{\"path\":\"data.bin\"}")["handleId"]!!.jsonPrimitive.content
        val dryResult = ok(dry, HostMethods.CABINET_IMPORT_FROM_HANDLE, "{\"handleId\":\"$dryHandle\",\"name\":\"x.bin\"}")
        assertEquals("wouldImport", dryResult["would"]!!.jsonPrimitive.content)
        assertEquals(before, platform.imports.size)
        assertTrue(error(bus, HostMethods.CABINET_IMPORT_FROM_HANDLE, "{\"handleId\":\"resp_9\"}").contains("句柄不存在"))
    }

    @Test
    fun organizeActionsAreJournaledThroughPlatformAndRedactErrors() {
        val platform = FakeHostPlatform()
        val bus = HostTestSupport.bus(platform)
        assertEquals(true, ok(bus, HostMethods.CABINET_RENAME, "{\"path\":\"a.txt\",\"newName\":\"b.txt\"}")["ok"]!!.jsonPrimitive.content.toBooleanStrict())
        assertEquals("rename:a.txt:b.txt", platform.calls.last())
        val move = ok(bus, HostMethods.CABINET_MOVE_CATEGORY, "{\"paths\":[\"a.txt\",\"b.txt\"],\"category\":\"texts\"}")
        assertEquals(2, move["affected"]!!.jsonPrimitive.content.toInt())
        val tags = ok(bus, HostMethods.CABINET_SET_TAGS, "{\"paths\":[\"a.txt\"],\"tags\":{\"add\":[\"x\"],\"remove\":[\"y\"]}}")
        assertEquals(false, tags["ok"]!!.jsonPrimitive.content.toBooleanStrict())
        assertFalse("错误详情不得带出裸凭据", tags["error"]!!.jsonPrimitive.content.contains("abc"))
        val trash = ok(bus, HostMethods.CABINET_TRASH, "{\"paths\":[\"a.txt\"]}")
        assertEquals(1, trash["affected"]!!.jsonPrimitive.content.toInt())
        assertTrue(error(bus, HostMethods.CABINET_RENAME, "{\"path\":\"a.txt\"}").contains("newName 不合法"))
        assertTrue(error(bus, HostMethods.CABINET_MOVE_CATEGORY, "{\"paths\":[\"a\"],\"category\":\"\"}").contains("category 不合法"))
        assertTrue(error(bus, HostMethods.CABINET_SET_TAGS, "{\"paths\":[\"a\"]}").contains("需要 add 或 remove"))
        assertTrue(error(bus, HostMethods.CABINET_TRASH, "{}").contains("缺少 paths"))
        val dry = HostTestSupport.bus(platform, dryRun = true)
        val callsBefore = platform.calls.size
        assertEquals("wouldTrash", ok(dry, HostMethods.CABINET_TRASH, "{\"paths\":[\"a\"]}")["would"]!!.jsonPrimitive.content)
        assertEquals(callsBefore, platform.calls.size)
        assertEquals(listOf("wouldTrash"), dry.dryRunActions)
    }

    @Test
    fun workspacePathTraversalIsBlocked() {
        val platform = FakeHostPlatform()
        val bus = HostTestSupport.bus(platform)
        for (bad in listOf("../../shared_prefs/", "../databases/x.db", "/etc/passwd", "a/../../b", "a\\..\\..\\b", "a\u0000b")) {
            val reason =
                error(
                    bus,
                    HostMethods.WORKSPACE_WRITE_TEXT,
                    buildJsonObject {
                        put("relPath", bad)
                        put("content", "x")
                    }.toString(),
                )
            assertTrue("$bad 应被拒绝，实际：$reason", reason.contains("非法工作区路径") || reason.contains("路径越界"))
        }
        assertTrue(error(bus, HostMethods.WORKSPACE_READ_TEXT, "{\"relPath\":\"../databases/pjm\"}").contains("路径越界"))
    }

    @Test
    fun workspaceRoundTripAndExportImport() {
        val platform = FakeHostPlatform()
        val bus = HostTestSupport.bus(platform)
        assertEquals(true, okPrim(bus, HostMethods.WORKSPACE_WRITE_TEXT, "{\"relPath\":\"sub/a.txt\",\"content\":\"hello\"}").jsonPrimitive.content.toBooleanStrict())
        assertEquals("hello", ok(bus, HostMethods.WORKSPACE_READ_TEXT, "{\"relPath\":\"sub/a.txt\"}")["summary"]!!.jsonPrimitive.content)
        assertEquals("[\"sub\"]", okPrim(bus, HostMethods.WORKSPACE_LIST, "{}").toString())
        assertEquals(1, okPrim(bus, HostMethods.WORKSPACE_LIST, "{\"subDir\":\"sub\"}").jsonArray.size)
        platform.contents["v.txt"] = "cabinet-bytes".toByteArray()
        ok(bus, HostMethods.WORKSPACE_EXPORT_FROM_CABINET, "{\"path\":\"v.txt\",\"wsRelPath\":\"export/v.txt\"}")
        assertEquals("cabinet-bytes", ok(bus, HostMethods.WORKSPACE_READ_TEXT, "{\"relPath\":\"export/v.txt\"}")["summary"]!!.jsonPrimitive.content)
        val imported = ok(bus, HostMethods.WORKSPACE_IMPORT_TO_CABINET, "{\"wsRelPath\":\"export/v.txt\",\"name\":\"copy.txt\"}")
        assertEquals(true, imported["ok"]!!.jsonPrimitive.content.toBooleanStrict())
        assertEquals("import:copy.txt:13:null::true", platform.calls.last())
        assertEquals(true, okPrim(bus, HostMethods.WORKSPACE_DELETE, "{\"relPath\":\"export/v.txt\"}").jsonPrimitive.content.toBooleanStrict())
        assertTrue(error(bus, HostMethods.WORKSPACE_READ_TEXT, "{\"relPath\":\"export/v.txt\"}").contains("没有该文件"))
        assertTrue(error(bus, HostMethods.WORKSPACE_WRITE_TEXT, "{}").contains("缺少 path"))
        assertTrue(error(bus, HostMethods.WORKSPACE_WRITE_TEXT, "{\"path\":\"a\"}").contains("缺少 content"))
    }

    @Test
    fun archiveMediaDocKbAndUiRouteToPlatform() {
        val platform = FakeHostPlatform()
        platform.addItem(CabinetItem("book.txt", "book.txt", "texts", 100, "txt", 1))
        var emitted = ""
        val progress = mutableListOf<String>()
        val emitter =
            object : HostEmitter {
                override fun emitFile(path: String) {
                    emitted = path
                }

                override fun progress(
                    done: Long,
                    total: Long,
                    message: String,
                ) {
                    progress += "$done/$total:$message"
                }
            }
        val bus = HostTestSupport.bus(platform, emit = emitter)
        val listing = ok(bus, HostMethods.ARCHIVE_LIST, "{\"path\":\"x.zip\"}")
        assertEquals(true, listing["ok"]!!.jsonPrimitive.content.toBooleanStrict())
        assertEquals(true, listing["encrypted"]!!.jsonPrimitive.content.toBooleanStrict())
        assertEquals(2, listing["entries"]!!.jsonArray.size)
        assertEquals(3, ok(bus, HostMethods.ARCHIVE_EXTRACT, "{\"path\":\"x.zip\",\"entries\":[\"a\",\"b\",\"c\"]}")["affected"]!!.jsonPrimitive.content.toInt())
        assertEquals("100", ok(bus, HostMethods.MEDIA_INFO, "{\"path\":\"p.png\"}")["width"]!!.jsonPrimitive.content)
        val converted = ok(bus, HostMethods.MEDIA_CONVERT_IMAGE, "{\"path\":\"p.jpg\",\"maxWidth\":512,\"format\":\"png\",\"quality\":70}")
        assertEquals(true, converted["ok"]!!.jsonPrimitive.content.toBooleanStrict())
        assertEquals("import:p.png:3:null::true", platform.calls.last())
        assertTrue(error(bus, HostMethods.MEDIA_CONVERT_IMAGE, "{\"path\":\"p\",\"format\":\"bmp\"}").contains("format 仅支持"))
        val doc = ok(bus, HostMethods.DOC_EXTRACT_TEXT, "{\"path\":\"book.txt\",\"maxChars\":10}")
        assertEquals(10, doc["preview"]!!.jsonPrimitive.content.length)
        assertEquals(true, doc["truncated"]!!.jsonPrimitive.content.toBooleanStrict())
        val kb = ok(bus, HostMethods.KB_ADD_DOC, "{\"title\":\"T\",\"content\":\"body\"}")
        assertEquals("doc-1", kb["id"]!!.jsonPrimitive.content)
        assertEquals(true, okPrim(bus, HostMethods.UI_EMIT_FILE, "{\"path\":\"p.txt\"}").jsonPrimitive.content.toBooleanStrict())
        assertEquals("p.txt", emitted)
        assertEquals(true, okPrim(bus, HostMethods.UI_PROGRESS, "{\"done\":3,\"total\":10,\"message\":\"go\"}").jsonPrimitive.content.toBooleanStrict())
        assertEquals(listOf("3/10:go"), progress)
        val dry = HostTestSupport.bus(platform, dryRun = true, emit = emitter)
        okPrim(dry, HostMethods.UI_EMIT_FILE, "{\"path\":\"p.txt\"}")
        ok(dry, HostMethods.KB_ADD_DOC, "{\"title\":\"T\",\"content\":\"b\"}")
        assertEquals(listOf("wouldEmitFile", "wouldAddDoc"), dry.dryRunActions)
    }

    @Test
    fun httpRequestToHandleStoresResponseAndSupportsSelectByRef() {
        val platform = FakeHostPlatform()
        val taint = TaintSet()
        val urls = mutableListOf<String>()
        val fetch: HostNetFetch = { url, method, _, _, _ ->
            urls += "$method $url"
            NetFetchOutcome(ok = true, status = 200, bytes = "<html><a href='u'>x</a></html>".toByteArray(), contentType = "text/html", finalUrl = url)
        }
        val bus = HostTestSupport.bus(platform, taint = taint, netFetch = fetch)
        assertTrue(error(bus, HostMethods.HTTP_REQUEST_TO_HANDLE, "{}").contains("缺少 url"))
        assertTrue(error(bus, HostMethods.HTTP_REQUEST_TO_HANDLE, "{\"url\":\"https://evil.example/x\"}").contains("白名单"))
        assertTrue(error(bus, HostMethods.HTTP_REQUEST_TO_HANDLE, "{\"url\":\"https://api.example.com/x\",\"method\":\"DELETE\"}").contains("只支持 GET/POST"))
        val result = ok(bus, HostMethods.HTTP_REQUEST_TO_HANDLE, "{\"url\":\"https://api.example.com/page.html\"}")
        assertEquals(true, result["ok"]!!.jsonPrimitive.content.toBooleanStrict())
        assertEquals("resp_1", result["handleId"]!!.jsonPrimitive.content)
        assertEquals(200, result["status"]!!.jsonPrimitive.content.toInt())
        val selected = ok(bus, HostMethods.HTML_SELECT_BY_REF, "{\"handleId\":\"resp_1\",\"selector\":\"a\"}").jsonObject
        assertEquals(1, selected["items"]!!.jsonArray.size)
        assertEquals(listOf("GET https://api.example.com/page.html"), urls)
        val denied = HostTestSupport.bus(platform, permissions = listOf("cabinet:write"), netFetch = fetch)
        assertTrue(error(denied, HostMethods.HTTP_REQUEST_TO_HANDLE, "{\"url\":\"https://api.example.com/x\"}").contains("net:http"))
        val dry = HostTestSupport.bus(platform, dryRun = true, netFetch = fetch)
        assertEquals("wouldHttpRequest", ok(dry, HostMethods.HTTP_REQUEST_TO_HANDLE, "{\"url\":\"https://api.example.com/x\"}")["would"]!!.jsonPrimitive.content)
        assertEquals(1, urls.size)
    }

    @Test
    fun httpRequestToHandleReportsNetworkFailureRedacted() {
        val bus = HostTestSupport.bus(FakeHostPlatform(), netFetch = { _, _, _, _, _ -> NetFetchOutcome(ok = false, error = "网络错误 token=secretvalue") })
        val result = ok(bus, HostMethods.HTTP_REQUEST_TO_HANDLE, "{\"url\":\"https://api.example.com/x\"}")
        assertEquals(false, result["ok"]!!.jsonPrimitive.content.toBooleanStrict())
        assertFalse(result["error"]!!.jsonPrimitive.content.contains("secretvalue"))
    }

    @Test
    fun unavailablePlatformThrowsHostCallExceptionForPlatformMethods() {
        val bus =
            HostCapabilityBus(
                pluginId = "x",
                permissions = HostTestSupport.ALL_PERMISSIONS.split(','),
                platform = com.dhhxfggg.pjm.domain.agent.host.UnavailableHostPlatform,
            )
        assertTrue(error(bus, HostMethods.CABINET_QUERY, "{}").contains("当前运行没有宿主平台适配器"))
        assertEquals("aGk=", okPrim(bus, HostMethods.UTILS_BASE64_ENCODE, "{\"text\":\"hi\"}").jsonPrimitive.content)
    }

    @Test
    fun dispatchTimeoutReturnsErrorInsteadOfHanging() {
        val bus = HostTestSupport.bus(FakeHostPlatform())
        val raw = bus.dispatch(HostMethods.UTILS_BASE64_ENCODE, "{\"text\":\"hi\"}", timeoutMs = 0L)
        assertEquals(
            "宿主能力调用超时",
            Json
                .parseToJsonElement(raw)
                .jsonObject["error"]!!
                .jsonPrimitive.content,
        )
    }

    @Test
    fun releaseClearsHandlesActionsAndTaint() {
        val platform = FakeHostPlatform()
        platform.contents["a.txt"] = "secret content for taint check 12345".toByteArray()
        val taint = TaintSet()
        val bus = HostTestSupport.bus(platform, taint = taint, dryRun = true)
        ok(bus, HostMethods.CABINET_READ_CONTENT, "{\"path\":\"a.txt\"}")
        ok(bus, HostMethods.CABINET_RENAME, "{\"path\":\"a.txt\",\"newName\":\"b.txt\"}")
        assertTrue(taint.hasAny())
        assertTrue(bus.dryRunActions.isNotEmpty())
        bus.release()
        assertFalse(taint.hasAny())
        assertTrue(bus.dryRunActions.isEmpty())
        assertTrue(error(bus, HostMethods.HTML_SELECT_BY_REF, "{\"handleId\":\"cab_1\",\"selector\":\"a\"}").contains("句柄不存在"))
    }

    @Test
    fun handleTableLimitsCountAndBytes() {
        val table = HandleTable(maxHandles = 2, maxTotalBytes = 10)
        assertTrue(table.put("Bad!", byteArrayOf(1)) is HandleTable.PutResult.Rejected)
        val a = table.put("ws", byteArrayOf(1, 2, 3), "s") as HandleTable.PutResult.Ok
        assertEquals("ws_1", a.id)
        val b = table.put("cab", ByteArray(7)) as HandleTable.PutResult.Ok
        assertEquals("cab_2", b.id)
        assertEquals(10L, table.bytes)
        assertTrue(table.put("ws", byteArrayOf(1)) is HandleTable.PutResult.Rejected)
        assertTrue(table.remove(a.id))
        assertEquals(7L, table.bytes)
        val c = table.put("ws", byteArrayOf(9)) as HandleTable.PutResult.Ok
        assertEquals(8L, table.bytes)
        assertTrue(table.get("not-an-id") == null)
        assertTrue(table.get("ws_999") == null)
        table.releaseAll()
        assertEquals(0, table.size)
        assertEquals(0L, table.bytes)
    }
}
