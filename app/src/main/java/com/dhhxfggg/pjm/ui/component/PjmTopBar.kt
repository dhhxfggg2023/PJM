package com.dhhxfggg.pjm.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.ArrowLeft
import com.composables.icons.lucide.Lucide
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 全应用统一的顶部栏：返回 + 标题/副标题 + 右侧动作。
 *
 * ### 为什么要有这一个组件
 * 主页、设置、聊天、阅读器过去各画各的顶栏：水平内缩 4/12/16 不等、
 * 标题字号混用、返回键有的带底色有的不带。单看每屏都「能用」，
 * 来回切就是「这不是一个应用」。
 *
 * 更要紧的是**阅读器**：它的顶栏底色写死成近黑（`CHROME_BG`），
 * 浅色主题下顶部永远压着一条黑边 —— 这是「硬塞进去」最具体的一处证据。
 * 统一到本组件后，颜色由调用方给，默认跟随主题。
 *
 * ### 这一版只统一结构，不改观感
 * 迁移第一批（阅读器）先用**原来的颜色**调用它，确认像素没变、测试全绿，
 * 下一步再单独把颜色换成主题派生值 —— 一次只改一件事，出问题才定位得到。
 *
 * @param containerColor 底色；默认取主题 surface。压在内容上的页面（阅读器、播放器）
 *   传半透明底色，但**仍然从主题派生**，不要写死颜色。
 * @param contentColor 标题与图标的前景色
 * @param actions 右侧动作区；动作必须是 [PjmIconButton]（受守控件）
 */
@Composable
fun PjmTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .background(containerColor)
                .statusBarsPadding()
                .padding(horizontal = PjmSpacing.Small, vertical = PjmSpacing.Hair),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PjmIconButton(
            icon = Lucide.ArrowLeft,
            contentDescription = stringResource(R.string.action_back),
            onClick = onBack,
            tint = contentColor,
        )
        Column(
            modifier = Modifier.weight(1f).padding(horizontal = PjmSpacing.Hair),
            // 两行文字必须显式分行高与间隔：靠字体自带行高时，
            // 系统字号放大或中英混排会让标题与副标题的行盒相互覆盖。
            verticalArrangement = Arrangement.spacedBy(PjmSpacing.Hairline),
        ) {
            Text(
                text = title,
                color = contentColor,
                style = MaterialTheme.typography.titleSmall,
                lineHeight = TITLE_LINE_HEIGHT,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    color = contentColor.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.labelSmall,
                    lineHeight = SUBTITLE_LINE_HEIGHT,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        actions()
    }
}

/**
 * 标题行高 18sp / 副标题 14sp。
 *
 * 与原来阅读器顶栏的取值**逐像素一致** —— 这次只是把它搬进共用组件，
 * 不改观感。显式行高是必需的：两行文字的容器高度由内容决定，
 * 靠字体默认行高会在系统字号放大时互相压住。
 */
private val TITLE_LINE_HEIGHT = 18.sp

private val SUBTITLE_LINE_HEIGHT = 14.sp
