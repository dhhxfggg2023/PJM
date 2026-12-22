package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.audio.AudioEffectScope
import com.dhhxfggg.pjm.domain.audio.SystemScopeStatus
import com.dhhxfggg.pjm.domain.audio.systemChainWanted
import com.dhhxfggg.pjm.domain.audio.systemScopeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 生效范围状态文案的判定回归：系统链是否已挂载必须同时看实际挂载结果与设置意图。
 *
 * 旧实现只看 `attached` 与均衡总开关：旁路对比释放系统链时会被误报成「设备不支持」，
 * 而「均衡关、只有低音开启」且挂载失败时又被误报成「总开关关闭、暂未挂载」。
 */
class AudioScopeStatusTest {
    @Test
    fun inAppScopeNeverReportsSystemStatus() {
        for (attached in listOf(false, true)) {
            for (bypassing in listOf(false, true)) {
                assertEquals(
                    SystemScopeStatus.IN_APP,
                    systemScopeStatus(AudioEffectScope.PJM_ONLY, attached, eqEnabled = true, bassGainDb = 6.0, bypassing = bypassing),
                )
            }
        }
    }

    @Test
    fun attachedSystemChainShowsAttachedWhenNotBypassing() {
        assertEquals(
            SystemScopeStatus.ATTACHED,
            systemScopeStatus(AudioEffectScope.ALL_APPS, attached = true, eqEnabled = true, bassGainDb = 0.0, bypassing = false),
        )
        assertEquals(
            SystemScopeStatus.ATTACHED,
            systemScopeStatus(AudioEffectScope.ALL_APPS, attached = true, eqEnabled = false, bassGainDb = 6.0, bypassing = false),
        )
    }

    @Test
    fun bypassReleasingSystemChainIsPausedNotUnsupported() {
        // 旁路期间 AudioSettings 会释放系统链（attached=false），但这是主动暂停而非设备不支持
        assertEquals(
            SystemScopeStatus.PAUSED_BY_BYPASS,
            systemScopeStatus(AudioEffectScope.ALL_APPS, attached = false, eqEnabled = true, bassGainDb = 0.0, bypassing = true),
        )
        assertEquals(
            SystemScopeStatus.PAUSED_BY_BYPASS,
            systemScopeStatus(AudioEffectScope.ALL_APPS, attached = false, eqEnabled = false, bassGainDb = 6.0, bypassing = true),
        )
    }

    @Test
    fun bypassWithNothingToPauseIsIdle() {
        assertEquals(
            SystemScopeStatus.IDLE,
            systemScopeStatus(AudioEffectScope.ALL_APPS, attached = false, eqEnabled = false, bassGainDb = 0.0, bypassing = true),
        )
    }

    @Test
    fun failedAttachmentReportsUnsupportedForBassOnlyToo() {
        // 均衡关闭但低音 > 0：系统链仍被需要，挂载失败必须报不支持而不是「总开关关闭」
        assertEquals(
            SystemScopeStatus.UNSUPPORTED,
            systemScopeStatus(AudioEffectScope.ALL_APPS, attached = false, eqEnabled = false, bassGainDb = 9.0, bypassing = false),
        )
        assertEquals(
            SystemScopeStatus.UNSUPPORTED,
            systemScopeStatus(AudioEffectScope.ALL_APPS, attached = false, eqEnabled = true, bassGainDb = 0.0, bypassing = false),
        )
    }

    @Test
    fun nothingRequestedIsIdleEvenIfNotAttached() {
        assertEquals(
            SystemScopeStatus.IDLE,
            systemScopeStatus(AudioEffectScope.ALL_APPS, attached = false, eqEnabled = false, bassGainDb = 0.0, bypassing = false),
        )
    }

    @Test
    fun chainWantedMirrorsClampAndBypassRules() {
        assertTrue(systemChainWanted(eqEnabled = true, bassGainDb = 0.0, bypassing = false))
        assertTrue(systemChainWanted(eqEnabled = false, bassGainDb = 6.0, bypassing = false))
        assertFalse(systemChainWanted(eqEnabled = false, bassGainDb = 0.0, bypassing = false))
        assertFalse("负值经夹取为 0，不应请求系统链", systemChainWanted(eqEnabled = false, bassGainDb = -3.0, bypassing = false))
        assertFalse("NaN 经夹取为 0", systemChainWanted(eqEnabled = false, bassGainDb = Double.NaN, bypassing = false))
        assertFalse("旁路期间不请求", systemChainWanted(eqEnabled = true, bassGainDb = 6.0, bypassing = true))
    }
}
