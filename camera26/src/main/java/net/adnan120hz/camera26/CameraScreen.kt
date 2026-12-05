package net.adnan120hz.camera26

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.DynamicRange
import androidx.camera.extensions.ExtensionMode
import androidx.camera.video.Quality
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

private fun qualityOf(name: String): Quality = when (name.substringBefore('_')) {
    "UHD" -> Quality.UHD
    "FHD" -> Quality.FHD
    "HD" -> Quality.HD
    else -> Quality.SD
}

private fun latestMediaUri(resolver: ContentResolver): Uri? {
    fun queryLatest(collection: Uri): Pair<Uri, Long>? {
        val proj = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_ADDED)
        return try {
            resolver.query(
                collection, proj, null, null,
                MediaStore.MediaColumns.DATE_ADDED + " DESC"
            )?.use { c ->
                if (c.moveToFirst()) {
                    ContentUris.withAppendedId(collection, c.getLong(0)) to c.getLong(1)
                } else null
            }
        } catch (e: Throwable) {
            null
        }
    }
    val img = queryLatest(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
    val vid = queryLatest(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
    return when {
        img == null -> vid?.first
        vid == null -> img.first
        else -> if (img.second >= vid.second) img.first else vid.first
    }
}

/** Copy a finished time-lapse MP4 from cache into MediaStore (Movies/Aperture Camera). */
private fun saveVideoFileToMediaStore(context: Context, file: File): Uri? {
    if (file.length() == 0L) return null
    val resolver = context.contentResolver
    val name = java.text.SimpleDateFormat("'TL_'yyyyMMdd_HHmmss_SSS'.mp4'", java.util.Locale.US)
        .format(java.util.Date())
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, name)
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Aperture Camera")
        put(MediaStore.Video.Media.IS_PENDING, 1)
    }
    val uri = runCatching { resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) }
        .getOrNull() ?: return null
    return try {
        val output = resolver.openOutputStream(uri) ?: throw IOException("No video output stream")
        output.use { out -> file.inputStream().use { input -> input.copyTo(out) } }
        val published = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
        if (resolver.update(uri, published, null, null) != 1) throw IOException("Could not publish the clip")
        uri
    } catch (_: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        null
    }
}

@Composable
fun CameraScreen() {
    val context = LocalContext.current
    val lifecycleOwner = remember { context as LifecycleOwner }
    val state = remember { CameraState(context) }
    val controller = remember { CameraController(context) }
    val scope = rememberCoroutineScope()
    val videoEvidence = remember(context) { VideoEvidenceLog(context.applicationContext) }
    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    val captureFlash = remember { Animatable(0f) }
    val focusScale = remember { Animatable(1f) }
    var exposureAcc by remember { mutableFloatStateOf(0f) }
    val photoQueue = remember { PhotoCaptureQueue() }
    var benchmarkJob by remember { mutableStateOf<Job?>(null) }
    var benchmarkProgress by remember { mutableStateOf<String?>(null) }
    var benchmarkSummary by remember { mutableStateOf<String?>(null) }
    val photoTiming = remember { PhotoTiming() }
    var rejectedPhotoProfile by remember { mutableStateOf<Triple<Pair<Boolean,String?>, Int, PhotoAspect>?>(null) }
    var shutterDown by remember { mutableLongStateOf(0L) }
    var firstPreviewMs by remember { mutableStateOf<Long?>(null) }
    val startupNanos = remember { SystemClock.elapsedRealtimeNanos() }
    DisposableEffect(previewView, lifecycleOwner) {
        val stream = previewView?.previewStreamState
        val observer = androidx.lifecycle.Observer<PreviewView.StreamState> { state ->
            if (state == PreviewView.StreamState.STREAMING && firstPreviewMs == null) {
                firstPreviewMs = (SystemClock.elapsedRealtimeNanos() - startupNanos) / 1_000_000
            }
        }
        stream?.observe(lifecycleOwner, observer)
        onDispose { stream?.removeObserver(observer) }
    }
    var thumbnailJob by remember { mutableStateOf<Job?>(null) }
    var quickTakeVideoSession by remember { mutableStateOf(false) }
    var quickTakeStopping by remember { mutableStateOf(false) }
    var lastVideoUri by remember { mutableStateOf<Uri?>(null) }
    var lastPhotoUri by remember { mutableStateOf<Uri?>(null) }
    var cameraTiming by remember { mutableStateOf<CameraTiming?>(null) }
    DisposableEffect(state.measurePerformance, context) {
        controller.zoomTiming.enabled = state.measurePerformance
        controller.frames.enabled = state.measurePerformance
        if (state.measurePerformance) {
            controller.frames.clear()
            photoTiming.clear()
        }
        val window = (context as? android.app.Activity)?.window
        val timing = if (state.measurePerformance && window != null) CameraTiming(window) else null
        cameraTiming = timing
        onDispose {
            timing?.close()
        }
    }
    var captureRotation by remember { mutableStateOf(Surface.ROTATION_0) }

    var eightKProfile by remember { mutableStateOf<NativeVideoProfile?>(null) }
    var highSpeedProfiles by remember { mutableStateOf<Map<String, NativeVideoProfile>>(emptyMap()) }
    var rejectedHighSpeedIds by remember { mutableStateOf(emptySet<String>()) }
    var rejectedEightKCameraIds by remember { mutableStateOf(emptySet<String>()) }
    var nativeVideoFailure by remember { mutableStateOf<String?>(null) }
    var nativeRecorder by remember { mutableStateOf<NativeVideoRecorder?>(null) }
    var nativeTexture by remember { mutableStateOf<SurfaceTexture?>(null) }
    var nativePreviewSize by remember { mutableStateOf(0 to 0) }
    var cameraVisible by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    val cameraKey = state.facingFront to state.desiredSessionId
    var probedCameraKey by remember { mutableStateOf<Pair<Boolean, String?>?>(null) }
    val videoProbeKey = Triple(cameraKey, rejectedEightKCameraIds, rejectedHighSpeedIds)
    var probedVideoKey by remember { mutableStateOf<Triple<Pair<Boolean, String?>, Set<String>, Set<String>>?>(null) }
    val videoFormatsReady = probedVideoKey == videoProbeKey
    val needsVideoFormats = state.capsReady &&
        (state.mode.recordsVideo || state.mode == CamMode.TIME_LAPSE || state.settingsOpen || firstPreviewMs != null)
    val selectedNativeProfile = if (videoFormatsReady && state.mode.recordsVideo) {
        when (state.videoRes?.qualityName) {
            EIGHT_K_QUALITY -> eightKProfile
            else -> state.videoRes?.qualityName?.let(highSpeedProfiles::get)
        }
    } else null
    var firstModeEffect by remember { mutableStateOf(true) }
    val haptics = LocalHapticFeedback.current
    val modePulse = remember { Animatable(0f) }
    var timelapseEncoder by remember { mutableStateOf<TimelapseEncoder?>(null) }
    var timelapseFile by remember { mutableStateOf<File?>(null) }

    // Software gyro EIS (ACTION): the GL pipeline owns the camera while it
    // is live; CameraX stays unbound in that window.
    var eisPipeline by remember { mutableStateOf<EisPipeline?>(null) }
    var eisReleasing by remember { mutableStateOf(false) }
    var eisSurface by remember { mutableStateOf<Surface?>(null) }
    var eisSurfaceSize by remember { mutableStateOf(0 to 0) }
    var eisFacing by remember { mutableStateOf(state.facingFront) }
    // fix11 ordered-handover bookkeeping: a pipeline failure must not
    // surface (or rebind CameraX) until the camera is really released,
    // and its failure notice is only shown once the replacement preview
    // is bound and on screen. eisGen invalidates stale teardowns.
    var eisFailureNoticePending by remember { mutableStateOf(false) }
    var eisFailureNoticeText by remember { mutableStateOf("") }
    var eisGen by remember { mutableStateOf(0) }
    val eisWanted = videoFormatsReady && state.mode == CamMode.VIDEO && state.actionOn && state.eisEnabled &&
        state.caps.gyroAvailable && state.supportsSoftwareEisFormat &&
        state.desiredSessionId == null && !state.eisFailed && cameraVisible
    // A shutter tap that lands while the EIS pipeline is still spinning up
    // (or whose encoder start failed) is parked here and resolved on the
    // EIS / plain path as soon as either is ready — the tap is never dropped.
    var pendingEisRecord by remember { mutableStateOf(false) }
    var pendingFallbackRecord by remember { mutableStateOf(false) }
    var lastZoomStopIdx by remember { mutableStateOf(-1) }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        state.micGranted = granted
        state.micAsked = true
    }
    fun requestMic() {
        state.micAsked = true
        micLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    fun refreshThumb(preferredUri: Uri? = null, timing: PhotoTiming.Shot? = null) {
        thumbnailJob?.cancel()
        thumbnailJob = scope.launch {
            val result = withContext(Dispatchers.IO) {
                val resolver = context.contentResolver
                val latest = preferredUri ?: latestMediaUri(resolver) ?: return@withContext null
                val thumbnail = runCatching { resolver.loadThumbnail(latest, Size(160, 160), null) }.getOrNull()
                latest to thumbnail
            } ?: return@launch
            state.thumbUri = result.first
            state.thumbBitmap = result.second
            if (result.second != null && timing != null) timing.thumbnail = SystemClock.elapsedRealtimeNanos()
        }
    }

    fun doCapture(
        touchReleased: Long = 0L,
        benchmark: Boolean = false,
        completed: (Boolean) -> Unit = {}
    ) {
        if (!state.sessionBound) {
            completed(false)
            return
        }
        val portraitStrength = if (state.mode == CamMode.PORTRAIT &&
            state.appliedExtension != ExtensionMode.BOKEH && state.softwarePortraitAvailable
        ) state.apertureStrength else null
        val gradeMatrix = if (state.mode == CamMode.PHOTO || state.mode == CamMode.PORTRAIT) {
            state.activeGradeMatrix()
        } else null
        val photoConfig = if (state.mode == CamMode.PHOTO) state.photoConfig() else null
        val cropAspect = state.softwarePhotoAspect
        val balanced = state.computationalPhoto
        val cropZoom = state.imageZoomScale
        val edited = cropZoom > 1f || balanced || cropAspect != null || gradeMatrix != null || portraitStrength != null ||
            (photoConfig != null && !photoConfig.isNeutral)
        val slot = photoQueue.enqueue(edited)
        if (slot == null) {
            photoTiming.rejected()
            state.toast = "Still saving. Try again in a moment."
            completed(false)
            return
        }
        val steady = !benchmark && state.steadyPhotos && state.mode == CamMode.PHOTO && !edited && !state.facingFront &&
            state.flash == FlashSetting.OFF && state.aspect == PhotoAspect.RATIO_4_3 &&
            !state.rawRequested && !state.ultraHdrActive && state.appliedExtension == ExtensionMode.NONE
        val automaticTone = !benchmark && state.automaticTone && !steady && state.mode == CamMode.PHOTO && !edited &&
            !state.rawRequested && !state.ultraHdrActive && state.appliedExtension == ExtensionMode.NONE
        val timing = PhotoTiming.Shot(when {
            benchmark && !edited -> "30-shot benchmark · native JPEG"
            cropZoom > 1f -> "Extended digital zoom"
            balanced -> "24 MP downsampled JPEG"
            edited -> "Photo with edits"
            state.rawRequested -> "RAW DNG"
            state.fastShutterActive -> "Zero shutter lag requested"
            state.lowLatencyPhoto -> "Low-latency JPEG"
            state.ultraHdrActive -> "Ultra HDR"
            state.appliedExtension != ExtensionMode.NONE -> "OEM extension ${state.appliedExtension}"
            else -> "Native JPEG"
        }, shutterDown.takeIf { !benchmark && touchReleased > 0 && touchReleased - it in 0..999_999_999L } ?: 0L,
            touchReleased)
        val traceId = timing.requested.toInt()
        if (state.measurePerformance) android.os.Trace.beginAsyncSection("Aperture photo to publication", traceId)
        val traced = state.measurePerformance
        if (!benchmark) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        if (!benchmark) scope.launch {
            captureFlash.snapTo(0.52f)
            withFrameNanos { timing.feedback = SystemClock.elapsedRealtimeNanos() }
            captureFlash.animateTo(0f, tween(115))
        }
        val failed: (String) -> Unit = { message ->
            photoQueue.finish(slot)
            photoTiming.failed()
            if (traced) android.os.Trace.endAsyncSection("Aperture photo to publication", traceId)
            state.toast = message
            completed(false)
        }
        try {
            controller.applyZoomRatio((state.zoomRatio / state.currentSessionRatio)
                .coerceIn(state.sessionMinZoom, state.sessionMaxZoom))
            controller.takePhoto(
                outputAspect = cropAspect,
                cropZoom = cropZoom,
                preserveOriginal = state.fullPhotoSource && state.preserveWideOriginal
                    && state.aspect == PhotoAspect.RATIO_16_9,
                gradeMatrix = gradeMatrix,
                portraitStrength = portraitStrength,
                portraitBackdrop = state.portraitBackdrop,
                photoConfig = photoConfig,
                balanced = balanced,
                timing = timing,
                onSaved = { original ->
                    photoQueue.finish(slot)
                    photoTiming.saved(timing)
                    if (traced) android.os.Trace.endAsyncSection("Aperture photo to publication", traceId)
                    lastPhotoUri = original
                    refreshThumb(original, timing)
                    completed(true)
                    if (steady && !photoQueue.busy) {
                        controller.enqueueSteadyPhoto(original) { companion ->
                            if (state.thumbUri == original) refreshThumb(companion)
                        }
                    } else if (automaticTone) {
                        controller.enqueueAutomaticTone(original) { companion ->
                            if (state.thumbUri == original) refreshThumb(companion)
                        }
                    }
                },
                onError = failed,
                onNotice = { msg -> state.toast = msg }
            )
        } catch (_: Exception) {
            failed("Could not start the photo capture.")
        }
    }

    fun startRecording() {
        if (state.videoPreparing || controller.recordingActive) return
        if (!state.sessionBound || (state.mode.recordsVideo && !videoFormatsReady)) {
            state.toast = "The camera is getting ready."
            if (state.quickTake) {
                state.quickTake = false
                quickTakeVideoSession = false
            }
            return
        }
        if (state.isNativeVideo) {
            val recorder = nativeRecorder
            if (!state.nativeVideoReady || recorder == null) {
                state.toast = "The recording session is getting ready."
                return
            }
            state.videoPreparing = true
            val rotationDegrees = when (captureRotation) {
                Surface.ROTATION_90 -> 90
                Surface.ROTATION_180 -> 180
                Surface.ROTATION_270 -> 270
                else -> 0
            }
            recorder.startRecording(state.micGranted, rotationDegrees)
            return
        }
        if (!controller.videoReady) {
            state.toast = if (state.mode.recordsVideo) {
                "This video format could not be opened. Choose another resolution or frame rate."
            } else {
                "QuickTake could not open a supported video format on this lens."
            }
            state.quickTake = false
            quickTakeVideoSession = false
            return
        }
        val quickTake = state.quickTake
        val option = state.videoRes.takeUnless { quickTake }
        val requestedRate = state.fps.takeIf { !quickTake && it > 0 }
        val target = RecordingTarget(
            title = listOfNotNull("Camera ${controller.boundCameraId ?: "?"}", "CameraX",
                if (quickTake) "QuickTake" else option?.label ?: "Auto",
                requestedRate?.let { "$it fps" }).joinToString(" · "),
            quality = option?.qualityName, playbackFps = requestedRate,
            hlg = option?.dynamicRange == androidx.camera.core.DynamicRange.HLG_10_BIT
        )
        try {
            state.videoPreparing = true
            controller.startRecording(state.micGranted, onStart = {
                videoEvidence.opened(target)
                if (!quickTakeStopping) {
                    state.videoPreparing = false
                    state.isRecording = true
                    state.recordSeconds = 0
                }
            }) { uri, ok ->
                val cancelledBeforeStart = quickTakeStopping && !state.isRecording
                state.videoPreparing = false
                state.isRecording = false
                state.quickTake = false
                quickTakeVideoSession = false
                quickTakeStopping = false
                if (ok && uri != null) {
                    lastVideoUri = uri
                    scope.launch(Dispatchers.IO) { videoEvidence.checkFile(context, target, uri) }
                    refreshThumb()
                } else if (!cancelledBeforeStart) {
                    state.toast = "Could not save the recording."
                }
            }
        } catch (_: Exception) {
            state.videoPreparing = false
            state.quickTake = false
            quickTakeVideoSession = false
            state.toast = "Could not start recording."
        }
    }

    fun finishQuickTake() {
        if (!state.quickTake) return
        if (controller.recordingActive) {
            quickTakeStopping = true
            state.videoPreparing = true
            controller.stopRecording()
        } else {
            state.quickTake = false
            quickTakeVideoSession = false
            state.videoPreparing = false
        }
    }

    fun stopRecording() {
        if (!state.isRecording || state.videoPreparing) return
        state.videoPreparing = true
        if (state.isNativeVideo) nativeRecorder?.stopRecording() else controller.stopRecording()
    }

    // Action uses software stabilization only at resolutions it can record.
    fun eisRecordSize(): Pair<Int, Int> = when (state.videoRes?.qualityName) {
        "FHD" -> 1920 to 1080
        "HD" -> 1280 to 720
        else -> 854 to 480
    }

    /**
     * fix11 ordered teardown: release the GL pipeline WITHOUT ever
     * blocking the main thread, then run [onDone] once the camera device
     * is really free. The old effect called the latch-blocking stop()
     * inline — up to 3 s of frozen UI on an entry phone — and latched
     * eisFailed in the same breath, so the CameraX rebind raced a camera
     * the GL pipeline still held, failed once, and was never retried:
     * the viewfinder stayed dead until the failure toast. Now the latch
     * flips only from [onDone], so the rebind it triggers binds a free
     * camera and succeeds first try.
     */
    fun tearDownEisPipeline(onDone: (() -> Unit)? = null) {
        val p = eisPipeline
        eisPipeline = null
        if (p == null) {
            onDone?.invoke()
            return
        }
        eisReleasing = true
        p.stopAsync {
            eisReleasing = false
            onDone?.invoke()
        }
    }

    /**
     * fix11: single failure path for the software pipeline. The failure
     * notice is parked ([eisFailureNoticePending]) and only toasted once
     * the fallback CameraX preview is bound and visible — the user is
     * never asked to read "it failed" while staring at a dead finder,
     * and capture works again the moment the image is back.
     */
    fun failEisToFallback(noticeText: String) {
        eisFailureNoticeText = noticeText
        eisFailureNoticePending = true
        tearDownEisPipeline {
            state.eisActive = false
            state.eisPreviewLive = false
            state.eisFailed = true
        }
    }

    fun startEisRecording() {
        if (state.videoPreparing || state.isRecording) return
        val pipeline = eisPipeline
        if (pipeline == null || !state.eisActive) {
            // Still spinning up: park the tap; the resolver effects start
            // the recording on whichever path survives (EIS or fallback).
            if (eisWanted) pendingEisRecord = true else state.toast = "Gyro stabilization is getting ready."
            return
        }
        val (w, h) = eisRecordSize()
        val mic = state.micGranted
        state.videoPreparing = true
        // fix11: encoder bring-up (MediaCodec configure + EGL surface)
        // can take seconds on an entry HAL. Running it on the main
        // thread froze the shutter — the "stuck" half of the ACTION
        // report. It happens on a background thread now; only the state
        // flips land back on main, and a failed start hands over through
        // the same ordered fallback as a dead pipeline.
        scope.launch(Dispatchers.Default) {
            val ok = try {
                pipeline.startRecording(mic, w, h)
            } catch (e: Throwable) {
                false
            }
            withContext(Dispatchers.Main) {
                state.videoPreparing = false
                if (eisPipeline !== pipeline) return@withContext
                if (ok) {
                    state.isRecording = true
                    state.recordSeconds = 0
                } else {
                    // The tap is not lost: it continues on the plain
                    // CameraX path as soon as that is bound again (see
                    // the resolver effects).
                    pendingFallbackRecord = true
                    failEisToFallback(
                        "Gyro stabilization could not start. Using regular recording."
                    )
                }
            }
        }
    }

    fun stopEisRecording() {
        eisPipeline?.stopRecording()
        state.isRecording = false
    }

    // --- Panorama: guided sweep -> cylindrical stitch -----------------------
    val pano = remember { PanoEngine(context) }
    val panoRt = remember { PanoRuntime() }

    fun capturePanoFrame(yaw: Float) {
        if (panoRt.captureBusy) return
        panoRt.captureBusy = true
        val hfov = cameraHfovDeg(context, state.facingFront, state.zoomRatio)
        controller.captureBitmap { bmp ->
            panoRt.captureBusy = false
            if (bmp == null) return@captureBitmap
            if (!state.panoSweeping) {
                try { bmp.recycle() } catch (e: Throwable) { /* already gone */ }
                return@captureBitmap
            }
            val scaled = PanoStitcher.downscale(bmp, PANO_WORK_H)
            pano.addFrame(PanoFrame(scaled, yaw, hfov))
            state.panoFrameCount = pano.frameCount
        }
    }

    fun startPano() {
        if (state.panoSweeping || state.panoStitching ||
            state.isRecording || state.timelapseRunning
        ) {
            return
        }
        pano.discardFrames()
        // Motion source: the real gyroscope (restored 80dcd84 tracker);
        // devices without one fall back to timed captures, same guide.
        val gyroOk = state.caps.gyroAvailable
        pano.start(gyroOk)
        panoRt.reset(pano.yawDeg())
        state.panoSweeping = true
        state.panoProgress = 0f
        state.panoFrameCount = 0
        state.panoTooFast = false
        state.panoDirRight = true
        capturePanoFrame(panoRt.lastCaptureYaw)
        if (!gyroOk) {
            // Honest gate: no gyroscope -> timed captures, same guide.
            state.toast =
                "Panorama will capture frames at timed intervals."
        }
    }

    fun finishPano() {
        if (!state.panoSweeping) return
        state.panoSweeping = false
        pano.stop()
        val frames = pano.takeFrames()
        state.panoFrameCount = 0
        state.panoProgress = 0f
        state.panoTooFast = false
        if (frames.size < 2) {
            frames.forEach { try { it.bmp.recycle() } catch (e: Throwable) { /* gone */ } }
            state.toast = "Pan farther before ending the panorama."
            return
        }
        state.panoStitching = true
        scope.launch(Dispatchers.Default) {
            val stitched = try {
                PanoStitcher.stitch(frames)
            } catch (e: Throwable) {
                null
            }
            if (stitched != null) {
                val uri = PanoSaver.saveJpeg(context, stitched)
                try { stitched.recycle() } catch (e: Throwable) { /* gone */ }
                frames.forEach { try { it.bmp.recycle() } catch (e: Throwable) { /* gone */ } }
                withContext(Dispatchers.Main) {
                    state.panoStitching = false
                    if (uri != null) {
                        refreshThumb()
                        state.toast = "Panorama saved."
                    } else {
                        state.toast = "Could not save the panorama."
                    }
                }
            } else {
                // Honest fallback: keep the middle (best-aimed) frame.
                val uri = PanoSaver.saveJpeg(context, frames[frames.size / 2].bmp)
                frames.forEach { try { it.bmp.recycle() } catch (e: Throwable) { /* gone */ } }
                withContext(Dispatchers.Main) {
                    state.panoStitching = false
                    if (uri != null) {
                        refreshThumb()
                        state.toast = "Could not join the panorama. The best frame was saved."
                    } else {
                        state.toast = "Could not save the panorama."
                    }
                }
            }
        }
    }

    fun cancelPano() {
        if (!state.panoSweeping) return
        state.panoSweeping = false
        pano.stop()
        pano.discardFrames()
        state.panoProgress = 0f
        state.panoFrameCount = 0
        state.panoTooFast = false
        state.toast = "Panorama canceled."
    }

    // --- Time-lapse: real interval capture -> MP4 ---------------------------
    suspend fun captureBitmapSuspend(): Bitmap? = suspendCancellableCoroutine { cont ->
        controller.captureBitmap { bmp -> if (cont.isActive) cont.resume(bmp) }
    }

    fun startTimelapse() {
        if (!state.sessionBound || !videoFormatsReady) {
            state.toast = "The camera is getting ready."
            return
        }
        // Output size follows the chosen video resolution (the top-left pill).
        val longSide = when (state.timeLapseFormat?.qualityName) {
            "FHD" -> 1920
            "HD" -> 1280
            "SD" -> 854
            else -> 1920
        }
        val (fw, fh) = when (state.aspect) {
            PhotoAspect.RATIO_16_9 -> longSide to (longSide * 9 / 16)
            PhotoAspect.RATIO_4_3 -> (longSide * 3 / 4) to (longSide * 9 / 16)
            PhotoAspect.SQUARE -> minOf(longSide, 1080) to minOf(longSide, 1080)
        }
        val file = File(context.cacheDir, "timelapse_${System.currentTimeMillis()}.mp4")
        val enc = TimelapseEncoder(file)
        if (!enc.prepare(fw, fh) || !enc.start()) {
            state.toast = "Could not start time-lapse on this device."
            return
        }
        timelapseEncoder = enc
        timelapseFile = file
        state.timelapseFrames = 0
        state.timelapseRunning = true
    }

    fun stopTimelapse() {
        state.timelapseRunning = false
        val enc = timelapseEncoder
        val file = timelapseFile
        timelapseEncoder = null
        timelapseFile = null
        scope.launch(Dispatchers.IO) {
            val ok = enc?.stop() ?: false
            if (ok && file != null) {
                val uri = saveVideoFileToMediaStore(context, file)
                try { file.delete() } catch (_: Throwable) { /* cache cleanup */ }
                if (uri != null) {
                    refreshThumb()
                    state.toast = "Time-lapse saved."
                } else {
                    state.toast = "Could not save the time-lapse."
                }
            } else {
                state.toast = "Could not create the time-lapse."
            }
        }
    }

    fun setExposureIndex(i: Int) {
        state.exposureIndex = i.coerceIn(state.exposureMin, state.exposureMax)
    }

    var lastZoomInteractionMs by remember { mutableLongStateOf(0L) }
    fun updateZoom(ratio: Float) {
        if (!ratio.isFinite()) return
        lastZoomInteractionMs = SystemClock.uptimeMillis()
        state.zoomRatio = ratio.coerceIn(state.dialMin, state.dialMax)
    }

    fun selectZoomStop(stop: Float) {
        lastZoomInteractionMs = SystemClock.uptimeMillis()
        val lens = state.pickedLens(stop)
        if (lens != null && lens.cameraId != state.desiredSessionId) {
                if (photoQueue.busy) return
            state.sessionBound = false
            state.desiredSessionId = lens.cameraId
            state.currentSessionRatio = lens.ratio
            state.zoomRatio = stop
            return
        }
        updateZoom(stop)
    }

    fun applyZoom() {
        val ratio = state.zoomRatio
        when {
            state.isNativeVideo -> nativeRecorder?.setZoom(ratio / state.currentSessionRatio)
            state.eisActive -> eisPipeline?.setZoom(ratio)
            state.sessionBound -> controller.applyZoomRatio(
                (ratio / state.currentSessionRatio).coerceIn(state.sessionMinZoom, state.sessionMaxZoom)
            )
        }
    }

    LaunchedEffect(controller) {
        snapshotFlow { state.zoomRatio }.conflate().collect {
            // Give the camera worker the latest dial value on a display frame.
            // The worker paces submissions independently of CameraX acknowledgements.
            withFrameNanos { applyZoom() }
        }
    }

    fun runCameraBenchmark(photos: Boolean) {
        if (benchmarkJob != null || state.isRecording || state.videoPreparing || photoQueue.busy) return
        state.settingsOpen = false
        if (state.mode != CamMode.PHOTO || state.facingFront || !state.sessionBound || state.desiredSessionId != null) {
            state.toast = "Open rear Photo on the main camera before running the benchmark."
            return
        }
        if (photos && (state.flash != FlashSetting.OFF || state.aspect != PhotoAspect.RATIO_4_3 ||
                state.appliedExtension != ExtensionMode.NONE || state.computationalPhoto ||
                state.rawRequested || state.useMaxPhotoDetail || state.photoResolution != 12 ||
                state.activeGrade() != null || !state.photoConfig().isNeutral || state.timerSec != 0
            )
        ) {
            state.toast = "For the photo test, choose the everyday 4:3 mode and turn off flash, RAW, the timer and photo effects."
            return
        }
        val view = previewView ?: return
        val initialZoom = state.zoomRatio
        val label = if (photos) "30-photo benchmark" else "Preview zoom sweep"
        state.measurePerformance = true
        benchmarkProgress = label
        benchmarkJob = scope.launch {
            var attempted = 0
            var saved = 0
            var noResponse = 0
            val visible = mutableListOf<Long>()
            try {
                delay(400)
                photoTiming.clear()
                controller.zoomTiming.clear()
                controller.frames.clear()
                cameraTiming?.startSample(label)
                if (photos) {
                    updateZoom(1f)
                    applyZoom()
                    delay(550)
                    repeat(BENCHMARK_PHOTOS) { index ->
                        if (!cameraVisible || !state.sessionBound || state.mode != CamMode.PHOTO) return@launch
                        benchmarkProgress = "Photo ${index + 1} / $BENCHMARK_PHOTOS"
                        attempted++
                        val ok = kotlinx.coroutines.withTimeoutOrNull(8_000) {
                            suspendCancellableCoroutine { result ->
                                doCapture(benchmark = true) { if (result.isActive) result.resume(it) }
                            }
                        } ?: false
                        if (ok) saved++
                        delay(200)
                    }
                } else {
                    val targets = (listOf(state.dialMin, 1f, 2f) + state.caps.physicalLensRatios +
                        listOf(5f, state.nativeZoomMax, state.dialMax, 1f))
                        .map { it.coerceIn(state.dialMin, state.dialMax) }
                        .distinct()
                    for (target in targets + targets.asReversed().drop(1)) {
                        if (!cameraVisible || previewView !== view || !state.sessionBound) return@launch
                        if (kotlin.math.abs(target - state.zoomRatio) < 0.05f) continue
                        benchmarkProgress = "Zoom to ${formatZoomValue(target)}"
                        val reference = samplePreviewLuma(view)
                        if (reference == null) {
                            state.toast = "Preview sampling is unavailable on this surface."
                            return@launch
                        }
                        attempted++
                        val started = SystemClock.elapsedRealtimeNanos()
                        updateZoom(target)
                        applyZoom()
                        val changed = kotlinx.coroutines.withTimeoutOrNull(2_200) {
                            var detected: Long? = null
                            while (detected == null) {
                                delay(32)
                                val current = samplePreviewLuma(view)
                                if (current != null && previewMeanDifference(reference, current) >= PREVIEW_CHANGE_THRESHOLD) {
                                    detected = SystemClock.elapsedRealtimeNanos() - started
                                }
                            }
                            detected
                        }
                        if (changed == null) noResponse++ else visible += changed
                        delay(300)
                    }
                }
            } finally {
                if (cameraVisible && state.mode == CamMode.PHOTO) {
                    updateZoom(initialZoom)
                    applyZoom()
                }
                benchmarkSummary = buildString {
                    appendLine(label)
                    if (photos) appendLine("  Attempts: $attempted · Saved to Gallery: $saved")
                    else {
                        appendLine("  Stationary-scene steps: $attempted · No threshold response within 2.2 s: $noResponse")
                        appendTiming("Input to first sampled preview pixel change", visible)
                        appendLine("  Uses 48 × 32 viewfinder samples at roughly 32 ms intervals. Movement and auto exposure can affect detection.")
                    }
                }.trimEnd()
                benchmarkProgress = null
                benchmarkJob = null
                if (photos && saved > 0) refreshThumb(lastPhotoUri)
            }
        }
    }

    LaunchedEffect(cameraVisible) {
        if (!cameraVisible) benchmarkJob?.cancel()
    }

    fun selectMode(m: CamMode) {
        if (benchmarkJob != null || state.isRecording || state.videoPreparing || state.timelapseRunning ||
            state.panoSweeping || photoQueue.busy || m == state.mode
        ) return
        // Unavailable modes render dimmed in the carousel; selecting is a no-op.
        if (!state.modeAvailable(m)) return
        state.sessionBound = false
        state.mode = m
        state.sheet = SheetKind.NONE
        state.dialVisible = false
        state.countdown = null
        if (m == CamMode.VIDEO && !state.micGranted && !state.micAsked) {
            requestMic()
        }
    }

    fun swipeMode(dir: Int) {
        // fix8: ONE settle rule shared with the pill drag (see
        // nextAvailableModeIndex): a released gesture moves at most one
        // hop, always landing on the next AVAILABLE mode in that
        // direction — unavailable modes are never a landing spot and a
        // swipe can never overshoot by a mode.
        val modes = CamMode.values().toList()
        val idx = modes.indexOf(state.mode)
        if (idx < 0) return
        val target = nextAvailableModeIndex(modes, idx, dir) { state.modeAvailable(it) }
        if (target != idx) selectMode(modes[target])
    }

    val actions = CameraActions(
        onModeSelect = { m -> selectMode(m) },
        onOpenSheet = { kind ->
            state.dialVisible = false
            state.sheet = kind
        },
        onCloseSheet = { state.sheet = SheetKind.NONE },
        onShutterPress = { shutterDown = SystemClock.elapsedRealtimeNanos() },
        onShutterTap = {
            when {
                benchmarkJob != null -> benchmarkJob?.cancel()
                state.videoPreparing -> Unit
                state.timelapseRunning -> stopTimelapse()
                state.isRecording ->
                    if (eisPipeline?.recording == true) stopEisRecording() else stopRecording()
                state.panoSweeping -> finishPano()
                state.mode == CamMode.PANO -> startPano()
                state.mode == CamMode.TIME_LAPSE -> startTimelapse()
                state.mode.recordsVideo ->
                    when {
                        state.eisActive -> startEisRecording()
                        // Pipeline still spinning up: park the tap; the
                        // resolver effects start the recording the moment
                        // the pipeline (or the fallback) is ready.
                        eisWanted -> pendingEisRecord = true
                        else -> startRecording()
                    }
                else -> {
                    if (state.countdown != null) state.countdown = null
                    else if (state.timerSec > 0) state.countdown = state.timerSec
                    else doCapture(touchReleased = SystemClock.elapsedRealtimeNanos())
                }
            }
        },
        onShutterHoldStart = {
            if (benchmarkJob == null && state.mode == CamMode.PHOTO && state.sessionBound && !state.isRecording &&
                !state.videoPreparing && (controller.videoReady || !photoQueue.busy) && state.countdown == null
            ) {
                updateZoom(state.zoomRatio.coerceAtMost(state.nativeZoomMax))
                if (controller.videoReady) applyZoom()
                state.quickTake = true
                state.quickTakeLocked = false
                if (controller.videoReady) {
                    startRecording()
                } else {
                    state.videoPreparing = true
                    quickTakeVideoSession = true
                }
            }
        },
        onShutterHoldEnd = ::finishQuickTake,
        onShutterZoom = { dy ->
            if (state.quickTake) {
                updateZoom(zoomAfterDrag(state.zoomRatio, dy, 105f, state.dialMin, state.dialMax))
            }
        },
        onFlip = {
            if (benchmarkJob == null && !state.isRecording && !state.videoPreparing && !photoQueue.busy) {
                if (state.panoSweeping) cancelPano()
                if (state.timelapseRunning) stopTimelapse()
                state.facingFront = !state.facingFront
                state.desiredSessionId = null
                state.currentSessionRatio = 1f
                state.sessionBound = false
                state.nativeVideoReady = false
                updateZoom(1f)
                state.zoomRatio = 1f
                state.videoTorch = false
                state.focusPoint = null
                state.sheet = SheetKind.NONE
                state.dialVisible = false
                state.countdown = null
            }
        },
        onZoomTo = { if (benchmarkJob == null) selectZoomStop(it) },
        onZoomDial = { if (benchmarkJob == null) updateZoom(it) },
        onDialShow = { state.dialVisible = true },
        onFlash = { f ->
            if (!photoQueue.busy) {
                state.flash = f
                controller.setFlashMode(f)
                state.persistAll()
            }
        },
        onToggleTorch = {
            state.videoTorch = !state.videoTorch
            controller.setTorch(state.videoTorch)
            nativeRecorder?.setTorch(state.videoTorch)
        },
        onTimer = { sec -> state.timerSec = sec },
        onAspect = { a ->
            if (!photoQueue.busy) {
                state.aspect = a
                state.persistAll()
            }
        },
        onExposure = { i -> setExposureIndex(i) },
        onVideoRes = { option ->
            if (videoFormatsReady && option in state.videoResOptions &&
                !state.isRecording && !state.videoPreparing && !state.timelapseRunning
            ) {
                if (state.mode == CamMode.TIME_LAPSE) {
                    state.timeLapseQuality = option.qualityName
                } else {
                    state.selectVideoFormat(option)
                    if (state.mode == CamMode.VIDEO && !state.facingFront && state.desiredSessionId == null) {
                        state.savedQualityName = option.qualityName
                    }
                }
                state.persistAll()
            }
        },
        onToggleVideoDetail = {
            if (!state.isRecording && !state.videoPreparing && state.videoRes?.detailBitrate != null) {
                state.detailVideo = !state.detailVideo
                state.persistAll()
            }
        },
        onFps = { rate ->
            if (rate in state.frameRates && !state.isRecording && !state.videoPreparing) {
                state.fps = rate
                state.persistAll()
            }
        },
        onToggleGrid = {
            state.gridOn = !state.gridOn
            state.persistAll()
        },
        onToggleNight = {
            if (state.mode == CamMode.PHOTO && state.nightExtAvailable && !photoQueue.busy && !state.isRecording) {
                state.nightOn = !state.nightOn
                if (state.nightOn) {
                    state.hdrOn = false
                    state.autoEnhance = false
                    state.maxPhotoDetail = false
                }
                state.persistAll()
            }
        },
        onToggleHdr = {
            if (!photoQueue.busy && !state.isRecording) {
                state.hdrOn = !state.hdrOn
                if (state.hdrOn) {
                    state.nightOn = false
                    state.autoEnhance = false
                    state.maxPhotoDetail = false
                }
                state.persistAll()
            }
        },
        onToggleAutoEnhance = {
            if (state.mode == CamMode.PHOTO && state.autoExtAvailable && !photoQueue.busy && !state.isRecording) {
                state.autoEnhance = !state.autoEnhance
                if (state.autoEnhance) {
                    state.nightOn = false
                    state.hdrOn = false
                    state.maxPhotoDetail = false
                }
                state.persistAll()
            }
        },
        onPhotoResolution = { megapixels ->
            if (state.mode == CamMode.PHOTO && !photoQueue.busy && !state.isRecording && !state.videoPreparing &&
                (megapixels == 12 || state.photoFormats.sizeFor(megapixels) != null)
            ) {
                rejectedPhotoProfile = null
                state.photoResolution = megapixels
                state.maxPhotoDetail = false
                if (megapixels != 12) {
                    state.rawRequested = false
                    state.hdrOn = false
                    state.nightOn = false
                    state.autoEnhance = false
                }
                state.persistAll()
                state.sheet = SheetKind.NONE
            }
        },
        onToggleRaw = {
            if (!photoQueue.busy && !state.isRecording && !state.videoPreparing && state.rawAvailable &&
                state.uneditedPhoto && state.mode == CamMode.PHOTO) {
                state.rawRequested = !state.rawRequested
            }
        },
        onToggleMaxDetail = {
            if (!photoQueue.busy && !state.isRecording) {
                if (!state.maxPhotoDetail && !state.uneditedPhoto) {
                    state.toast = "Max Detail is available for unedited 4:3 or 16:9 photos"
                } else {
                    state.maxPhotoDetail = !state.maxPhotoDetail
                    if (state.maxPhotoDetail) {
                        state.photoResolution = 12
                        state.hdrOn = false
                        state.nightOn = false
                        state.autoEnhance = false
                    }
                    state.persistAll()
                }
            }
        },
        onPortraitLight = { id ->
            if (state.mode == CamMode.PORTRAIT && !photoQueue.busy &&
                PortraitLights.any { it.preset.id == id && (it.real || state.softwarePortraitAvailable) }
            ) {
                state.portraitLightId = id
                state.persistAll()
            }
        },
        onCopyCameraReport = {
            val formats = state.videoResOptions.toList()
            val status = state.eightKStatus
            val nativeFailure = nativeVideoFailure
            val cameraId = nativeRecorder?.profile?.cameraId ?: controller.boundCameraId ?: state.videoCameraId
            val info = controller.cameraInfo(state.facingFront, state.desiredSessionId)
            val canProbeAlternateMain = !state.facingFront && state.desiredSessionId == null
            val rejectedEightK = rejectedEightKCameraIds
            val rejectedHighSpeed = rejectedHighSpeedIds
            val firstPreview = firstPreviewMs
            val benchmarkResult = benchmarkSummary
            val zoomTimings = controller.zoomTiming.report()
            val photoFormats = state.photoFormats
            val clip = lastVideoUri
            val timing = cameraTiming
            val photoTimings = photoTiming.report()
            val frameTimings = controller.frames.report()
            val openableCameraIds = state.cameraXIds.toList()
            val lastPhoto = lastPhotoUri
            val fastShutterAvailable = state.fastShutterAvailable
            scope.launch {
                val report = withContext(Dispatchers.IO) {
                    val freshFormats = if (formats.isEmpty() && info != null) {
                        runCatching { readVideoFormats(context, info, canProbeAlternateMain, rejectedEightK, rejectedHighSpeed) }
                            .getOrNull()
                    } else null
                    buildString {
                        appendLine(cameraReport(context, cameraId, freshFormats?.options ?: formats,
                            listOfNotNull(freshFormats?.eightKStatus ?: status, nativeFailure).joinToString("\n"), clip))
                        appendLine()
                        appendLine(videoEvidence.report())
                        appendLine("CameraX selectable camera IDs: ${openableCameraIds.joinToString()}")
                        appendLine("CameraX reports zero-shutter-lag: $fastShutterAvailable")
                        appendLine("Public JPEG everyday size: ${photoFormats.everyday ?: "none reported"}")
                        appendLine("Native 24 MP: ${photoFormats.native24 ?: "unavailable"}; 24 MP downsample source: ${photoFormats.balancedSource ?: "unavailable"}")
                        appendLine("Native 50 MP: ${photoFormats.native50 ?: "unavailable"}")
                        appendLine("Camera2 maximum sensor-mode JPEG: ${photoFormats.maximumSensorJpeg.joinToString().ifEmpty { "none reported" }}")
                        firstPreview?.let { appendLine("Camera screen to CameraX preview streaming notification: $it ms") }
                        benchmarkResult?.let { appendLine(it) }
                        appendLine(photoTimings)
                        appendLine(frameTimings)
                        zoomTimings?.let { appendLine(it) }
                        lastPhoto?.let { uri ->
                            inspectSavedPhoto(context, uri)?.let { appendLine("Last original photo: $it") }
                        }
                        timing?.let { appendLine(it.report()) }
                    }.trimEnd()
                }
                val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Aperture Camera report", report))
            }
        },
        onThumbnailTap = {
            if (!state.isRecording && !state.videoPreparing) {
                val uri = state.thumbUri
                if (uri == null) {
                    state.toast = "Take a photo or record a video first."
                } else {
                    context.startActivity(Intent(context, CaptureReviewActivity::class.java).setData(uri))
                }
            }
        },
        onPanoCancel = { cancelPano() }
    )

    // ------------------------------------------------------------ init
    var extensionsReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        state.micGranted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        try {
            val provider = controller.initProvider()
            state.capsReady = true
            state.cameraXIds = provider.availableCameraInfos.mapNotNull { runCatching { it.camera2Id() }.getOrNull() }.toSet()
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            state.bindError = "Camera is unavailable on this device"
        }
    }

    val runSecondaryInitialization = state.capsReady && (firstPreviewMs != null || state.mode != CamMode.PHOTO)
    LaunchedEffect(runSecondaryInitialization) {
        val provider = controller.provider ?: return@LaunchedEffect
        if (!runSecondaryInitialization) return@LaunchedEffect
        val backId = controller.cameraInfo(false, null)?.camera2Id()
        launch { state.caps = withContext(Dispatchers.Default) { computeCaps(context, backId) } }
        launch { state.softwarePortraitAvailable = withContext(Dispatchers.Default) { PortraitFallback.available } }
        launch {
            controller.initExtensions(provider)
            extensionsReady = true
        }
        refreshThumb()
    }

    LaunchedEffect(cameraKey, state.capsReady) {
        if (!state.capsReady) return@LaunchedEffect
        val (front, cameraId) = cameraKey
        val camera = controller.cameraInfo(front, cameraId)
        val actualId = camera?.let { runCatching { it.camera2Id() }.getOrNull() }
        state.videoCameraId = actualId
        state.photoFormats = withContext(Dispatchers.IO) { readPhotoFormats(context, actualId) }
        state.rawAvailable = controller.supportsRaw(camera)
        state.fastShutterAvailable = controller.supportsFastShutter(camera)
        if (!state.rawAvailable) state.rawRequested = false
        probedCameraKey = cameraKey
    }

    LaunchedEffect(cameraKey, extensionsReady) {
        val (front, cameraId) = cameraKey
        state.nightExtAvailable = controller.extensionAvailable(front, cameraId, ExtensionMode.NIGHT)
        state.hdrExtAvailable = controller.extensionAvailable(front, cameraId, ExtensionMode.HDR)
        state.autoExtAvailable = controller.extensionAvailable(front, cameraId, ExtensionMode.AUTO)
        state.bokehExtAvailable = controller.extensionAvailable(front, cameraId, ExtensionMode.BOKEH)
    }

    LaunchedEffect(needsVideoFormats, videoProbeKey, probedCameraKey) {
        if (!needsVideoFormats || probedCameraKey != cameraKey || videoFormatsReady) return@LaunchedEffect
        val (front, cameraId) = cameraKey
        val camera = controller.cameraInfo(front, cameraId)
        val rejected = rejectedEightKCameraIds
        val rejectedHighSpeed = rejectedHighSpeedIds
        val preferred = if (!front && cameraId == null) state.savedQualityName else state.videoRes?.qualityName
        state.videoResOptions = emptyList()
        state.eightKStatus = "Checking 8K support…"
        val formats = withContext(Dispatchers.IO) {
            camera?.let {
                runCatching { readVideoFormats(context, it, cameraId == null, rejected, rejectedHighSpeed) }.getOrNull()
            }
        }
        val options = formats?.options.orEmpty()
        eightKProfile = formats?.eightK
        highSpeedProfiles = formats?.highSpeed.orEmpty()
        state.eightKStatus = formats?.eightKStatus ?: "The camera could not report its 8K capabilities."
        state.videoResOptions = options
        state.chooseVideoFormat(preferred)
        if (state.mode == CamMode.SLOW_MOTION && state.highSpeedFormats.isEmpty()) {
            state.mode = CamMode.VIDEO
        }
        probedVideoKey = videoProbeKey
    }

    LaunchedEffect(state.mode, state.hdrVideo, state.advancedVideoSizes, videoFormatsReady) {
        if (videoFormatsReady && state.mode.recordsVideo) {
            state.chooseVideoFormat(if (state.mode == CamMode.VIDEO) state.savedQualityName else state.videoRes?.qualityName)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                captureRotation = when (orientation) {
                    in 45..134 -> Surface.ROTATION_270
                    in 135..224 -> Surface.ROTATION_180
                    in 225..314 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                controller.updateRotation(captureRotation)
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    cameraVisible = true
                    listener.enable()
                }
                Lifecycle.Event.ON_STOP -> {
                    cameraVisible = false
                    listener.disable()
                    finishQuickTake()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            listener.disable()
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(selectedNativeProfile, nativeTexture, nativeRecorder, cameraVisible, state.eisActive, eisReleasing) {
        val profile = selectedNativeProfile
        val texture = nativeTexture
        val current = nativeRecorder
        if (current != null) {
            if (current.profile != profile || current.texture !== texture || !cameraVisible) {
                state.nativeVideoReady = false
                state.sessionBound = false
                current.close {
                    if (nativeRecorder === current) nativeRecorder = null
                }
            }
            return@LaunchedEffect
        }
        if (profile == null || texture == null || texture.isReleased || !cameraVisible ||
            state.eisActive || eisReleasing
        ) return@LaunchedEffect
        controller.unbindAll()
        state.bindError = null
        state.sessionBound = false
        state.hardwareVideoStabilization = false
        state.sessionMinZoom = 1f
        state.sessionMaxZoom = profile.maxZoom
        updateZoom(state.zoomRatio)
        val slowMotion = profile.highSpeedPreviewRate != null
        val target = RecordingTarget(
            "Camera ${profile.cameraId} · Camera2 · ${profile.size} · ${profile.fps} fps requested capture",
            if (slowMotion) "Slow motion" else EIGHT_K_QUALITY,
            if (slowMotion) 30 else profile.fps, false, profile.size.width, profile.size.height
        )
        val recorder = NativeVideoRecorder(
            context, profile, texture,
            onReady = {
                state.nativeVideoReady = it
                state.sessionBound = it
                if (it) applyZoom()
            },
            onStarted = {
                videoEvidence.opened(target)
                state.videoPreparing = false
                state.isRecording = true
                state.recordSeconds = 0
            },
            onFinished = { uri ->
                state.videoPreparing = false
                state.isRecording = false
                if (uri != null) {
                    lastVideoUri = uri
                    scope.launch(Dispatchers.IO) { videoEvidence.checkFile(context, target, uri) }
                    refreshThumb()
                }
                else state.toast = "Could not save the clip. Try a longer recording or another format."
            },
            onUnavailable = { reason ->
                nativeVideoFailure = "Camera ${profile.cameraId}: $reason"
                if (cameraVisible) {
                    if (profile.highSpeedPreviewRate != null) {
                        rejectedHighSpeedIds = rejectedHighSpeedIds + highSpeedRejection(profile.cameraId, highSpeedQuality(profile.size, profile.fps))
                    } else {
                        rejectedEightKCameraIds = rejectedEightKCameraIds + profile.cameraId
                    }
                }
                state.nativeVideoReady = false
                state.videoPreparing = false
                state.isRecording = false
                state.toast = "The phone rejected this recording session. Choose another format."
            }
        )
        nativeRecorder = recorder
        recorder.setZoom(state.zoomRatio / state.currentSessionRatio)
        recorder.setExposure(state.exposureIndex)
        recorder.setTorch(state.videoTorch)
        recorder.open()
    }

    // ------------------------------------------------------------ bind
    val useRaw = state.mode == CamMode.PHOTO && state.rawRequested && state.rawAvailable && state.uneditedPhoto
    val photoProfileKey = Triple(cameraKey, state.photoResolution, state.aspect)
    val requestedPhotoSize = if (state.mode == CamMode.PHOTO && state.photoResolution != 12 &&
        state.activeGrade() == null && state.photoConfig().isNeutral && !useRaw && !quickTakeVideoSession &&
        rejectedPhotoProfile != photoProfileKey
    ) state.photoFormats.sizeFor(state.photoResolution) else null
    val fullPhotoSource = state.mode == CamMode.PHOTO && !quickTakeVideoSession && !useRaw &&
        state.extensionMode == ExtensionMode.NONE && state.aspect == PhotoAspect.RATIO_16_9 &&
        (state.preserveWideOriginal || requestedPhotoSize != null)
    val extMode = if (useRaw || requestedPhotoSize != null) ExtensionMode.NONE else state.extensionMode
    val quality = state.videoRes?.qualityName?.takeIf { state.mode == CamMode.VIDEO }
    val requestedFps = if (state.mode == CamMode.VIDEO) state.fps else 30
    val videoBitrate = state.videoRes?.detailBitrate?.takeIf {
        state.detailVideo && state.mode == CamMode.VIDEO && !state.eisActive && !state.isNativeVideo
    }
    val useHardwareStabilization = state.mode != CamMode.VIDEO || state.stabilizeVideo
    val prefersSteadyJpeg = state.steadyPhotos && !state.facingFront && state.flash == FlashSetting.OFF &&
        state.aspect == PhotoAspect.RATIO_4_3
    val preferUltraHdr = state.mode == CamMode.PHOTO && state.uneditedPhoto && !prefersSteadyJpeg && !fullPhotoSource
    val requestFastShutter = state.fastShutter && state.mode == CamMode.PHOTO &&
        state.uneditedPhoto && !useRaw && !state.useMaxPhotoDetail &&
        !quickTakeVideoSession && extMode == ExtensionMode.NONE && requestedPhotoSize == null
    val requestZsl = requestFastShutter && state.fastShutterAvailable && state.flash == FlashSetting.OFF
    val bindKey = listOf(
        cameraKey, state.mode, quickTakeVideoSession, state.quickTakePrewarm, extMode, state.aspect, state.useMaxPhotoDetail,
        preferUltraHdr, useRaw, requestFastShutter, requestZsl, requestedPhotoSize, fullPhotoSource, quality, requestedFps, videoBitrate, useHardwareStabilization, state.eisActive, state.eisFailed
    )
    val readyToBind = !state.mode.recordsVideo && state.mode != CamMode.TIME_LAPSE || videoFormatsReady
    LaunchedEffect(bindKey, previewView, probedCameraKey, readyToBind, nativeRecorder, selectedNativeProfile, eisReleasing) {
        val pv = previewView ?: return@LaunchedEffect
        if (probedCameraKey != cameraKey || ((state.mode.recordsVideo || state.mode == CamMode.TIME_LAPSE) && !videoFormatsReady) ||
            state.eisActive || eisReleasing ||
            selectedNativeProfile != null || state.mode == CamMode.SLOW_MOTION || nativeRecorder != null
        ) return@LaunchedEffect
        if (controller.recordingActive) return@LaunchedEffect
        state.sessionBound = false
        state.computationalPhoto = false
        val ok = controller.bind(
            lifecycleOwner, pv.surfaceProvider, state.facingFront, state.desiredSessionId,
            if (quickTakeVideoSession) ExtensionMode.NONE else extMode,
            if (quickTakeVideoSession) CamMode.VIDEO else state.mode,
            state.aspect, state.useMaxPhotoDetail && !quickTakeVideoSession,
            preferUltraHdr && !quickTakeVideoSession,
            qualityOf(quality ?: "FHD"),
            if (quickTakeVideoSession) DynamicRange.SDR else state.videoRes?.dynamicRange ?: DynamicRange.SDR,
            if (quickTakeVideoSession) 0 else requestedFps,
            raw = useRaw && !quickTakeVideoSession,
            quickTakeOnly = quickTakeVideoSession,
            quickTakePrewarm = state.quickTakePrewarm,
            videoBitrate = videoBitrate,
            useHardwareStabilization = useHardwareStabilization,
            requestFastShutter = requestFastShutter,
            requestZsl = requestZsl,
            everydayPhotoSize = if (state.mode == CamMode.PHOTO) {
                if (state.aspect == PhotoAspect.RATIO_16_9 && !fullPhotoSource) state.photoFormats.everydayWide
                else state.photoFormats.everyday
            } else null,
            photoSize = requestedPhotoSize,
            useFullPhotoSource = fullPhotoSource
        )
        state.sessionBound = ok
        if (!ok) {
            if (requestedPhotoSize != null) {
                rejectedPhotoProfile = photoProfileKey
                state.toast = "The camera rejected the selected stream. This session uses everyday capture."
                return@LaunchedEffect
            }
            if (useRaw && !quickTakeVideoSession) {
                state.rawRequested = false
                state.toast = "DNG could not open on this lens. Returning to standard photo."
                return@LaunchedEffect
            }
            if (quickTakeVideoSession) {
                state.toast = "QuickTake could not open a recording session."
                finishQuickTake()
            } else {
                state.bindError = "Could not open this camera"
            }
            return@LaunchedEffect
        }
        val requestedId = state.desiredSessionId
        if (requestedId != null && requestedId != controller.boundCameraId) {
            state.desiredSessionId = null
            state.currentSessionRatio = 1f
        }
        state.bindError = null
        state.boundPhotoSize = controller.photoCaptureSize()
        state.fullPhotoSource = fullPhotoSource && state.boundPhotoSize?.let {
            kotlin.math.abs(maxOf(it.width, it.height).toDouble() / minOf(it.width, it.height) - 4.0 / 3.0) < 0.035
        } == true
        state.appliedExtension = controller.activeExtensionMode
        state.ultraHdrActive = controller.ultraHdrPhotoEnabled
        state.fastShutterActive = controller.fastShutterActive
        state.lowLatencyPhoto = controller.lowLatencyPhoto
        state.computationalPhoto = requestedPhotoSize != null && state.photoResolution == 24 &&
            state.photoFormats.native24 == null
        state.hardwareVideoStabilization = controller.videoStabilizationEnabled
        if (!quickTakeVideoSession && extMode != ExtensionMode.NONE && extMode != state.appliedExtension) {
            state.toast = "The selected photo mode is unavailable on this lens. Using standard capture."
        }
        controller.readZoomState()?.let { (min, max) ->
            state.sessionMinZoom = min
            state.sessionMaxZoom = max
            state.zoomRatio = state.zoomRatio.coerceIn(state.dialMin, state.dialMax)
        }
        controller.readExposureState()?.let { (lo, hi, step) ->
            state.exposureMin = lo
            state.exposureMax = hi
            state.exposureStep = step
            state.exposureIndex = state.exposureIndex.coerceIn(lo, hi)
            if (state.exposureIndex != 0) controller.setExposure(state.exposureIndex)
        } ?: run {
            state.exposureMin = 0
            state.exposureMax = 0
        }
        controller.setFlashMode(state.flash)
        if (state.mode == CamMode.VIDEO && state.videoTorch) controller.setTorch(true)
        applyZoom()
        if (quickTakeVideoSession && state.quickTake) {
            state.videoPreparing = false
            startRecording()
        }
    }

    // ------------------------------------------------------------ effects
    // Software gyro EIS lifecycle: while wanted, CameraX unbinds and the GL
    // pipeline owns the camera. Any pipeline failure latches eisFailed and
    // the normal CameraX path (hardware stabilization / plain recording)
    // takes over again — never a dead viewfinder.
    LaunchedEffect(eisWanted, state.facingFront, eisSurface, eisSurfaceSize, eisReleasing, nativeRecorder) {
        if (eisWanted) {
            val surface = eisSurface ?: return@LaunchedEffect
            val (sw, sh) = eisSurfaceSize
            if (sw <= 0 || sh <= 0 || eisReleasing || nativeRecorder != null) return@LaunchedEffect
            if (state.eisActive && eisFacing == state.facingFront && eisPipeline != null) {
                eisPipeline?.updatePreviewSize(sw, sh)
                return@LaunchedEffect
            }
            // fix11: the previous pipeline is torn down ASYNC and the new
            // one is only created once the camera is really free (the
            // generation token drops stale completions when the user
            // flips or toggles mid-teardown). Nothing on this path waits
            // on the main thread, and the "Preparing stabilization…" bridge (see
            // the preview overlay) covers the spin-up instead of a frozen
            // dark finder.
            eisGen += 1
            val gen = eisGen
            tearDownEisPipeline {
                if (gen != eisGen) return@tearDownEisPipeline
                if (controller.recordingActive) controller.stopRecording()
                controller.unbindAll()
                state.sessionBound = false
                // The GL surface only replaces the CameraX preview once real
                // frames have been presented (onFirstFrame below).
                state.eisPreviewLive = false
                val pipeline = EisPipeline(context)
                eisPipeline = pipeline
                eisFacing = state.facingFront
                pipeline.listener = object : EisPipeline.Listener {
                    override fun onStarted() {
                        state.eisActive = true
                        state.bindError = null
                        state.currentSessionRatio = 1f
                        state.sessionMinZoom = 1f
                        state.sessionMaxZoom = 8f
                        updateZoom(state.zoomRatio)
                        pipeline.setZoom(state.zoomRatio)
                        pipeline.setTorch(state.videoTorch)
                    }

                    override fun onFirstFrame() {
                        state.eisPreviewLive = true
                    }

                    override fun onFailed(reason: String) {
                        // Ordered handover (fix11): release first, latch
                        // eisFailed only once the camera is free, and let
                        // the notice wait for the fallback image.
                        failEisToFallback(
                            "Software stabilization could not start. Using regular recording."
                        )
                    }

                    override fun onRecordingSaved(uri: Uri) {
                        state.isRecording = false
                        refreshThumb()
                    }

                    override fun onRecordingFailed() {
                        state.isRecording = false
                        state.toast = "Could not save the stabilized recording."
                    }
                }
                pipeline.start(surface, sw, sh, state.facingFront)
            }
        } else {
            // Invalidate any in-flight start teardown (fix11): without
            // this, its completion could still create a pipeline after
            // the user already turned ACTION off.
            eisGen += 1
            tearDownEisPipeline()
            state.eisActive = false
            state.eisPreviewLive = false
            // A parked shutter tap belongs to the run that just ended —
            // unless this exit IS the failure fallback, whose resolver
            // effects still need it to start the plain recording.
            if (!state.eisFailed) {
                pendingEisRecord = false
                pendingFallbackRecord = false
            }
        }
    }

    // fix8: turning ACTION or the EIS toggle off re-arms the pipeline.
    // The failure latch holds only while the user keeps ACTION on (so a
    // dead pipeline never loops start/fail), but one transient failure no
    // longer disables EIS for the rest of the session.
    LaunchedEffect(state.actionOn, state.eisEnabled) {
        if (!state.actionOn || !state.eisEnabled) state.eisFailed = false
    }

    // Parked-tap resolvers (see pendingEisRecord / pendingFallbackRecord):
    // start the recording as soon as whichever path survived is ready.
    LaunchedEffect(state.eisActive, state.eisFailed) {
        if (pendingEisRecord && state.eisActive) {
            pendingEisRecord = false
            startEisRecording()
        } else if (pendingEisRecord && state.eisFailed) {
            pendingEisRecord = false
            pendingFallbackRecord = true
        }
    }

    LaunchedEffect(state.sessionBound, state.eisFailed) {
        if (pendingFallbackRecord && state.eisFailed &&
            state.sessionBound && !state.isRecording
        ) {
            pendingFallbackRecord = false
            startRecording()
        }
    }

    // fix11: the failure notice only appears once the replacement
    // preview is actually bound and on screen — never while the user is
    // still staring at the dead/frozen one.
    LaunchedEffect(state.sessionBound, state.eisPreviewLive, eisFailureNoticePending) {
        if (eisFailureNoticePending && (state.sessionBound || state.eisPreviewLive)) {
            state.toast = eisFailureNoticeText
            eisFailureNoticePending = false
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            // Async teardown (fix11): dispose must never park the main
            // thread on the pipeline's stop latch.
            tearDownEisPipeline()
            nativeRecorder?.close()
            controller.release()
            pano.stop()
        }
    }

    // Panorama sweep pump: poll the yaw, drive the guide (progress,
    // direction, too-fast warning) and trigger a capture every
    // PANO_STEP_DEG of pan travel; finishing is automatic at the target
    // sweep or the frame cap.
    LaunchedEffect(state.panoSweeping) {
        if (!state.panoSweeping) return@LaunchedEffect
        var lastPollNs = SystemClock.elapsedRealtimeNanos()
        while (state.panoSweeping) {
            delay(40)
            val yaw = pano.yawDeg()
            val nowNs = SystemClock.elapsedRealtimeNanos()
            val dt = ((nowNs - lastPollNs) / 1e9f).coerceIn(0.01f, 0.2f)
            lastPollNs = nowNs
            val vel = (yaw - panoRt.lastYaw) / dt
            panoRt.yawVelEma = panoRt.yawVelEma * 0.8f + vel * 0.2f
            state.panoTooFast = abs(panoRt.yawVelEma) > PANO_TOO_FAST_DEG_S
            if (!panoRt.dirLocked && abs(yaw - panoRt.startYaw) > 3f) {
                panoRt.dirLocked = true
                panoRt.dirSign = if (yaw >= panoRt.startYaw) 1f else -1f
                state.panoDirRight = panoRt.dirSign > 0f
            }
            if (yaw < panoRt.minYaw) panoRt.minYaw = yaw
            if (yaw > panoRt.maxYaw) panoRt.maxYaw = yaw
            state.panoProgress =
                ((panoRt.maxYaw - panoRt.minYaw) / PANO_TARGET_DEG).coerceIn(0f, 1f)
            if (!panoRt.captureBusy &&
                abs(yaw - panoRt.lastCaptureYaw) >= PANO_STEP_DEG
            ) {
                panoRt.lastCaptureYaw = yaw
                capturePanoFrame(yaw)
            }
            panoRt.lastYaw = yaw
            if (state.panoProgress >= 1f || pano.frameCount >= PANO_MAX_FRAMES) {
                finishPano()
            }
        }
    }

    LaunchedEffect(state.videoTorch, state.eisActive) {
        if (state.eisActive) eisPipeline?.setTorch(state.videoTorch)
    }

    LaunchedEffect(state.exposureIndex) {
        controller.setExposure(state.exposureIndex)
        nativeRecorder?.setExposure(state.exposureIndex)
    }

    // Time-lapse frame pump: one still per interval into the encoder.
    LaunchedEffect(state.timelapseRunning) {
        if (!state.timelapseRunning) return@LaunchedEffect
        while (state.timelapseRunning) {
            val enc = timelapseEncoder
            if (enc != null) {
                val bmp = captureBitmapSuspend()
                if (bmp != null && state.timelapseRunning) {
                    enc.addFrame(bmp)
                    state.timelapseFrames += 1
                }
            }
            delay(state.timelapseIntervalMs)
        }
    }

    LaunchedEffect(state.dialVisible) {
        if (state.dialVisible) {
            snapshotFlow {
                val ratio = state.zoomRatio
                state.quickStops().indexOfFirst { abs(it - ratio) < 0.04f }
            }.collect { stop ->
                if (stop >= 0 && stop != lastZoomStopIdx) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                lastZoomStopIdx = stop
            }
        } else lastZoomStopIdx = -1
    }

    LaunchedEffect(state.toast) {
        val t = state.toast ?: return@LaunchedEffect
        delay(3400)
        if (state.toast == t) state.toast = null
    }

    // Status banner auto-dismiss (~1.5 s, like iOS).
    LaunchedEffect(state.bannerNonce) {
        if (state.bannerText != null) {
            delay(1500)
            state.bannerText = null
        }
    }

    LaunchedEffect(state.isRecording) {
        if (state.isRecording) {
            state.recordSeconds = 0
            while (true) {
                delay(1000)
                state.recordSeconds += 1
            }
        }
    }

    LaunchedEffect(state.countdown) {
        val c = state.countdown ?: return@LaunchedEffect
        if (c <= 0) {
            state.countdown = null
            doCapture()
        } else {
            delay(1000)
            if (state.countdown == c) state.countdown = c - 1
        }
    }

    LaunchedEffect(state.dialVisible) {
        if (state.dialVisible) {
            snapshotFlow {
                (state.zoomDialDragging || state.pinchActive) to state.zoomRatio
            }.collectLatest { (dragging, _) ->
                if (!dragging) {
                    delay(1700)
                    state.dialVisible = false
                }
            }
        }
    }

    LaunchedEffect(state.focusNonce) {
        if (state.focusPoint != null) {
            focusScale.snapTo(1.3f)
            focusScale.animateTo(
                1f,
                spring(dampingRatio = androidx.compose.animation.core.Spring.DampingRatioMediumBouncy)
            )
            if (!state.focusLocked) {
                delay(2800)
                state.focusPoint = null
            }
        }
    }

    LaunchedEffect(state.mode) {
        if (firstModeEffect) {
            firstModeEffect = false
            return@LaunchedEffect
        }
        // iOS-like mode crossfade: a brief dim pulse over the viewfinder.
        scope.launch {
            modePulse.snapTo(0.30f)
            modePulse.animateTo(0f, tween(150))
        }
    }

    fun handleFocus(off: Offset, topLeft: Offset, lock: Boolean) {
        val local = off - topLeft
        state.focusPoint = off
        state.focusLocked = lock
        state.focusNonce += 1
        exposureAcc = 0f
        if (state.isNativeVideo) {
            nativeRecorder?.let { recorder ->
                val (width, height) = nativePreviewSize
                val point = recorder.profile.meteringPoint(local, width, height)
                recorder.focus(point.x, point.y, lock)
            }
            return
        }
        if (state.eisActive) {
            // Real AF/AE metering regions in the EIS pipeline's Camera2
            // session. Normalise by the GL surface's own pixel size (the
            // tap offsets are in layout px of the preview area, which the
            // surface fills) — the physical screen size skewed the region.
            eisPipeline?.tapToFocus(
                local.x / eisSurfaceSize.first.coerceAtLeast(1),
                local.y / eisSurfaceSize.second.coerceAtLeast(1)
            )
            return
        }
        val pv = previewView ?: return
        try {
            val centre = Offset(pv.width / 2f, pv.height / 2f)
            val sensorViewPoint = centre + (local - centre) / state.imageZoomScale
            controller.startFocus(pv.meteringPointFactory.createPoint(sensorViewPoint.x, sensorViewPoint.y), lock)
        } catch (e: Throwable) { /* metering unsupported */ }
    }

    // ------------------------------------------------------------ UI
    val activeGradeMatrix = if (state.mode == CamMode.PHOTO || state.mode == CamMode.PORTRAIT) {
        state.activeGradeMatrix()
    } else null
    val gradedPreview = activeGradeMatrix != null && Build.VERSION.SDK_INT >= 31
    val useTexturePreview = gradedPreview || eisWanted || state.eisActive || state.supportsExtendedPhotoZoom
    val letterboxedMode = state.mode == CamMode.PHOTO && !state.quickTake || state.mode == CamMode.PORTRAIT ||
        state.mode == CamMode.TIME_LAPSE
    // Preview region: everything above the solid-black control strip
    // (strip content height + this device's navigation-bar inset). The
    // shutter and mode pill live on that strip, never over the preview.
    // The strip height is state-dependent (the Portrait wheel grows it):
    // using the bare constant here let the preview creep up and swallow
    // the top black band in exactly those states.
    val screenDensity = LocalDensity.current
    val navBottomDp = with(screenDensity) {
        WindowInsets.navigationBars.getBottom(screenDensity).toDp().value
    }
    val view = LocalView.current
    val interactiveZoom = state.pinchActive || state.zoomDialDragging || state.quickTake
    DisposableEffect(view, interactiveZoom) {
        if (Build.VERSION.SDK_INT >= 35 && interactiveZoom) {
            view.setRequestedFrameRate(android.view.View.REQUESTED_FRAME_RATE_CATEGORY_HIGH)
        }
        onDispose {
            if (Build.VERSION.SDK_INT >= 35 && interactiveZoom) {
                view.setRequestedFrameRate(android.view.View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT)
            }
        }
    }
    val pinchZoom by rememberUpdatedState<(Float) -> Unit>({ if (benchmarkJob == null) updateZoom(it) })
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color.Black).pointerInput(state) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        state.pinchActive = event.changes.count { it.pressed || it.previousPressed } > 1
                        if (event.changes.count { it.pressed && it.previousPressed } >= 2 &&
                            state.sheet == SheetKind.NONE && !state.settingsOpen
                        ) {
                            val factor = event.calculateZoom()
                            if (factor.isFinite() && factor != 1f) {
                                if (!state.quickTake) state.dialVisible = true
                                pinchZoom(state.zoomRatio * factor)
                                event.changes.filter { it.pressed && it.previousPressed }.forEach { it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                } finally {
                    state.pinchActive = false
                }
            }
        }
    ) {
        val previewRegionH = (maxHeight.value - bottomStripHeightDp() - navBottomDp).coerceAtLeast(1f)
        val previewArea = previewAreaDp(
            aspect = state.aspect,
            letterboxedMode = letterboxedMode,
            screenW = maxWidth.value,
            screenH = previewRegionH
        )
        val frameLeft = (maxWidth.value - previewArea.first) / 2f
        val frameTop = previewRegionH - previewArea.second
        val frameOrigin = with(screenDensity) { Offset(frameLeft.dp.toPx(), frameTop.dp.toPx()) }
        val frameSize = with(screenDensity) { Offset(previewArea.first.dp.toPx(), previewArea.second.dp.toPx()) }
        fun inFrame(position: Offset): Boolean {
            val point = position - frameOrigin
            return point.x in 0f..frameSize.x && point.y in 0f..frameSize.y
        }
        val isFullBleed = previewArea.first >= maxWidth.value - 0.5f &&
            previewArea.second >= previewRegionH - 0.5f
        Box(Modifier.fillMaxWidth().height(previewRegionH.dp)) {
        Box(
            if (activeGradeMatrix != null && Build.VERSION.SDK_INT >= 31) {
                Modifier.graphicsLayer {
                    renderEffect = android.graphics.RenderEffect.createColorFilterEffect(
                        android.graphics.ColorMatrixColorFilter(
                            android.graphics.ColorMatrix(activeGradeMatrix)
                        )
                    ).asComposeRenderEffect()
                }
            } else {
                Modifier
            }.then(
                if (isFullBleed) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier
                        .align(Alignment.BottomCenter)
                        .size(previewArea.first.dp, previewArea.second.dp)
                }
            )
        ) {
            Box(Modifier.fillMaxSize().clipToBounds()) {
            if (eisWanted || state.eisActive) {
                // ACTION gyro-EIS: the GL pipeline's own preview surface;
                // the warped (stabilized) output shows before recording.
                // fix8 handover: this surface sits UNDER the CameraX
                // preview until the pipeline has actually presented frames
                // (state.eisPreviewLive). The viewfinder is never handed
                // to a pipeline that has not produced an image — and on
                // failure the CameraX preview simply never left.
                AndroidView(
                    factory = { ctx ->
                        SurfaceView(ctx).apply {
                            holder.addCallback(object : SurfaceHolder.Callback {
                                override fun surfaceCreated(h: SurfaceHolder) {
                                    eisSurface = h.surface
                                    val f = h.surfaceFrame
                                    eisSurfaceSize = f.width() to f.height()
                                }

                                override fun surfaceChanged(
                                    h: SurfaceHolder,
                                    format: Int,
                                    w: Int,
                                    ht: Int
                                ) {
                                    eisSurface = h.surface
                                    eisSurfaceSize = w to ht
                                }

                                override fun surfaceDestroyed(h: SurfaceHolder) {
                                    eisSurface = null
                                    eisSurfaceSize = 0 to 0
                                }
                            })
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
            if (selectedNativeProfile != null) {
                NativeVideoPreview(selectedNativeProfile, Modifier.fillMaxSize()) { surface, width, height ->
                    nativeTexture = surface
                    nativePreviewSize = width to height
                }
            } else if (!state.eisPreviewLive) {
                key(useTexturePreview) {
                    AndroidView(
                        factory = { ctx ->
                            PreviewView(ctx).apply {
                                implementationMode = if (useTexturePreview) PreviewView.ImplementationMode.COMPATIBLE
                                    else PreviewView.ImplementationMode.PERFORMANCE
                                scaleType = PreviewView.ScaleType.FILL_CENTER
                            }
                        },
                        modifier = Modifier.fillMaxSize().graphicsLayer {
                            val scale = state.imageZoomScale
                            scaleX = scale
                            scaleY = scale
                        },
                        update = { pv -> if (previewView !== pv) previewView = pv }
                    )
                }
            }
            }
            if (selectedNativeProfile != null && !state.nativeVideoReady && !state.isRecording) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = CameraAccent, modifier = Modifier.size(28.dp))
                }
            }
            // fix11 preparing bridge: while the software pipeline spins
            // up, an honest progress chip rides over the still-live
            // CameraX preview instead of a silently frozen dark finder.
            // It vanishes the moment real EIS frames are presented
            // (eisPreviewLive) — long before the 10 s ceiling — and if
            // the pipeline dies, the ordered fallback clears it by
            // latching eisFailed.
            if ((eisWanted || state.eisActive) && !state.eisPreviewLive &&
                !state.eisFailed && !state.isRecording
            ) {
                Box(
                    Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        Modifier
                            .background(
                                Color(0xB3000000),
                                RoundedCornerShape(16.dp)
                            )
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(
                            color = CameraAccent,
                            modifier = Modifier.size(26.dp)
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Preparing stabilization…", color = Color.White,
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }
        }

        // Mode-change pulse: a brief dim, like the iOS viewfinder crossfade.
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = modePulse.value }.background(Color.Black))

        // Gesture layer (below all controls).
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(frameOrigin, frameSize) {
                    detectTapGestures(
                        onTap = { off ->
                            if (state.sheet != SheetKind.NONE) {
                                state.sheet = SheetKind.NONE
                            } else if (inFrame(off)) {
                                handleFocus(off, frameOrigin, lock = false)
                            }
                        },
                        onLongPress = { off -> if (inFrame(off)) handleFocus(off, frameOrigin, lock = true) }
                    )
                }
                .pointerInput(previewRegionH) {
                    var total = 0f
                    var fromStrip = false
                    val stripTopPx = with(screenDensity) { previewRegionH.dp.toPx() }
                    detectHorizontalDragGestures(
                        // Swipes that START on the bottom control strip
                        // belong to the carousel pill / shutter zone; the
                        // full-screen swipe must not also fire there (the
                        // two settle paths fighting was one source of the
                        // "won't stay on PHOTO" behaviour).
                        onDragStart = { pos ->
                            total = 0f
                            fromStrip = pos.y >= stripTopPx
                        },
                        onHorizontalDrag = { _, drag -> total += drag },
                        onDragEnd = {
                            // fix11: while the zoom dial owns the screen,
                            // a horizontal drag is a zoom gesture, never a
                            // mode swipe — the dial lives above the strip,
                            // so strip-started drags were the only ones
                            // guarded before and dial drags kept leaking
                            // into the carousel (the "tiba-tiba pindah ke
                            // PORTRAIT" report). The carousel only moves
                            // from its own pill.
                            if (!fromStrip && !state.dialVisible &&
                                abs(total) > 70f && state.sheet == SheetKind.NONE
                            ) {
                                swipeMode(if (total < 0) 1 else -1)
                            }
                        },
                        onDragCancel = { }
                    )
                }
                .pointerInput(Unit) {
                    detectVerticalDragGestures { _, drag ->
                        if (state.focusPoint != null && state.exposureSupported) {
                            exposureAcc += -drag
                            val steps = (exposureAcc / 26f).toInt()
                            if (steps != 0) {
                                exposureAcc -= steps * 26f
                                setExposureIndex(state.exposureIndex + steps)
                            }
                        }
                    }
                }
        )

        // Grid overlay (preview region only — never over the black strip).
        if (state.gridOn) {
            CameraGrid(Modifier.offset(x = frameLeft.dp, y = frameTop.dp)
                .size(previewArea.first.dp, previewArea.second.dp).clipToBounds())
        }

        // Focus box.
        state.focusPoint?.let { fp ->
            val density = LocalDensity.current
            val halfPx = with(density) { 46.dp.toPx() }
            Box(
                Modifier
                    .offset {
                        IntOffset((fp.x - halfPx).toInt(), (fp.y - halfPx).toInt())
                    }
                    .size(92.dp)
                    .scale(focusScale.value)
            ) {
                FocusReticle(state, Modifier.fillMaxSize())
            }
        }

        // Recording indicator.
        if (state.isRecording) {
            Row(
                Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 12.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.45f))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFFF3B30))
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    "%d:%02d".format(state.recordSeconds / 60, state.recordSeconds % 60),
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // Time-lapse indicator.
        if (state.timelapseRunning) {
            Row(
                Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 12.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.45f))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFFF3B30))
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    "Time-lapse · ${state.timelapseFrames} ${if (state.timelapseFrames == 1) "frame" else "frames"}",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        val glassFrame = rememberPreviewGlass(
            previewView, state.liveGlass && cameraVisible && state.sessionBound && !state.isRecording &&
                !state.videoPreparing && !state.isNativeVideo && !eisWanted && !state.settingsOpen &&
                !state.panoSweeping && !state.timelapseRunning,
            zooming = benchmarkJob != null || state.pinchActive || state.zoomDialDragging || state.quickTake || photoQueue.busy,
            lastZoomInteractionMs = lastZoomInteractionMs
        )
        androidx.compose.runtime.CompositionLocalProvider(LocalPreviewGlass provides glassFrame) {
            Controls26(state, actions)
        }

        androidx.compose.animation.AnimatedVisibility(
            visible = state.toast != null && !state.settingsOpen,
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 56.dp),
            enter = androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.fadeOut()
        ) {
            Text(state.toast.orEmpty(), color = Color.White, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 18.dp).clip(RoundedCornerShape(18.dp))
                    .background(Color(0xBB221F1B)).padding(horizontal = 14.dp, vertical = 8.dp))
        }

        // In-app Settings & Info (credits / license / developer).
        if (state.settingsOpen) {
            CameraSettingsScreen(
                state, onBack = { state.settingsOpen = false }, onCopyReport = actions.onCopyCameraReport,
                onPhotoBenchmark = { runCameraBenchmark(photos = true) },
                onZoomBenchmark = { runCameraBenchmark(photos = false) }
            )
        }

        benchmarkProgress?.let { progress ->
            Text("$progress · Tap to stop", color = Color.White, fontSize = 12.sp,
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 60.dp)
                    .clip(RoundedCornerShape(18.dp)).background(Color(0xCC221F1B))
                    .clickable { benchmarkJob?.cancel() }.padding(horizontal = 13.dp, vertical = 9.dp))
        }

        // Countdown.
        state.countdown?.let { c ->
            if (c > 0) {
                Text(
                    c.toString(),
                    color = CameraAccent,
                    fontSize = 110.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.Center)
                )
            }
        }

        Box(Modifier.fillMaxSize().graphicsLayer { alpha = captureFlash.value }.background(Color.Black))

        // Bind error banner.
        state.bindError?.let { msg ->
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 190.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xFFB3261E).copy(alpha = 0.92f))
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Text(msg, color = Color.White, fontSize = 12.sp)
            }
        }
    }
}

@Composable
internal fun CameraGrid(modifier: Modifier) {
    Canvas(modifier) {
        val color = Color.White.copy(alpha = 0.27f)
        for (fraction in listOf(1f / 3f, 2f / 3f)) {
            val x = size.width * fraction
            val y = size.height * fraction
            drawLine(color, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
            drawLine(color, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
    }
}

/** Largest undistorted framing rectangle in the region above the controls. */
internal fun previewAreaDp(
    aspect: PhotoAspect,
    letterboxedMode: Boolean,
    screenW: Float,
    screenH: Float
): Pair<Float, Float> {
    val ratio = if (!letterboxedMode) 16f / 9f else when (aspect) {
        PhotoAspect.RATIO_4_3 -> 4f / 3f
        PhotoAspect.SQUARE -> 1f
        PhotoAspect.RATIO_16_9 -> 16f / 9f
    }
    val width = minOf(screenW, screenH / ratio)
    return width to width * ratio
}
