package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Settings
import com.composables.icons.lucide.ShieldAlert
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 权限申请页：列出缺失的高危权限，并直接跳系统设置。
 *
 * 用途是个人自用场景，不做权限用途讲解的展开页，只给「缺什么、去哪儿开」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionScreen(
    onOpenSettings: () -> Unit,
    onSkip: (() -> Unit)? = null,
) {
    Scaffold { paddingValues ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(PjmSpacing.Panel)
                    .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = Lucide.ShieldAlert,
                contentDescription = null,
                modifier = Modifier.size(100.dp),
                tint = MaterialTheme.colorScheme.error,
            )

            Spacer(modifier = Modifier.height(32.dp))

            Text(
                text = stringResource(R.string.permission_header),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Black,
                textAlign = TextAlign.Center,
            )

            Spacer(modifier = Modifier.height(PjmSpacing.ScreenGutter))

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors =
                    CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f),
                    ),
                shape = MaterialTheme.shapes.large,
            ) {
                Column(
                    modifier = Modifier.padding(PjmSpacing.Large),
                    verticalArrangement = Arrangement.spacedBy(PjmSpacing.ScreenGutter),
                ) {
                    Text(
                        text = stringResource(R.string.permission_msg_1),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Bold,
                    )

                    Text(
                        text = stringResource(R.string.permission_msg_2),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }

            Spacer(modifier = Modifier.height(48.dp))

            // 「去设置」是这一页唯一的主操作，走主操作档（渐变/胶囊圆角/图标间距统一）。
            PrimaryActionButton(
                text = stringResource(R.string.action_open_settings),
                icon = Lucide.Settings,
                onClick = onOpenSettings,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(64.dp),
            )

            if (onSkip != null) {
                Spacer(modifier = Modifier.height(PjmSpacing.Normal))
                // 「跳过」是放弃主操作的出口，弱化到文字档。
                TextActionButton(
                    text = stringResource(R.string.action_skip_permission),
                    onClick = onSkip,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
