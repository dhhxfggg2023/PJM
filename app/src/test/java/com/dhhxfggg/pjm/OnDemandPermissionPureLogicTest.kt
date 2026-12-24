package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.service.SongCountGate
import com.dhhxfggg.pjm.domain.service.TakeoverNotifications
import com.dhhxfggg.pjm.domain.util.canConfirmFolderSelection
import com.dhhxfggg.pjm.domain.util.isCoveredBySafTreeIds
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 按需权限相关的**纯 JVM** 逻辑测试（不用 Robolectric，确保 JaCoCo 真实计入行覆盖）。
 */
class OnDemandPermissionPureLogicTest {
    @Test
    fun takeoverRestrictedOnlyWhenActiveAndNoReadChannel() {
        assertFalse(TakeoverNotifications.isTakeoverPermissionRestricted(isEnabled = false, managedCount = 3, hasPrivilegedChannel = false, canReadMedia = false))
        assertFalse(TakeoverNotifications.isTakeoverPermissionRestricted(isEnabled = true, managedCount = 0, hasPrivilegedChannel = false, canReadMedia = false))
        assertFalse(TakeoverNotifications.isTakeoverPermissionRestricted(isEnabled = true, managedCount = 1, hasPrivilegedChannel = false, canReadMedia = true))
        assertTrue(TakeoverNotifications.isTakeoverPermissionRestricted(isEnabled = true, managedCount = 1, hasPrivilegedChannel = false, canReadMedia = false))
        assertFalse(TakeoverNotifications.isTakeoverPermissionRestricted(isEnabled = true, managedCount = 1, hasPrivilegedChannel = true, canReadMedia = false))
    }

    @Test
    fun canConfirmFolderSelectionRequiresRealAccess() {
        assertTrue(canConfirmFolderSelection(true, false, false, false, 34, false))
        assertTrue(canConfirmFolderSelection(false, true, false, false, 34, false))
        assertTrue(canConfirmFolderSelection(false, false, true, false, 34, false))
        assertTrue(canConfirmFolderSelection(false, false, false, true, 34, false))
        assertFalse(canConfirmFolderSelection(false, false, false, false, 34, false))
        assertFalse(canConfirmFolderSelection(false, false, false, false, 29, true))
        assertTrue(canConfirmFolderSelection(false, false, false, false, 28, true))
        assertFalse(canConfirmFolderSelection(false, false, false, false, 28, false))
        assertFalse(canConfirmFolderSelection(false, false, false, false, 33, true))
    }

    @Test
    fun safTreeCoverageMatchesRootAndSubtreePrefixes() {
        assertTrue(isCoveredBySafTreeIds("/storage/emulated/0/Download", listOf("primary:")))
        assertTrue(isCoveredBySafTreeIds("/storage/emulated/0", listOf("primary:")))
        assertTrue(isCoveredBySafTreeIds("/storage/emulated/0/Android/data", listOf("primary:Android/data")))
        assertTrue(isCoveredBySafTreeIds("/storage/emulated/0/Android/data/tv.danmaku.bili", listOf("primary:Android/data/tv.danmaku.bili")))
        assertFalse(isCoveredBySafTreeIds("/storage/emulated/0/Android/data/other.app", listOf("primary:Android/data/tv.danmaku.bili")))
        assertFalse(isCoveredBySafTreeIds("/storage/emulated/0/Android/data", listOf("AAAA-BBBB:Android/data")))
        assertFalse(isCoveredBySafTreeIds("/storage/emulated/0/Android/data", emptyList()))
    }

    @Test
    fun songCountGateMergesDuplicateSignalsButKeepsDistinctTracks() {
        val gate = SongCountGate(windowMs = 250L)
        assertTrue(gate.shouldCount(0, 1, 1000L))
        assertFalse("同一次播放完成的重复信号在窗口内必须合并", gate.shouldCount(0, 1, 1100L))
        assertTrue("不同曲目下标变化代表真正切到了下一首", gate.shouldCount(1, 2, 1150L))
        assertTrue("超过合并窗后同向信号可再次计数（如单曲循环）", gate.shouldCount(1, 2, 2000L))
        gate.reset()
        assertTrue("reset 后必须立即允许计数", gate.shouldCount(1, 2, 2010L))
    }
}
