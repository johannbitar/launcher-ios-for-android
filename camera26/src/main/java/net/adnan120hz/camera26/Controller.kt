package net.adnan120hz.camera26

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Range
import android.view.Surface
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ExperimentalZeroShutterLag
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.MeteringPoint
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.extensions.ExtensionSessionConfig
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min
import kotlinx.coroutines.suspendCancellableCoroutine

suspend fun <T> ListenableFuture<T>.awaitValue(executor: Executor): T =
    suspendCancellableCoroutine { cont ->
        addListener({
            try {
                cont.resume(get())
            } catch (e: Throwable) {
                cont.resumeWithException(e)
            }
        }, executor)
    }

class CameraController(private val context: Context) {
    private val mainExecutor = ContextCompat.getMainExecutor(context)

    var provider: ProcessCameraProvider? = null
        private set
    var extensionsManager: ExtensionsManager? = null
        private set
    var camera: Camera? = null
        private set

    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private val zoomRequests = ZoomRequests()
    private val zoomHandler = Handler(Looper.getMainLooper())
    private var zoomSession = 0L
    private var zoomScheduled = false
    private var nextZoomDispatch = 0L
    private val sendLatestZoom = Runnable { dispatchPendingZoom() }
    private companion object { const val ZOOM_INTERVAL_MS = 33L }
    internal val zoomTiming = ZoomTiming()
    internal val frames = CameraFrames()
    private val cameraScreenStarted = SystemClock.elapsedRealtimeNanos()

    private val captureIo = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val captureCallbacks = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val processingExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val toneExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val toneBusy = AtomicBoolean(false)
    var fastShutterActive = false
        private set
    var lowLatencyPhoto = false
        private set

    private var targetRotation = Surface.ROTATION_0
    var activeExtensionMode: Int = ExtensionMode.NONE
        private set
    var ultraHdrPhotoEnabled = false
        private set
    var videoStabilizationEnabled = false
        private set

    val boundCameraId: String?
        get() = camera?.cameraInfo?.camera2Id()

    fun updateRotation(rotation: Int) {
        if (targetRotation == rotation) return
        targetRotation = rotation
        imageCapture?.targetRotation = rotation
        videoCapture?.targetRotation = rotation
    }

    fun release() {
        stopRecording()
        unbindAll()
        captureIo.shutdown()
        captureCallbacks.shutdown()
        processingExecutor.shutdown()
        toneExecutor.shutdown()
    }

    val recordingActive: Boolean get() = recording != null
    val videoReady: Boolean get() = videoCapture != null

    fun photoCaptureSize(): android.util.Size? = imageCapture?.resolutionInfo?.cropRect?.let {
        android.util.Size(it.width(), it.height())
    }

    /** Release the camera completely (the EIS GL pipeline takes over). */
    fun unbindAll() {
        try {
            provider?.unbindAll()
        } catch (e: Throwable) { /* already unbound */ }
        camera = null
        zoomSession++
        zoomHandler.removeCallbacks(sendLatestZoom)
        zoomScheduled = false
        nextZoomDispatch = 0
        zoomRequests.reset()
        frames.endSession()
        imageCapture = null
        videoCapture = null
        fastShutterActive = false
        lowLatencyPhoto = false
        activeExtensionMode = ExtensionMode.NONE
        ultraHdrPhotoEnabled = false
        videoStabilizationEnabled = false
    }

    suspend fun initProvider(): ProcessCameraProvider {
        provider?.let { return it }
        val p = ProcessCameraProvider.getInstance(context).awaitValue(mainExecutor)
        provider = p
        return p
    }

    suspend fun initExtensions(p: ProcessCameraProvider) {
        try {
            extensionsManager =
                ExtensionsManager.getInstanceAsync(context, p).awaitValue(mainExecutor)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            extensionsManager = null
        }
    }

    private fun baseSelector(front: Boolean, sessionCameraId: String?): CameraSelector {
        val b = CameraSelector.Builder()
            .requireLensFacing(
                if (front) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            )
        if (sessionCameraId != null) {
            b.addCameraFilter { infos ->
                infos.filter { info ->
                    try {
                        info.camera2Id() == sessionCameraId
                    } catch (e: Throwable) {
                        false
                    }
                }.toMutableList()
            }
        }
        return b.build()
    }

    fun cameraInfo(front: Boolean, sessionCameraId: String?) =
        provider?.availableCameraInfos?.let { infos ->
            runCatching { baseSelector(front, sessionCameraId).filter(infos).firstOrNull() }.getOrNull()
        }

    fun extensionAvailable(front: Boolean, sessionCameraId: String?, extension: Int): Boolean =
        runCatching {
            extensionsManager?.isExtensionAvailable(baseSelector(front, sessionCameraId), extension) == true
        }.getOrDefault(false)

    fun supportsRaw(info: androidx.camera.core.CameraInfo?): Boolean = info != null && runCatching {
        ImageCapture.OUTPUT_FORMAT_RAW in ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats
    }.getOrDefault(false)

    @androidx.annotation.OptIn(ExperimentalZeroShutterLag::class)
    fun supportsFastShutter(info: androidx.camera.core.CameraInfo?): Boolean =
        runCatching { info?.isZslSupported == true }.getOrDefault(false)

    fun bind(
        owner: LifecycleOwner,
        surfaceProvider: Preview.SurfaceProvider,
        front: Boolean,
        sessionCameraId: String?,
        extensionMode: Int,
        mode: CamMode,
        aspect: PhotoAspect,
        maxPhotoDetail: Boolean,
        preferUltraHdr: Boolean,
        videoQuality: Quality,
        videoRange: DynamicRange,
        fps: Int,
        raw: Boolean = false,
        quickTakeOnly: Boolean = false,
        quickTakePrewarm: Boolean = false,
        videoBitrate: Int? = null,
        useHardwareStabilization: Boolean = true,
        requestFastShutter: Boolean = false,
        requestZsl: Boolean = false,
        everydayPhotoSize: android.util.Size? = null,
        photoSize: android.util.Size? = null,
        useFullPhotoSource: Boolean = false
    ): Boolean {
        val provider = provider ?: return false
        unbindAll()
        val base = baseSelector(front, sessionCameraId)
        val default = baseSelector(front, null)
        val includeVideo = mode == CamMode.VIDEO || (mode == CamMode.PHOTO && quickTakePrewarm && !maxPhotoDetail)
        val includePhoto = mode != CamMode.VIDEO

        fun attempt(
            selector: CameraSelector,
            extension: Int = ExtensionMode.NONE,
            photo: Boolean = includePhoto,
            video: Boolean = includeVideo,
            stabilize: Boolean = useHardwareStabilization,
            ultraHdr: Boolean = false,
            fastShutter: Boolean = false
        ): Boolean = bindOnce(
            provider, owner, surfaceProvider, selector, extension,
            aspect, maxPhotoDetail, if (mode == CamMode.VIDEO) videoQuality else Quality.FHD,
            if (mode == CamMode.VIDEO) videoRange else DynamicRange.SDR,
            if (mode == CamMode.VIDEO) fps else 0, photo, video, stabilize, ultraHdr, raw, quickTakeOnly, videoBitrate, fastShutter,
            requestFastShutter && mode == CamMode.PHOTO && extension == ExtensionMode.NONE && !raw &&
                !maxPhotoDetail && !ultraHdr && photoSize == null,
            everydayPhotoSize, photoSize, useFullPhotoSource
        )

        if (raw || photoSize != null) return attempt(base, photo = true, video = false)
        if (extensionMode != ExtensionMode.NONE) {
            val manager = extensionsManager
            if (preferUltraHdr && Build.VERSION.SDK_INT >= 34 && manager != null) {
                val hdrInExtension = runCatching {
                    val info = provider.getCameraInfo(base, ExtensionSessionConfig(extensionMode, manager))
                    ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR in
                        ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats
                }.getOrDefault(false)
                if (hdrInExtension && attempt(base, extensionMode, photo = true, video = false, ultraHdr = true)) {
                    return true
                }
            }
            val selector = runCatching {
                manager?.getExtensionEnabledCameraSelector(base, extensionMode)
            }.getOrNull()
            if (selector != null && attempt(selector, extensionMode, photo = true, video = false)) {
                return true
            }
        }
        if (requestZsl && mode == CamMode.PHOTO && !raw && !maxPhotoDetail &&
            extensionMode == ExtensionMode.NONE && supportsFastShutter(cameraInfo(front, sessionCameraId)) &&
            attempt(base, photo = true, video = false, fastShutter = true)
        ) return true

        val ultraHdrSupported = preferUltraHdr && Build.VERSION.SDK_INT >= 34 && runCatching {
            val info = base.filter(provider.availableCameraInfos).first()
            ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR in
                ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats
        }.getOrDefault(false)
        if (ultraHdrSupported) {
            if (attempt(base, ultraHdr = true)) return true
            if (includePhoto && includeVideo && attempt(base, video = false, ultraHdr = true)) return true
        }
        if (attempt(base)) return true
        if (includeVideo && useHardwareStabilization && attempt(base, stabilize = false)) return true
        if (includePhoto && includeVideo && attempt(base, video = false)) return true
        if (sessionCameraId != null && attempt(default)) return true
        // A preview alone cannot fulfill a Video binding.
        return includePhoto && includeVideo && attempt(default, video = false)
    }

    @androidx.annotation.OptIn(ExperimentalZeroShutterLag::class, ExperimentalCamera2Interop::class)
    private fun bindOnce(
        provider: ProcessCameraProvider,
        owner: LifecycleOwner,
        surfaceProvider: Preview.SurfaceProvider,
        selector: CameraSelector,
        extension: Int,
        aspect: PhotoAspect,
        maxPhotoDetail: Boolean,
        quality: Quality,
        videoRange: DynamicRange,
        fps: Int,
        withPhoto: Boolean,
        withVideo: Boolean,
        stabilize: Boolean,
        ultraHdr: Boolean,
        raw: Boolean,
        quickTakeOnly: Boolean,
        videoBitrate: Int?,
        fastShutter: Boolean,
        minimizeLatency: Boolean,
        everydayPhotoSize: android.util.Size?,
        photoSize: android.util.Size?,
        useFullPhotoSource: Boolean
    ): Boolean {
        return try {
            val ratio = if (aspect == PhotoAspect.RATIO_16_9 || !withPhoto) {
                AspectRatio.RATIO_16_9
            } else {
                AspectRatio.RATIO_4_3
            }
            val aspectStrategy = AspectRatioStrategy(ratio, AspectRatioStrategy.FALLBACK_RULE_AUTO)
            val preview = Preview.Builder()
                .apply {
                    if (extension == ExtensionMode.NONE) {
                        Camera2Interop.Extender(this).setSessionCaptureCallback(frames.newSession(cameraScreenStarted))
                    }
                }
                .setResolutionSelector(
                    ResolutionSelector.Builder().setAspectRatioStrategy(aspectStrategy)
                        .setResolutionStrategy(ResolutionStrategy(
                            if (ratio == AspectRatio.RATIO_4_3) android.util.Size(1440, 1080) else android.util.Size(1920, 1080),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                        )).build()
                )
                .setTargetRotation(targetRotation)
                .build()
            preview.setSurfaceProvider(surfaceProvider)
            val useCases = mutableListOf<UseCase>(preview)

            val photo = if (withPhoto) {
                val sourceAspect = if (useFullPhotoSource || photoSize != null)
                    AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY else aspectStrategy
                val resolutions = ResolutionSelector.Builder().setAspectRatioStrategy(sourceAspect)
                if ((maxPhotoDetail || raw) && extension == ExtensionMode.NONE) {
                    resolutions.setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
                        .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                }
                if (everydayPhotoSize != null && photoSize == null && !raw && !maxPhotoDetail &&
                    extension == ExtensionMode.NONE
                ) {
                    resolutions.setResolutionStrategy(ResolutionStrategy(
                        everydayPhotoSize, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                    ))
                }
                if (photoSize != null) {
                    resolutions.setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
                        .setResolutionStrategy(ResolutionStrategy(photoSize, ResolutionStrategy.FALLBACK_RULE_NONE))
                }
                ImageCapture.Builder()
                    .setCaptureMode(when {
                        fastShutter -> ImageCapture.CAPTURE_MODE_ZERO_SHUTTER_LAG
                        minimizeLatency -> ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
                        else -> ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
                    })
                    .apply { if (fastShutter) setFlashMode(ImageCapture.FLASH_MODE_OFF) }
                    .setJpegQuality(100)
                    .apply {
                        if (raw) setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW)
                        else if (ultraHdr) setOutputFormat(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
                    }
                    .setIoExecutor(captureIo)
                    .setResolutionSelector(resolutions.build())
                    .setTargetRotation(targetRotation)
                    .build().also(useCases::add)
            } else null

            var stabilization = false
            val video = if (withVideo) {
                val info = selector.filter(provider.availableCameraInfos).first()
                val caps = Recorder.getVideoCapabilities(info)
                val selection = if (withPhoto || quickTakeOnly) {
                    QualitySelector.from(quality, FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD))
                } else {
                    QualitySelector.from(quality)
                }
                val recorder = Recorder.Builder().setQualitySelector(selection).apply {
                    videoBitrate?.let { setTargetVideoEncodingBitRate(it) }
                }.build()
                stabilization = stabilize && caps.isStabilizationSupported
                VideoCapture.Builder(recorder)
                    .setDynamicRange(videoRange)
                    .apply { if (fps > 0) setTargetFrameRate(Range(fps, fps)) }
                    .setVideoStabilizationEnabled(stabilization)
                    .setTargetRotation(targetRotation)
                    .build().also(useCases::add)
            } else null
            camera = if (extension != ExtensionMode.NONE && ultraHdr) {
                val manager = checkNotNull(extensionsManager)
                provider.bindToLifecycle(owner, selector, ExtensionSessionConfig(extension, manager, useCases))
            } else {
                provider.bindToLifecycle(owner, selector, *useCases.toTypedArray())
            }
            if (photoSize != null && photo?.resolutionInfo?.resolution != photoSize) {
                unbindAll()
                return false
            }
            zoomRequests.reset(camera?.cameraInfo?.zoomState?.value?.zoomRatio)
            imageCapture = photo
            videoCapture = video
            fastShutterActive = fastShutter && photo != null
            lowLatencyPhoto = minimizeLatency && photo != null && !fastShutter
            activeExtensionMode = extension
            ultraHdrPhotoEnabled = ultraHdr && photo != null
            videoStabilizationEnabled = stabilization
            true
        } catch (_: Exception) {
            unbindAll()
            false
        }
    }

    // ------------------------------------------------------------- controls

    fun setFlashMode(f: FlashSetting) {
        imageCapture?.flashMode = when (f) {
            FlashSetting.OFF -> ImageCapture.FLASH_MODE_OFF
            FlashSetting.AUTO -> ImageCapture.FLASH_MODE_AUTO
            FlashSetting.ON -> ImageCapture.FLASH_MODE_ON
        }
    }

    fun setTorch(on: Boolean) {
        try {
            camera?.cameraControl?.enableTorch(on)
        } catch (e: Throwable) { /* no torch on this camera */ }
    }

    fun setExposure(index: Int) {
        try {
            camera?.cameraControl?.setExposureCompensationIndex(index)
        } catch (e: Throwable) { /* unsupported */ }
    }

    /** Returns (minIndex, maxIndex, step) or null when exposure comp is unsupported. */
    fun readExposureState(): Triple<Int, Int, Float>? {
        val es = camera?.cameraInfo?.exposureState ?: return null
        if (!es.isExposureCompensationSupported) return null
        return Triple(
            es.exposureCompensationRange.lower,
            es.exposureCompensationRange.upper,
            es.exposureCompensationStep.toFloat()
        )
    }

    /** Returns (minZoomRatio, maxZoomRatio) of the bound camera. */
    fun readZoomState(): Pair<Float, Float>? {
        val zs = camera?.cameraInfo?.zoomState?.value ?: return null
        return zs.minZoomRatio to zs.maxZoomRatio
    }

    fun applyZoomRatio(ratio: Float) {
        if (camera == null) return
        zoomRequests.offer(ratio)
        if (!zoomRequests.hasPending || zoomScheduled) return
        val delay = nextZoomDispatch - SystemClock.uptimeMillis()
        if (delay <= 0) dispatchPendingZoom() else {
            zoomScheduled = true
            zoomHandler.postDelayed(sendLatestZoom, delay)
        }
    }

    /** Submit the pending target before the still capture enters CameraX's camera executor. */
    private fun flushPendingZoom() {
        zoomHandler.removeCallbacks(sendLatestZoom)
        dispatchPendingZoom()
    }

    private fun dispatchPendingZoom() {
        zoomScheduled = false
        val active = camera ?: return
        val request = zoomRequests.take() ?: return
        val session = zoomSession
        nextZoomDispatch = SystemClock.uptimeMillis() + ZOOM_INTERVAL_MS
        val issued = if (zoomTiming.enabled) SystemClock.elapsedRealtimeNanos() else 0L
        if (issued != 0L) frames.zoomSubmitted(request.ratio, issued)
        val future = try {
            active.cameraControl.setZoomRatio(request.ratio)
        } catch (_: RuntimeException) {
            zoomRequests.retryAfterFailure(request)
            if (issued != 0L) zoomTiming.complete(issued, ZoomOutcome.FAILED)
            return
        }
        future.addListener({
            val sameSession = session == zoomSession && active === camera
            val outcome = try {
                future.get()
                if (sameSession) ZoomOutcome.APPLIED else ZoomOutcome.SESSION_CHANGED
            } catch (error: Exception) {
                val cause = (error as? ExecutionException)?.cause ?: error
                classifyZoomOutcome(sameSession, zoomRequests.isSuperseded(request),
                    cause is CameraControl.OperationCanceledException || cause is CancellationException)
            }
            if (sameSession && (outcome == ZoomOutcome.FAILED || outcome == ZoomOutcome.CANCELLED)) {
                zoomRequests.retryAfterFailure(request)
            }
            if (issued != 0L) zoomTiming.complete(issued, outcome)
        }, mainExecutor)
    }

    fun startFocus(point: MeteringPoint, lock: Boolean) {
        val cam = camera ?: return
        try {
            val builder = FocusMeteringAction.Builder(
                point,
                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
            )
            if (lock) {
                builder.setAutoCancelDuration(365, TimeUnit.DAYS)
            } else {
                builder.setAutoCancelDuration(4, TimeUnit.SECONDS)
            }
            val start = if (frames.enabled) SystemClock.elapsedRealtimeNanos() else 0L
            val outcome = cam.cameraControl.startFocusAndMetering(builder.build())
            if (start > 0L) outcome.addListener({
                if (runCatching { outcome.get().isFocusSuccessful }.getOrDefault(false)) frames.focusCompleted(start)
            }, mainExecutor)
        } catch (e: Throwable) { /* metering unsupported */ }
    }

    fun cancelFocus() {
        try {
            camera?.cameraControl?.cancelFocusAndMetering()
        } catch (e: Throwable) { /* ignore */ }
    }

    // ------------------------------------------------------------- capture

    internal fun takePhoto(
        outputAspect: PhotoAspect? = null,
        cropZoom: Float = 1f,
        preserveOriginal: Boolean = false,
        gradeMatrix: FloatArray? = null,
        portraitStrength: Float? = null,
        portraitBackdrop: PortraitBackdrop = PortraitBackdrop.BLUR,
        photoConfig: PhotoConfig? = null,
        balanced: Boolean = false,
        timing: PhotoTiming.Shot,
        onSaved: (Uri) -> Unit,
        onError: (String) -> Unit,
        onNotice: (String) -> Unit = {}
    ) {
        val capture = imageCapture ?: run { onError("Camera is getting ready"); return }
        flushPendingZoom()
        if (balanced) {
            takeBalancedPhoto(capture, outputAspect, timing, onSaved, onError, onNotice)
            return
        }
        val needsBitmap = cropZoom > 1f || outputAspect != null || gradeMatrix != null || portraitStrength != null ||
            (photoConfig != null && !photoConfig.isNeutral)
        if (!needsBitmap) {
            val output = ImageCapture.OutputFileOptions.Builder(
                context.contentResolver,
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                imageValues(capture.outputFormat == ImageCapture.OUTPUT_FORMAT_RAW)
            ).build()
            timing.submitted = SystemClock.elapsedRealtimeNanos()
            capture.takePicture(output, captureCallbacks, object : ImageCapture.OnImageSavedCallback {
                override fun onCaptureStarted() {
                    timing.started = SystemClock.elapsedRealtimeNanos()
                }

                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    timing.published = SystemClock.elapsedRealtimeNanos()
                    mainExecutor.execute { result.savedUri?.let(onSaved) ?: onError("Could not save the photo") }
                }

                override fun onError(exception: ImageCaptureException) {
                    mainExecutor.execute { onError("Could not take the photo") }
                }
            })
            return
        }

        timing.submitted = SystemClock.elapsedRealtimeNanos()
        capture.takePicture(captureCallbacks, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureStarted() {
                timing.started = SystemClock.elapsedRealtimeNanos()
            }

            override fun onCaptureSuccess(image: ImageProxy) {
                timing.imageReady = SystemClock.elapsedRealtimeNanos()
                try {
                    processingExecutor.execute { process(image) }
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    image.close()
                    mainExecutor.execute { onError("Photo processing stopped") }
                }
            }

            private fun process(image: ImageProxy) {
                timing.processStarted = SystemClock.elapsedRealtimeNanos()
                val crop = imageCropRect(image, outputAspect, cropZoom)
                val rotation = image.imageInfo.rotationDegrees
                var original: ByteArray? = null
                val bitmap = runCatching {
                    image.use {
                        if (outputAspect != null || cropZoom > 1f) {
                            val bytes = jpegBytes(it)
                            if (preserveOriginal) original = bytes
                            val region = bytes?.let { jpeg -> runCatching { decodeJpegCrop(jpeg, crop) }.getOrNull() }
                            if (region != null) return@use rotateOwnedPhoto(region, rotation)
                        }
                        val decoded = it.toBitmap()
                        val safe = android.graphics.Rect(0, 0, decoded.width, decoded.height).contains(crop)
                        val cropped = if (safe) Bitmap.createBitmap(decoded, crop.left, crop.top, crop.width(), crop.height()) else decoded
                        if (cropped !== decoded) decoded.recycle()
                        rotateOwnedPhoto(cropped, rotation)
                    }
                }.getOrNull()
                if (bitmap == null) {
                    mainExecutor.execute { onError("Could not process the photo") }
                    return
                }

                fun finish(subject: Bitmap, notice: String? = null) {
                    var owned = subject
                    fun transform(convert: (Bitmap) -> Bitmap) {
                        val previous = owned
                        owned = convert(previous)
                        if (previous !== owned) previous.recycle()
                    }
                    val savedUri = try {
                        runCatching {
                            if (gradeMatrix != null) transform { applyGrade(it, gradeMatrix) }
                            if (photoConfig != null && !photoConfig.isNeutral) {
                                transform { PhotoConfigProcessor.apply(it, photoConfig) }
                            }
                            timing.processed = SystemClock.elapsedRealtimeNanos()
                            saveProcessedPhoto(owned).also { if (it != null) timing.published = SystemClock.elapsedRealtimeNanos() }
                        }.getOrNull()
                    } finally {
                        owned.recycle()
                    }
                    mainExecutor.execute {
                        if (savedUri == null) {
                            onError("Could not save the photo")
                        } else {
                            onSaved(savedUri)
                            notice?.let(onNotice)
                        }
                    }
                    if (savedUri != null) original?.let { jpeg ->
                        runCatching { saveCropOriginal(jpeg, rotation) }
                    }
                }
                if (portraitStrength == null) {
                    finish(bitmap)
                } else {
                    PortraitProcessor.process(bitmap, portraitStrength, portraitBackdrop) { portrait ->
                        val subject = portrait ?: bitmap
                        if (subject !== bitmap) bitmap.recycle()
                        try {
                            processingExecutor.execute {
                                finish(subject, if (portrait == null) "No clear foreground detected. Saved the original look." else null)
                            }
                        } catch (_: java.util.concurrent.RejectedExecutionException) {
                            subject.recycle()
                            mainExecutor.execute { onError("Photo processing stopped") }
                        }
                    }
                }
            }

            override fun onError(exception: ImageCaptureException) {
                mainExecutor.execute { onError("Could not take the photo") }
            }
        })
    }

    private fun saveCropOriginal(jpeg: ByteArray, rotation: Int): Uri? {
        val resolver = context.contentResolver
        return publishPhoto(imageValues(prefix = "ORIG")) { uri ->
            (resolver.openOutputStream(uri) ?: throw IOException("No image output")).use { it.write(jpeg) }
            if (rotation != 0) resolver.openFileDescriptor(uri, "rw")?.use { file ->
                val exif = android.media.ExifInterface(file.fileDescriptor)
                if (exif.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 0) <= 1) {
                    val orientation = when (rotation) {
                        90 -> 6
                        180 -> 3
                        270 -> 8
                        else -> 1
                    }
                    exif.setAttribute(android.media.ExifInterface.TAG_ORIENTATION, orientation.toString())
                    exif.saveAttributes()
                }
            }
        }
    }

    private fun takeBalancedPhoto(
        capture: ImageCapture,
        outputAspect: PhotoAspect?,
        timing: PhotoTiming.Shot,
        onSaved: (Uri) -> Unit,
        onError: (String) -> Unit,
        onNotice: (String) -> Unit
    ) {
        val source = File(context.cacheDir, "balanced-${timing.requested}.jpg")
        val output = ImageCapture.OutputFileOptions.Builder(source).build()
        timing.submitted = SystemClock.elapsedRealtimeNanos()
        capture.takePicture(output, processingExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onCaptureStarted() {
                timing.started = SystemClock.elapsedRealtimeNanos()
            }

            override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                timing.imageReady = SystemClock.elapsedRealtimeNanos()
                try {
                    val balancedUri = runCatching {
                        val memory = android.app.ActivityManager.MemoryInfo()
                        context.getSystemService(android.app.ActivityManager::class.java)?.getMemoryInfo(memory)
                        check(!memory.lowMemory) { "The conversion needs additional memory" }
                        val bitmap = BalancedPhoto.decode(source, outputAspect)
                        try {
                            publishPhoto(imageValues()) { uri ->
                                val resolver = context.contentResolver
                                val outputStream = resolver.openOutputStream(uri)
                                    ?: throw IOException("No image output stream")
                                outputStream.use { BalancedPhoto.encode(bitmap, it) }
                                resolver.openFileDescriptor(uri, "rw")?.use {
                                    BalancedPhoto.writeExposureMetadata(source, android.media.ExifInterface(it.fileDescriptor))
                                }
                            }
                        } finally {
                            bitmap.recycle()
                        }
                    }.getOrNull()
                    val saved = balancedUri ?: publishPhoto(imageValues()) { uri ->
                        val outputStream = context.contentResolver.openOutputStream(uri)
                            ?: throw IOException("No image output stream")
                        outputStream.use { target -> source.inputStream().use { it.copyTo(target) } }
                    }
                    if (saved != null) timing.published = SystemClock.elapsedRealtimeNanos()
                    mainExecutor.execute {
                        if (saved == null) {
                            onError("Could not save the photo")
                        } else {
                            if (balancedUri == null) {
                                timing.path = "Native JPEG fallback"
                                onNotice("The 24 MP conversion could not finish. The full-resolution original was saved.")
                            }
                            onSaved(saved)
                        }
                    }
                } finally {
                    source.delete()
                }
            }

            override fun onError(exception: ImageCaptureException) {
                source.delete()
                mainExecutor.execute { onError("Could not take the photo") }
            }
        })
    }

    fun enqueueSteadyPhoto(original: Uri, onSaved: (Uri) -> Unit) {
        val capture = imageCapture ?: return
        val power = context.getSystemService(android.os.PowerManager::class.java)
        if ((power?.currentThermalStatus ?: 0) >= android.os.PowerManager.THERMAL_STATUS_SEVERE ||
            !toneBusy.compareAndSet(false, true)
        ) return
        val file = File(context.cacheDir, "steady-${SystemClock.elapsedRealtimeNanos()}.jpg")
        fun finish() {
            file.delete()
            toneBusy.set(false)
        }
        try {
            val target = ImageCapture.OutputFileOptions.Builder(file).build()
            capture.takePicture(target, mainExecutor, object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    try {
                        toneExecutor.execute {
                            try {
                                val result = SteadyPhoto.createCompanion(context, original, file) ?: return@execute
                                try {
                                    saveProcessedPhoto(result, "STEADY")?.let { uri -> mainExecutor.execute { onSaved(uri) } }
                                } finally {
                                    result.recycle()
                                }
                            } catch (_: Exception) {
                                // The primary camera JPEG is already published.
                            } catch (_: OutOfMemoryError) {
                                // Keep the primary JPEG when memory pressure changes mid-decode.
                            } finally {
                                finish()
                            }
                        }
                    } catch (_: java.util.concurrent.RejectedExecutionException) {
                        finish()
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    finish()
                }
            })
        } catch (_: Exception) {
            finish()
        }
    }

    fun enqueueAutomaticTone(original: Uri, onSaved: (Uri) -> Unit) {
        val power = context.getSystemService(android.os.PowerManager::class.java)
        if ((power?.currentThermalStatus ?: 0) >= android.os.PowerManager.THERMAL_STATUS_SEVERE ||
            !toneBusy.compareAndSet(false, true)
        ) return
        try {
            toneExecutor.execute {
                try {
                    val bitmap = AutomaticTone.createCompanion(context, original) ?: return@execute
                    try {
                        saveProcessedPhoto(bitmap, "TONE")?.let { saved ->
                            mainExecutor.execute { onSaved(saved) }
                        }
                    } finally {
                        bitmap.recycle()
                    }
                } catch (_: Exception) {
                    // The native original was already published successfully.
                } finally {
                    toneBusy.set(false)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            toneBusy.set(false)
        }
    }

    /** Capture one still as a rotated Bitmap (time-lapse frame source). */
    fun captureBitmap(onResult: (Bitmap?) -> Unit) {
        val capture = imageCapture ?: run { onResult(null); return }
        capture.takePicture(processingExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val bitmap = runCatching { image.use(::imageProxyToBitmap) }.getOrNull()
                mainExecutor.execute { onResult(bitmap) }
            }

            override fun onError(exception: ImageCaptureException) {
                mainExecutor.execute { onResult(null) }
            }
        })
    }

    private fun imageProxyToBitmap(image: ImageProxy): Bitmap {
        val bitmap = image.toBitmap()
        val crop = image.cropRect
        val safeCrop = crop.left >= 0 && crop.top >= 0 && crop.right <= bitmap.width &&
            crop.bottom <= bitmap.height && crop.width() > 0 && crop.height() > 0
        val rotation = image.imageInfo.rotationDegrees
        val matrix = if (rotation == 0) null else Matrix().apply { postRotate(rotation.toFloat()) }
        if (!safeCrop && matrix == null) return bitmap
        val converted = try {
            Bitmap.createBitmap(bitmap, if (safeCrop) crop.left else 0, if (safeCrop) crop.top else 0,
                if (safeCrop) crop.width() else bitmap.width, if (safeCrop) crop.height() else bitmap.height, matrix, true)
        } catch (error: Throwable) {
            bitmap.recycle()
            throw error
        }
        if (converted !== bitmap) bitmap.recycle()
        return converted
    }

    /** Apply a real colour grade (FILTER / STYLES) to the captured photo. */
    private fun applyGrade(src: Bitmap, matrix: FloatArray): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint().apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix(matrix))
        }
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    private fun cropBitmapToSquare(bmp: Bitmap): Bitmap {
        val side = min(bmp.width, bmp.height)
        return Bitmap.createBitmap(
            bmp, (bmp.width - side) / 2, (bmp.height - side) / 2, side, side
        )
    }

    private fun imageValues(raw: Boolean = false, prefix: String = "IMG") = ContentValues().apply {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        put(MediaStore.Images.Media.DISPLAY_NAME, "${prefix}_$timestamp." + if (raw) "dng" else "jpg")
        put(MediaStore.Images.Media.MIME_TYPE, if (raw) "image/x-adobe-dng" else "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Aperture Camera")
    }

    private fun saveProcessedPhoto(bitmap: Bitmap, prefix: String = "IMG"): Uri? =
        publishPhoto(imageValues(prefix = prefix)) { uri ->
            val output = context.contentResolver.openOutputStream(uri) ?: throw IOException("No image output stream")
            output.use {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it)) {
                    throw IOException("JPEG compression failed")
                }
            }
        }

    private fun publishPhoto(values: ContentValues, write: (Uri) -> Unit): Uri? {
        val resolver = context.contentResolver
        values.put(MediaStore.Images.Media.IS_PENDING, 1)
        val uri = runCatching { resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) }
            .getOrNull() ?: return null
        var committed = false
        return try {
            write(uri)
            val published = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            if (resolver.update(uri, published, null, null) != 1) {
                throw IOException("Could not publish the photo")
            }
            committed = true
            uri
        } catch (_: Exception) {
            null
        } finally {
            if (!committed) runCatching { resolver.delete(uri, null, null) }
        }
    }

    // ------------------------------------------------------------- video

    fun startRecording(withAudio: Boolean, onStart: () -> Unit = {}, onFinalize: (Uri?, Boolean) -> Unit) {
        if (recording != null) return
        val vc = videoCapture ?: run { onFinalize(null, false); return }
        val name = "VID_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()) + ".mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Aperture Camera")
        }
        val output = MediaStoreOutputOptions.Builder(
            context.contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(values).build()

        var pending = vc.output.prepareRecording(context, output)
        if (withAudio && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            pending = pending.withAudioEnabled()
        }
        recording = pending.start(mainExecutor) { event ->
            if (event is VideoRecordEvent.Start) onStart()
            if (event is VideoRecordEvent.Finalize) {
                val ok = !event.hasError()
                recording = null
                onFinalize(if (ok) event.outputResults.outputUri else null, ok)
            }
        }
    }

    fun stopRecording() {
        try {
            recording?.stop()
        } catch (e: Throwable) { /* already stopped */ }
    }
}
