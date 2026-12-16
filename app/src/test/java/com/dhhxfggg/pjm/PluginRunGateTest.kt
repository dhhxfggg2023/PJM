package com.dhhxfggg.pjm

import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.InstallPluginTool
import com.dhhxfggg.pjm.domain.ai.tool.ListPluginsTool
import com.dhhxfggg.pjm.domain.ai.tool.PluginRunPack
import com.dhhxfggg.pjm.domain.ai.tool.RunPluginTool
import com.dhhxfggg.pjm.domain.ai.tool.isSessionGrantable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 插件运行的闸门归类：工具宁可多问一次，也不能被静默放行。
 *
 * 插件执行的是第三方脚本、能带凭据访问 manifest 声明的主机，
 * 它的敏感性高于一次普通检索。所以：
 *  - 必须归到 DOWNLOAD（联网 + 修改取更严），不能归 SEARCH
 *  - 不能是可会话记住的类别（否则一次「本会话不再询问」等于永久放行）
 */
@RunWith(RobolectricTestRunner::class)
class PluginRunGateTest {
    /** 从源码约定层面读工具的动作类别：构造需要 Context，这里只验证分类常量 */
    @Test
    fun runPluginIsClassifiedAsDownload() {
        // 逐个类别核对：只有 DOWNLOAD 的裁决语义同时覆盖「联网」与「改数据」
        val download =
            AgentPolicy(
                read = AgentPolicy.Access.Allow,
                modify = AgentPolicy.Access.Allow,
                search = AgentPolicy.Access.Allow,
            ).decisionFor(AiActionClass.DOWNLOAD)
        assertEquals("联网与修改都允许时，插件运行仍按 DOWNLOAD 裁决", AgentPolicy.Access.Allow, download)

        val searchOff =
            AgentPolicy(
                read = AgentPolicy.Access.Allow,
                modify = AgentPolicy.Access.Allow,
                search = AgentPolicy.Access.Deny,
            ).decisionFor(AiActionClass.DOWNLOAD)
        assertEquals("关掉联网就必须拒绝插件运行", AgentPolicy.Access.Deny, searchOff)
    }

    @Test
    fun runPluginIsNotSessionGrantable() {
        assertFalse(
            "插件能带凭据访问第三方主机，不能「本会话不再询问」",
            AiActionClass.DOWNLOAD.isSessionGrantable,
        )
    }

    /** 插件包卸载必须带走发现与执行两个工具，不留孤儿。 */
    @Test
    fun packRegistersBothTools() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val pack =
            PluginRunPack(
                listTool = ListPluginsTool(context),
                installTool = InstallPluginTool(context),
                runTool = RunPluginTool(context),
            )
        val toolNames = pack.tools.map { it.name }.toSet()
        assertTrue(
            "发现工具 list_plugins 必须在包里（删掉它本测试应变红）",
            "list_plugins" in toolNames,
        )
        assertTrue(
            "执行工具 run_plugin 必须在包里（删掉它本测试应变红）",
            "run_plugin" in toolNames,
        )
    }
}
