package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.SessionGrants
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「本次会话内不再询问」的授权边界。
 *
 * 原来的实现是一份**进程级**的工具名集合：在 A 会话点「本次允许」之后，
 * 切到 B 会话做同类操作也不再询问。这条测试钉住文案承诺的语义：
 * 授权只属于它被授予的那个会话。
 */
class SessionGrantsTest {
    @Test
    fun grantInOneSessionDoesNotLeakToAnother() {
        val grants = SessionGrants()
        grants.grant("session-a", "rename_file")

        assertTrue(grants.isGranted("session-a", "rename_file"))
        assertFalse("另一个会话不能复用这次授权", grants.isGranted("session-b", "rename_file"))
        assertFalse("同一会话里的别的工具不受影响", grants.isGranted("session-a", "other_tool"))
    }

    @Test
    fun forgetDropsOnlyThatSession() {
        val grants = SessionGrants()
        grants.grant("session-a", "rename_file")
        grants.grant("session-b", "rename_file")

        grants.forget("session-a")

        assertFalse(grants.isGranted("session-a", "rename_file"))
        assertTrue("删 A 会话不该动 B 会话的授权", grants.isGranted("session-b", "rename_file"))
    }

    @Test
    fun clearDropsEverything() {
        val grants = SessionGrants()
        grants.grant("session-a", "rename_file")
        grants.grant("session-b", "rename_file")

        grants.clear()

        assertFalse(grants.isGranted("session-a", "rename_file"))
        assertFalse(grants.isGranted("session-b", "rename_file"))
    }
}
