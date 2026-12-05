package net.adnan120hz.camera26

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics as Keys
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.CamcorderProfile
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.util.Size
import java.util.Locale

internal fun cameraReport(
    context: Context,
    activeId: String?,
    formats: List<VideoResOption>,
    eightKStatus: String,
    clip: Uri?
): String = buildString {
    appendLine("Aperture Camera public camera capability report")
    val installed = context.packageManager.getPackageInfo(context.packageName, 0)
    appendLine("App ${installed.versionName} (build ${installed.longVersionCode})")
    appendLine("${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} · ${Build.DISPLAY}")
    appendLine("Selected camera: ${activeId ?: "unknown"}")
    appendLine(eightKStatus)
    appendLine("Declared recording candidates for the selected camera")
    for (format in formats) {
        val rates = format.frameRates.joinToString { if (it == 0) "profile default" else "$it fps" }
        appendLine("  ${format.label}: $rates")
    }
    if (clip != null) {
        appendLine()
        appendLine("Last saved video")
        appendLine(inspectClip(context, clip))
    }
    val manager = context.getSystemService(CameraManager::class.java) ?: return@buildString
    val publicIds = runCatching { manager.cameraIdList.toSet() }.getOrDefault(emptySet())
    val physicalIds = publicIds.flatMap { id ->
        runCatching { manager.getCameraCharacteristics(id).physicalCameraIds }.getOrDefault(emptySet())
    }.toSet()
    for (id in publicIds + physicalIds) {
        appendLine()
        appendLine("Camera $id · ${if (id in publicIds) "public ID" else "physical member"}")
        runCatching {
            val c = manager.getCameraCharacteristics(id)
            val facing = when (c[Keys.LENS_FACING]) {
                Keys.LENS_FACING_BACK -> "rear"
                Keys.LENS_FACING_FRONT -> "front"
                else -> "external"
            }
            val abilities = c[Keys.REQUEST_AVAILABLE_CAPABILITIES] ?: intArrayOf()
            appendLine("  $facing · focal lengths ${c[Keys.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.joinToString()} mm")
            val equivalentFocal = eqFocalMm(c)
            if (equivalentFocal > 0f) appendLine(String.format(Locale.US, "  Horizontal 35 mm equivalent: %.1f mm", equivalentFocal))
            appendLine("  Physical members: ${c.physicalCameraIds.joinToString().ifEmpty { "none reported" }}")
            appendLine("  Sensor pixels: ${c[Keys.SENSOR_INFO_PIXEL_ARRAY_SIZE]}")
            if (Build.VERSION.SDK_INT >= 31) {
                appendLine("  Maximum sensor pixels: ${c[Keys.SENSOR_INFO_PIXEL_ARRAY_SIZE_MAXIMUM_RESOLUTION]}")
                c[Keys.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION]?.let { appendStreams("Maximum", it) }
                if (id in publicIds) {
                    val profiles = CamcorderProfile.getAll(id, CamcorderProfile.QUALITY_8KUHD)
                    for (video in profiles?.videoProfiles.orEmpty()) {
                        appendLine("  8K profile: ${video.width}×${video.height}, ${video.frameRate} fps, ${video.bitrate} bps, codec ${video.codec}")
                    }
                }
            }
            c[Keys.SCALER_STREAM_CONFIGURATION_MAP]?.let { appendStreams("Standard", it) }
            appendLine("  AE frame-rate ranges: ${c[Keys.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]?.joinToString()}")
            val zoom = if (Build.VERSION.SDK_INT >= 30) c[Keys.CONTROL_ZOOM_RATIO_RANGE] else null
            appendLine("  Zoom range: ${zoom ?: c[Keys.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM]}")
            appendLine("  RAW: ${Keys.REQUEST_AVAILABLE_CAPABILITIES_RAW in abilities} · Manual sensor: ${Keys.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in abilities}")
            appendLine("  Reprocessing: YUV ${Keys.REQUEST_AVAILABLE_CAPABILITIES_YUV_REPROCESSING in abilities}, private ${Keys.REQUEST_AVAILABLE_CAPABILITIES_PRIVATE_REPROCESSING in abilities}")
            appendLine("  Maximum sensor mode capability: ${Build.VERSION.SDK_INT >= 31 && Keys.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR in abilities}")
            appendLine("  OIS modes: ${c[Keys.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION]?.joinToString()}")
            appendLine("  Video stabilization modes: ${c[Keys.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES]?.joinToString()}")
            if (Build.VERSION.SDK_INT >= 31 && id in publicIds) {
                appendLine("  OEM extensions: ${manager.getCameraExtensionCharacteristics(id).supportedExtensions}")
            }
            if (Build.VERSION.SDK_INT >= 33) {
                appendLine("  Dynamic range IDs: ${c[Keys.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES]?.supportedProfiles}")
            }
        }.onFailure { appendLine("  Camera query failed: ${it.javaClass.simpleName}") }
    }
    appendLine()
    appendLine("Hardware surface encoders · declared 7680×4320 support")
    runCatching {
        for (encoder in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos) {
            if (!encoder.isEncoder || !encoder.isHardwareAccelerated) continue
            for (mime in encoder.supportedTypes.filter { it == "video/hevc" || it == "video/avc" }) {
                val caps = encoder.getCapabilitiesForType(mime)
                if (android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface !in caps.colorFormats) continue
                val video = caps.videoCapabilities ?: continue
                val rates = listOf(24, 30, 60).filter { video.areSizeAndRateSupported(7680, 4320, it.toDouble()) }
                appendLine("  ${encoder.name} $mime: ${rates.joinToString().ifEmpty { "none" }}")
            }
        }
    }.onFailure { appendLine("  Codec query failed: ${it.javaClass.simpleName}") }
}

private fun StringBuilder.appendStreams(label: String, map: StreamConfigurationMap) {
    val jpeg = map.getOutputSizes(ImageFormat.JPEG).orEmpty()
    appendLine("  $label JPEG: ${jpeg.joinToString().ifEmpty { "none reported" }}")
    val largestJpeg = jpeg.maxByOrNull { it.width.toLong() * it.height }
    if (largestJpeg != null) {
        val stall = runCatching { map.getOutputStallDuration(ImageFormat.JPEG, largestJpeg) }.getOrNull()
        if (stall != null) appendLine("  $label JPEG $largestJpeg declared stall: ${stall / 1_000_000} ms")
    }
    appendLine("  $label high-resolution JPEG: ${map.getHighResolutionOutputSizes(ImageFormat.JPEG)?.joinToString()}")
    appendLine("  $label RAW sensor: ${map.getOutputSizes(ImageFormat.RAW_SENSOR)?.joinToString()}")
    appendLine("  $label preview: ${map.getOutputSizes(SurfaceTexture::class.java)?.joinToString()}")
    for (target in listOf(MediaRecorder::class.java, MediaCodec::class.java)) {
        val sizes = map.getOutputSizes(target).orEmpty()
        val entries = sizes.sortedByDescending { it.width.toLong() * it.height }.map { size ->
            val duration = runCatching { map.getOutputMinFrameDuration(target, size) }.getOrDefault(0L)
            if (duration > 0) "$size (${(1e9 / duration).toInt()} fps stream ceiling)" else "$size"
        }
        appendLine("  $label ${target.simpleName}: ${entries.joinToString()}")
    }
    val highSpeed = runCatching { map.highSpeedVideoSizes }.getOrDefault(emptyArray<Size>())
    for (size in highSpeed) {
        appendLine("  $label high-speed $size: ${map.getHighSpeedVideoFpsRangesFor(size).joinToString()}")
    }
}

internal fun inspectClip(
    context: Context, uri: Uri, onVideo: ((VideoFileEvidence) -> Unit)? = null
): String {
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(context, uri, null)
        buildString {
            var audioDuration: Long? = null
            var videoDuration: Long? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else null
                val durationLabel = duration?.let { String.format(Locale.US, "%.2f s", it / 1e6) } ?: "unknown duration"
                appendLine("  Track $i: $mime, $durationLabel")
                if (mime.startsWith("audio/")) {
                    audioDuration = duration
                    for (key in listOf(MediaFormat.KEY_SAMPLE_RATE, MediaFormat.KEY_CHANNEL_COUNT, MediaFormat.KEY_BIT_RATE)) {
                        if (format.containsKey(key)) appendLine("  $key: ${format.getNumber(key)}")
                    }
                }
                if (!mime.startsWith("video/")) continue
                videoDuration = duration
                appendLine("  Dimensions: ${format.getInteger(MediaFormat.KEY_WIDTH)} × ${format.getInteger(MediaFormat.KEY_HEIGHT)}")
                for (key in listOf(MediaFormat.KEY_FRAME_RATE, MediaFormat.KEY_BIT_RATE,
                    MediaFormat.KEY_COLOR_STANDARD, MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.KEY_COLOR_RANGE,
                    MediaFormat.KEY_ROTATION, MediaFormat.KEY_PROFILE, MediaFormat.KEY_LEVEL)) {
                    if (format.containsKey(key)) appendLine("  $key: ${format.getNumber(key)}")
                }
                extractor.selectTrack(i)
                val times = ArrayList<Long>(600)
                var payloadBytes = 0L
                val firstTimestamp = extractor.sampleTime
                while (times.size < 600 && extractor.sampleTime >= 0L &&
                    extractor.sampleTime < firstTimestamp + 6_000_000L
                ) {
                    times += extractor.sampleTime
                    payloadBytes += extractor.sampleSize.coerceAtLeast(0L)
                    if (!extractor.advance()) break
                }
                extractor.unselectTrack(i)
                val ordered = times.distinct().sorted()
                val fps = if (ordered.size >= 2) (ordered.size - 1) * 1e6 / (ordered.last() - ordered.first()) else null
                onVideo?.invoke(VideoFileEvidence(
                    format.getInteger(MediaFormat.KEY_WIDTH), format.getInteger(MediaFormat.KEY_HEIGHT),
                    mime, if (format.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) format.getInteger(MediaFormat.KEY_COLOR_TRANSFER) else null,
                    fps, ordered.size
                ))
                if (fps != null) {
                    val megabits = payloadBytes * 8.0 * fps / ordered.size / 1e6
                    val worstGap = ordered.zipWithNext { first, next -> (next - first) / 1000.0 }.max()
                    appendLine(String.format(Locale.US, "  Sampled %.2f fps, %.2f Mb/s, largest frame interval %.2f ms (%d frames)", fps, megabits, worstGap, ordered.size))
                }
            }
            val audio = audioDuration
            val video = videoDuration
            if (audio != null && video != null) {
                appendLine(String.format(Locale.US, "  Audio/video container duration difference: %.1f ms", kotlin.math.abs(audio - video) / 1e3))
            }
        }.trimEnd()
    } catch (_: Exception) {
        "  Saved file metadata could not be read."
    } finally {
        extractor.release()
    }
}
