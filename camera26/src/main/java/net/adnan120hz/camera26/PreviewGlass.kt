package net.adnan120hz.camera26

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.annotation.RequiresApi
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine

internal data class PreviewGlassFrame(val image: Bitmap, val origin: Offset, val width: Int, val height: Int)

internal val LocalPreviewGlass = compositionLocalOf<State<PreviewGlassFrame?>?> { null }

/** Downsampled asynchronous samples leave the main preview and encoder surfaces as-is. */
@Composable
internal fun rememberPreviewGlass(
    view: PreviewView?,
    enabled: Boolean,
    zooming: Boolean,
    lastZoomInteractionMs: Long = 0L
): State<PreviewGlassFrame?> {
    val pauseSampling = rememberUpdatedState(zooming)
    val recentInput = rememberUpdatedState(lastZoomInteractionMs)
    return produceState<PreviewGlassFrame?>(null, view, enabled) {
        value = null
        if (Build.VERSION.SDK_INT < 33 || view == null || !enabled) return@produceState
        val handler = Handler(Looper.getMainLooper())
        val location = IntArray(2)
        while (true) {
            if (pauseSampling.value || SystemClock.uptimeMillis() - recentInput.value < 240L) {
                value = null
                delay(100)
                continue
            }
            val preview = view.findPreviewOutput()
            if (preview != null && preview.width > 0 && preview.height > 0) {
                preview.getLocationInWindow(location)
                val origin = Offset(location[0].toFloat(), location[1].toFloat())
                val image = when (preview) {
                    is SurfaceView -> if (preview.holder.surface.isValid) copyPreview(preview, preview.width, preview.height, handler) else null
                    is TextureView -> if (preview.isAvailable) {
                        val longest = maxOf(preview.width, preview.height)
                        runCatching {
                            preview.getBitmap((preview.width * 112 / longest).coerceAtLeast(1),
                                (preview.height * 112 / longest).coerceAtLeast(1))
                        }.getOrNull()
                    } else null
                    else -> null
                }
                if (image != null) value = PreviewGlassFrame(image, origin, preview.width, preview.height)
            } else {
                value = null
            }
            // A single small sample feeds every visible glass control.
            delay(if (preview is TextureView) 360 else 200)
        }
    }
}

internal fun View.findPreviewOutput(): View? {
    if (this is SurfaceView || this is TextureView) return this
    if (this is ViewGroup) {
        for (i in 0 until childCount) getChildAt(i).findPreviewOutput()?.let { return it }
    }
    return null
}

private suspend fun copyPreview(surface: SurfaceView, width: Int, height: Int, handler: Handler): Bitmap? =
    suspendCancellableCoroutine { continuation ->
        val longestSide = maxOf(width, height)
        val image = Bitmap.createBitmap(
            (width * 160 / longestSide).coerceAtLeast(1),
            (height * 160 / longestSide).coerceAtLeast(1),
            Bitmap.Config.ARGB_8888
        )
        try {
            PixelCopy.request(surface, image, { result ->
                if (result == PixelCopy.SUCCESS && continuation.isActive) continuation.resume(image)
                else {
                    image.recycle()
                    if (continuation.isActive) continuation.resume(null)
                }
            }, handler)
        } catch (_: RuntimeException) {
            image.recycle()
            continuation.resume(null)
        }
    }

@Composable
internal fun Modifier.previewGlass(radius: Dp): Modifier {
    val frame = LocalPreviewGlass.current
    val location = remember { mutableStateOf(Offset.Unspecified) }
    val program = remember {
        lazy { if (Build.VERSION.SDK_INT >= 33) runCatching { createGlassShader() }.getOrNull() else null }
    }
    return onGloballyPositioned { location.value = it.positionInWindow() }.drawWithCache {
        val corner = minOf(radius.toPx(), size.minDimension / 2f)
        val sample = frame?.value
        val position = location.value
        val shader = if (sample != null) program.value else null
        val brush = if (Build.VERSION.SDK_INT >= 33 && sample != null && shader != null &&
            position != Offset.Unspecified &&
            position.x + size.width / 2f in sample.origin.x..(sample.origin.x + sample.width) &&
            position.y + size.height / 2f in sample.origin.y..(sample.origin.y + sample.height)
        ) {
            sampledGlass(shader, sample, position, size.width, size.height, corner)
        } else {
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.20f),
                0.12f to Color.Black.copy(alpha = 0.26f),
                0.80f to Color.Black.copy(alpha = 0.31f),
                1f to Color.White.copy(alpha = 0.10f)
            )
        }
        val rim = Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.42f),
            0.42f to Color.White.copy(alpha = 0.08f),
            1f to Color.White.copy(alpha = 0.20f)
        )
        val radiusPx = CornerRadius(corner)
        onDrawBehind {
            drawRoundRect(brush, cornerRadius = radiusPx)
            drawRoundRect(rim, cornerRadius = radiusPx, style = Stroke(1.dp.toPx()))
        }
    }
}

@RequiresApi(33)
private fun createGlassShader(): RuntimeShader = RuntimeShader(
        """
        uniform shader preview;
        uniform float2 origin;
        uniform float2 sampleScale;
        uniform float2 extent;
        uniform float radius;

        half4 main(float2 p) {
            float2 center = extent * 0.5;
            float2 q = abs(p - center) - (center - radius);
            float edge = radius - (length(max(q, 0.0)) + min(max(q.x,q.y),0.0));
            float rim = 1.0 - smoothstep(0.0, 7.0, edge);
            float2 bend = (center - p) / max(center, float2(1.0)) * rim * 9.0;
            float2 uv = (p + origin + bend) * sampleScale;
            half3 base = preview.eval(uv).rgb * 0.36;
            base += (preview.eval(uv + float2(1.35, 0.0)).rgb +
                     preview.eval(uv - float2(1.35, 0.0)).rgb +
                     preview.eval(uv + float2(0.0, 1.35)).rgb +
                     preview.eval(uv - float2(0.0, 1.35)).rgb) * 0.16;
            half light = dot(base, half3(0.2126, 0.7152, 0.0722));
            half3 shaded = base * half(0.96 - 0.57 * smoothstep(0.22, 0.88, light));
            half gloss = half(rim * (0.025 + 0.16 * (1.0 - p.y / max(extent.y, 1.0))));
            half opacity = half(0.82 + 0.16 * smoothstep(0.20, 0.74, light));
            return half4((shaded + gloss) * opacity, opacity);
        }
        """.trimIndent()
    )
@RequiresApi(33)
private fun sampledGlass(shader: RuntimeShader, frame: PreviewGlassFrame, position: Offset, width: Float, height: Float, radius: Float): Brush {
    shader.setInputShader("preview", BitmapShader(frame.image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
    shader.setFloatUniform("origin", position.x - frame.origin.x, position.y - frame.origin.y)
    shader.setFloatUniform("sampleScale", frame.image.width.toFloat() / frame.width, frame.image.height.toFloat() / frame.height)
    shader.setFloatUniform("extent", width, height)
    shader.setFloatUniform("radius", radius)
    return ShaderBrush(shader)
}
