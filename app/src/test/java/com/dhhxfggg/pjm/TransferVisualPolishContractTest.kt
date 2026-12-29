package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** S38 界面实拍问题回归契约：字符串换行、胶囊单行、日期格可见性、禁用原因说明、取回复选框与电脑端缩放。 */
class TransferVisualPolishContractTest {
    @Test
    fun stringResourcesNeverContainLiteralNewlinesInsideTag() {
        for (rel in listOf("src/main/res/values/strings.xml", "src/main/res/values-en/strings.xml")) {
            val raw = File(rel).readText(Charsets.UTF_8)
            val re = Regex("""<string name="([^"]+)">([\s\S]*?)</string>""")
            for (m in re.findAll(raw)) {
                val body = m.groupValues[2]
                assertFalse(
                    "$rel 的 ${m.groupValues[1]} 含字面换行（会被 Android 资源编译折叠成空格），请改用 \\n 转义",
                    body.contains("\n") || body.contains("\r"),
                )
            }
            val confirmBlock = raw.substringAfter("name=\"transfer_push_confirm_msg\"").substringBefore("</string>")
            assertTrue("$rel 的确认弹窗正文必须含 \\n 分行转义", confirmBlock.contains("\\n"))
        }
    }

    @Test
    fun directionUsesSegmentedAndPullFoldersUsePjmCheckbox() {
        val ts = File("src/main/java/com/dhhxfggg/pjm/ui/screen/TransferSettings.kt").readText(Charsets.UTF_8)
        assertTrue("方向二选一必须用语义正确的 PjmSegmented", ts.contains("PjmSegmented(") && ts.contains("import com.dhhxfggg.pjm.ui.component.PjmSegmented"))
        assertFalse("方向切换不应再套一张 SettingsCategory 叠两个胶囊", ts.contains("SettingsCategory(title = stringResource(R.string.transfer_direction))"))
        assertTrue("取回文件夹行必须使用统一 PjmCheckbox（带勾图标）而不是手搓色块", ts.contains("PjmCheckbox("))
        assertFalse("旧的手搓色块 Box 复选框必须移除", ts.substringAfter("private fun FolderRow(").substringBefore("private fun categoryLabelRes").contains("RoundedCornerShape(6.dp)"))
    }

    @Test
    fun pushPanelExplainsWhyStartIsDisabledAndShowsReadableDateCards() {
        val ps = File("src/main/java/com/dhhxfggg/pjm/ui/screen/TransferPushSection.kt").readText(Charsets.UTF_8)
        assertTrue("电脑未连接导致按钮禁用时必须给出明确原因提示", ps.contains("state.pcOnline") && ps.contains("transfer_push_block_pc_offline"))
        assertTrue("未选日期属于普通提示，不应渲染成红色 error 报错", !ps.contains("if (state.selectedDates.isEmpty()) MaterialTheme.colorScheme.error else"))
        assertTrue("未选中日期格必须有可见边界，不能是近乎透明的悬空文字", ps.contains("BorderStroke("))
        assertFalse("分类胶囊必须按每行 4 个显式 chunked 等宽排布，消除 FlowRow weight 不齐", ps.contains("FlowRow("))
    }

    @Test
    fun pjmChipLabelIsSingleLineWithEllipsis() {
        val chip = File("src/main/java/com/dhhxfggg/pjm/ui/component/PjmChip.kt").readText(Charsets.UTF_8)
        assertTrue("PjmChip 文字必须 maxLines = 1 防止折行撑高整行胶囊", chip.contains("maxLines = 1") && chip.contains("TextOverflow.Ellipsis"))
    }

    @Test
    fun linearProgressNeverShowsStopDotInsteadOfTrack() {
        val prog = File("src/main/java/com/dhhxfggg/pjm/ui/component/PjmProgress.kt").readText(Charsets.UTF_8)
        assertTrue("线性进度条必须自绘完整轨道并保留无障碍语义，避免 0% 时只渲染孤立圆点", prog.contains("progressBarRangeInfo") && prog.contains("CircleShape"))
    }

    @Test
    fun pcLinkScriptDeclaresDpiAwarenessAndModernRoundedUi() {
        val scriptFile = File("../tools/pc-link/PJM-Link.ps1")
        val head = scriptFile.readBytes().take(3)
        assertTrue("脚本必须保留 UTF-8 BOM", head == listOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
        val script = scriptFile.readText(Charsets.UTF_8)
        assertTrue("脚本必须声明 Windows DPI 感知，避免 150% 缩放位图拉伸发虚", script.contains("SetProcessDpiAwarenessContext") || script.contains("SetProcessDPIAware"))
        val uiStart = script.indexOf("function Start-MainWindow {")
        val uiBlock = script.substring(uiStart)
        assertTrue("窗体必须启用自动缩放（AutoScaleMode）", uiBlock.contains("AutoScaleMode"))
        assertTrue("必须提供圆角路径绘制以去掉老式直角边框", script.contains("AddArc") || script.contains("GraphicsPath"))
        assertTrue("日志区必须升级为 RichTextBox 以支持分级颜色与舒适内边距", script.contains("class LogBox : RichTextBox") && uiBlock.contains("New-Object PjmUi.LogBox"))
        assertFalse("窗口不应继续写死禁止调整的 FixedSingle 老式窗体", uiBlock.contains("FormBorderStyle = [System.Windows.Forms.FormBorderStyle]::FixedSingle"))
    }
}
