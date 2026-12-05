package net.adnan120hz.camera26

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import androidx.camera.view.PreviewView
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlinx.coroutines.suspendCancellableCoroutine

internal const val BENCHMARK_PHOTOS = 30
internal const val PREVIEW_CHANGE_THRESHOLD = 8.0

/** The actual preview surface is sampled at tiny resolution only during the opt-in bench. */
internal suspend fun samplePreviewLuma(view: PreviewView): IntArray? {
    val output = view.findPreviewOutput() ?: return null
    val width = 48
    val height = 32
    val bitmap = when (output) {
        is TextureView -> if (output.isAvailable) runCatching { output.getBitmap(width, height) }.getOrNull() else null
        is SurfaceView -> if (output.holder.surface.isValid) {
            suspendCancellableCoroutine { continuation ->
                val target = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    PixelCopy.request(output, target, { status ->
                        if (status == PixelCopy.SUCCESS && continuation.isActive) continuation.resume(target)
                        else {
                            target.recycle()
                            if (continuation.isActive) continuation.resume(null)
                        }
                    }, Handler(Looper.getMainLooper()))
                } catch (_: RuntimeException) {
                    target.recycle()
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        } else null
        else -> null
    } ?: return null
    return try {
        IntArray(width * height).also { pixels ->
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            for (i in pixels.indices) {
                val c = pixels[i]
                pixels[i] = ((54 * (c ushr 16 and 255) + 183 * (c ushr 8 and 255) + 19 * (c and 255)) ushr 8)
            }
        }
    } finally {
        bitmap.recycle()
    }
}

internal fun previewMeanDifference(reference: IntArray, current: IntArray): Double {
    if (reference.isEmpty() || reference.size != current.size) return 0.0
    var delta = 0L
    for (i in reference.indices) delta += abs(reference[i] - current[i])
    return delta.toDouble() / reference.size
}
