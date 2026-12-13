package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.search.SearchSettings
import com.dhhxfggg.pjm.domain.ai.search.SearchSettingsStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 搜索 Key 不允许明文落盘。
 *
 * AndroidKeyStore 在 JVM/Robolectric 上通常不可用；这条测试要保证的是：
 * 不可用时宁可丢掉 Key，也不能把第三方凭据明文写进 DataStore。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SearchCredentialStorageTest {
    @Test
    fun secretIsNeverWrittenInPlaintext() =
        runBlocking {
            val context: Application = ApplicationProvider.getApplicationContext()
            val secret = "PJM_SEARCH_SECRET_123"
            SearchSettingsStore(context).save(
                SearchSettings(enabled = true, providerId = "tavily", apiKey = secret),
            )

            val dataStoreFile = File(context.filesDir, "datastore/ai_search.preferences_pb")
            assertTrue("保存配置后 DataStore 文件应存在，否则这条断言没有意义", dataStoreFile.exists())
            val raw = dataStoreFile.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse("搜索 Key 必须以密文或空值落盘，不能出现明文", raw.contains(secret))
        }
}
