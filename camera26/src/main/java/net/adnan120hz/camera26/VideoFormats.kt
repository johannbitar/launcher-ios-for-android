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
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraInfo
import androidx.camera.core.Preview
import androidx.camera.core.SessionConfig
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.DynamicRange
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import kotlin.math.abs

internal const val EIGHT_K_QUALITY = "8KUHD"

internal data class EightKProfile(
    val cameraId: String,
    val size: Size,
    val previewSize: Size,
    val fps: Int,
    val aeRange: Range<Int>?,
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
    val eightKStatus: String
)

internal fun readVideoFormats(
    context: Context,
    info: CameraInfo,
    includeAlternateMain: Boolean,
    rejectedCameraIds: Set<String>
): CameraVideoFormats {
    val cameraId = info.camera2Id()
    val manager = checkNotNull(context.getSystemService(CameraManager::class.java))
    val chars = manager.getCameraCharacteristics(cameraId)
    val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
    val aeRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
    val capabilities = Recorder.getVideoCapabilities(info)
    val qualities = capabilities.getSupportedQualities(DynamicRange.SDR)

    fun ratesFor(quality: Quality, range: DynamicRange): List<Int> {
        val size = QualitySelector.getResolution(info, quality)
        val duration = size?.let {
            runCatching { map?.getOutputMinFrameDuration(MediaRecorder::class.java, it) }.getOrNull()
        } ?: 0L
        val sessionRanges = if (Build.VERSION.SDK_INT >= 35 &&
            (chars.get(CameraCharacteristics.INFO_SESSION_CONFIGURATION_QUERY_VERSION) ?: 0) >= 35
        ) {
            runCatching { sessionFrameRates(info, quality, range) }.getOrNull()
        } else null
        if (range != DynamicRange.SDR && sessionRanges.isNullOrEmpty()) return listOf(0)
        val exposedRanges = sessionRanges?.takeUnless { it.isEmpty() } ?: aeRanges.toSet()
        val candidates = (listOf(24, 25, 30) + exposedRanges.filter { it.lower == it.upper }.map { it.upper })
            .distinct().sorted().filter { it in 24..240 }
        val supported = candidates.filter { fps ->
            val exactRange = exposedRanges.any { it.upper == fps && (fps <= 30 || it.lower == fps) }
            val withinStreamLimit = duration == 0L || 1_000_000_000.0 / duration >= fps - 0.5
            exactRange && withinStreamLimit &&
                (fps <= 30 || size != null && duration > 0L && findVideoEncoder(size, fps) != null)
        }
        return supported.ifEmpty { listOf(0) }
    }

    val options = listOf(
        Triple("4K", "UHD", Quality.UHD),
        Triple("1080p", "FHD", Quality.FHD),
        Triple("720p", "HD", Quality.HD),
        Triple("SD", "SD", Quality.SD)
    ).mapNotNull { (label, name, quality) ->
        if (quality !in qualities) return@mapNotNull null
        VideoResOption(label, name, ratesFor(quality, DynamicRange.SDR))
    }

    val eightK = findEightKProfile(manager, cameraId, chars, includeAlternateMain, rejectedCameraIds)
    val hdr = listOf(
        Triple("HLG", "HDR", DynamicRange.HLG_10_BIT),
        Triple("HDR10", "HDR10", DynamicRange.HDR10_10_BIT),
        Triple("HDR10+", "HDR10P", DynamicRange.HDR10_PLUS_10_BIT)
    ).flatMap { (label, name, range) ->
        val supported = runCatching { capabilities.getSupportedQualities(range) }.getOrDefault(emptyList())
        listOf("UHD" to Quality.UHD, "FHD" to Quality.FHD).mapNotNull { (qualityName, quality) ->
            val standard = options.firstOrNull { it.qualityName == qualityName }
            if (quality !in supported || standard == null) null
            else VideoResOption("${standard.label} $label", "${qualityName}_$name", ratesFor(quality, range), range)
        }
    }
    return CameraVideoFormats(
        options + hdr + listOfNotNull(eightK.profile?.let { VideoResOption("8K", EIGHT_K_QUALITY, listOf(it.fps)) }),
        eightK.profile,
        eightK.detail
    )
}

private fun sessionFrameRates(info: CameraInfo, quality: Quality, range: DynamicRange): Set<Range<Int>> {
    val preview = Preview.Builder().setResolutionSelector(
        ResolutionSelector.Builder().setAspectRatioStrategy(
            AspectRatioStrategy(AspectRatio.RATIO_16_9, AspectRatioStrategy.FALLBACK_RULE_AUTO)
        ).build()
    ).build()
    val recorder = Recorder.Builder().setQualitySelector(QualitySelector.from(quality)).build()
    val video = VideoCapture.Builder(recorder).setDynamicRange(range).build()
    return info.getSupportedFrameRateRanges(SessionConfig(preview, video))
}

private enum class EightKStage { STREAM, PREVIEW, RATE, ENCODER, SESSION, AVAILABLE }

private data class EightKProbe(
    val stage: EightKStage,
    val detail: String,
    val profile: EightKProfile? = null
)

private fun findEightKProfile(
    manager: CameraManager,
    activeId: String,
    activeChars: CameraCharacteristics,
    includeAlternateMain: Boolean,
    rejectedCameraIds: Set<String>
): EightKProbe {
    if (activeChars.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) {
        return EightKProbe(EightKStage.STREAM, "8K recording requires a supported rear camera.")
    }
    val cameras = mutableListOf(activeId to activeChars)
    val focalMm = eqFocalMm(activeChars)
    if (includeAlternateMain && focalMm > 0f) {
        // Only separately openable rear IDs with a main-lens field of view.
        for (id in manager.cameraIdList.filter { it != activeId }) {
            val chars = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: continue
            if (chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK &&
                abs(eqFocalMm(chars) / focalMm - 1f) <= 0.15f
            ) cameras += id to chars
        }
    }

    var closest = EightKProbe(EightKStage.STREAM, "Android exposes no 7680 × 4320 recording stream for this lens.")
    for ((cameraId, chars) in cameras) {
        if (cameraId in rejectedCameraIds) {
            closest = EightKProbe(EightKStage.SESSION, "The phone rejected the 8K recording session on camera $cameraId.")
            continue
        }
        val maps = buildList {
            chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.let { add(it to false) }
            if (Build.VERSION.SDK_INT >= 31) {
                chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
                    ?.let { add(it to true) }
            }
        }
        for ((map, maximum) in maps) {
            val probe = runCatching { readEightKProfile(cameraId, chars, map, maximum) }.getOrNull()
                ?: continue
            if (probe.profile != null) return probe
            if (probe.stage > closest.stage) closest = probe
        }
    }
    return closest
}

private fun readEightKProfile(
    cameraId: String,
    chars: CameraCharacteristics,
    map: StreamConfigurationMap,
    maximumSensorResolution: Boolean
): EightKProbe {
    val size = Size(7680, 4320)
    if (size !in map.getOutputSizes(MediaRecorder::class.java).orEmpty()) {
        return EightKProbe(EightKStage.STREAM, "Android exposes no 7680 × 4320 recording stream for this lens.")
    }
    val previewSize = map.getOutputSizes(SurfaceTexture::class.java).orEmpty()
        .filter { it.width <= 1280 && it.height <= 720 }
        .minByOrNull {
            abs(it.width.toDouble() / it.height - 16.0 / 9.0) * 10_000.0 +
                (1280 - it.width)
        } ?: return EightKProbe(EightKStage.PREVIEW, "Camera $cameraId exposes 8K without a compatible preview stream.")
    val declared = if (Build.VERSION.SDK_INT >= 31) {
        runCatching { CamcorderProfile.getAll(cameraId, CamcorderProfile.QUALITY_8KUHD) }
            .getOrNull()?.videoProfiles?.firstOrNull {
                it.width == size.width && it.height == size.height &&
                    (Build.VERSION.SDK_INT < 33 || it.bitDepth == 8)
            }
            ?.let { RecorderProfile(it.frameRate, it.codec, it.bitrate) }
    } else null
    val duration = map.getOutputMinFrameDuration(MediaRecorder::class.java, size)
    val aeRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
    val fps = selectEightKFrameRate(declared?.frameRate, duration, aeRanges.map { it.lower..it.upper })
        ?: return EightKProbe(EightKStage.RATE, "Camera $cameraId exposes 8K without a compatible recording frame rate.")
    val aeRange = aeRanges.filter { it.upper == fps }.maxByOrNull { it.lower }
    val matchingProfile = declared?.takeIf { it.frameRate == fps }
    val codec = findVideoEncoder(size, fps, matchingProfile?.codec)
        ?: return EightKProbe(EightKStage.ENCODER, "No hardware encoder accepts 7680 × 4320 at $fps fps.")
    val bitrate = (matchingProfile?.bitrate ?: 100_000_000).coerceIn(codec.bitrateRange.lower, codec.bitrateRange.upper)
    val maxZoom = if (Build.VERSION.SDK_INT >= 30) {
        chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.upper
    } else null
    val profile = EightKProfile(
        cameraId, size, previewSize, fps, aeRange, codec.encoder, bitrate,
        chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90,
        maximumSensorResolution,
        maxZoom ?: chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f,
        chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true,
        chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?.contains(1) == true
    )
    return EightKProbe(EightKStage.AVAILABLE, "8K at $fps fps is exposed on camera $cameraId.", profile)
}

internal fun selectEightKFrameRate(
    declaredRate: Int?,
    minFrameDurationNs: Long,
    exposureRanges: List<IntRange>
): Int? {
    fun fits(rate: Int) = rate > 0 && (
        minFrameDurationNs <= 0 || 1_000_000_000.0 / minFrameDurationNs >= rate - 0.5
        )
    if (declaredRate != null && fits(declaredRate)) return declaredRate
    if (minFrameDurationNs <= 0) return null
    return listOf(30, 24).firstOrNull { rate ->
        fits(rate) && exposureRanges.any { it.last == rate }
    }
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
