package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.ContextManager
import com.dhhxfggg.pjm.domain.ai.mood.MoodCodec
import com.dhhxfggg.pjm.domain.ai.mood.MoodPrompt
import com.dhhxfggg.pjm.domain.ai.mood.MoodSignal
import com.dhhxfggg.pjm.domain.ai.mood.MoodSignalStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 「此刻状态」：只在有效期内注入、最多三条、由用户自己写。
 *
 * 这里没有一条测试关于「识别情绪」—— 产品不做那件事。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoodTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val now = 1_700_000_000_000L

    @Before
    fun setUp() {
        runBlocking { MoodSignalStore(context).clear() }
    }

    private fun signal(
        id: String,
        text: String,
        createdAt: Long = now,
    ) = MoodSignal(id = id, text = text, createdAt = createdAt)

    @Test
    fun codecRoundTripsAndSkipsBrokenRows() {
        val raw =
            MoodCodec.encode(
                listOf(signal("a", "想被安慰"), signal("b", "只要结论")),
            )
        val decoded = MoodCodec.decode(raw)
        assertEquals(listOf("想被安慰", "只要结论"), decoded.map { it.text })

        val broken =
            "{\"version\":1,\"signals\":[{\"id\":\"\",\"text\":\"没有 id\"}," +
                "{\"id\":\"ok\",\"text\":\"保留这条\"}]}"
        assertEquals(listOf("保留这条"), MoodCodec.decode(broken).map { it.text })
    }

    @Test
    fun expiredSignalsAreNotActive() {
        val fresh = signal("a", "想被安慰", createdAt = now - 60_000)
        val stale = signal("b", "昨天很累", createdAt = now - MoodSignal.TTL_MS - 1)
        assertTrue(fresh.isActive(now))
        assertFalse(stale.isActive(now))
    }

    @Test
    fun promptSkipsExpiredAndKeepsWithinBudget() {
        assertNotNull(MoodPrompt.render(listOf(signal("a", "想被安慰")), now))
        assertTrue(
            "过期的标记不能继续影响语气",
            MoodPrompt.render(listOf(signal("b", "昨天很累", now - MoodSignal.TTL_MS - 1)), now) == null,
        )

        val block = MoodPrompt.render(listOf(signal("a", "想被安慰")), now)!!
        assertTrue("必须说清这是用户的说明，不是模型的情绪", block.contains("不是你的情绪"))
        assertTrue(block.contains("想被安慰"))

        val long = (1..3).map { signal("m" + it, "很长的状态".repeat(8)) }
        val limited = MoodPrompt.render(long, now)!!
        assertTrue(ContextManager.estimateTokens(limited) <= MoodPrompt.BLOCK_TOKEN_BUDGET)
        assertTrue(
            "超预算时要从后面丢，不能把三条全塞进去",
            limited.lines().count { it.startsWith("- ") } < 3,
        )
    }

    @Test
    fun storeCapsAtThreeAndToggles() =
        runBlocking {
            val store = MoodSignalStore(context)
            store.add("一")
            store.add("二")
            store.add("三")
            store.add("四")
            val all = store.load()
            assertEquals(MoodSignal.MAX_SIGNALS, all.size)
            // 最新的在前，最早那条被挤掉
            assertEquals(listOf("四", "三", "二"), all.map { it.text })

            // 再点一次同一句：移除，而不是加第二条
            store.toggle("四")
            assertEquals(listOf("三", "二"), store.load().map { it.text })

            store.remove(store.load().first().id)
            assertEquals(listOf("二"), store.load().map { it.text })

            store.clear()
            assertTrue(store.load().isEmpty())
        }

    @Test
    fun addDoesNotDuplicateOrRemoveAnExistingSignal() =
        runBlocking {
            val store = MoodSignalStore(context)
            store.add("只要结论")
            store.add("只要结论")
            assertEquals(1, store.load().size)
        }
}
