package com.dhhxfggg.pjm

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.AiTokenUsage
import com.dhhxfggg.pjm.ui.screen.chat.ChatUsageFooter
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 聊天上下文占用 UI 展示缓存命中率与节省情况（O6）。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChatUsageFooterTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun showsCacheHitRateWhenCachedTokensPresent() {
        val usage = AiTokenUsage(promptTokens = 1000, completionTokens = 100, cachedTokens = 750)
        composeRule.setContent {
            ChatUsageFooter(
                contextWindow = 8000,
                lastUsage = usage,
                lastRounds = 1,
                totalUsage = usage,
            )
        }
        composeRule
            .onNodeWithText(context.getString(R.string.chat_footer_context, "1.0k", "8.0k", 12), substring = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.chat_footer_cache_hit, "75%"), substring = true)
            .assertIsDisplayed()
    }

    @Test
    fun keepsBasicUsageWhenNoCacheHit() {
        val usage = AiTokenUsage(promptTokens = 1000, completionTokens = 100)
        composeRule.setContent {
            ChatUsageFooter(
                contextWindow = 8000,
                lastUsage = usage,
                lastRounds = 1,
                totalUsage = usage,
            )
        }
        composeRule
            .onNodeWithText(context.getString(R.string.chat_footer_hint, "1.0k", "100", "0"), substring = true)
            .assertIsDisplayed()
    }
}
