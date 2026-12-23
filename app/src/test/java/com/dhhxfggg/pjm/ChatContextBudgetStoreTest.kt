package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.ChatContextBudget
import com.dhhxfggg.pjm.domain.ai.ChatContextBudgetStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 聊天上下文经济性预算的持久化与窗口换算（O6）。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChatContextBudgetStoreTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        // DataStore 按 Context 缓存，清回默认档，避免影响同进程其他测试
        runBlocking { ChatContextBudgetStore(context).saveMode(ChatContextBudget.Mode.STANDARD).join() }
    }

    @Test
    fun defaultIsStandardAndPersistsAcrossStoreInstances() =
        runBlocking {
            val store = ChatContextBudgetStore(context)
            assertEquals(ChatContextBudget.Mode.STANDARD, store.loadMode())
            assertEquals(32_768, ChatContextBudget.historyBudget(ChatContextBudget.Mode.STANDARD, 128_000))

            store.saveMode(ChatContextBudget.Mode.ECONOMY).join()
            assertEquals(ChatContextBudget.Mode.ECONOMY, ChatContextBudgetStore(context).loadMode())
            assertEquals(16_384, ChatContextBudget.historyBudget(ChatContextBudget.Mode.ECONOMY, 128_000))
        }

    @Test
    fun followWindowUsesModelWindowAndEconomyCapsIt() {
        assertEquals(96_000, ChatContextBudget.historyBudget(ChatContextBudget.Mode.FOLLOW_WINDOW, 128_000))
        assertEquals(16_384, ChatContextBudget.historyBudget(ChatContextBudget.Mode.ECONOMY, 128_000))
        assertEquals(0, ChatContextBudget.historyBudget(ChatContextBudget.Mode.FOLLOW_WINDOW, null))
        assertEquals(0, ChatContextBudget.historyBudget(ChatContextBudget.Mode.ECONOMY, null))
        assertEquals(0, ChatContextBudget.historyBudget(ChatContextBudget.Mode.ECONOMY, 0))
        assertEquals(0, ChatContextBudget.historyBudget(ChatContextBudget.Mode.ECONOMY, -8))
    }

    @Test
    fun followWindowIsClampedToAbsoluteMax() {
        assertEquals(
            ChatContextBudget.ABSOLUTE_HISTORY_CAP,
            ChatContextBudget.historyBudget(ChatContextBudget.Mode.FOLLOW_WINDOW, 1_000_000),
        )
    }

    @Test
    fun cachedTokensHitRateIsExposedOnUsage() {
        val usage =
            com.dhhxfggg.pjm.domain.ai.AiTokenUsage(
                promptTokens = 1000,
                completionTokens = 100,
                cachedTokens = 750,
            )
        assertEquals(0.75f, usage.cacheHitRate, 0.001f)
        assertEquals(0f, com.dhhxfggg.pjm.domain.ai.AiTokenUsage.NONE.cacheHitRate, 0.001f)
    }
}
