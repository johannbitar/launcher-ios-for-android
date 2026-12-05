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
import android.provider.MediaStore
import android.util.Range
import android.view.Surface
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.FocusMeteringAction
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
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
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

    /** Photo post-processing (portrait segmentation, grading) off the main thread. */
    private val processingExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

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
        processingExecutor.shutdown()
    }

    val recordingActive: Boolean get() = recording != null
    val videoReady: Boolean get() = videoCapture != null

    /** Release the camera completely (the EIS GL pipeline takes over). */
    fun unbindAll() {
        try {
            provider?.unbindAll()
        } catch (e: Throwable) { /* already unbound */ }
        camera = null
        zoomRequests.reset()
        imageCapture = null
        videoCapture = null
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
        } catch (e: Throwable) {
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
        raw: Boolean = false
    ): Boolean {
        val provider = provider ?: return false
        unbindAll()
        val base = baseSelector(front, sessionCameraId)
        val default = baseSelector(front, null)
        val includeVideo = mode == CamMode.VIDEO || (mode == CamMode.PHOTO && !maxPhotoDetail)
        val includePhoto = mode != CamMode.VIDEO

        fun attempt(
            selector: CameraSelector,
            extension: Int = ExtensionMode.NONE,
            photo: Boolean = includePhoto,
            video: Boolean = includeVideo,
            stabilize: Boolean = true,
            ultraHdr: Boolean = false
        ): Boolean = bindOnce(
            provider, owner, surfaceProvider, selector, extension,
            aspect, maxPhotoDetail, if (mode == CamMode.VIDEO) videoQuality else Quality.FHD,
            if (mode == CamMode.VIDEO) videoRange else DynamicRange.SDR,
            if (mode == CamMode.VIDEO) fps else 0, photo, video, stabilize, ultraHdr, raw
        )

        if (raw) return attempt(base, photo = true, video = false)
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
        val ultraHdrSupported = preferUltraHdr && Build.VERSION.SDK_INT >= 34 && runCatching {
            val info = base.filter(provider.availableCameraInfos).first()
            ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR in
                ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats
        }.getOrDefault(false)
        if (ultraHdrSupported && attempt(base, ultraHdr = true)) return true
        if (attempt(base)) return true
        if (includeVideo && attempt(base, stabilize = false)) return true
        if (sessionCameraId != null && attempt(default)) return true
        // Some devices cannot stream a still and a movie from the same
        // session. Keep the still camera or video viewfinder usable.
        return includeVideo && attempt(default, photo = includePhoto, video = false)
    }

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
        raw: Boolean
    ): Boolean {
        return try {
            val ratio = if (aspect == PhotoAspect.RATIO_16_9 || !withPhoto) {
                AspectRatio.RATIO_16_9
            } else {
                AspectRatio.RATIO_4_3
            }
            val aspectStrategy = AspectRatioStrategy(ratio, AspectRatioStrategy.FALLBACK_RULE_AUTO)
            val preview = Preview.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder().setAspectRatioStrategy(aspectStrategy).build()
                )
                .setTargetRotation(targetRotation)
                .build()
            preview.setSurfaceProvider(surfaceProvider)
            val useCases = mutableListOf<UseCase>(preview)

            val photo = if (withPhoto) {
                val resolutions = ResolutionSelector.Builder().setAspectRatioStrategy(aspectStrategy)
                if ((maxPhotoDetail || raw) && extension == ExtensionMode.NONE) {
                    resolutions.setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
                }
                ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setJpegQuality(100)
                    .apply {
                        if (raw) setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW)
                        else if (ultraHdr) setOutputFormat(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
                    }
                    .setIoExecutor(processingExecutor)
                    .setResolutionSelector(resolutions.build())
                    .setTargetRotation(targetRotation)
                    .build().also(useCases::add)
            } else null

            var stabilization = false
            val video = if (withVideo) {
                val info = selector.filter(provider.availableCameraInfos).first()
                val caps = Recorder.getVideoCapabilities(info)
                val selection = if (withPhoto) {
                    QualitySelector.from(quality, FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD))
                } else {
                    QualitySelector.from(quality)
                }
                val recorder = Recorder.Builder().setQualitySelector(selection).build()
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
            imageCapture = photo
            videoCapture = video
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
        val active = camera ?: return
        zoomRequests.offer(ratio)?.let { request -> submitZoom(active, request) }
    }

    private fun submitZoom(active: Camera, request: ZoomRequests.Request) {
        val done = Runnable {
            if (active === camera) {
                zoomRequests.complete(request)?.let { next -> submitZoom(active, next) }
            }
        }
        val result = runCatching { active.cameraControl.setZoomRatio(request.ratio) }.getOrNull()
        if (result != null) result.addListener(done, mainExecutor) else done.run()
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
            cam.cameraControl.startFocusAndMetering(builder.build())
        } catch (e: Throwable) { /* metering unsupported */ }
    }

    fun cancelFocus() {
        try {
            camera?.cameraControl?.cancelFocusAndMetering()
        } catch (e: Throwable) { /* ignore */ }
    }

    // ------------------------------------------------------------- capture

    fun takePhoto(
        squareCrop: Boolean,
        gradeMatrix: FloatArray? = null,
        portraitStrength: Float? = null,
        photoConfig: PhotoConfig? = null,
        onSaved: (Uri) -> Unit,
        onError: (String) -> Unit,
        onNotice: (String) -> Unit = {}
    ) {
        val capture = imageCapture ?: run { onError("Camera is getting ready"); return }
        val needsBitmap = squareCrop || gradeMatrix != null || portraitStrength != null ||
            (photoConfig != null && !photoConfig.isNeutral)
        if (!needsBitmap) {
            val output = ImageCapture.OutputFileOptions.Builder(
                context.contentResolver,
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                imageValues(capture.outputFormat == ImageCapture.OUTPUT_FORMAT_RAW)
            ).build()
            capture.takePicture(output, mainExecutor, object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    result.savedUri?.let(onSaved) ?: onError("Could not save the photo")
                }

                override fun onError(exception: ImageCaptureException) {
                    onError("Could not take the photo")
                }
            })
            return
        }

        capture.takePicture(processingExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val bitmap = runCatching { image.use(::imageProxyToBitmap) }.getOrNull()
                if (bitmap == null) {
                    mainExecutor.execute { onError("Could not process the photo") }
                    return
                }
                fun finish(subject: Bitmap, notice: String? = null) {
                    val savedUri = runCatching {
                        val graded = gradeMatrix?.let { applyGrade(subject, it) } ?: subject
                        val framed = if (squareCrop) cropBitmapToSquare(graded) else graded
                        val adjusted = if (photoConfig != null && !photoConfig.isNeutral) {
                            PhotoConfigProcessor.apply(framed, photoConfig)
                        } else framed
                        saveProcessedPhoto(adjusted)
                    }.getOrNull()
                    mainExecutor.execute {
                        if (savedUri == null) {
                            onError("Could not save the photo")
                        } else {
                            onSaved(savedUri)
                            notice?.let(onNotice)
                        }
                    }
                }
                if (portraitStrength == null) {
                    finish(bitmap)
                } else {
                    PortraitProcessor.process(bitmap, portraitStrength) { portrait ->
                        if (!processingExecutor.isShutdown) {
                            runCatching {
                                processingExecutor.execute {
                                    finish(
                                        portrait ?: bitmap,
                                        if (portrait == null) "Subject not detected. Saved without background blur." else null
                                    )
                                }
                            }
                        }
                    }
                }
            }

            override fun onError(exception: ImageCaptureException) {
                mainExecutor.execute { onError("Could not take the photo") }
            }
        })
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
        val rotation = image.imageInfo.rotationDegrees
        if (rotation == 0) return bitmap
        val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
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

    private fun imageValues(raw: Boolean = false) = ContentValues().apply {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        put(MediaStore.Images.Media.DISPLAY_NAME, "IMG_$timestamp." + if (raw) "dng" else "jpg")
        put(MediaStore.Images.Media.MIME_TYPE, if (raw) "image/x-adobe-dng" else "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Camera26")
    }

    private fun saveProcessedPhoto(bitmap: Bitmap): Uri? {
        val resolver = context.contentResolver
        val values = imageValues().apply { put(MediaStore.Images.Media.IS_PENDING, 1) }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("No image output stream")
            output.use {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it)) {
                    throw IOException("JPEG compression failed")
                }
            }
            val published = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            if (resolver.update(uri, published, null, null) != 1) {
                throw IOException("Could not publish the photo")
            }
            uri
        } catch (_: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            null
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
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Camera26")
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
