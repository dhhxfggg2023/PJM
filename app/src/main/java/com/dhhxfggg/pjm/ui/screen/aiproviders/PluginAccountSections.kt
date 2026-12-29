package com.dhhxfggg.pjm.ui.screen.aiproviders

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.plugin.PjmPluginWireCodec
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.UiText
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.TonalActionButton
import com.dhhxfggg.pjm.ui.component.asString
import com.dhhxfggg.pjm.ui.screen.SettingsCategory
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke

/**
 * 插件档案的账号区：登录状态、设备码授权、退出登录、重新拉取模型目录。
 *
 * 与内置服务的「凭据（API Key）」区互斥：插件档案的 token 由插件自己持有并续期，
 * 宿主只显示登录状态，不提供明文录入或查看。
 */
@Composable
internal fun PluginAccountSection(
    pluginName: String,
    auth: PjmPluginWireCodec.AuthStatus?,
    pending: PjmPluginWireCodec.DeviceAuth?,
    onLogin: () -> Unit,
    onCancelLogin: () -> Unit,
    onLogout: () -> Unit,
    onRefreshModels: () -> Unit,
    accounts: List<PjmPluginWireCodec.PluginAccount> = emptyList(),
    activeId: String? = null,
    accountError: UiText? = null,
    /** 登录状态查询/设备码授权失败原因；null = 无错误 */
    authError: UiText? = null,
    onSelectAccount: (String) -> Unit = {},
    onRemoveAccount: (String) -> Unit = {},
    /** 积分余额；null = 未查或不支持，不展示积分行 */
    credits: Long? = null,
    creditsError: UiText? = null,
    onRefreshCredits: () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val cannotOpenMsg = stringResource(R.string.ai_plugin_open_browser_failed)
    // 设备码到手就用系统浏览器打开授权页：用户不必手抄链接。
    // key 用 verificationUriComplete，正好带上 user_code，打开即完成输入。
    val openBrowser: (String) -> Unit = { url ->
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { AppNoticeBus.warning(title = cannotOpenMsg) }
    }
    // 每次拿到一个新的设备码只自动打开一次；重复组合（切页面返回）不再打断用户。
    LaunchedEffect(pending?.verificationUriComplete) {
        pending?.verificationUriComplete?.let(openBrowser)
    }
    SettingsCategory(title = stringResource(R.string.ai_plugin_account_section)) {
        Column(modifier = Modifier.fillMaxWidth().padding(PjmSpacing.Large)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text =
                        when {
                            pending != null -> stringResource(R.string.ai_plugin_login_waiting)
                            auth == null -> stringResource(R.string.ai_plugin_status_unknown)
                            auth.loggedIn -> stringResource(R.string.ai_plugin_status_logged_in)
                            else -> stringResource(R.string.ai_plugin_status_logged_out)
                        },
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (auth?.loggedIn == true) scheme.primary else scheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (pending != null) {
                    PjmCircularProgress(size = PjmIconSize.Text, strokeWidth = PjmStroke.Emphasis)
                }
            }
            auth?.accountLabel?.takeIf { it.isNotBlank() }?.let { label ->
                Spacer(Modifier.height(PjmSpacing.Hair))
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // 积分余额：未实现 credits.fetch 时有错误说明，拿到点数才展示。
            PluginCreditsRow(credits = credits, creditsError = creditsError, onRefresh = onRefreshCredits)
            // 登录状态/设备码错误：类型化后按当前语言解析，不再直接展示 auth.error。
            authError?.let { error ->
                Spacer(Modifier.height(PjmSpacing.Hair))
                Text(
                    text = error.asString(),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.error,
                )
            }
            pending?.let { info ->
                Spacer(Modifier.height(PjmSpacing.Small))
                Text(
                    text = stringResource(R.string.ai_plugin_device_hint, pluginName),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(PjmSpacing.Hair))
                Text(
                    text = info.userCode,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = scheme.primary,
                )
                Spacer(Modifier.height(PjmSpacing.Hair))
                SelectionContainer {
                    Text(
                        text = info.verificationUriComplete,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(PjmSpacing.Hair))
                Text(
                    text = stringResource(R.string.ai_plugin_device_expiry, info.expiresInSec / 60),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(PjmSpacing.Hair))
                Text(
                    text = stringResource(R.string.ai_plugin_device_done_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                TonalActionButton(
                    text = stringResource(R.string.ai_plugin_reopen_browser),
                    onClick = { openBrowser(info.verificationUriComplete) },
                )
            }
            // 账号池：插件提供多个账号时列出，点击非当前账号即切换
            PluginAccountList(
                accounts = accounts,
                activeId = activeId,
                onSelectAccount = onSelectAccount,
                onRemoveAccount = onRemoveAccount,
            )
            accountError?.let { error ->
                Spacer(Modifier.height(PjmSpacing.Hair))
                Text(
                    text = error.asString(),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.error,
                )
            }
            Spacer(Modifier.height(PjmSpacing.Normal))
            when {
                pending != null -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onCancelLogin)
                        Spacer(Modifier.width(PjmSpacing.Normal))
                        TonalActionButton(text = stringResource(R.string.ai_plugin_refresh_models), onClick = onRefreshModels)
                    }
                }
                auth?.loggedIn == true -> {
                    // 已登录时仍要能再登一个账号：账号池的核心入口。
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TonalActionButton(text = stringResource(R.string.ai_plugin_login_another), onClick = onLogin)
                        Spacer(Modifier.width(PjmSpacing.Normal))
                        TonalActionButton(text = stringResource(R.string.ai_plugin_refresh_models), onClick = onRefreshModels)
                    }
                    Spacer(Modifier.height(PjmSpacing.Small))
                    TextActionButton(text = stringResource(R.string.ai_plugin_logout), onClick = onLogout)
                }
                else -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PrimaryActionButton(text = stringResource(R.string.ai_plugin_login), onClick = onLogin)
                        Spacer(Modifier.width(PjmSpacing.Normal))
                        TonalActionButton(text = stringResource(R.string.ai_plugin_refresh_models), onClick = onRefreshModels)
                    }
                }
            }
        }
    }
}
