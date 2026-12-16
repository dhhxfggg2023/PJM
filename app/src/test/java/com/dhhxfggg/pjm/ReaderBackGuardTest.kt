package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 阅读器层内返回守卫：目录/搜索/设置面板是层内页面栈，系统返回必须先关面板而不是退出阅读器。
 * 与 SettingsBackGuardTest 一样，这是源码级配置守卫；行为由 Robolectric/设备手工验证覆盖。
 */
class ReaderBackGuardTest {
    private val source: String by lazy {
        val file = File("src/main/java/com/dhhxfggg/pjm/ui/screen/ReaderScreen.kt")
        assertTrue("找不到阅读器源文件：${file.absolutePath}", file.isFile)
        file.readText(Charsets.UTF_8)
    }

    @Test
    fun readerBackHandlerClosesPanelsBeforeExiting() {
        assertTrue("阅读器必须注册系统返回处理", source.contains("BackHandler("))
        val start = source.indexOf("BackHandler(")
        val block = source.substring(start, source.indexOf("\n    }", start) + 1)
        assertTrue("返回必须先关搜索面板", block.contains("showSearch = false"))
        assertTrue("返回必须先关目录面板", block.contains("showToc = false"))
        assertTrue("返回必须先关设置面板", block.contains("showSettings = false"))
    }
}
