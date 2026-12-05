package net.adnan120hz.camera26

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.util.Size
import java.io.File
import java.io.IOException
import java.io.OutputStream

/** Downsample a full-detail sensor JPEG. The caller keeps the original when this cannot complete. */
internal object BalancedPhoto {
    fun decode(source: File, aspect: PhotoAspect? = null): Bitmap = ImageDecoder.decodeBitmap(
        ImageDecoder.createSource(source)
    ) { decoder, info, _ ->
        val input = info.size
        check(input.width.toLong() * input.height <= 64_000_000L)
        val target: Size = checkNotNull(balancedOutputFor(input.width, input.height))
        decoder.setTargetSize(target.width, target.height)
        if (aspect != null) {
            val crop = photoCropSize(target.width, target.height, aspect, 1f)
            val left = (target.width - crop.width) / 2
            val top = (target.height - crop.height) / 2
            decoder.setCrop(android.graphics.Rect(left, top, left + crop.width, top + crop.height))
        }
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
    }

    fun encode(bitmap: Bitmap, output: OutputStream) {
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 98, output)) {
            throw IOException("Could not encode the balanced photo")
        }
    }

    /** ImageDecoder applies orientation during decode, so only orientation-independent tags carry over. */
    @Suppress("DEPRECATION")
    fun writeExposureMetadata(source: File, target: ExifInterface) {
        val original = ExifInterface(source)
        for (tag in listOf(
            ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
            ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_ISO_SPEED_RATINGS, ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, ExifInterface.TAG_WHITE_BALANCE,
            ExifInterface.TAG_FLASH, ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL
        )) {
            original.getAttribute(tag)?.let { target.setAttribute(tag, it) }
        }
        target.saveAttributes()
    }
}
