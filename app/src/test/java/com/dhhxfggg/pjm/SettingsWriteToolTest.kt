package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.tool.SettingsWriteTool
import com.dhhxfggg.pjm.domain.util.SettingsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors

/**
 * AI 写设置的端到端回归：工具落库 → 新实例读回。
 *
 * 判据用「换实例读回」而不是「看同一个对象」，因为 key 写错时同一个对象
 * 可能仍读到内存旧值。这里也钉住越界值必须被拒，而不是静默夹到边界。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SettingsWriteToolTest {
    private val background = Executors.newSingleThreadExecutor()
    private val tempDirs = mutableListOf<File>()
    private var storeScope: CoroutineScope? = null
    private lateinit var tool: SettingsWriteTool
    private lateinit var reader: SettingsManager

    private fun <T> io(block: suspend () -> T): T = background.submit<T> { runBlocking { block() } }.get()

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dir = Files.createTempDirectory("pjm-write-tool-test").toFile()
        tempDirs += dir
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        storeScope = scope
        val store: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = scope) { File(dir, "app_settings.preferences_pb") }
        tool = SettingsWriteTool(SettingsManager(context).apply { useDataStoreForTest(store) })
        reader = SettingsManager(context).apply { useDataStoreForTest(store) }
    }

    @After
    fun tearDown() {
        storeScope?.cancel()
        storeScope = null
        background.shutdownNow()
        tempDirs.forEach { it.deleteRecursively() }
        tempDirs.clear()
    }

    private fun write(
        key: String,
        value: String,
    ): ToolEnvelope =
        io {
            tool.execute(
                mapOf("key" to JsonPrimitive(key), "value" to JsonPrimitive(value)),
            )
        }

    @Test
    fun newlyWritableSettingsPersist() {
        assertTrue("result=${write(Settings.KEY_AI_FONT_SCALE, "1.4")}", write(Settings.KEY_AI_FONT_SCALE, "1.4") is ToolEnvelope.Ok)
        write(Settings.KEY_COVER_REFRESH, "daily")

        val snapshot = io { reader.settings.first() }
        assertEquals(1.4f, snapshot.aiFontScale, 0.001f)
        assertEquals("daily", snapshot.coverRefresh)
    }

    @Test
    fun outOfRangeValueIsRejectedNotClamped() {
        val result = write(Settings.KEY_AI_FONT_SCALE, "9.9")
        assertTrue("越界值必须被拒", result is ToolEnvelope.Error)
        val snapshot = io { reader.settings.first() }
        assertEquals("被拒后不能悄悄写入", 1.0f, snapshot.aiFontScale, 0.001f)
    }

    @Test
    fun forbiddenKeyIsStillRejected() {
        val result = write(Settings.KEY_HIDDEN_NAV_TABS, "chat")
        assertTrue("隐藏页签不该由 AI 改", result is ToolEnvelope.Error)
    }
}
