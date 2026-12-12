package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.DocumentPositionStore
import com.dhhxfggg.pjm.domain.util.SettingsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors

/**
 * 状态持久化：写进去的值必须能被**新实例**读回来。
 *
 * 这一类回归的麻烦之处是它不会报错：界面上表现为「重进 App 设置又变回默认」，
 * 或者「PDF 每次都从第 1 页开始」，没有任何异常可抓。
 * 所以判据写成「写入 → 换一个实例读回」，而不是「写完再看同一个对象的字段」——
 * 后者连 key 写错都发现不了（同一个对象可能读的是内存里的旧值）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SettingsPersistenceTest {
    private val background = Executors.newSingleThreadExecutor()
    private val tempDirs = mutableListOf<File>()
    private var storeScope: CoroutineScope? = null

    @After
    fun tearDown() {
        storeScope?.cancel()
        storeScope = null
        background.shutdownNow()
        tempDirs.forEach { it.deleteRecursively() }
        tempDirs.clear()
    }

    /** DataStore 的读写一律放后台线程：Robolectric 主 Looper 是 PAUSED，两者互等会死锁。 */
    private fun <T> io(block: suspend () -> T): T = background.submit<T> { runBlocking { block() } }.get()

    private fun newStore(): DataStore<Preferences> {
        val dir = Files.createTempDirectory("pjm-persist-test").toFile()
        tempDirs += dir
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        storeScope = scope
        return PreferenceDataStoreFactory.create(scope = scope) { File(dir, "app_settings.preferences_pb") }
    }

    @Test
    fun libraryViewMode_themeAndFontScale_surviveNewInstance() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val store = newStore()
        val writer = SettingsManager(context).apply { useDataStoreForTest(store) }
        io {
            writer.updateStringSetting(SettingsManager.KEY_FILE_VIEW_MODE, "list")
            writer.updateIntSetting(SettingsManager.KEY_GRID_SPAN_COUNT, 3)
            writer.updateStringSetting(SettingsManager.KEY_THEME, "dark")
            writer.updateFloatSetting(SettingsManager.KEY_AI_FONT_SCALE, 1.25f)
        }

        // 换一个实例读：模拟重进页面/重建依赖图之后读到的值
        val reader = SettingsManager(context).apply { useDataStoreForTest(store) }
        val snapshot = io { reader.settings.first() }

        assertEquals("库的列表/网格必须重进不重置", "list", snapshot.fileViewMode)
        assertEquals("网格列数必须记住", 3, snapshot.gridSpanCount)
        assertEquals("主题必须记住", "dark", snapshot.theme)
        assertEquals("AI 文字大小必须记住", 1.25f, snapshot.aiFontScale, 0.001f)
    }

    @Test
    fun pdfPagePosition_survivesNewRead() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val key = "others/PJM_20260101_120000.pdf"

        DocumentPositionStore.savePage(context, key, 7)
        assertEquals("PDF 页码必须记住（重进不回到第 1 页）", 7, DocumentPositionStore.pageOf(context, key))
        assertEquals("没读过的文档从第 1 页开始", 0, DocumentPositionStore.pageOf(context, "others/never-opened.pdf"))
    }
}
