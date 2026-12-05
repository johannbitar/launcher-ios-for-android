package net.adnan120hz.camera26

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import androidx.camera.core.DynamicRange
import androidx.camera.extensions.ExtensionMode
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import kotlin.math.roundToInt

enum class CamMode(val label: String) {
    TIME_LAPSE("TIME-LAPSE"),
    SLOW_MOTION("SLOW MOTION"),
    VIDEO("VIDEO"),
    PHOTO("PHOTO"),
    PORTRAIT("PORTRAIT"),
    PANO("PANO");

    val recordsVideo: Boolean get() = this == VIDEO || this == SLOW_MOTION
}

enum class FlashSetting { OFF, AUTO, ON }

enum class PhotoAspect { RATIO_4_3, RATIO_16_9, SQUARE }

enum class SheetKind { NONE, GRID, FLASH, EXPOSURE, TIMER, ASPECT, RESOLUTION, FILTER, STYLES, APERTURE, ACTION, CONFIG, PHOTO_RESOLUTION, FRAME_RATE }

data class VideoResOption(
    val label: String,
    val qualityName: String,
    val frameRates: List<Int> = listOf(30),
    val dynamicRange: DynamicRange = DynamicRange.SDR,
    val detailBitrate: Int? = null
)

class CameraState(context: Context) {
    // Nullable so screenshot tests (layoutlib contexts) can construct the
    // state even where SharedPreferences is unavailable; real devices always
    // get the real preferences store.
    private val prefs: SharedPreferences? = try {
        context.getSharedPreferences("camera26_prefs", Context.MODE_PRIVATE)
    } catch (e: Throwable) {
        null
    }

    var mode by mutableStateOf(CamMode.PHOTO)
    var facingFront by mutableStateOf(false)

    var flash by mutableStateOf(
        when (prefs?.getString("flash", "AUTO")) {
            "OFF" -> FlashSetting.OFF
            "ON" -> FlashSetting.ON
            else -> FlashSetting.AUTO
        }
    )
    var videoTorch by mutableStateOf(false)
    var timerSec by mutableStateOf(0)
    var aspect by mutableStateOf(
        when (prefs?.getString("aspect", "4_3")) {
            "16_9" -> PhotoAspect.RATIO_16_9
            "1_1" -> PhotoAspect.SQUARE
            else -> PhotoAspect.RATIO_4_3
        }
    )
    var liveGlass by mutableStateOf(prefs?.getBoolean("live_glass", true) ?: true)
    var measurePerformance by mutableStateOf(false)
    var gridOn by mutableStateOf(prefs?.getBoolean("grid", false) ?: false)

    // Exposure compensation (index into the device range).
    var exposureIndex by mutableStateOf(0)
    var exposureMin by mutableStateOf(0)
    var exposureMax by mutableStateOf(0)
    var exposureStep by mutableStateOf(0f)
    val exposureSupported: Boolean get() = exposureMax > exposureMin

    var zoomRatio by mutableFloatStateOf(1f)
    var desiredSessionId by mutableStateOf<String?>(null) // null = logical camera
    var sessionBound by mutableStateOf(false)   // controller bound to desired session
    var currentSessionRatio by mutableStateOf(1f)
    var sessionMinZoom by mutableStateOf(1f)
    var sessionMaxZoom by mutableStateOf(1f)

    var sheet by mutableStateOf(SheetKind.NONE)
    var dialVisible by mutableStateOf(false)

    var zoomDialDragging by mutableStateOf(false)


    /** Latest GitHub camera release found by the update checker (runtime). */

    // CONFIG (this app's own photo-quality settings, PhotoConfig.kt):
    // five real adjustments applied to captured photos, persisted.
    var configPresetId by mutableStateOf(prefs?.getString("config_preset", "default") ?: "default")
    var configSharpness by mutableFloatStateOf(prefs?.getFloat("config_sharpness", 0f) ?: 0f)
    var configSaturation by mutableFloatStateOf(prefs?.getFloat("config_saturation", 1f) ?: 1f)
    var configContrast by mutableFloatStateOf(prefs?.getFloat("config_contrast", 1f) ?: 1f)
    var configGamma by mutableFloatStateOf(prefs?.getFloat("config_gamma", 1f) ?: 1f)
    var configDenoise by mutableFloatStateOf(prefs?.getFloat("config_denoise", 0f) ?: 0f)

    fun photoConfig(): PhotoConfig = PhotoConfig(
        sharpness = configSharpness,
        saturation = configSaturation,
        contrast = configContrast,
        gamma = configGamma,
        denoise = configDenoise
    )

    /** Apply a CONFIG preset: fills the sliders, persists. */
    fun applyConfigPreset(preset: PhotoConfigPreset) {
        configPresetId = preset.id
        configSharpness = preset.config.sharpness
        configSaturation = preset.config.saturation
        configContrast = preset.config.contrast
        configGamma = preset.config.gamma
        configDenoise = preset.config.denoise
        persistAll()
    }

    /** Any manual slider move turns the preset into "Kustom". */
    fun markConfigCustom() {
        if (configPresetId != "custom") configPresetId = "custom"
    }

    // Mode carousel pill (below the shutter): horizontal drag offset in px,
    // written by the pill's gesture handler and settled back to 0 on release.
    var carouselDragPx by mutableFloatStateOf(0f)

    // True while a finger presses/drag the carousel pill: drives the iOS 26
    // Liquid Glass jelly-bubble on the selected capsule (idle = plain capsule).
    var carouselPressed by mutableStateOf(false)

    var settingsOpen by mutableStateOf(false)

    var focusPoint by mutableStateOf<Offset?>(null)
    var focusLocked by mutableStateOf(false)
    var focusNonce by mutableStateOf(0)

    var countdown by mutableStateOf<Int?>(null)
    var isRecording by mutableStateOf(false)
    var recordSeconds by mutableStateOf(0)
    var fastShutter by mutableStateOf(prefs?.getBoolean("fast_shutter", true) ?: true)
    var fastShutterAvailable by mutableStateOf(false)
    var fastShutterActive by mutableStateOf(false)
    var lowLatencyPhoto by mutableStateOf(false)
    var computationalPhoto by mutableStateOf(false)
    var quickTakePrewarm by mutableStateOf(prefs?.getBoolean("prewarm_quick_take", false) ?: false)
    var preserveWideOriginal by mutableStateOf(prefs?.getBoolean("preserve_wide_original", false) ?: false)
    var preferDedicatedTele by mutableStateOf(prefs?.getBoolean("dedicated_tele_photo", false) ?: false)
    var cameraXIds by mutableStateOf<Set<String>>(emptySet())
    val dedicatedTeleAvailable: Boolean
        get() = caps.backSessions.any { it.cameraId in cameraXIds && it.ratio in 1.8f..4.5f }
    var steadyPhotos by mutableStateOf(prefs?.getBoolean("steady_photos", false) ?: false)
    var automaticTone by mutableStateOf(prefs?.getBoolean("automatic_tone", false) ?: false)
    var photoFormats by mutableStateOf(PhotoFormats())
    var photoResolution by mutableStateOf(prefs?.getInt("photo_resolution", 12) ?: 12)
    var boundPhotoSize by mutableStateOf<android.util.Size?>(null)
    var fullPhotoSource by mutableStateOf(false)
    internal val softwarePhotoAspect: PhotoAspect?
        get() {
            val bound = boundPhotoSize
            val nativeRatio = bound?.let { maxOf(it.width, it.height).toDouble() / minOf(it.width, it.height) }
            return when {
                mode != CamMode.PHOTO && mode != CamMode.PORTRAIT -> null
                rawRequested && mode == CamMode.PHOTO && rawAvailable && uneditedPhoto -> null
                aspect == PhotoAspect.SQUARE -> PhotoAspect.SQUARE
                aspect == PhotoAspect.RATIO_16_9 && (fullPhotoSource ||
                    nativeRatio != null && kotlin.math.abs(nativeRatio - 16.0 / 9.0) >= 0.035) -> PhotoAspect.RATIO_16_9
                else -> null
            }
        }
    internal fun estimatedPhotoDimensions(): CropSize? {
        val source = if (computationalPhoto) photoFormats.outputSizeFor(24) ?: boundPhotoSize else boundPhotoSize
        return source?.let { photoCropSize(it.width, it.height, softwarePhotoAspect, imageZoomScale) }
    }
    var rawAvailable by mutableStateOf(false)
    var rawRequested by mutableStateOf(false)
    var pinchActive by mutableStateOf(false)
    var quickTake by mutableStateOf(false)
    var quickTakeLockArmed by mutableStateOf(false)
    var quickTakeLocked by mutableStateOf(false)

    var thumbBitmap by mutableStateOf<Bitmap?>(null)
    var thumbUri by mutableStateOf<Uri?>(null)

    var advancedVideoSizes by mutableStateOf(prefs?.getBoolean("advanced_video_sizes", false) ?: false)
    var hdrVideo by mutableStateOf(prefs?.getBoolean("video_hdr", false) ?: false)
    var stabilizeVideo by mutableStateOf(prefs?.getBoolean("video_stabilization", true) ?: true)
    var detailVideo by mutableStateOf(prefs?.getBoolean("detail_video", false) ?: false)
    var videoResOptions by mutableStateOf<List<VideoResOption>>(emptyList())
    var videoCameraId by mutableStateOf<String?>(null)
    var eightKStatus by mutableStateOf("Checking 8K support…")
    var videoRes by mutableStateOf<VideoResOption?>(null)
    var fps by mutableStateOf(prefs?.getInt("fps", 30) ?: 30)
    var savedQualityName: String? = prefs?.getString("video_quality", null)
    var nativeVideoReady by mutableStateOf(false)
    var videoPreparing by mutableStateOf(false)
    var hardwareVideoStabilization by mutableStateOf(false)
    val frameRates: List<Int> get() = videoRes?.frameRates ?: listOf(30)
    val isNativeVideo: Boolean get() = mode.recordsVideo && isNativeVideoQuality(videoRes?.qualityName)
    var timeLapseQuality by mutableStateOf(prefs?.getString("timelapse_quality", "FHD"))
    val ordinaryVideoFormats: List<VideoResOption>
        get() = standardVideoOptions(videoResOptions, hdrVideo, advancedVideoSizes)

    val highSpeedFormats: List<VideoResOption>
        get() = videoResOptions.filter { it.qualityName.startsWith("HIGH_SPEED_") }

    fun chooseVideoFormat(preferred: String?) {
        val choices = when (mode) {
            CamMode.SLOW_MOTION -> highSpeedFormats
            CamMode.VIDEO -> ordinaryVideoFormats
            else -> return
        }
        selectVideoFormat(choices.firstOrNull { it.qualityName == preferred }
            ?: choices.firstOrNull { mode == CamMode.VIDEO && it.qualityName.substringBefore('_') == preferred?.substringBefore('_') }
            ?: choices.firstOrNull())
    }

    val timeLapseFormats: List<VideoResOption>
        get() = videoResOptions.filter { it.qualityName in listOf("FHD", "HD", "SD") }
    val timeLapseFormat: VideoResOption?
        get() = timeLapseFormats.firstOrNull { it.qualityName == timeLapseQuality } ?: timeLapseFormats.firstOrNull()

    fun selectVideoFormat(option: VideoResOption?) {
        videoRes = option
        if (fps !in frameRates) fps = frameRates.firstOrNull { it == 30 } ?: frameRates.first()
    }

    var caps by mutableStateOf(DeviceCaps())
    var capsReady by mutableStateOf(false)
    var nightExtAvailable by mutableStateOf(false)
    var bokehExtAvailable by mutableStateOf(false)
    var softwarePortraitAvailable by mutableStateOf(false)
    var hdrExtAvailable by mutableStateOf(false)
    var autoExtAvailable by mutableStateOf(false)
    var hdrOn by mutableStateOf(prefs?.getBoolean("hdr_on", false) ?: false)
    var autoEnhance by mutableStateOf(prefs?.getBoolean("auto_enhance", false) ?: false)
    var maxPhotoDetail by mutableStateOf(prefs?.getBoolean("max_photo_detail", false) ?: false)
    var nightOn by mutableStateOf(false)
    var appliedExtension by mutableStateOf(ExtensionMode.NONE)
    var ultraHdrActive by mutableStateOf(false)

    val uneditedPhoto: Boolean
        get() = aspect != PhotoAspect.SQUARE && activeGrade() == null && photoConfig().isNeutral

    val useMaxPhotoDetail: Boolean
        get() = mode == CamMode.PHOTO && !facingFront && desiredSessionId == null &&
            caps.highDetailPhoto && maxPhotoDetail && uneditedPhoto

    var toast by mutableStateOf<String?>(null)

    // iOS-style transient status banner ("FLASH ON", "NIGHT MODE OFF", …)
    // shown at the top centre whenever a toggle changes. The nonce restarts
    // the auto-dismiss timer on every change.
    var bannerText by mutableStateOf<String?>(null)
    var bannerNonce by mutableStateOf(0)
    fun showBanner(text: String) {
        bannerText = text
        bannerNonce += 1
    }

    /** Portrait lighting effect id (see PortraitLights in Grade.kt). */
    var portraitLightId by mutableStateOf(
        prefs?.getString("portrait_light", "natural") ?: "natural"
    )
    internal val portraitBackdrop: PortraitBackdrop
        get() = if (!softwarePortraitAvailable) PortraitBackdrop.BLUR else when (portraitLightId) {
            "stage" -> PortraitBackdrop.STAGE
            "stage_mono" -> PortraitBackdrop.STAGE_MONO
            "high_key_mono" -> PortraitBackdrop.HIGH_KEY_MONO
            else -> PortraitBackdrop.BLUR
        }
    var micGranted by mutableStateOf(false)
    var micAsked by mutableStateOf(false)
    var bindError by mutableStateOf<String?>(null)

    // Real, device-gated features (no dead controls anywhere in the UI):
    // FILTER / STYLES are real colour grades applied at capture; APERTURE
    // drives the portrait background-blur strength; ACTION is video
    // stabilization; TIME-LAPSE runs an interval-capture encoder.
    var filterId by mutableStateOf<String?>(prefs?.getString("filter_id", null))
    var styleId by mutableStateOf<String?>(prefs?.getString("style_id", null))
    var apertureF by mutableStateOf(prefs?.getFloat("aperture_f", 2.8f) ?: 2.8f)
    var actionOn by mutableStateOf(false)

    // Software gyro EIS (ACTION mode): the GL gyro pipeline takes over the
    // VIDEO preview + recording when ACTION is on and the user toggle allows.
    var eisEnabled by mutableStateOf(prefs?.getBoolean("eis_enabled", true) ?: true)
    /** Runtime: the EIS GL pipeline currently owns the camera/preview. */
    var eisActive by mutableStateOf(false)
    /** Runtime latch: the pipeline failed on this device -> hw/plain fallback. */
    var eisFailed by mutableStateOf(false)
    /** Runtime: the EIS GL preview has actually presented frames, so the UI
     *  may swap the CameraX preview out for the GL surface. Until the first
     *  frame lands, the CameraX preview stays composed (never a black
     *  viewfinder while the pipeline spins up or fails). */
    var eisPreviewLive by mutableStateOf(false)

    val supportsSoftwareEisFormat: Boolean
        get() = videoRes?.qualityName in listOf("FHD", "HD", "SD") && fps == 30
    var timelapseRunning by mutableStateOf(false)
    var timelapseFrames by mutableStateOf(0)
    val timelapseIntervalMs: Long = 1000L

    // Panorama (real sweep-and-stitch, see Pano.kt): shutter starts a guided
    // sweep; the gyroscope (or a timed fallback) triggers frame captures at
    // even yaw steps and the frames are cylindrically stitched into one JPEG.
    var panoSweeping by mutableStateOf(false)
    var panoStitching by mutableStateOf(false)
    var panoProgress by mutableFloatStateOf(0f)
    var panoFrameCount by mutableStateOf(0)
    var panoTooFast by mutableStateOf(false)
    var panoDirRight by mutableStateOf(true)

    // Grade adjustment (Styles/Filters): overall intensity + warmth shift,
    // applied for real on top of the selected preset's matrix.
    var gradeIntensity by mutableFloatStateOf(prefs?.getFloat("grade_intensity", 1f) ?: 1f)
    var gradeWarmth by mutableFloatStateOf(prefs?.getFloat("grade_warmth", 0f) ?: 0f)

    /** The active colour grade preset: a chosen filter wins over a style, like iOS. */
    fun activeGrade(): GradePreset? =
        filterId?.let { id -> FilterPresets.firstOrNull { it.id == id } }
            ?: styleId?.let { id -> StylePresets.firstOrNull { it.id == id } }
            ?: if (mode == CamMode.PORTRAIT) {
                // Portrait lighting rides the same real grade pipeline:
                // a chosen lighting look grades the captured portrait.
                PortraitLights.firstOrNull { it.preset.id == portraitLightId }
                    ?.takeIf { it.real && it.preset.id != "natural" }?.preset
            } else null

    /** The active grade as a colour matrix, including intensity/warmth adjustments. */
    fun activeGradeMatrix(): FloatArray? =
        activeGrade()?.matrix(gradeIntensity, gradeWarmth)

    /** Portrait blur strength 0..1 derived from the ƒ slider (wide ƒ = strong blur). */
    val apertureStrength: Float
        get() = ((16f - apertureF) / (16f - 1.4f)).coerceIn(0.05f, 1f)

    /**
     * Capability-based mode availability for the five real modes.
     * PANO is real (gyro-guided sweep + cylindrical stitch, Pano.kt) and
     * always available — without a gyroscope it falls back to timed
     * captures with the same guide. (CINEMATIC and SLO-MO were removed
     * entirely by user order — no ghost modes remain.)
     */
    fun modeAvailable(m: CamMode): Boolean = when (m) {
        CamMode.PHOTO, CamMode.VIDEO -> true
        CamMode.SLOW_MOTION -> highSpeedFormats.isNotEmpty()
        // BOKEH extension when the OEM provides it, otherwise the real
        // ML Kit segmentation portrait pipeline.
        CamMode.PORTRAIT -> bokehExtAvailable || softwarePortraitAvailable
        CamMode.TIME_LAPSE -> caps.timelapseAvailable
        CamMode.PANO -> true
    }

    /** ExtensionMode to bind with, or NONE. Portrait=Bokeh, Night=Night extension. */
    val extensionMode: Int
        get() = when {
            mode == CamMode.PORTRAIT && bokehExtAvailable && portraitBackdrop == PortraitBackdrop.BLUR -> ExtensionMode.BOKEH
            nightOn && nightExtAvailable && mode == CamMode.PHOTO -> ExtensionMode.NIGHT
            hdrOn && hdrExtAvailable && mode == CamMode.PHOTO && !useMaxPhotoDetail -> ExtensionMode.HDR
            autoEnhance && autoExtAvailable && mode == CamMode.PHOTO && !useMaxPhotoDetail -> ExtensionMode.AUTO
            else -> ExtensionMode.NONE
        }

    val dialMin: Float get() = (currentSessionRatio * sessionMinZoom).coerceAtLeast(0.1f)
    val nativeZoomMax: Float get() = (currentSessionRatio * sessionMaxZoom).coerceAtLeast(dialMin)
    val supportsExtendedPhotoZoom: Boolean
        get() = mode == CamMode.PHOTO && !facingFront && !rawRequested && photoResolution == 12 &&
            !useMaxPhotoDetail && extensionMode == ExtensionMode.NONE
    val dialMax: Float get() = if (supportsExtendedPhotoZoom && !quickTake && !isRecording &&
        !videoPreparing && nativeZoomMax >= 5f) maxOf(nativeZoomMax, 30f) else nativeZoomMax
    val imageZoomScale: Float get() = if (supportsExtendedPhotoZoom && !quickTake && !isRecording &&
        !videoPreparing) (zoomRatio / nativeZoomMax).coerceAtLeast(1f) else 1f

    val canSwitchLens: Boolean
        get() = !facingFront && !isNativeVideo && !isRecording && !videoPreparing &&
            !eisActive && !timelapseRunning && !panoSweeping

    fun quickStops(): List<Float> {
        val inRange = if (canSwitchLens) {
            caps.logicalMinZoomRatio..maxOf(caps.logicalMaxZoomRatio, dialMax)
        } else {
            dialMin..dialMax
        }
        val options = mutableListOf(inRange.start, 1f, 2f)
        if (!facingFront && !isNativeVideo) options += caps.physicalLensRatios
        val stops = options.filter { it in inRange }.toMutableList()
        if (canSwitchLens) stops += caps.backSessions.filter { it.cameraId in cameraXIds }.map { it.ratio }
        // Keep the logical minimum when an adjacent standalone lens rounds to the same label.
        return stops.distinctBy { (it * 10).roundToInt() }.sorted().ifEmpty { listOf(dialMin) }
    }

    /** Standalone lens switches happen only from a stop, never from a drag. */
    fun pickedLens(stop: Float): LensSession? {
        if (!canSwitchLens) return null
        val logical = LensSession(null, 1f, caps.baseEqMm, "1×")
        val separate = caps.backSessions.firstOrNull {
            it.cameraId in cameraXIds && kotlin.math.abs(it.ratio - stop) < 0.025f
        }
        if (mode == CamMode.PHOTO && preferDedicatedTele && separate != null && separate.ratio in 1.8f..4.5f) {
            return separate
        }
        val servedByLogical = stop in caps.logicalMinZoomRatio..caps.logicalMaxZoomRatio
        return if (servedByLogical) logical else separate
    }

    val currentEqMm: Int
        get() = if (caps.baseEqMm > 0f) (zoomRatio * caps.baseEqMm).roundToInt() else 0

    fun persistAll() {
        val p = prefs ?: return
        p.edit()
            .putString("flash", flash.name)
            .putString(
                "aspect", when (aspect) {
                    PhotoAspect.RATIO_4_3 -> "4_3"
                    PhotoAspect.RATIO_16_9 -> "16_9"
                    PhotoAspect.SQUARE -> "1_1"
                }
            )
            .putBoolean("grid", gridOn)
            .putBoolean("live_glass", liveGlass)
            .putBoolean("fast_shutter", fastShutter)
            .putInt("photo_resolution", photoResolution)
            .putBoolean("prewarm_quick_take", quickTakePrewarm)
            .putBoolean("preserve_wide_original", preserveWideOriginal)
            .putBoolean("dedicated_tele_photo", preferDedicatedTele)
            .putBoolean("steady_photos", steadyPhotos)
            .putBoolean("automatic_tone", automaticTone)
            .putBoolean("video_hdr", hdrVideo)
            .putBoolean("advanced_video_sizes", advancedVideoSizes)
            .putBoolean("video_stabilization", stabilizeVideo)
            .putBoolean("detail_video", detailVideo)
            .putInt("fps", fps)
            .putString("video_quality", savedQualityName)
            .putString("timelapse_quality", timeLapseQuality)
            .putBoolean("hdr_on", hdrOn)
            .putBoolean("auto_enhance", autoEnhance)
            .putBoolean("max_photo_detail", maxPhotoDetail)
            .putString("filter_id", filterId)
            .putString("style_id", styleId)
            .putString("portrait_light", portraitLightId)
            .putFloat("aperture_f", apertureF)
            .putBoolean("eis_enabled", eisEnabled)
            .putFloat("grade_intensity", gradeIntensity)
            .putFloat("grade_warmth", gradeWarmth)
            .putString("config_preset", configPresetId)
            .putFloat("config_sharpness", configSharpness)
            .putFloat("config_saturation", configSaturation)
            .putFloat("config_contrast", configContrast)
            .putFloat("config_gamma", configGamma)
            .putFloat("config_denoise", configDenoise)
            .apply()
    }
}
