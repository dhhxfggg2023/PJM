package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.search.PublicOnlyDns
import com.dhhxfggg.pjm.domain.ai.search.SearchProvider
import com.dhhxfggg.pjm.domain.ai.search.SearchSettings
import com.dhhxfggg.pjm.domain.ai.search.WebUrlGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** S26：纯搜索协议与安全边界属于 :core:domain（零 Android/Compose 依赖） */
class SearchProtocolModulePurityTest {
    @Test
    fun pureSearchProtocolLivesInCoreDomain() {
        val core = File("../core/domain/src/main/kotlin/com/dhhxfggg/pjm/domain/ai/search")
        val symbols =
            listOf(
                "SearchApi.kt",
                "SearchResponseParsers.kt",
                "PageExtractors.kt",
                "SearchProvider.kt",
                "SearchSettings.kt",
                "WebUrlGuard.kt",
                "PublicOnlyDns.kt",
            )
        symbols.forEach { name ->
            assertTrue("$name 必须迁入 :core:domain", File(core, name).isFile)
            assertFalse("$name 不得留在 :app", File("src/main/java/com/dhhxfggg/pjm/domain/ai/search/$name").exists())
            val text = File(core, name).readText(Charsets.UTF_8)
            assertFalse("$name 不得依赖 Android SDK", text.contains("import android."))
            assertFalse("$name 不得依赖 Compose", text.contains("import androidx.compose"))
        }
        assertEquals("deepseek", SearchProvider.DEEPSEEK.id)
        assertEquals(null, SearchSettings().providerId)
        assertTrue(WebUrlGuard.check("http://127.0.0.1/secret") is WebUrlGuard.Verdict.Rejected)
        assertTrue(PublicOnlyDns() is okhttp3.Dns)
    }
}
