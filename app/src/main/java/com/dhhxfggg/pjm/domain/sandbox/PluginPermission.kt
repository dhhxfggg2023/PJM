package com.dhhxfggg.pjm.domain.sandbox

import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass

/**
 * 插件 manifest 的声明式权限与动作类别推导。
 *
 * 权限是**审批卡展示**与**动态工具危险度推导**的单一事实来源；
 * 真正的网络/凭据边界仍由 [SandboxHttpPolicy] / [SandboxHttpFetcher] 按 manifest 的
 * `allow_hosts` 与 `credential_hosts` 执行，不依赖这个列表做运行期放行。
 */
object PluginPermission {
    const val NET_HTTP = "net:http"
    const val NET_CREDENTIAL = "net:credential"
    const val CABINET_READ_META = "cabinet:read_meta"
    const val CABINET_READ_CONTENT = "cabinet:read_content"
    const val CABINET_WRITE = "cabinet:write"
    const val CABINET_DELETE = "cabinet:delete"
    const val WORKSPACE_RW = "workspace:rw"
    const val ARCHIVE_RW = "archive:rw"
    const val MEDIA_PROCESS = "media:process"
    const val KB_WRITE = "kb:write"
    const val STORAGE_KV = "storage:kv"
    const val UI_EMIT = "ui:emit"
    const val SHIZUKU_FS = "shizuku:fs"

    val ALL: Set<String> =
        setOf(
            NET_HTTP,
            NET_CREDENTIAL,
            CABINET_READ_META,
            CABINET_READ_CONTENT,
            CABINET_WRITE,
            CABINET_DELETE,
            WORKSPACE_RW,
            ARCHIVE_RW,
            MEDIA_PROCESS,
            KB_WRITE,
            STORAGE_KV,
            UI_EMIT,
            SHIZUKU_FS,
        )

    /** 按最严一档推导动态工具的动作类别；删除/系统级权限永不静默放行。 */
    fun actionClassOf(permissions: List<String>): AiActionClass =
        when {
            SHIZUKU_FS in permissions -> AiActionClass.SYSTEM
            CABINET_DELETE in permissions -> AiActionClass.DELETE
            NET_HTTP in permissions && CABINET_WRITE in permissions -> AiActionClass.DOWNLOAD
            CABINET_WRITE in permissions || KB_WRITE in permissions || WORKSPACE_RW in permissions || ARCHIVE_RW in permissions -> AiActionClass.WRITE_CONTENT
            CABINET_READ_CONTENT in permissions || MEDIA_PROCESS in permissions -> AiActionClass.READ_CONTENT
            else -> AiActionClass.READ_META
        }

    /** 审批卡要点的纯文本版本（无 Context 依赖），与 InstallPluginTool 的展示口径一致。 */
    fun approvalHighlightTextsOf(plugin: SandboxPlugin): List<String> {
        val hosts = plugin.normalizedAllowHosts().sorted()
        val creds = plugin.normalizedCredentialHosts().sorted()
        return listOf(
            "插件：" + plugin.name.ifBlank { plugin.id },
            "说明：" + plugin.description.ifBlank { "（未填写）" },
            "版本：" + plugin.version,
            "权限：" + plugin.permissions.joinToString("、"),
            if (hosts.isEmpty()) "可访问主机：无" else "可访问主机：" + hosts.joinToString("、"),
            if (creds.isEmpty()) "凭据主机：无" else "凭据主机：" + creds.joinToString("、"),
        )
    }

    /** 权限 Diff：升级安装时高亮新增项，不能只平铺全部清单让用户盲点确认。 */
    data class Diff(
        val added: List<String>,
        val removed: List<String>,
    ) {
        val hasExpansion: Boolean get() = added.isNotEmpty()
    }

    fun diff(
        old: SandboxPlugin?,
        new: SandboxPlugin,
    ): Diff {
        if (old == null) return Diff(emptyList(), emptyList())
        val oldAll = old.normalizedAllowHosts() + old.normalizedCredentialHosts()
        val newAll = new.normalizedAllowHosts() + new.normalizedCredentialHosts()
        val addedHosts = (newAll - oldAll).sorted().map { "net:http:$it" }
        val addedCreds = (new.normalizedCredentialHosts() - old.normalizedCredentialHosts()).sorted().map { "net:credential:$it" }
        val addedPerms = (new.permissions.toSet() - old.permissions.toSet()).sorted()
        return Diff(
            added = (addedPerms + addedHosts + addedCreds).distinct(),
            removed = (old.permissions.toSet() - new.permissions.toSet()).sorted(),
        )
    }
}
