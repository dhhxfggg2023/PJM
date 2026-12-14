package com.dhhxfggg.pjm.ui.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R

/**
 * 应用内统一的调节滑条，横竖两种朝向共用一份实现。
 *
 * 不用 Material 默认 Slider：那根 4dp 轨道 + 两侧留白 + 默认波纹，
 * 放在设置页里显得又厚又碎，跟播放器的进度条也不是一套视觉。
 * 这里只用一条细轨 + 一个圆点，点按/拖动都能改值，尺寸和配色跟着主题走。
 *
 * @param vertical true = 纵轴推子：值从下往上增大（均衡器那种 5 根并排的推子），
 *               false = 横轴滑条（默认，设置页里那种一行一根的）。
 *               两种朝向的语义（progressBarRangeInfo / setProgress）完全一致，
 *               读屏用户不会因为朝向不同而听到不同的行为。
 * @param modifier 横轴下本组件自己会 fillMaxWidth + 固定 30dp 高；
 *                 纵轴下高度由调用方给（推子多长由布局决定），宽度默认填满调用方给的列宽，
 *                 使推子宽度与列宽一致、命中区与视觉尺寸对齐。
 */
@Composable
fun PjmSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChangeFinished: (() -> Unit)? = null,
    enabled: Boolean = true,
    vertical: Boolean = false,
) {
    val latestValue by rememberUpdatedState(value)
    val latestChange by rememberUpdatedState(onValueChange)
    val latestFinished by rememberUpdatedState(onValueChangeFinished)
    val primary = MaterialTheme.colorScheme.primary
    val inactive = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val knobFill = MaterialTheme.colorScheme.surface
    val sliderLabel = stringResource(R.string.cd_adjust_slider)
    // 区间跨度供语义/手势/绘制共用，避免三处各算一遍导致读屏值与视觉值不一致
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f

    Canvas(
        modifier =
            modifier
                .then(if (vertical) Modifier else Modifier.fillMaxWidth().height(30.dp))
                // 读屏用户靠语义调节：直接报告真实区间与当前值，setProgress 回调与点按/拖动
                // 共用同一份 onValueChange + onValueChangeFinished，视觉和读屏不会各走一套逻辑。
                // 朝向只影响「手指往哪边推」，不改语义数据。
                .semantics(mergeDescendants = true) {
                    contentDescription = sliderLabel
                    progressBarRangeInfo = ProgressBarRangeInfo(latestValue, valueRange)
                    setProgress { target ->
                        val newValue = target.coerceIn(valueRange.start, valueRange.endInclusive)
                        latestChange(newValue)
                        latestFinished?.invoke()
                        true
                    }
                }.pointerInput(enabled, valueRange, vertical) {
                    if (!enabled) return@pointerInput
                    val pad = KNOB_INSET.toPx()
                    detectTapGestures { offset ->
                        // 纵推子把命中区限制在轨道中心附近，避免点到相邻推子的列
                        if (vertical && kotlin.math.abs(offset.x - size.width / 2f) > TAP_SLOP.toPx()) return@detectTapGestures
                        // 横轴：x 从左往右算；纵轴：y 从下往上算（屏幕坐标向下为正，所以要取反）
                        val f =
                            if (vertical) {
                                val usable = (size.height - pad * 2).coerceAtLeast(1f)
                                ((size.height - pad - offset.y) / usable).coerceIn(0f, 1f)
                            } else {
                                val usable = (size.width - pad * 2).coerceAtLeast(1f)
                                ((offset.x - pad) / usable).coerceIn(0f, 1f)
                            }
                        latestChange(valueRange.start + span * f)
                        latestFinished?.invoke()
                    }
                }.pointerInput(enabled, valueRange, vertical) {
                    if (!enabled) return@pointerInput
                    val pad = KNOB_INSET.toPx()

                    // 触点 → 值：两个朝向只在「量哪条边、从哪头算」上不同，换算完都归一到 0..1
                    fun emitAt(position: Offset) {
                        val f =
                            if (vertical) {
                                val usable = (size.height - pad * 2).coerceAtLeast(1f)
                                ((size.height - pad - position.y) / usable).coerceIn(0f, 1f)
                            } else {
                                val usable = (size.width - pad * 2).coerceAtLeast(1f)
                                ((position.x - pad) / usable).coerceIn(0f, 1f)
                            }
                        latestChange(valueRange.start + span * f)
                    }

                    if (vertical) {
                        detectVerticalDragGestures(
                            onDragStart = { emitAt(it) },
                            onDragEnd = { latestFinished?.invoke() },
                            onDragCancel = { latestFinished?.invoke() },
                        ) { change, _ ->
                            if (kotlin.math.abs(change.position.x - size.width / 2f) > TAP_SLOP.toPx()) return@detectVerticalDragGestures
                            // 纵轴必须消费竖直方向的位移，否则手势会被外层（可滚动容器、pager）抢走，
                            // 推子拖到一半就断了
                            change.consume()
                            emitAt(change.position)
                        }
                    } else {
                        detectHorizontalDragGestures(
                            onDragStart = { emitAt(it) },
                            onDragEnd = { latestFinished?.invoke() },
                            onDragCancel = { latestFinished?.invoke() },
                        ) { change, _ ->
                            change.consume()
                            emitAt(change.position)
                        }
                    }
                },
    ) {
        val pad = KNOB_INSET.toPx()
        val trackH = TRACK_HEIGHT.toPx()
        val knobR = KNOB_RADIUS.toPx()
        val f = ((value - valueRange.start) / span).coerceIn(0f, 1f)
        if (vertical) {
            // 纵轴：轨道竖直居中，值从底部往上长；圆点的 x 固定在中心
            val usable = (size.height - pad * 2).coerceAtLeast(1f)
            val cx = size.width / 2f
            drawRoundRect(
                color = inactive,
                topLeft = Offset(cx - trackH / 2f, pad),
                size = Size(trackH, usable),
                cornerRadius = CornerRadius(trackH / 2f),
            )
            if (f > 0f) {
                // 从底部往上填：顶部 = 容器底部 − 内边距 − 已填充长度
                drawRoundRect(
                    color = primary,
                    topLeft = Offset(cx - trackH / 2f, size.height - pad - usable * f),
                    size = Size(trackH, usable * f),
                    cornerRadius = CornerRadius(trackH / 2f),
                )
            }
            val knobY = size.height - pad - usable * f
            // 圆点：主题色描边 + 内部底色，暗色主题下也不会糊成一团
            drawCircle(color = primary, radius = knobR, center = Offset(cx, knobY))
            drawCircle(color = knobFill, radius = knobR - KNOB_FILL_INSET.toPx(), center = Offset(cx, knobY))
        } else {
            val usable = (size.width - pad * 2).coerceAtLeast(1f)
            val cy = size.height / 2f
            drawRoundRect(
                color = inactive,
                topLeft = Offset(pad, cy - trackH / 2f),
                size = Size(usable, trackH),
                cornerRadius = CornerRadius(trackH / 2f),
            )
            if (f > 0f) {
                drawRoundRect(
                    color = primary,
                    topLeft = Offset(pad, cy - trackH / 2f),
                    size = Size(usable * f, trackH),
                    cornerRadius = CornerRadius(trackH / 2f),
                )
            }
            val knobX = pad + usable * f
            // 圆点：主题色描边 + 内部底色，暗色主题下也不会糊成一团
            drawCircle(color = primary, radius = knobR, center = Offset(knobX, cy))
            drawCircle(color = knobFill, radius = knobR - KNOB_FILL_INSET.toPx(), center = Offset(knobX, cy))
        }
    }
}

/**
 * 滑块的几何参数。
 *
 * ### 为什么不进 PjmSpacing
 * 这四个数彼此咬合：留白必须不小于圆点半径（否则圆点被容器裁掉），
 * 轨道高度决定两端的圆头半径，填充内缩必须小于圆点半径（否则看不见）。
 * 它们描述的是**一个控件的形状**，不是界面上的间距。
 * 塞进间距令牌会让「改一个滑块半径」看起来像「改全局间距」。
 *
 * 收在一处是因为它们是同一份几何：单看每一处都有理由，
 * 但改了其中一个必须同时看另外三个才安全。
 */
private val KNOB_INSET = 9.dp
private val TRACK_HEIGHT = 6.dp
private val KNOB_RADIUS = 8.dp

/** 圆点内部填充比外圈小多少：留出一圈描边，深色主题下才看得出圆点边界 */
private val KNOB_FILL_INSET = 2.5.dp

/** 点击/拖动起点与滑块中心的最大水平偏差：超出就当作落在轨道外，不开始拖 */
private val TAP_SLOP = 20.dp
