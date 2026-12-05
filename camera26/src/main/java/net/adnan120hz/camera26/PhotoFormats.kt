package net.adnan120hz.camera26

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.util.Size

internal val balancedPhotoSize = Size(5656, 4242)

data class PhotoFormats(
    val everyday: Size? = null,
    val native24: Size? = null,
    val native50: Size? = null,
    val balancedSource: Size? = null,
    val maximumSensorJpeg: List<Size> = emptyList(),
    val everydayWide: Size? = null
) {
    fun sizeFor(megapixels: Int): Size? = when (megapixels) {
        24 -> native24 ?: balancedSource
        50 -> native50
        else -> everyday
    }

    fun outputSizeFor(megapixels: Int): Size? =
        if (megapixels == 24 && native24 == null && balancedSource != null) balancedPhotoSize
        else sizeFor(megapixels)
}

internal fun nativePhotoFormats(
    normalJpeg: List<Size>,
    highJpeg: List<Size>,
    maximumSensorJpeg: List<Size> = emptyList()
): PhotoFormats {
    fun pixels(size: Size) = size.width.toLong() * size.height
    fun fourByThree(size: Size): Boolean =
        size.height > 0 && kotlin.math.abs(size.width.toDouble() / size.height - 4.0 / 3.0) < 0.035
    val normal = normalJpeg.filter(::fourByThree)
    val eligible = (normal + highJpeg.filter(::fourByThree)).distinct()
    val native24 = eligible.filter { pixels(it) in 23_500_000L..24_499_999L }.maxByOrNull(::pixels)
    return PhotoFormats(
        everyday = normal.filter { pixels(it) <= 12_800_000L }.maxByOrNull(::pixels) ?: normal.minByOrNull(::pixels),
        native24 = native24,
        native50 = eligible.filter { pixels(it) in 49_500_000L..50_499_999L }.maxByOrNull(::pixels),
        balancedSource = if (native24 == null) eligible
            .filter {
                it.width >= balancedPhotoSize.width && it.height >= balancedPhotoSize.height &&
                    pixels(it) in 26_000_000L..64_000_000L
            }
            .minByOrNull(::pixels) else null,
        maximumSensorJpeg = maximumSensorJpeg,
        everydayWide = normalJpeg.filter {
            it.height > 0 && kotlin.math.abs(it.width.toDouble() / it.height - 16.0 / 9.0) < 0.035
        }.maxByOrNull(::pixels)
    )
}

internal fun readPhotoFormats(context: Context, cameraId: String?): PhotoFormats {
    if (cameraId == null) return PhotoFormats()
    return runCatching {
        val chars = context.getSystemService(CameraManager::class.java)
            ?.getCameraCharacteristics(cameraId)
        val map = chars?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val maximum = if (android.os.Build.VERSION.SDK_INT >= 31) {
            chars?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
        } else null
        nativePhotoFormats(
            map?.getOutputSizes(ImageFormat.JPEG).orEmpty().toList(),
            map?.getHighResolutionOutputSizes(ImageFormat.JPEG).orEmpty().toList(),
            maximum?.getOutputSizes(ImageFormat.JPEG).orEmpty().toList()
        )
    }.getOrDefault(PhotoFormats())
}

internal fun balancedOutputFor(width: Int, height: Int): Size? {
    val target = if (width >= height) balancedPhotoSize else Size(balancedPhotoSize.height, balancedPhotoSize.width)
    if (width < target.width || height < target.height) return null
    val scale = minOf(target.width.toDouble() / width, target.height.toDouble() / height)
    return Size(kotlin.math.round(width * scale).toInt(), kotlin.math.round(height * scale).toInt())
}

internal fun inspectSavedPhoto(context: Context, uri: Uri): String? = runCatching {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth > 0 && bounds.outHeight > 0) {
        "${bounds.outWidth} × ${bounds.outHeight} (${String.format(java.util.Locale.US, "%.2f", bounds.outWidth.toLong() * bounds.outHeight / 1e6)} MP)"
    } else {
        resolver.openInputStream(uri)?.use {
            val exif = android.media.ExifInterface(it)
            val width = exif.getAttributeInt(android.media.ExifInterface.TAG_IMAGE_WIDTH, 0)
            val height = exif.getAttributeInt(android.media.ExifInterface.TAG_IMAGE_LENGTH, 0)
            if (width > 0 && height > 0) "$width × $height (${String.format(java.util.Locale.US, "%.2f", width.toLong() * height / 1e6)} MP)" else null
        }
    }
}.getOrNull()
