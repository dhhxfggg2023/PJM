package com.dhhxfggg.pjm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.CabinetCategories
import com.dhhxfggg.pjm.domain.util.CabinetPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch

/**
 * getNextCabinetPath 并发安全回归测试。
 *
 * 旧实现用 while(candidate.exists()) 轮询追加 (1)/(2)：并发导入两个同名文件时，
 * 两者会拿到同一目标路径，后者覆盖前者并让数据库两行塌缩成一行。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CabinetPathsTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun sameNameDifferentCalls_produceDistinctPaths() {
        val a = CabinetPaths.getNextCabinetPath(context, CabinetCategories.CAT_VIDEOS, "movie.mp4", 1000L)
        val b = CabinetPaths.getNextCabinetPath(context, CabinetCategories.CAT_VIDEOS, "movie.mp4", 1000L)
        assertNotEquals("同名文件必须拿到不同的物理路径", a.absolutePath, b.absolutePath)
        assertEquals("扩展名必须保留", "mp4", a.extension)
        assertEquals("分类目录必须保留", CabinetCategories.CAT_VIDEOS, a.parentFile?.name)
    }

    /**
     * 越界路径必须被拒。
     *
     * `File(root, "../../databases/pjm.db")` 是裸拼接：File 本身不消解 `..`，
     * 但后续的 `exists()` / `readBytes()` 会 —— 于是读到的是聊天数据库、凭据文件、日志。
     *
     * 库里的 relativePath 是受控的，所以这条当前**不可**从模型触发；
     * 但 `getFileByRelativePath` 是公开 API，安全性不该外包给
     * 「调用方保证参数合法」这个不成文约定。
     */
    @Test
    fun pathOutsideCabinetIsRejected() {
        var thrown = false
        try {
            CabinetPaths.getFileByRelativePath(context, "../databases/pjm.db")
        } catch (e: java.io.IOException) {
            thrown = true
        }
        assertTrue("越出资源柜的路径必须被拒绝", thrown)
    }

    @Test
    fun deepPathOutsideCabinetIsRejected() {
        var thrown = false
        try {
            CabinetPaths.getFileByRelativePath(context, "texts/../../shared_prefs/ai_credential_store.xml")
        } catch (e: java.io.IOException) {
            thrown = true
        }
        assertTrue("越出资源柜的路径必须被拒绝", thrown)
    }

    @Test
    fun normalPathInsideCabinetIsAccepted() {
        val file = CabinetPaths.getFileByRelativePath(context, "texts/a.txt")
        assertTrue("资源柜内的正常路径必须能拿到", file.absolutePath.contains("pjm_vault"))
    }

    /** 实体入口 getFileFromEntity 同样必须拒绝越界 relativePath，不能只做裸拼接。 */
    @Test
    fun getFileFromEntityRejectsEscapingPathAndResolvesNestedPath() {
        val escapingEntity =
            FileEntity(
                relativePath = "sub/../../outside_vault.txt",
                name = "outside_vault.txt",
                size = 16L,
                category = "texts",
                lastModified = 1_700_000_000_000L,
                isImage = false,
                extension = "txt",
                contentHash = null,
            )
        val outsideError =
            runCatching { CabinetPaths.getFileFromEntity(context, escapingEntity) }.exceptionOrNull()
        assertTrue(
            "getFileFromEntity 必须拒绝越出 pjm_vault 的 relativePath，实际异常：$outsideError",
            outsideError is java.io.IOException,
        )

        val nestedEntity = escapingEntity.copy(relativePath = "texts/nested/note.txt")
        val resolved = CabinetPaths.getFileFromEntity(context, nestedEntity).canonicalFile
        val root = CabinetPaths.cabinetRoot(context).canonicalFile
        assertTrue(
            "库内嵌套相对路径必须定位到 pjm_vault 内对应文件",
            resolved.path.startsWith(root.path + File.separator) && resolved.name == "note.txt",
        )
    }

    /**
     * 并发第一次建分类目录时，每个调用方返回前目录必须已经存在。
     *
     * 旧实现先登记「已建」再 mkdirs：后到的线程看到登记就返回，
     * 紧接着写文件会撞上还不存在的目录，表现为批量导入随机少一条。
     */
    @Test
    fun concurrentFirstUseCreatesDirectoryBeforeReturning() =
        runBlocking {
            val category = "race_" + System.nanoTime()
            val start = CountDownLatch(1)
            val failures =
                (1..64)
                    .map { index ->
                        async(Dispatchers.IO) {
                            start.await()
                            runCatching {
                                val dir = CabinetPaths.getCategoryDir(context, category)
                                File(dir, "file-$index.txt").writeText("x")
                            }.exceptionOrNull()
                        }
                    }.also { start.countDown() }
                    .awaitAll()
                    .filterNotNull()

            assertTrue("并发建目录时不能有写入失败", failures.isEmpty())
        }
}
