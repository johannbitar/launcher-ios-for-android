package net.adnan120hz.camera26

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

internal val ZoomWheelHeight = 82.dp
internal const val ZOOM_WHEEL_RADIUS_SCALE = 1.64f
internal const val ZOOM_WHEEL_SWEEP_DEGREES = 102f

internal fun zoomWheelSensitivity(heightPx: Float, min: Float, max: Float): Float =
    (heightPx * ZOOM_WHEEL_RADIUS_SCALE *
        Math.toRadians(ZOOM_WHEEL_SWEEP_DEGREES.toDouble()).toFloat()) / ln(max / min)

internal fun zoomFraction(ratio: Float, min: Float, max: Float): Float =
    if (min > 0f && max > min) (ln(ratio.coerceIn(min, max) / min) / ln(max / min)).coerceIn(0f, 1f)
    else 0f

/** Apply pointer movement in logarithmic zoom space without accumulating movement at the limits. */
internal fun zoomAfterDrag(ratio: Float, dx: Float, sensitivity: Float, min: Float, max: Float): Float {
    if (!min.isFinite() || !max.isFinite() || min <= 0f || max < min) return ratio
    val start = if (ratio.isFinite()) ratio.coerceIn(min, max) else min
    if (!dx.isFinite() || !sensitivity.isFinite() || sensitivity <= 0f) return start
    return (start * exp(-dx / sensitivity)).coerceIn(min, max)
}

@Composable
fun ArcDial(state: CameraState, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(34.dp)
    val label by remember(state) {
        derivedStateOf {
            formatZoomValue(state.zoomRatio) + if (state.imageZoomScale > 1f) " digital" else ""
        }
    }
    val textMeasurer = rememberTextMeasurer()
    val min = state.dialMin
    val max = state.dialMax
    val stops = (state.quickStops() + listOf(5f, 10f, 15f, 20f, 30f))
        .distinctBy { (it * 10).toInt() }.filter { it in min..max }.sorted()
    Box(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(ZoomWheelHeight)
            .clip(shape)
            .previewGlass(34.dp)
            .drawWithCache {
                val center = Offset(size.width / 2f, size.height * 2.05f)
                val radius = size.height * ZOOM_WHEEL_RADIUS_SCALE
                val sweep = ZOOM_WHEEL_SWEEP_DEGREES
                fun at(angle: Float, distance: Float): Offset {
                    val radians = Math.toRadians(angle.toDouble())
                    return center + Offset(cos(radians).toFloat(), sin(radians).toFloat()) * distance
                }

                val ticks = (0..60).map { i ->
                    val angle = -90f + i / 60f * sweep
                    val major = i % 5 == 0
                    val length = if (major) 12.dp.toPx() else 6.dp.toPx()
                    Triple(at(angle, radius), at(angle, radius - length), major)
                }
                val markers = stops.map { ratio ->
                    val angle = -90f + zoomFraction(ratio, min, max) * sweep
                    val layout = textMeasurer.measure(
                        formatRatioLabel(ratio),
                        TextStyle(color = Color.White.copy(alpha = 0.78f), fontSize = 10.sp)
                    )
                    angle to layout
                }
                val needleTop = center.y - radius - 4.dp.toPx()
                onDrawBehind {
                    // A draw-phase state read moves the marks without rebuilding
                    // the camera screen or running a spring for each pointer event.
                    val shift = zoomFraction(state.zoomRatio, min, max) * sweep
                    rotate(-shift, center) {
                        for ((start, end, major) in ticks) {
                            drawLine(
                                Color.White.copy(alpha = if (major) 0.85f else 0.34f),
                                start, end, if (major) 1.6.dp.toPx() else 1.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }
                    }
                    var previousLabelEnd = 0f
                    val labelGap = 7.dp.toPx()
                    for ((angle, layout) in markers) {
                        val position = at(angle - shift, radius - 25.dp.toPx())
                        val left = position.x - layout.size.width / 2f
                        val right = left + layout.size.width
                        if (left >= previousLabelEnd + labelGap && right <= size.width - labelGap &&
                            position.y + layout.size.height / 2f <= size.height &&
                            kotlin.math.abs(position.x - center.x) >= 16.dp.toPx()
                        ) {
                            drawText(layout, topLeft = Offset(left, position.y - layout.size.height / 2f))
                            previousLabelEnd = right
                        }
                    }
                    drawLine(
                        CameraAccent, Offset(center.x, needleTop),
                        Offset(center.x, needleTop + 15.dp.toPx()), 2.dp.toPx(), cap = StrokeCap.Round
                    )
                }
            },
        contentAlignment = Alignment.TopCenter
    ) {
        Text(
            label,
            modifier = Modifier.padding(top = 8.dp),
            color = CameraAccent,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
