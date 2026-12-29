package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.transfer.CabinetTransferServer
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** 电脑拉手机分页与多分类契约：第 2001 个以后的文件绝不能因默认 2000 上限静默丢失。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TransferServerPagingAndScopeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private var server: CabinetTransferServer? = null

    @After
    fun tearDown() {
        server?.stop()
    }

    private fun entity(
        cat: String,
        n: Int,
        importedAt: Long,
    ) = FileEntity(
        relativePath = "$cat/f$n.jpg",
        name = "f$n.jpg",
        size = 10L,
        category = cat,
        lastModified = importedAt,
        isImage = cat == "images",
        extension = "jpg",
        contentHash = null,
        importedAt = importedAt,
    )

    @Test
    fun offsetPagingReturnsEveryFileBeyondTwoThousand() {
        val root = tmp.newFolder("cab")
        val list = ArrayList<FileEntity>()
        for (i in 0 until 2050) {
            val cat = if (i % 3 == 0) "videos" else "images"
            val e = entity(cat, i, 1_700_000_000_000L + i * 1000L)
            File(root, e.relativePath).apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(1, 2))
            }
            list.add(e)
        }
        val s = CabinetTransferServer(root, { list }, { it.name }, preferredPort = 0)
        assertTrue(s.start())
        server = s
        val all = LinkedHashSet<String>()
        var offset = 0
        var pages = 0
        while (true) {
            val conn = URL("http://127.0.0.1:${s.port}/api/files?categories=images,videos&from=0&to=0&limit=700&offset=$offset").openConnection() as HttpURLConnection
            assertEquals(200, conn.responseCode)
            val arr = JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
            conn.disconnect()
            for (i in 0 until arr.length()) all.add(arr.getJSONObject(i).getString("p"))
            pages++
            if (arr.length() < 700) break
            offset += arr.length()
        }
        assertEquals("2050 条必须分 3 页拉全（而不是只给 2000 条）", 3, pages)
        assertEquals(2050, all.size)
    }

    @Test
    fun categoriesAndDateRangeFilterTogether() {
        val root = tmp.newFolder("cab2")
        val day1 = 1_700_006_400_000L
        val day2 = day1 + 86_400_000L
        val list =
            listOf(
                entity("images", 1, day1),
                entity("videos", 2, day1),
                entity("images", 3, day2),
                entity("audios", 4, day2),
            )
        val s = CabinetTransferServer(root, { list }, { it.name }, preferredPort = 0)
        assertTrue(s.start())
        server = s
        val conn = URL("http://127.0.0.1:${s.port}/api/files?categories=images,videos&from=${day1 - 1000}&to=${day1 + 1000}").openConnection() as HttpURLConnection
        val arr = JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
        conn.disconnect()
        assertEquals(2, arr.length())
        val paths = (0 until arr.length()).map { arr.getJSONObject(it).getString("p") }.toSet()
        assertEquals(setOf("images/f1.jpg", "videos/f2.jpg"), paths)
    }
}
