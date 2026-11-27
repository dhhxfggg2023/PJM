package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.shizuku.EmbeddedPrivilegedIo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「用电脑 adb 启动内置特权服务」这条路径的可用性判定。
 *
 * 背景：工作资料 / 多用户下 getStartCommand 会写出 /storage/emulated/10/... 的路径，
 * 但 adb shell 固定以 user 0 身份执行。实测（emulator-5556, API 34）：
 *   adb shell cat /storage/emulated/10/Android/data/<pkg>/files/start.sh
 *   -> cat: ... Permission denied
 * 也就是说，路径拼得再对用户也用不了这条命令。旧实现只判断「脚本文件是否写成」，
 * 于是工作资料下照样弹出一条命令，用户复制去执行必然失败，且界面上没有任何提示。
 *
 * 这里钉住两个契约：
 *  1. 非主用户 => 一律不可用（与外部存储是否可用无关）；
 *  2. 主用户 + 外部存储可用 => 可用（不误伤正常场景）。
 */
class AdbStartAvailabilityTest {
    @Test
    fun canStartViaAdb_primaryUserWithStorage_isAvailable() {
        assertTrue(EmbeddedPrivilegedIo.canStartViaAdb(isSystemUser = true, hasExternalStorage = true))
    }

    @Test
    fun canStartViaAdb_primaryUserWithoutStorage_isUnavailable() {
        // getExternalFilesDir 返回 null（存储未挂载/被移除）时脚本根本没写出来
        assertFalse(EmbeddedPrivilegedIo.canStartViaAdb(isSystemUser = true, hasExternalStorage = false))
    }

    @Test
    fun canStartViaAdb_secondaryUser_isUnavailableEvenWithStorage() {
        // 关键回归：工作资料下存储完全正常，但 adb 以 user 0 执行读不到，
        // 必须仍然判为不可用，否则界面会给出必然失败的指引。
        assertFalse(EmbeddedPrivilegedIo.canStartViaAdb(isSystemUser = false, hasExternalStorage = true))
    }

    @Test
    fun canStartViaAdb_secondaryUserWithoutStorage_isUnavailable() {
        assertFalse(EmbeddedPrivilegedIo.canStartViaAdb(isSystemUser = false, hasExternalStorage = false))
    }
}
