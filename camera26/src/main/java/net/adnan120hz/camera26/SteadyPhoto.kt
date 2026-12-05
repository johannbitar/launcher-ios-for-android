package net.adnan120hz.camera26

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.File
import kotlin.math.abs

/** Conservative translation alignment and two-frame noise reduction for steady SDR JPEG scenes. */
internal object SteadyPhoto {
    data class Shift(val x: Int, val y: Int, val error: Double)

    private fun luma(pixel: Int): Int =
        (54 * (pixel ushr 16 and 255) + 183 * (pixel ushr 8 and 255) + 19 * (pixel and 255)) ushr 8

    fun align(width: Int, height: Int, reference: (Int, Int) -> Int, next: (Int, Int) -> Int): Shift? {
        val margin = 16
        if (width <= margin * 2 || height <= margin * 2) return null
        val stepX = ((width - margin * 2) / 28).coerceAtLeast(1)
        val stepY = ((height - margin * 2) / 23).coerceAtLeast(1)
        val points = ArrayList<Triple<Int, Int, Int>>()
        for (y in margin until height - margin step stepY) {
            for (x in margin until width - margin step stepX) points += Triple(x, y, luma(reference(x, y)))
        }
        fun score(dx: Int, dy: Int): Shift {
            var error = 0
            for ((x, y, baseline) in points) error += abs(baseline - luma(next(x + dx, y + dy)))
            return Shift(dx, dy, error.toDouble() / points.size)
        }
        val unshifted = score(0, 0)
        var best = unshifted
        for (y in -9..9 step 3) {
            for (x in -9..9 step 3) {
                val candidate = score(x, y)
                if (candidate.error + 0.05 < best.error) best = candidate
            }
        }
        val coarse = best
        for (y in coarse.y - 2..coarse.y + 2) {
            for (x in coarse.x - 2..coarse.x + 2) {
                val candidate = score(x, y)
                if (candidate.error + 0.05 < best.error) best = candidate
            }
        }
        if (unshifted.error - best.error < 0.45) best = unshifted
        return best.takeIf { it.error <= 8.0 && abs(it.x) < 11 && abs(it.y) < 11 }
    }

    fun blend(reference: Int, next: Int): Int {
        fun channel(pixel: Int, position: Int) = (pixel ushr position) and 255
        val r = channel(reference, 16)
        val g = channel(reference, 8)
        val b = channel(reference, 0)
        val rn = channel(next, 16)
        val gn = channel(next, 8)
        val bn = channel(next, 0)
        val residual = maxOf(abs(r - rn), abs(g - gn), abs(b - bn))
        if (residual > 20 || luma(reference) > 224) return reference
        // A smaller residual gets more weight. Isolated large changes keep the reference pixel.
        val weight = if (residual <= 10) 128 else (20 - residual) * 12
        fun mix(a: Int, z: Int) = (a * (256 - weight) + z * weight + 128) ushr 8
        return (reference and 0xFF000000.toInt()) or
            (mix(r, rn) shl 16) or (mix(g, gn) shl 8) or mix(b, bn)
    }

    fun createCompanion(context: Context, reference: Uri, extra: File): Bitmap? {
        val memory = android.app.ActivityManager.MemoryInfo()
        context.getSystemService(android.app.ActivityManager::class.java)?.getMemoryInfo(memory)
        if (memory.lowMemory) return null
        val pixelLimit = minOf(15_000_000L, Runtime.getRuntime().maxMemory() / 14)
        fun decode(source: ImageDecoder.Source, mutable: Boolean) =
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                check(info.size.width.toLong() * info.size.height <= pixelLimit)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = mutable
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            }

        val base = decode(ImageDecoder.createSource(context.contentResolver, reference), true)
        var keep = false
        try {
            val other = decode(ImageDecoder.createSource(extra), false)
            try {
                val width = base.width
                val height = base.height
                if (width != other.width || height != other.height) return null
                val shift = align(width, height, base::getPixel, other::getPixel) ?: return null
                val left = maxOf(0, -shift.x)
                val top = maxOf(0, -shift.y)
                val right = minOf(width, width - shift.x)
                val bottom = minOf(height, height - shift.y)
                val rowWidth = right - left
                val strips = 24
                val primary = IntArray(rowWidth * strips)
                val secondary = IntArray(rowWidth * strips)
                var row = top
                while (row < bottom) {
                    val count = minOf(strips, bottom - row)
                    base.getPixels(primary, 0, rowWidth, left, row, rowWidth, count)
                    other.getPixels(secondary, 0, rowWidth, left + shift.x, row + shift.y, rowWidth, count)
                    for (i in 0 until rowWidth * count) primary[i] = blend(primary[i], secondary[i])
                    base.setPixels(primary, 0, rowWidth, left, row, rowWidth, count)
                    row += count
                }
                keep = true
                return base
            } finally {
                other.recycle()
            }
        } finally {
            if (!keep) base.recycle()
        }
    }
}
