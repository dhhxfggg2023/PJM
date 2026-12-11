package com.dhhxfggg.pjm.debug

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.screen.SettingsButton
import com.dhhxfggg.pjm.ui.theme.LucideIconPack
import kotlinx.coroutines.launch

/**
 * **只在调试版存在**的设置行：一键把示例文件灌进资源柜。
 *
 * release 变体编译的是 `src/release/.../DebugSeedEntry.kt` 里的空实现，
 * 所以正式包里既没有这一行，也没有它背后的代码与素材。
 *
 * ### 为什么需要它
 * 空资源柜什么都测不出来：「总结文件分布」「查找重复图片」「读文件」在空库上
 * 全部返回「没有文件」，看起来像功能坏了。手动导入要过系统文件选择器，
 * 每次调 UI 都得点一遍 —— 这是给开发者的入口，不是给用户的。
 */
@Composable
fun DebugSeedEntry(modifier: Modifier = Modifier) {
    var confirming by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var lastCount by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val doneTemplate = stringResource(R.string.debug_seed_done)

    Column(modifier = modifier.fillMaxWidth()) {
        SettingsButton(
            icon = LucideIconPack.setData,
            title = stringResource(R.string.debug_seed_title),
            // 上一次的结果直接挂在副标题上：灌完不用再去找提示条。
            description =
                when {
                    running -> stringResource(R.string.debug_seed_running)
                    lastCount != null -> stringResource(R.string.debug_seed_last, lastCount ?: 0)
                    else -> stringResource(R.string.debug_seed_desc)
                },
            onClick = { if (!running) confirming = true },
            accent = MaterialTheme.colorScheme.tertiary,
        )
        Text(
            text = stringResource(R.string.debug_seed_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
        )
    }

    if (confirming) {
        PjmAeroDialog(
            onDismissRequest = { if (!running) confirming = false },
            title = stringResource(R.string.debug_seed_title),
            confirmButton = {
                PrimaryActionButton(
                    text = stringResource(R.string.debug_seed_confirm),
                    onClick = {
                        running = true
                        scope.launch {
                            val count = runCatching { DebugSampleSeeder.seed(context) }.getOrDefault(0)
                            running = false
                            lastCount = count
                            confirming = false
                            AppNoticeBus.info(title = doneTemplate.format(count))
                        }
                    },
                )
            },
            dismissButton = {
                TextActionButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = { confirming = false },
                )
            },
        ) {
            Text(
                text = stringResource(R.string.debug_seed_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
