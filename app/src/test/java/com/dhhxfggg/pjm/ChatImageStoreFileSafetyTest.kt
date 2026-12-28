package com.dhhxfggg.pjm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.ChatImageStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * S20d：聊天图存储的文件名边界与缓存失效回归测试。
 *
 * 旧实现直接 File(root, name) 拼接：数据库/恢复来源的 localName 或 imagePath 若含 `../`，
 * load/file 能读到 chat_images 目录外的兄弟文件，delete 能把目录外的文件删掉。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatImageStoreFileSafetyTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun traversalNamesCannotReadWriteOrDeleteOutsideDirectory() {
        val store = ChatImageStore(context)
        val root = File(context.filesDir, "chat_images").apply { mkdirs() }
        val outside = File(context.filesDir, "outside_secret_" + System.nanoTime() + ".jpg")
        outside.writeBytes(byteArrayOf(9, 8, 7))
        try {
            val escape = "../" + outside.name
            assertNull("load 不得越界读目录外文件", store.load(escape))
            assertNull("file 不得越界返回目录外文件", store.file(escape))
            store.delete(escape)
            assertTrue("delete 不得越界删目录外文件", outside.exists())
            val nested = File(root, "nested").apply { mkdirs() }
            val nestedFile = File(nested, "inner.jpg").apply { writeBytes(byteArrayOf(1, 1)) }
            assertNull("子目录里的文件不能当合法附图名", store.load("nested/inner.jpg"))
            assertFalse("合法附图名只能指向 chat_images 根下直接文件", store.file("nested/inner.jpg") == nestedFile)
        } finally {
            outside.delete()
        }
    }

    @Test
    fun savedImageIsReadableAndInvalidatedByDeleteAndClear() {
        val store = ChatImageStore(context)
        val body = ByteArray(64) { it.toByte() }
        val name = store.save(body)
        assertTrue("保存应返回文件名", !name.isNullOrBlank())
        assertArrayEquals("第一次读取应与写入一致", body, store.load(name!!))
        assertArrayEquals("第二次读取（命中缓存）应与写入一致", body, store.load(name))
        store.delete(name)
        assertNull("删除后缓存不得复活", store.load(name))
        val second = store.save(body)!!
        assertArrayEquals(body, store.load(second))
        store.clearAll()
        assertNull("清空后缓存不得复活", store.load(second))
    }
}
