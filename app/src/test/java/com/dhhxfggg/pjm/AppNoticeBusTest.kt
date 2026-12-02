package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 应用内提示总线的优先级行为。
 *
 * 真实事故：自动密码提示（重要）刚显示，就被随后的「导入完成：成功 1」通用汇总顶掉，
 * 用户完全没看到「密码被自动套用」。原因是 consume() 清空当前值的同时把优先级
 * 保护窗口也清零了，通用汇总于是畅通无阻。
 */
class AppNoticeBusTest {
    private fun notice(
        title: String,
        priority: AppNoticeBus.Priority = AppNoticeBus.Priority.Normal,
        durationMs: Long = 4000L,
    ) = AppNoticeBus.Notice(title = title, priority = priority, durationMs = durationMs)

    @Test
    fun normalNoticeIsShown() {
        AppNoticeBus.clear()
        AppNoticeBus.post(notice("普通"))
        assertEquals("普通", AppNoticeBus.current.value?.title)
    }

    @Test
    fun importantSurvivesFollowingNormalEvenAfterConsume() {
        AppNoticeBus.clear()
        AppNoticeBus.post(notice("已用保存的密码解压", AppNoticeBus.Priority.Important))
        val important = AppNoticeBus.current.value
        // 界面取走后清空当前值 —— 保护窗口必须继续有效
        AppNoticeBus.consume(important)
        assertNull(AppNoticeBus.current.value)
        AppNoticeBus.post(notice("导入完成：成功 1"))
        assertNull(
            "重要提示的保护窗口内，通用汇总不得顶上来",
            AppNoticeBus.current.value,
        )
    }

    @Test
    fun importantCanReplaceNormal() {
        AppNoticeBus.clear()
        AppNoticeBus.post(notice("普通"))
        AppNoticeBus.post(notice("重要", AppNoticeBus.Priority.Important))
        assertEquals("重要", AppNoticeBus.current.value?.title)
    }

    @Test
    fun normalReplacesNormal() {
        AppNoticeBus.clear()
        AppNoticeBus.post(notice("第一条"))
        AppNoticeBus.post(notice("第二条"))
        assertEquals("第二条", AppNoticeBus.current.value?.title)
    }

    @Test
    fun clearResetsProtection() {
        AppNoticeBus.clear()
        AppNoticeBus.post(notice("重要", AppNoticeBus.Priority.Important))
        AppNoticeBus.clear()
        AppNoticeBus.post(notice("普通"))
        assertEquals("清空后保护窗口应解除", "普通", AppNoticeBus.current.value?.title)
    }

    @Test
    fun protectionExpires() {
        AppNoticeBus.clear()
        AppNoticeBus.post(notice("重要", AppNoticeBus.Priority.Important, durationMs = 1L))
        Thread.sleep(20)
        AppNoticeBus.post(notice("普通"))
        assertEquals("保护窗口过期后通用提示可以正常显示", "普通", AppNoticeBus.current.value?.title)
    }
}
