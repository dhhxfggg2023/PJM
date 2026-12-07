package com.dhhxfggg.pjm.ui.component

import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider

/**
 * 弹窗正文区的高度上限（#184）。
 *
 * 正文区不再自带 verticalScroll —— 调用方普遍会在里面放 LazyColumn，
 * 同方向嵌套滚动在下一个调用方漏写 heightIn 时会在组合期崩溃。
 * 改由这里统一限高，调用方可以放心放 LazyColumn。
 */
private val CONTENT_MAX_HEIGHT = 420.dp

/**
 * PJM 毛玻璃弹窗容器。
 *
 * 统一入口，替代直接使用 AlertDialog，保证所有弹窗的圆角、磨砂背景与
 * 按钮排布一致。
 *
 * @param onDismissRequest 点击弹窗外部或返回键时的回调
 * @param title 标题，null 表示不显示标题区
 * @param icon 标题上方的图标，null 表示不显示
 * @param confirmButton 主操作按钮
 * @param dismissButton 次要操作按钮，null 表示单按钮弹窗
 * @param content 弹窗正文
 */
@Composable
fun PjmAeroDialog(
    onDismissRequest: () -> Unit,
    title: String? = null,
    icon: (@Composable () -> Unit)? = null,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        // 磨砂设在弹窗自己的 Window 上：作用范围仅随弹窗出现与消失，
        // 不需要 Activity 级别的开关，也不影响弹窗之外的界面。
        //
        // 用 DisposableEffect(window) 而不是 SideEffect：设置窗口属性是一次跨进程的
        // WindowManager 调用，SideEffect 每次成功重组都会重跑一遍；
        // 以 window 为 key 后只在窗口实例变化时执行，离开组合时还要把标志清掉，
        // 否则窗口实例被复用时后续对话框会残留背景模糊。
        //
        // ### 为什么不再用 FLAG_BLUR_BEHIND
        // Activity 根 Surface 是 Color.Transparent，窗口后面没有可模糊的内容；
        // 加上 blurBehindRadius=80 后，主界面在弹窗显示期间被整片渲染成黑色
        // （实测：从外部 intent 分享进应用时，弹窗正常但背后一片黑，
        // 关掉弹窗的瞬间主界面才闪一下）。弹窗本身已有 62% 半透明底色，
        // 视觉上足够把它与下层区分开，不需要窗口级模糊。
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        if (window != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            DisposableEffect(window) {
                // 只保证弹窗自身绘制在 Activity 之上、且不使用透明窗口，
                // 不做背景模糊（见上方说明）。
                window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                window.attributes.blurBehindRadius = 0
                window.setAttributes(window.attributes)
                onDispose {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    window.attributes.blurBehindRadius = 0
                    window.setAttributes(window.attributes)
                }
            }
        }

        Box(
            modifier =
                Modifier
                    .wrapContentWidth()
                    .widthIn(max = 340.dp)
                    .fillMaxWidth(0.85f)
                    .wrapContentHeight()
                    .clip(MaterialTheme.shapes.extraLarge),
        ) {
            // 背景层留出透明度，窗口级磨砂才能透出后面的界面
            Box(
                modifier =
                    Modifier
                        .matchParentSize()
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.62f)),
            )

            // 内容层限高：大字体或大缩放时超出部分改为滚动，不撑破弹窗
            Column(
                modifier =
                    Modifier
                        .padding(20.dp)
                        .fillMaxWidth()
                        .heightIn(max = 620.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (icon != null) {
                    Box(modifier = Modifier.padding(bottom = 16.dp)) { icon() }
                }

                if (title != null) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Black,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(bottom = 16.dp),
                    )
                }

                // fill = false 让内容少于上限时按内容高度收缩，不占满剩余空间
                // 内容**不再**包 verticalScroll（#184）：
                // 两个调用方（PjmDeleteConfirmDialog / PjmDuplicateCompareDialog）
                // 都在内容里放了 LazyColumn —— 同方向嵌套滚动之所以没抛
                // 「Vertically scrollable component was measured with an infinity maximum height」，
                // 完全是因为那两个 LazyColumn 各自写了 heightIn(max = 360/420.dp)。
                // 下一个调用方漏写就会在组合期崩溃。
                // 现在由对话框统一约束内容高度，调用方可以放心放 LazyColumn。
                Box(
                    modifier =
                        Modifier
                            .weight(1f, fill = false)
                            .heightIn(max = CONTENT_MAX_HEIGHT),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        content()
                    }
                }

                Spacer(Modifier.height(24.dp))

                // 按钮纵向全宽排列：缩放后横向并排的按钮容易挤压换行，纵向可避免
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = Color.Transparent,
                    ) {
                        confirmButton()
                    }

                    if (dismissButton != null) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = Color.Transparent,
                        ) {
                            dismissButton()
                        }
                    }
                }
            }
        }
    }
}
