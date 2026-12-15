package com.dhhxfggg.pjm

import android.content.Context
import android.util.Base64
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.data.repository.FileRepositoryImpl
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.tool.MediaInfoTool
import com.dhhxfggg.pjm.domain.util.CabinetPaths
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 媒体信息工具的查找路径契约。
 *
 * 它按路径/显示名取一条记录，不能为了找一条文件把整个资源柜读进内存 ——
 * 数万条实体在低端机上就是一次明显的卡顿。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaInfoToolTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var daoRepo: FileRepositoryImpl
    private lateinit var tool: MediaInfoTool

    /** 包一层：一旦有人读取 allFiles 就直接失败，钉住「不得整库加载」 */
    private class NoFullScanRepository(
        private val delegate: FileRepository,
    ) : FileRepository by delegate {
        override val allFiles: Flow<List<FileEntity>>
            get() = error("MediaInfoTool 不能读取 allFiles（会加载整库索引）")
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        daoRepo = FileRepositoryImpl(context, db.fileDao(), db.takeoverJobDao())
        tool = MediaInfoTool(context, NoFullScanRepository(daoRepo))
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun storedImage(
        relativePath: String = "images/a.png",
        name: String = "a.png",
    ): FileEntity {
        val bytes = Base64.decode(TINY_PNG, Base64.DEFAULT)
        val entity =
            FileEntity(
                relativePath = relativePath,
                name = name,
                size = bytes.size.toLong(),
                category = "images",
                lastModified = 1_700_000_000_000,
                isImage = true,
                extension = "png",
                contentHash = null,
            )
        runBlocking { db.fileDao().upsertAll(listOf(entity)) }
        val file = CabinetPaths.getFileFromEntity(context, entity)
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        return entity
    }

    @Test
    fun lookupByRelativePath_doesNotLoadTheWholeLibrary() =
        runBlocking {
            val entity = storedImage()
            val result = tool.execute(mapOf("path" to JsonPrimitive(entity.relativePath)))

            assertTrue("应命中资源柜里的图片：$result", result is ToolEnvelope.Ok)
            val payload = (result as ToolEnvelope.Ok).payload.jsonObject
            assertEquals(entity.relativePath, payload["path"]!!.jsonPrimitive.content)
            assertEquals("images", payload["category"]!!.jsonPrimitive.content)
            assertEquals(entity.name, payload["name"]!!.jsonPrimitive.content)
        }

    @Test
    fun lookupByDisplayName_alsoDoesNotLoadTheWholeLibrary() =
        runBlocking {
            val entity = storedImage(relativePath = "images/renamed.png", name = "显示名.png")
            val result = tool.execute(mapOf("path" to JsonPrimitive(entity.name)))

            assertTrue("按显示名也要能找到：$result", result is ToolEnvelope.Ok)
            val payload = (result as ToolEnvelope.Ok).payload.jsonObject
            assertEquals(entity.relativePath, payload["path"]!!.jsonPrimitive.content)
        }

    @Test
    fun missingFile_isReportedAsError() =
        runBlocking {
            val result = tool.execute(mapOf("path" to JsonPrimitive("images/not-there.png")))
            assertTrue("不存在的文件必须报错而不是返回空载荷", result is ToolEnvelope.Error)
        }

    private companion object {
        const val TINY_PNG =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
    }
}
