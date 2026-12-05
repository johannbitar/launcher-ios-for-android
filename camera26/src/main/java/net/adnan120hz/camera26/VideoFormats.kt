package net.adnan120hz.camera26

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.CamcorderProfile
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Build
import android.util.Range
import android.util.Size
import androidx.camera.core.CameraInfo
import androidx.camera.core.DynamicRange
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import kotlin.math.roundToInt

internal const val EIGHT_K_QUALITY = "8KUHD"

internal data class EightKProfile(
    val cameraId: String,
    val size: Size,
    val previewSize: Size,
    val fps: Int,
    val aeRange: Range<Int>,
    val encoder: Int,
    val bitrate: Int,
    val sensorOrientation: Int,
    val maximumSensorResolution: Boolean,
    val maxZoom: Float,
    val torch: Boolean,
    val opticalStabilization: Boolean
)

internal data class CameraVideoFormats(
    val options: List<VideoResOption>,
    val eightK: EightKProfile?,
    val eightKStatus: String = "8K support not yet checked."
)

internal fun readVideoFormats(context: Context, info: CameraInfo): CameraVideoFormats {
    val cameraId = info.camera2Id()
    val manager = checkNotNull(context.getSystemService(CameraManager::class.java))
    val chars = manager.getCameraCharacteristics(cameraId)
    val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
    val aeRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
    val capabilities = Recorder.getVideoCapabilities(info)
    val qualities = capabilities.getSupportedQualities(DynamicRange.SDR)

    val options = listOf(
        Triple("4K", "UHD", Quality.UHD),
        Triple("1080p", "FHD", Quality.FHD),
        Triple("720p", "HD", Quality.HD),
        Triple("SD", "SD", Quality.SD)
    ).mapNotNull { (label, name, quality) ->
        if (quality !in qualities) return@mapNotNull null
        val size = QualitySelector.getResolution(info, quality)
        val minDuration = size?.let {
            runCatching { map?.getOutputMinFrameDuration(MediaRecorder::class.java, it) }
                .getOrNull()
        } ?: 0L
        val rates = listOf(24, 30, 60).filter { fps ->
            val exactRange = aeRanges.any { it.upper == fps } &&
                (fps <= 30 || aeRanges.any { it.lower == fps && it.upper == fps })
            val withinStreamLimit = minDuration == 0L || 1_000_000_000.0 / minDuration >= fps - 0.5
            exactRange && withinStreamLimit &&
                (fps < 60 || size != null && minDuration > 0L && findVideoEncoder(size, fps) != null)
        }
        VideoResOption(label, name, rates.ifEmpty { listOf(0) })
    }

    val eightKReasons = mutableListOf<String>()
    val rear = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
    val eightK = if (rear) {
        findEightKProfile(cameraId, chars, aeRanges, eightKReasons)
    } else null
    val eightKStatus = when {
        eightK != null -> "Native 7680 × 4320 at ${eightK.fps} fps reported; recording still needs a successful session."
        !rear -> "8K is not exposed for the front camera."
        else -> "Camera $cameraId: " + eightKReasons.joinToString(" • ")
    }
    val hlgQualities = runCatching { capabilities.getSupportedQualities(DynamicRange.HLG_10_BIT) }.getOrDefault(emptyList())
    val hdr = listOf("UHD" to Quality.UHD, "FHD" to Quality.FHD).mapNotNull { (name, quality) ->
        val standard = options.firstOrNull { it.qualityName == name } ?: return@mapNotNull null
        if (quality !in hlgQualities || 30 !in standard.frameRates) return@mapNotNull null
        VideoResOption("${standard.label} HDR", "${name}_HDR", listOf(30), DynamicRange.HLG_10_BIT)
    }
    return CameraVideoFormats(
        options + hdr + listOfNotNull(eightK?.let { VideoResOption("8K", EIGHT_K_QUALITY, listOf(it.fps)) }),
        eightK,
        eightKStatus
    )
}

private fun findEightKProfile(
    cameraId: String,
    chars: CameraCharacteristics,
    aeRanges: Array<out Range<Int>>,
    reasons: MutableList<String>
): EightKProfile? {
    fun probe(map: StreamConfigurationMap?, maximum: Boolean): EightKProfile? {
        val label = if (maximum) "Max-resolution map" else "Standard map"
        if (map == null) {
            reasons += "$label not exposed"
            return null
        }
        return runCatching {
            readEightKProfile(cameraId, chars, aeRanges, map, maximum) { reason ->
                reasons += "$label: $reason"
            }
        }.getOrElse {
            reasons += "$label: capability query failed"
            null
        }
    }
    probe(chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP), false)?.let { return it }
    if (Build.VERSION.SDK_INT >= 31) {
        probe(chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION), true)?.let { return it }
    }
    return null
}

private fun readEightKProfile(
    cameraId: String,
    chars: CameraCharacteristics,
    aeRanges: Array<out Range<Int>>,
    map: StreamConfigurationMap,
    maximumSensorResolution: Boolean,
    onReject: (String) -> Unit
): EightKProfile? {
    fun reject(reason: String): EightKProfile? { onReject(reason); return null }
    val size = Size(7680, 4320)
    if (size !in map.getOutputSizes(MediaRecorder::class.java).orEmpty()) {
        return reject("no public 7680 × 4320 recorder output")
    }
    val previewSize = map.getOutputSizes(SurfaceTexture::class.java).orEmpty()
        .filter { it.width <= 1280 && it.height <= 720 }
        .minByOrNull {
            kotlin.math.abs(it.width.toDouble() / it.height - 16.0 / 9.0) * 10_000.0 +
                (1280 - it.width)
        } ?: return reject("no compatible preview stream")
    val declared = if (Build.VERSION.SDK_INT >= 31) {
        runCatching { CamcorderProfile.getAll(cameraId, CamcorderProfile.QUALITY_8KUHD) }
            .getOrNull()?.videoProfiles?.firstOrNull { it.width == size.width && it.height == size.height }
            ?.let { RecorderProfile(it.frameRate, it.codec, it.bitrate) }
    } else null
    val duration = map.getOutputMinFrameDuration(MediaRecorder::class.java, size)
    val fps = declared?.frameRate ?: run {
        if (duration <= 0L) return reject("no usable 8K timing/profile information")
        val reportedFps = (1_000_000_000.0 / duration).roundToInt()
        listOf(30, 24).firstOrNull { it <= reportedFps && aeRanges.any { range -> range.upper == it } }
            ?: return reject("no supported 24/30 fps 8K stream")
    }
    if (fps <= 0 || (duration > 0 && 1_000_000_000.0 / duration < fps - 0.5)) {
        return reject("declared frame rate exceeds stream limit")
    }
    val aeRange = aeRanges.filter { it.upper == fps }.maxByOrNull { it.lower }
        ?: return reject("no compatible auto-exposure frame-rate range")
    val codec = findVideoEncoder(size, fps, declared?.codec)
        ?: return reject("no hardware H.264/HEVC encoder for native 8K at $fps fps")
    val bitrate = (declared?.bitrate ?: 100_000_000).coerceIn(codec.bitrateRange.lower, codec.bitrateRange.upper)
    val maxZoom = if (Build.VERSION.SDK_INT >= 30) {
        chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.upper
    } else null
    return EightKProfile(
        cameraId, size, previewSize, fps, aeRange, codec.encoder, bitrate,
        chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90,
        maximumSensorResolution,
        maxZoom ?: chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f,
        chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true,
        chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?.contains(1) == true
    )
}

private data class RecorderProfile(val frameRate: Int, val codec: Int, val bitrate: Int)
private data class VideoEncoder(val encoder: Int, val bitrateRange: Range<Int>)

private fun findVideoEncoder(size: Size, fps: Int, preferred: Int? = null): VideoEncoder? {
    val encoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { it.isEncoder && it.isHardwareAccelerated }
    val candidates = listOf(
        MediaRecorder.VideoEncoder.HEVC to MediaFormat.MIMETYPE_VIDEO_HEVC,
        MediaRecorder.VideoEncoder.H264 to MediaFormat.MIMETYPE_VIDEO_AVC
    ).sortedBy { if (it.first == preferred) 0 else 1 }
    for ((encoder, mime) in candidates) {
        for (codec in encoders) {
            val caps = runCatching { codec.getCapabilitiesForType(mime) }.getOrNull() ?: continue
            val video = caps.videoCapabilities ?: continue
            if (MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface in caps.colorFormats &&
                video.areSizeAndRateSupported(size.width, size.height, fps.toDouble())
            ) {
                return VideoEncoder(encoder, video.bitrateRange)
            }
        }
    }
    return null
}
