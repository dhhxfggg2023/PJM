package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.canConfirmFolderSelection
import com.dhhxfggg.pjm.domain.util.isCoveredBySafTreeIds
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 目录选择器权限判定的纯 JVM 单测（计入 JaCoCo domain.util 分组）。 */
class FolderSelectionPolicyTest {
    @Test
    fun safOrPrivilegedOrAllFilesAlwaysGrants() {
        assertTrue(canConfirmFolderSelection(true, false, false, false, 34, false))
        assertTrue(canConfirmFolderSelection(false, true, false, false, 34, false))
        assertTrue(canConfirmFolderSelection(false, false, true, false, 34, false))
        assertTrue(canConfirmFolderSelection(false, false, false, true, 34, false))
    }

    @Test
    fun scopedStorageBlocksBareFileApi() {
        assertFalse(canConfirmFolderSelection(false, false, false, false, 34, true))
        assertFalse(canConfirmFolderSelection(false, false, false, false, 29, true))
    }

    @Test
    fun legacyStoragePermissionWorksOnAndroid9AndBelow() {
        assertTrue(canConfirmFolderSelection(false, false, false, false, 28, true))
        assertFalse(canConfirmFolderSelection(false, false, false, false, 28, false))
    }

    @Test
    fun safTreeCoversExactAndSubdirectories() {
        val trees = listOf("primary:Android/data/com.example", "primary:Download")
        assertTrue(isCoveredBySafTreeIds("/storage/emulated/0/Android/data/com.example", trees))
        assertTrue(isCoveredBySafTreeIds("/storage/emulated/0/Android/data/com.example/files", trees))
        assertTrue(isCoveredBySafTreeIds("/sdcard/Download/sub/a.jpg", trees))
        assertFalse(isCoveredBySafTreeIds("/storage/emulated/0/Android/data/com.other", trees))
        assertFalse(isCoveredBySafTreeIds("/storage/emulated/0/Movies/a.mp4", trees))
    }

    @Test
    fun primaryRootCoversWholeSharedStorage() {
        assertTrue(isCoveredBySafTreeIds("/storage/emulated/0/Android/data", listOf("primary:")))
        assertTrue(isCoveredBySafTreeIds("/sdcard/Movies/x.mp4", listOf("primary:/")))
        assertFalse(isCoveredBySafTreeIds("/sdcard/Movies/x.mp4", emptyList()))
    }
}
