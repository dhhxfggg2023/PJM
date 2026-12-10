package com.dhhxfggg.pjm.ui.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.dhhxfggg.pjm.ui.navigation.NavTab
import com.dhhxfggg.pjm.ui.theme.IconPack

/** 底栏胶囊本身的高度（不含上下留白与系统导航条） */
val BottomNavBarContentHeight: Dp = 60.dp

/** 胶囊上下的留白 */
val BottomNavBarVerticalPadding: Dp = 10.dp

/**
 * 底栏**上方**额外的渐隐高度。
 *
 * ### 为什么需要它
 * 底栏是透明的（有意：内容铺满整屏、一直滚到底）。但透明意味着内容会**穿透**
 * 显示在底栏后面 —— 实测主页滚到底时「PJM 混淆包」的蓝色图标方块正好套在
 * 「主页」的胶囊里，看起来像画了两个重叠的圆圈。
 *
 * 只在本栏自己那 80dp 高的区域里做渐变是不够的：渐变从「全透明」过渡到
 * 「不透明」需要一段距离，如果这段距离全挤在栏内，那么**渐变起点处的内容
 * 仍然是半可读的** —— 看起来不是「淡出」，而是「糊了一层灰」。
 *
 * 所以往上多留一段专门给渐变用：从这一段的顶端开始淡出，
 * 到胶囊出现时已经完全不透明。内容有足够距离自然地淡走。
 */
val BottomNavBarTopFade: Dp = 28.dp

/**
 * 浮动胶囊式底部导航。
 *
 * 与裸 [androidx.material3.NavigationBar] 的区别：
 *  1. **悬浮**在内容之上（圆角胶囊 + 半透明表面），而不是贴底的一条实心色带；
 *  2. **选中项展开**成「图标 + 文字」的渐变胶囊，未选中只留图标与细字 ——
 *     层次靠形状而非仅靠颜色，弱视用户也能分辨；
 *  3. 保留原有的触感反馈与 `saveState/restoreState` 导航语义（切 Tab 不丢滚动位置）。
 *
 * ### 为什么底下垫一层内容渐隐
 * 底栏本身是**透明**的（这是有意的：内容铺满整屏、一直滚到底，
 * 不会出现「底栏那一条永远是空白壁纸」的割裂感）。
 * 但透明带来一个真实问题：内容滚到底部时，卡片上的图标与文字会**穿透**底栏显示出来，
 * 与选中项的渐变胶囊叠在一起 —— 实测截图里「PJM 混淆包」的蓝色图标方块
 * 正好套在「主页」的胶囊里，看起来像画了两个重叠的圆圈，像界面坏了。
 *
 * 解法不是把底栏改成不透明（那会把整条变成一块色带，回到旧样子），
 * 而是在它**下面**垫一层从透明到页面背景色的竖向渐变：
 * 内容滑到这个区域时自然淡出，底栏的图标与文字始终干净可读。
 *
 * 无障碍：图标带 `contentDescription`；选中项额外用 [Modifier.semantics] 标注 selected。
 */
@Composable
fun BottomNavBar(
    navController: NavHostController,
    iconPack: IconPack,
    visibleTabs: List<NavTab>,
) {
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val haptic = LocalHapticFeedback.current

    // 页签不再硬编码在这三个位置：NavTab 里声明，按用户的隐藏设置过滤。
    // 新增功能页只需在 NavTab 加一项（并补 iconPack 与文案），底栏自动跟上。
    val items = visibleTabs

    // 图标按页签查表：IconPack 是接口，这里不能写死具体实现，只能逐个取。
    fun iconOf(tab: NavTab): ImageVector =
        when (tab) {
            NavTab.HOME -> iconPack.home
            NavTab.DISCOVERY -> iconPack.discovery
            NavTab.CHAT -> iconPack.chat
            NavTab.SETTINGS -> iconPack.settings
        }

    val onNavigate =
        remember(navController, currentRoute) {
            { route: String ->
                if (currentRoute != route) {
                    // 切页签用 ContextClick（#174）：
                    // TextHandleMove 是「光标拖动」的触感，语义不对。
                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                    navController.navigate(route) {
                        popUpTo(navController.graph.startDestinationId) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
            }
        }

    // 整块（含上下留白与上方的渐隐区）用同一个 Box：
    // 渐隐要从胶囊**上方**就开始，否则渐变起点处的内容还是半可读的。
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        // 到胶囊上沿时已经基本不透明 —— 内容在进入胶囊区之前就淡完了
                        0.42f to MaterialTheme.colorScheme.background.copy(alpha = 0.97f),
                        1f to MaterialTheme.colorScheme.background,
                    ),
                ).padding(top = BottomNavBarTopFade)
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = BottomNavBarVerticalPadding),
    ) {
        // 底色直接取页面背景、不加描边与投影，只有选中项的高亮胶囊浮出来，
        // 避免出现「底栏一层、背景一层」的割裂感。
        Surface(
            modifier = Modifier.fillMaxWidth().height(BottomNavBarContentHeight),
            shape = CircleShape,
            color = Color.Transparent,
            border = null,
            shadowElevation = 0.dp,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEach { item ->
                    NavBarItem(
                        modifier = Modifier.weight(1f),
                        icon = iconOf(item),
                        label = stringResource(item.labelRes),
                        selected = currentRoute == item.route,
                        onClick = { onNavigate(item.route) },
                    )
                }
            }
        }
    }
}

@Composable
private fun NavBarItem(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    // 选中胶囊的主色渐变与主按钮共用同一个画刷 —— 两者都是「主色底 + onPrimary 文字」，
    // 各写一份迟早不一致（原来这里写死 PrimaryDark 起点，浅色下白字只有 1.61:1）。
    val gradient = pjmPrimaryBrush()
    val interaction = remember { MutableInteractionSource() }

    val activeProgress by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec =
            spring(
                stiffness = Spring.StiffnessMediumLow,
                dampingRatio = Spring.DampingRatioNoBouncy,
            ),
        label = "nav_pill_progress",
    )

    val animatedTint by animateColorAsState(
        targetValue = if (selected) scheme.onPrimary else scheme.onSurfaceVariant,
        animationSpec = tween(durationMillis = 200),
        label = "nav_item_tint",
    )

    Box(
        // 整格都是点击区域但不画背景：三个 Tab 共用底栏这一张背景，
        // 视觉上是一整条，而不是三块独立按钮。
        modifier =
            modifier
                .fillMaxHeight()
                .clickable(interactionSource = interaction, indication = null, onClick = onClick)
                // 把整格合成一个语义节点并暴露选中态，否则读屏用户听不出当前在哪个 Tab
                .semantics(mergeDescendants = true) {
                    role = Role.Tab
                    this.selected = selected
                    contentDescription = label
                },
        contentAlignment = Alignment.Center,
    ) {
        // 选中胶囊平滑渐变与微缩放（非突变）
        if (activeProgress > 0.001f) {
            Box(
                modifier =
                    Modifier
                        .graphicsLayer {
                            alpha = activeProgress
                            scaleX = 0.88f + 0.12f * activeProgress
                            scaleY = 0.88f + 0.12f * activeProgress
                        }.clip(CircleShape)
                        .background(gradient)
                        .matchParentSize(),
            )
        }
        Column(
            modifier =
                Modifier
                    .clip(CircleShape)
                    .padding(horizontal = 14.dp, vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                // 下方已有同文案的 Text，图标再带 contentDescription 会被 TalkBack 念两遍
                contentDescription = null,
                tint = animatedTint,
                modifier = Modifier.size(21.dp),
            )
            Text(
                text = label,
                color = animatedTint,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}
