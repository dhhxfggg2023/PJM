package com.dhhxfggg.pjm.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.dhhxfggg.pjm.domain.sandbox.SandboxCredentialStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 对话内「补充域名凭据」安全卡片：检测工具回执里的 missingCredentialHost，
 * 用掩码输入框收集凭据并直接加密写入 [SandboxCredentialStore]，
 * **明文绝不进聊天记录或大模型上下文**。
 *
 * 用户点取消或保存后本卡不再弹出；保存失败会提示（不静默吞掉）。
 */
@Composable
fun PluginCredentialPromptHost(
    toolMessages: List<String>,
    onNotice: (String) -> Unit = {},
) {
    var pendingHost by remember { mutableStateOf<String?>(null) }
    var handled by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(toolMessages) {
        for (raw in toolMessages) {
            if (raw in handled) continue
            val host = missingCredentialHostOf(raw) ?: continue
            handled = handled + raw
            pendingHost = host
            break
        }
    }
    val host = pendingHost ?: return
    val context = androidx.compose.ui.platform.LocalContext.current
    PjmCredentialDialog(
        initialHost = host,
        onDismiss = { pendingHost = null },
        onConfirm = { targetHost, secret ->
            pendingHost = null
            val saved = SandboxCredentialStore(context).save(targetHost, secret)
            onNotice(if (saved) "凭据已保存" else "凭据保存失败：密钥库不可用或主机名无效")
        },
    )
}

/** 从工具回执 JSON 中提取 missingCredentialHost；解析失败或没有则返回 null。 */
internal fun missingCredentialHostOf(raw: String): String? =
    runCatching {
        val obj = Json.parseToJsonElement(raw) as? JsonObject
        (obj?.get("missingCredentialHost") as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
    }.getOrNull()
