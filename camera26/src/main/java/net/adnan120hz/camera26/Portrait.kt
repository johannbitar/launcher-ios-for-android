package net.adnan120hz.camera26

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.SegmentationMask
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * Portrait fallback when the OEM provides no CameraX BOKEH extension:
 * ML Kit selfie segmentation separates the subject, the background gets a
 * real blur whose strength comes from the APERTURE (ƒ) slider. Processing is
 * capped at 1600 px for the mask and background blur. The foreground and
 * the saved image keep the captured resolution.
 */
object PortraitFallback {
    val available: Boolean by lazy {
        try {
            Segmentation.getClient(
                SelfieSegmenterOptions.Builder()
                    .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
                    .build()
            ).close()
            true
        } catch (_: Throwable) {
            false
        }
    }
}

internal enum class PortraitBackdrop { BLUR, STAGE, STAGE_MONO, HIGH_KEY_MONO }

internal object PortraitProcessor {

    private val executor = Executors.newSingleThreadExecutor()

    /**
     * done receives the composited portrait, or null when segmentation failed
     * or no subject was detected (caller then saves the original photo).
     */
    fun process(src: Bitmap, strength01: Float, backdrop: PortraitBackdrop, done: (Bitmap?) -> Unit) {
        executor.execute {
            try {
                val maxDim = 1600
                val scale = minOf(1f, maxDim.toFloat() / max(src.width, src.height))
                val work = if (scale < 1f) {
                    Bitmap.createScaledBitmap(
                        src,
                        (src.width * scale).toInt().coerceAtLeast(1),
                        (src.height * scale).toInt().coerceAtLeast(1),
                        true
                    )
                } else src
                val segmenter = Segmentation.getClient(
                    SelfieSegmenterOptions.Builder()
                        .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
                        .build()
                )
                segmenter.process(InputImage.fromBitmap(work, 0))
                    .addOnSuccessListener { mask ->
                        executor.execute {
                            val out = try {
                                composite(src, work, mask, strength01, backdrop)
                            } catch (_: Throwable) {
                                null
                            } finally {
                                segmenter.close()
                                if (work !== src) work.recycle()
                            }
                            done(out)
                        }
                    }
                    .addOnFailureListener {
                        segmenter.close()
                        if (work !== src) work.recycle()
                        done(null)
                    }
            } catch (_: Throwable) {
                done(null)
            }
        }
    }

    private fun composite(src: Bitmap, work: Bitmap, mask: SegmentationMask, strength01: Float,
        backdrop: PortraitBackdrop): Bitmap? {
        val w = work.width
        val h = work.height
        val mw = mask.width
        val mh = mask.height
        if (mw <= 0 || mh <= 0) return null
        val total = mw * mh
        val buf = mask.buffer
        buf.rewind()
        // Selfie segmentation masks are float-per-pixel; some builds ship
        // byte-per-pixel. Detect from the buffer size instead of assuming.
        val floatMask = buf.remaining() >= total * 4
        val conf = FloatArray(total)
        var fgCount = 0
        for (i in 0 until total) {
            val v = if (floatMask) {
                try { buf.getFloat() } catch (_: Throwable) { 0f }
            } else {
                try { (buf.get().toInt() and 0xFF) / 255f } catch (_: Throwable) { 0f }
            }
            val c = v.coerceIn(0f, 1f)
            conf[i] = c
            if (c > 0.5f) fgCount++
        }
        // No person in frame -> nothing meaningful to blur behind.
        if (fgCount < total * 0.004) return null

        val bgPx = IntArray(w * h)
        if (backdrop == PortraitBackdrop.BLUR) {
            val background = blurred(work, strength01)
            background.getPixels(bgPx, 0, w, 0, 0, w, h)
            if (background !== work) background.recycle()
        }
        for (y in 0 until h) {
            val maskY = (y + 0.5f) * mh / h - 0.5f
            val y0 = maskY.toInt().coerceIn(0, mh - 1)
            val y1 = (y0 + 1).coerceAtMost(mh - 1)
            val fy = (maskY - y0).coerceIn(0f, 1f)
            for (x in 0 until w) {
                val maskX = (x + 0.5f) * mw / w - 0.5f
                val x0 = maskX.toInt().coerceIn(0, mw - 1)
                val x1 = (x0 + 1).coerceAtMost(mw - 1)
                val fx = (maskX - x0).coerceIn(0f, 1f)
                val above = conf[y0 * mw + x0] * (1f - fx) + conf[y0 * mw + x1] * fx
                val below = conf[y1 * mw + x0] * (1f - fx) + conf[y1 * mw + x1] * fx
                val foreground = (above * (1f - fy) + below * fy).coerceIn(0f, 1f)
                val opacity = smoothPortraitBackground(foreground)
                val index = y * w + x
                val shade = when (backdrop) {
                    PortraitBackdrop.BLUR -> bgPx[index] and 0x00FFFFFF
                    PortraitBackdrop.STAGE, PortraitBackdrop.STAGE_MONO -> {
                        val light = (10f * (1f - x.toFloat() / w) * (1f - y.toFloat() / h)).toInt()
                        light * 0x010101
                    }
                    PortraitBackdrop.HIGH_KEY_MONO -> 0x00F3F3F3
                }
                bgPx[index] = shade or (opacity shl 24)
            }
        }
        val overlay = Bitmap.createBitmap(bgPx, w, h, Bitmap.Config.ARGB_8888)
        return try {
            val output = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            val subject = if (backdrop == PortraitBackdrop.STAGE_MONO || backdrop == PortraitBackdrop.HIGH_KEY_MONO) {
                Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }) }
            } else null
            canvas.drawBitmap(src, 0f, 0f, subject)
            canvas.drawBitmap(overlay, null, Rect(0, 0, output.width, output.height), Paint(Paint.FILTER_BITMAP_FLAG))
            output
        } finally {
            overlay.recycle()
        }
    }

    /** Cheap gaussian approximation: repeated downscale -> upscale passes. */
    private fun blurred(src: Bitmap, strength01: Float): Bitmap {
        var cur = src
        val divisor = 5f + strength01 * 11f // 5 (mild) .. 16 (strong)
        repeat(2) {
            val sw = max(1, (cur.width / divisor).toInt())
            val sh = max(1, (cur.height / divisor).toInt())
            val small = Bitmap.createScaledBitmap(cur, sw, sh, true)
            val enlarged = Bitmap.createScaledBitmap(small, src.width, src.height, true)
            if (cur !== src && cur !== small && cur !== enlarged) cur.recycle()
            if (small !== src && small !== enlarged) small.recycle()
            cur = enlarged
        }
        return cur
    }
}

internal fun smoothPortraitBackground(confidence: Float): Int {
    val x = ((confidence - 0.12f) / 0.76f).coerceIn(0f, 1f)
    return ((1f - x * x * (3f - 2f * x)) * 255f + 0.5f).toInt()
}
