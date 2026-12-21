package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.dhhxfggg.pjm.domain.audio.EqualizerSpec
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke

/**
 * 均衡器实时频响曲线。
 *
 * 与真实处理共用 [EqualizerSpec.responseCurve]：横轴为 20 Hz–20 kHz 对数轴，纵轴 ±18 dB，
 * 0 dB 中线固定不动。响应包含自动余量与手动前级，所以拖动频段时能直接看到整体是否被压低。
 *
 * @param gainsDb 10 段增益（dB）
 * @param preampDb 含自动余量的实际前级（dB）
 * @param dimmed 均衡器关闭或正在旁路对比时曲线变淡（仍是将要生效的形态）
 * @param contentDescription 读屏播报用的曲线描述
 */
@Composable
internal fun EqualizerResponseCurve(
    gainsDb: List<Double>,
    preampDb: Double,
    dimmed: Boolean,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val lineColor = if (dimmed) scheme.primary.copy(alpha = 0.35f) else scheme.primary
    val gridColor = scheme.onSurfaceVariant.copy(alpha = 0.18f)
    val zeroColor = scheme.onSurfaceVariant.copy(alpha = 0.38f)
    val bandDotColor = if (dimmed) scheme.primary.copy(alpha = 0.45f) else scheme.primary
    // 曲线采样在组合期按当前增益重算：480 点 × 10 段，单帧代价可忽略；用 remember 避免无关重组重算
    val curve =
        remember(gainsDb, preampDb) {
            EqualizerSpec.responseCurve(
                gainsDb = gainsDb.toDoubleArray(),
                preampDb = preampDb,
                sampleRate = SAMPLE_RATE,
                count = CURVE_POINTS,
            )
        }
    Canvas(
        modifier =
            modifier
                .fillMaxWidth()
                .height(PjmSpacing.ListRowHeight * 2)
                .semantics { this.contentDescription = contentDescription },
    ) {
        val w = size.width
        val h = size.height
        val midY = h / 2f
        val halfH = h / 2f
        val thin = PjmStroke.Regular.toPx()
        val thick = PjmStroke.Emphasis.toPx()

        fun yFor(db: Double): Float = midY - (db.coerceIn(-MAX_DB, MAX_DB) / MAX_DB).toFloat() * halfH

        // 横向参考线：±18 / ±12 / ±6 / 0 dB
        listOf(-18, -12, -6, 0, 6, 12, 18).forEach { db ->
            drawLine(
                color = if (db == 0) zeroColor else gridColor,
                start = Offset(0f, yFor(db.toDouble())),
                end = Offset(w, yFor(db.toDouble())),
                strokeWidth = if (db == 0) thick else thin,
                pathEffect = if (db == 0) PathEffect.dashPathEffect(floatArrayOf(12f, 12f)) else null,
            )
        }
        // 纵向参考线：每个频段的中心频率处
        EqualizerSpec.BANDS_HZ.forEach { freq ->
            val x = EqualizerSpec.logPosition(freq).toFloat() * w
            drawLine(gridColor, Offset(x, 0f), Offset(x, h), strokeWidth = thin)
        }
        // 响应曲线
        val path = Path()
        curve.forEachIndexed { index, db ->
            val x = index.toFloat() / (CURVE_POINTS - 1) * w
            val y = yFor(db)
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color = lineColor, style = Stroke(width = thick))
        // 每个频段中心处的实际合成响应点（落在曲线上，与推子数值一一对应）
        val gains = gainsDb.toDoubleArray()
        EqualizerSpec.BANDS_HZ.forEach { freq ->
            val response = EqualizerSpec.responseDb(gains, preampDb, freq, SAMPLE_RATE)
            val x = EqualizerSpec.logPosition(freq).toFloat() * w
            drawCircle(bandDotColor, radius = PjmStroke.Ring.toPx(), center = Offset(x, yFor(response)))
        }
    }
}

/** 纵轴显示范围（dB）：比 ±12 dB 增益上限留出 6 dB 给前级与段间叠加 */
private const val MAX_DB = 18.0

/** 曲线采样点数：480 点在手机宽度上足够平滑 */
private const val CURVE_POINTS = 480

/** 频响展示与自动余量使用同一参考采样率 */
private const val SAMPLE_RATE = 48000.0
