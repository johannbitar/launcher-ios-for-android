package net.adnan120hz.camera26

import android.graphics.Bitmap
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.os.Build
import androidx.camera.core.ImageProxy
import kotlin.math.roundToInt

internal data class CropSize(val width: Int, val height: Int)

/** Dimensions in the encoded buffer's axes, before EXIF rotation. */
internal fun photoCropSize(width: Int, height: Int, aspect: PhotoAspect?, zoom: Float): CropSize {
    require(width > 0 && height > 0)
    val ratio = when (aspect) {
        PhotoAspect.RATIO_4_3 -> 4.0 / 3.0
        PhotoAspect.RATIO_16_9 -> 16.0 / 9.0
        PhotoAspect.SQUARE -> 1.0
        null -> width.toDouble() / height
    }
    val oriented = if (aspect != null && width < height) 1.0 / ratio else ratio
    val safeZoom = if (zoom.isFinite()) zoom.coerceAtLeast(1f) else 1f
    val baseWidth = minOf(width.toDouble(), height * oriented)
    val baseHeight = minOf(height.toDouble(), width / oriented)
    return CropSize((baseWidth / safeZoom).roundToInt().coerceIn(1, width),
        (baseHeight / safeZoom).roundToInt().coerceIn(1, height))
}

internal fun imageCropRect(image: ImageProxy, aspect: PhotoAspect?, zoom: Float): Rect {
    val full = Rect(0, 0, image.width, image.height)
    val source = Rect(image.cropRect).takeIf { it.intersect(full) && !it.isEmpty } ?: full
    val target = photoCropSize(source.width(), source.height(), aspect, zoom)
    val left = source.left + (source.width() - target.width) / 2
    val top = source.top + (source.height() - target.height) / 2
    return Rect(left, top, left + target.width, top + target.height)
}

internal fun jpegBytes(image: ImageProxy): ByteArray? {
    if (image.format != ImageFormat.JPEG) return null
    val data = image.planes.firstOrNull()?.buffer?.duplicate() ?: return null
    data.rewind()
    return ByteArray(data.remaining()).also { data.get(it) }
}

@Suppress("DEPRECATION")
internal fun decodeJpegCrop(data: ByteArray, crop: Rect): Bitmap? {
    val decoder = if (Build.VERSION.SDK_INT >= 31) {
        BitmapRegionDecoder.newInstance(data, 0, data.size)
    } else {
        BitmapRegionDecoder.newInstance(data, 0, data.size, false)
    } ?: return null
    return try {
        if (!Rect(0, 0, decoder.width, decoder.height).contains(crop)) null else decoder.decodeRegion(crop, null)
    } finally {
        decoder.recycle()
    }
}

internal fun rotateOwnedPhoto(bitmap: Bitmap, rotation: Int): Bitmap {
    if (rotation == 0) return bitmap
    val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
    val rotated = try {
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    } catch (error: Throwable) {
        bitmap.recycle()
        throw error
    }
    if (rotated !== bitmap) bitmap.recycle()
    return rotated
}
