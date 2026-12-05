package net.adnan120hz.camera26

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import kotlin.math.roundToInt

/** Conservative SDR shadow lift. The captured original remains the reference. */
internal object AutomaticTone {
    fun shadowLift(histogram: IntArray): Int {
        val total = histogram.sum()
        if (total == 0) return 0
        fun percentile(numerator: Int): Int {
            val count = (total * numerator + 99) / 100
            var seen = 0
            for (i in histogram.indices) {
                seen += histogram[i]
                if (seen >= count) return i
            }
            return histogram.lastIndex
        }

        val shadows = percentile(25)
        val median = percentile(50)
        val highlights = percentile(95)
        // Sparse highlights in a dark scene can be intentional. Avoid making noise
        // brighter, and leave already balanced scenes alone.
        if (median !in 34..125 || shadows !in 20..82 || highlights < 173 || highlights - shadows < 100) return 0
        return ((88 - shadows) / 3).coerceIn(3, 17)
    }

    fun correctedPixel(argb: Int, strength: Int): Int {
        if (strength == 0) return argb
        val r = (argb ushr 16) and 255
        val g = (argb ushr 8) and 255
        val b = argb and 255
        val luma = (54 * r + 183 * g + 19 * b) ushr 8
        if (luma !in 21..155) return argb
        val weight = minOf((luma - 20) / 34f, (156 - luma) / 85f, 1f)
        val scale = minOf(1f + strength * weight / luma, 255f / maxOf(r, g, b))
        return (argb and 0xFF000000.toInt()) or
            ((r * scale).roundToInt() shl 16) or ((g * scale).roundToInt() shl 8) or (b * scale).roundToInt()
    }

    fun createCompanion(context: Context, original: Uri): Bitmap? {
        val source = ImageDecoder.createSource(context.contentResolver, original)
        val thumbnail = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val size = info.size
            val scale = (96f / maxOf(size.width, size.height)).coerceAtMost(1f)
            decoder.setTargetSize((size.width * scale).roundToInt().coerceAtLeast(1),
                (size.height * scale).roundToInt().coerceAtLeast(1))
        }
        val histogram = IntArray(256)
        try {
            val pixels = IntArray(thumbnail.width * thumbnail.height)
            thumbnail.getPixels(pixels, 0, thumbnail.width, 0, 0, thumbnail.width, thumbnail.height)
            for (pixel in pixels) {
                val r = (pixel ushr 16) and 255
                val g = (pixel ushr 8) and 255
                val b = pixel and 255
                histogram[(54 * r + 183 * g + 19 * b) ushr 8]++
            }
        } finally {
            thumbnail.recycle()
        }
        val strength = shadowLift(histogram)
        if (strength == 0) return null
        val pixelBudget = minOf(16_000_000L, Runtime.getRuntime().maxMemory() / 16)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            check(info.size.width.toLong() * info.size.height <= pixelBudget) { "Image exceeds the tone worker's memory budget" }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }
        try {
            val pixels = IntArray(bitmap.width * 32)
            var y = 0
            while (y < bitmap.height) {
                val count = minOf(32, bitmap.height - y)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, y, bitmap.width, count)
                for (i in 0 until count * bitmap.width) pixels[i] = correctedPixel(pixels[i], strength)
                bitmap.setPixels(pixels, 0, bitmap.width, 0, y, bitmap.width, count)
                y += count
            }
            return bitmap
        } catch (error: Exception) {
            bitmap.recycle()
            throw error
        }
    }
}
