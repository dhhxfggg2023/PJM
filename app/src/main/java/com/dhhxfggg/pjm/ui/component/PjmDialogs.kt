package com.dhhxfggg.pjm.ui.component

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
        properties =
            DialogProperties(
                // 关键：**不要**设 usePlatformDefaultWidth = false。
                //
                // 那个参数会让弹窗窗口铺满整个屏幕。窗口自身带一层背景，
                // 铺满后这层背景盖住了 Activity（实测弹窗显示期间弹窗之外整片黑，
                // 关掉弹窗瞬间主界面才闪回来）。设为默认宽度后窗口只包裹弹窗内容，
                // 窗口背景的暴露面积随之消失。
                //
                // 弹窗宽度由下方 Box 的 fillMaxWidth(0.85f) 控制，不依赖窗口宽度。
                usePlatformDefaultWidth = true,
                // 去掉 Compose 自带的半透明黑遮罩：弹窗已有实底，不需要再压一层黑。
                scrimAlpha = 0f,
            ),
    ) {
        // 弹窗窗口自身的属性设置。作用范围仅随弹窗出现与消失。
        //
        // 用 DisposableEffect(window) 而不是 SideEffect：设置窗口属性是一次跨进程的
        // WindowManager 调用，SideEffect 每次成功重组都会重跑一遍；
        // 以 window 为 key 后只在窗口实例变化时执行，离开组合时还要把标志清掉，
        // 否则窗口实例被复用时后续对话框会残留属性。
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        if (window != null) {
            DisposableEffect(window) {
                // **必须连同 FLAG_DIM_BEHIND 一起清掉，只把 dimAmount 设 0 不够。**
                //
                // 实测 dumpsys 显示弹窗窗口属性是 `fl=DIM_BEHIND`：
                // dimAmount=0 只是把「变暗程度」设为 0，但 DIM_BEHIND 这个标志仍会让
                // 窗口系统在该窗口后面铺一层遮罩。本应用 Activity 根 Surface 透明时，
                // 那层遮罩透出来就是整片黑（弹窗之外全黑、关掉瞬间主界面才闪回来）。
                //
                // 顺带清掉 FLAG_BLUR_BEHIND：没有可模糊的内容时它同样渲染成黑色，
                // 且 blurBehindRadius 需要 API 31（minSdk 24），这里干脆不再设置它。
                window.clearFlags(
                    WindowManager.LayoutParams.FLAG_DIM_BEHIND or
                        WindowManager.LayoutParams.FLAG_BLUR_BEHIND,
                )
                window.attributes.dimAmount = 0f
                // 弹窗窗口自身背景也置透明：内容自己画圆角与底色
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
                window.setAttributes(window.attributes)
                onDispose {
                    window.clearFlags(
                        WindowManager.LayoutParams.FLAG_DIM_BEHIND or
                            WindowManager.LayoutParams.FLAG_BLUR_BEHIND,
                    )
                    window.attributes.dimAmount = 0f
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
            // 背景层接近不透明。
            //
            // 这里原先是 alpha=0.62，理由是「窗口级磨砂可以透出后面的界面」——
            // 但 Activity 根 Surface 是 Color.Transparent，弹窗后面并没有界面，
            // 透出来的是纯黑：白色 surface 与黑色一混合，底色变成中灰（约 #9E9E9E），
            // 而正文用的是 onSurface（近黑）—— 深字压在中灰上对比度只剩 3:1 左右，
            // 字与色块糊在一起（实测分享确认框就是这样）。
            //
            // 现在既没有窗口磨砂、背后也没有内容，半透明只带来对比度损失，
            // 因此改为接近不透明，让文字回到正常可读的对比度。
            Box(
                modifier =
                    Modifier
                        .matchParentSize()
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.97f)),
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
