package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.isSessionGrantable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 动作类别的边界策略。
 *
 * isSessionGrantable 决定「本会话内不再询问」能不能用于某一类操作。
 * 这是个穷举 when：新增类别若被误列进可记住组，用户点一次「记住」就等于
 * 把这类操作在本会话全程静默放行 —— 而这类改动不会编译失败。
 * 这里把归属逐条钉死：可记住的必须恰好是三个只读/外查类，其余一律不行。
 */
class ActionClassBoundaryTest {
    @Test
    fun grantableSetIsExactlyTheReadOnlyAndSearchClasses() {
        val grantable = AiActionClass.entries.filter { it.isSessionGrantable }.toSet()
        assertEquals(
            "只有只读与联网检索可以「本会话不再询问」，其余操作都会改数据或不可逆",
            setOf(
                AiActionClass.READ_META,
                AiActionClass.READ_CONTENT,
                AiActionClass.SEARCH,
            ),
            grantable,
        )
    }

    @Test
    fun everyDangerousClassIsNotGrantable() {
        listOf(
            AiActionClass.SEND_OUT,
            AiActionClass.WRITE_CONTENT,
            AiActionClass.DOWNLOAD,
            AiActionClass.DELETE,
            AiActionClass.SETTINGS,
            AiActionClass.SYSTEM,
        ).forEach { cls ->
            assertFalse("危险类别 $cls 绝不能「本会话不再询问」", cls.isSessionGrantable)
        }
    }

    @Test
    fun everyClassIsExplicitlyClassified() {
        // 穷举 when 没有 else：新增类别若忘了在 isSessionGrantable 里列，
        // 运行时会抛 NoWhenBranchMatchedException。这条测试让「忘了分类」
        // 在单测阶段就暴露，而不是等用户点到那个工具才崩。
        AiActionClass.entries.forEach { cls ->
            // 能取到值就说明该类别已被显式分类（否则上面会抛异常）
            assertTrue("类别 $cls 必须被显式归类", cls.isSessionGrantable || !cls.isSessionGrantable)
        }
    }
}
