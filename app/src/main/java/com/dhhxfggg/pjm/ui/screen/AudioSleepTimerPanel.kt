package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.SleepTimerController
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 定时关闭的档位：(分钟, 首数)。最后一项两项都是 0，表示关闭。
 *
 * 分钟制和按首数制本来互斥（设一个就清另一个），所以放进同一个滚轮：
 * 分成两个滚轮，用户还得先想「该拨哪一边」。
 */
private val SLEEP_OPTIONS: List<Pair<Int, Int>> =
    listOf(
        15 to 0,
        30 to 0,
        45 to 0,
        60 to 0,
        90 to 0,
        0 to 1,
        0 to 3,
        0 to 5,
        0 to 10,
        0 to 0,
    )

/**
 * 滚轮一行的高度。
 *
 * 30dp 一行、整块露 5 行（上下各两行淡影，中间那行是选中项）：
 * 只露 3 行时停在列表两端就只剩 2 行，读不出「上下还有没有档位」；
 * 5 行还能顺手把整块顶得更高 —— 手指不用够到屏幕最下沿。
 */
private val SLEEP_WHEEL_ROW = 30.dp

/** 滚轮中间那行的位置：整块高 5 行时是中点 */
private const val SLEEP_WHEEL_VISIBLE_ROWS = 5

/**
 * 定时关闭：一个上下拨的档位轮。
 *
 * ### 为什么是滚轮而不是一排按钮
 * 九档并排只能靠压字号塞进一行，看着就像一排标签；
 * 滚轮一次只露三行、中间那行就是选中项，上下拨到哪就是哪 ——
 * 这是闹钟、计时器这类「从固定的几档里挑一个」的通用形态，不用逐个扫过去。
 *
 * ### 为什么停手才写状态
 * 拖动过程中会连续跨过好几档，每跨一档写一次会让下面那颗入口胶囊的字来回跳。
 * 停手写一次，与「停在哪就是哪个」的直觉一致。
 *
 * 面板自己不收起：下面那颗胶囊就是它的开关（展开时是主色高亮），
 * 再点一次收起，系统返回也先收面板。
 */
@Composable
internal fun SleepTimerPanel(
    state: SleepTimerController.State,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val initialIndex =
        remember(state.minutes, state.songs) {
            SLEEP_OPTIONS
                .indexOfFirst { it.first == state.minutes && it.second == state.songs }
                .takeIf { it >= 0 } ?: SLEEP_OPTIONS.lastIndex
        }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val rowPx = with(LocalDensity.current) { SLEEP_WHEEL_ROW.toPx() }
    val haptic = LocalHapticFeedback.current

    // 正对着中线的是第几行（拖动中是小数）。用滚动位置算，**不读 layoutInfo**：
    // layoutInfo 是布局阶段的产物，在 item 里读拿到的永远是上一帧（首帧为空），
    // 结果是整轮所有档位都一样淡 —— 第一版就是这么错的。
    val centerPosition by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex + listState.firstVisibleItemScrollOffset / rowPx }
    }

    // 滚轮每跨过一行给一次触感：与底栏胶囊、聊天发送同一档反馈
    LaunchedEffect(listState) {
        snapshotFlow { centerPosition.roundToInt() }
            .distinctUntilChanged()
            .drop(1)
            .collect { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    }

    // 停手才落库。第一次 isScrollInProgress=false 必须丢掉：
    // 面板展开动画期间视口还不到 3 行高，那时算出的中间项是错的，
    // 直接写进去会把用户原来的定时改掉。
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .distinctUntilChanged()
            .drop(1)
            .collect { scrolling ->
                if (scrolling) return@collect
                val (minutes, songs) = SLEEP_OPTIONS[centerPosition.roundToInt().coerceIn(SLEEP_OPTIONS.indices)]
                when {
                    minutes > 0 -> SleepTimerController.setMinutes(minutes)
                    songs > 0 -> SleepTimerController.setSongs(songs)
                    else -> SleepTimerController.clear()
                }
            }
    }

    Box(
        modifier =
            modifier
                .clip(AppShapes.card)
                // 底色取 surfaceVariant 的三分之一（与分段选择器的轨道同一口径）：
                // 面板属于页面内容，不该看起来是压在内容上的另一层 ——
                // 那正是被换掉的浮窗给人的感觉。也不能用 onSurface 的透明度：
                // 深色主题下这一页的底是纯黑，几个百分点的白压上去等于没画。
                .background(scheme.surfaceVariant.copy(alpha = 0.35f))
                .padding(horizontal = PjmSpacing.Compact, vertical = PjmSpacing.Small),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().height(SLEEP_WHEEL_ROW * SLEEP_WHEEL_VISIBLE_ROWS),
            contentAlignment = Alignment.Center,
        ) {
            // 中间那一行的选中带：滚轮靠它读出「现在停在哪」
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(SLEEP_WHEEL_ROW)
                        .clip(AppShapes.item)
                        .background(scheme.primary.copy(alpha = 0.14f)),
            )
            LazyColumn(
                state = listState,
                // 上下各留两行：第一项和最后一项也能停到中线
                contentPadding = PaddingValues(vertical = SLEEP_WHEEL_ROW * (SLEEP_WHEEL_VISIBLE_ROWS / 2)),
                flingBehavior = rememberSnapFlingBehavior(listState),
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(SLEEP_OPTIONS) { index, option ->
                    // 离中线越远越淡越小：滚轮的「深度」全靠这个，不然五行一样重。
                    // 两行之内线性衰减，再远就压到最低档（不再继续变淡，否则等于消失）
                    val distance = abs(index - centerPosition).coerceAtMost(2f)
                    val weight = 1f - distance / 2f
                    Box(
                        modifier = Modifier.fillMaxWidth().height(SLEEP_WHEEL_ROW),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text =
                                when {
                                    option.first > 0 -> stringResource(R.string.sleep_timer_minutes_short, option.first)
                                    option.second > 0 -> stringResource(R.string.sleep_timer_songs_short, option.second)
                                    else -> stringResource(R.string.sleep_timer_off)
                                },
                            color = scheme.onSurface.copy(alpha = 0.22f + 0.78f * weight),
                            fontSize = (13f + 5f * weight).sp,
                            fontWeight = if (weight > 0.5f) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
