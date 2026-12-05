package net.adnan120hz.camera26

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import androidx.core.content.ContextCompat
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/** Camera2 feeds the hardware encoder directly for native 8K and constrained high-speed profiles. */
internal class NativeVideoRecorder(
    context: Context,
    val profile: NativeVideoProfile,
    val texture: SurfaceTexture,
    private val onReady: (Boolean) -> Unit,
    private val onStarted: () -> Unit,
    private val onFinished: (Uri?) -> Unit,
    private val onUnavailable: (String) -> Unit
) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val main = ContextCompat.getMainExecutor(app)
    private val manager = checkNotNull(app.getSystemService(CameraManager::class.java))
    private val chars = manager.getCameraCharacteristics(profile.cameraId)
    private val worker = HandlerThread("Camera26-native-video").apply { start() }
    private val handler = Handler(worker.looper)
    private val viewfinder = Surface(texture)
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var request: CaptureRequest.Builder? = null
    private var recording: RecordingFile? = null
    private var opening = false
    private var previewOpened = false
    private var unavailableReported = false
    private var closing = false
    private var onClosed: (() -> Unit)? = null
    private var sessionVersion = 0
    private var zoom = 1f
    private val pendingZoom = AtomicReference(1f)
    private val zoomScheduled = AtomicBoolean(false)
    private var torch = false
    private var exposure = 0

    private class RecordingFile(
        val recorder: MediaRecorder,
        val uri: Uri,
        val descriptor: ParcelFileDescriptor
    ) {
        var started = false
    }

    private val availability = object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(cameraId: String) {
            if (cameraId != profile.cameraId || opening || closing || device != null) return
            manager.unregisterAvailabilityCallback(this)
            openCamera()
        }
    }

    fun open() {
        handler.post {
            if (closing) return@post
            manager.registerAvailabilityCallback(availability, handler)
            handler.postDelayed({
                if (!closing && !previewOpened) reportUnavailable()
            }, 4_000L)
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCamera() {
        opening = true
        try {
            manager.openCamera(profile.cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    opening = false
                    device = camera
                    if (closing) camera.close() else configure(null)
                }

                override fun onDisconnected(camera: CameraDevice) = fail(camera)
                override fun onError(camera: CameraDevice, error: Int) = fail(camera)

                private fun fail(camera: CameraDevice) {
                    opening = false
                    device = camera
                    camera.close()
                    if (!closing) reportUnavailable()
                }

                override fun onClosed(camera: CameraDevice) {
                    if (device === camera) device = null
                    if (closing) finishClose()
                }
            }, handler)
        } catch (error: Exception) {
            opening = false
            reportUnavailable(error)
        }
    }

    fun startRecording(audio: Boolean, rotationDegrees: Int) {
        handler.post {
            if (closing || recording != null) return@post
            if (device == null || session == null) {
                main.execute { onFinished(null) }
                return@post
            }
            main.execute { onReady(false) }
            try {
                val file = prepareRecording(audio, rotationDegrees)
                recording = file
                configure(file)
            } catch (error: Exception) {
                Log.w(TAG, "Could not prepare native recording", error)
                main.execute { onFinished(null); onReady(true) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun prepareRecording(audio: Boolean, rotationDegrees: Int): RecordingFile {
        val slowMotion = profile.highSpeedPreviewRate != null
        val withAudio = audio && !slowMotion
        val prefix = if (slowMotion) "SLOW_" else "VID_"
        val name = prefix + SimpleDateFormat("yyyyMMdd_HHmmss_SSS'.mp4'", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Aperture Camera")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Could not create video file")
        var descriptor: ParcelFileDescriptor? = null
        var recorder: MediaRecorder? = null
        try {
            val output = resolver.openFileDescriptor(uri, "w") ?: throw IOException("No video file descriptor")
            descriptor = output
            val media = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(app) else MediaRecorder()
            recorder = media
            media.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            if (withAudio) media.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
            media.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            media.setVideoEncoder(profile.encoder)
            media.setVideoSize(profile.size.width, profile.size.height)
            if (slowMotion) media.setCaptureRate(profile.fps.toDouble())
            media.setVideoFrameRate(if (slowMotion) 30 else profile.fps)
            media.setVideoEncodingBitRate(profile.bitrate)
            if (withAudio) {
                media.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                media.setAudioEncodingBitRate(160_000)
                media.setAudioSamplingRate(48_000)
            }
            media.setOrientationHint((profile.sensorOrientation - rotationDegrees + 360) % 360)
            media.setOutputFile(output.fileDescriptor)
            media.setOnErrorListener { _, _, _ ->
                handler.post {
                    if (!closing && recording?.recorder === media) recordingFailed()
                }
            }
            media.prepare()
            return RecordingFile(media, uri, output)
        } catch (error: Exception) {
            runCatching { recorder?.release() }
            runCatching { descriptor?.close() }
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
    }

    private fun configure(file: RecordingFile?) {
        val device = device ?: return
        val version = ++sessionVersion
        closeCaptureSession()
        try {
            val surfaces = listOfNotNull(viewfinder, file?.recorder?.surface)
            val template = if (file == null) CameraDevice.TEMPLATE_PREVIEW else CameraDevice.TEMPLATE_RECORD
            val builder = device.createCaptureRequest(template)
            surfaces.forEach(builder::addTarget)
            val callback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(capture: CameraCaptureSession) {
                    if (closing || version != sessionVersion) {
                        capture.close()
                        return
                    }
                    session = capture
                    request = builder
                    try {
                        if (chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                                ?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) == true
                        ) {
                            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                        }
                        val rate = if (file == null) profile.highSpeedPreviewRate else profile.aeRange
                        rate?.let { builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
                        if (profile.opticalStabilization) {
                            builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
                        }
                        submitPreview()
                        if (file == null) {
                            previewOpened = true
                            main.execute { onReady(true) }
                        } else {
                            file.recorder.start()
                            file.started = true
                            main.execute { onStarted() }
                        }
                    } catch (error: Exception) {
                        failConfiguration(error)
                    }
                }

                override fun onConfigureFailed(capture: CameraCaptureSession) {
                    capture.close()
                    if (!closing && version == sessionVersion) failConfiguration(null)
                }
            }
            val outputs = surfaces.map { surface ->
                OutputConfiguration(surface).also {
                    if (Build.VERSION.SDK_INT >= 31 && profile.maximumSensorResolution) {
                        it.addSensorPixelModeUsed(CaptureRequest.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 31 && profile.maximumSensorResolution) {
                builder.set(CaptureRequest.SENSOR_PIXEL_MODE, CaptureRequest.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
            }
            val type = if (profile.highSpeedPreviewRate == null) SessionConfiguration.SESSION_REGULAR
                else SessionConfiguration.SESSION_HIGH_SPEED
            val config = SessionConfiguration(type, outputs, { handler.post(it) }, callback)
            if (type == SessionConfiguration.SESSION_REGULAR && Build.VERSION.SDK_INT >= 35 &&
                (chars.get(CameraCharacteristics.INFO_SESSION_CONFIGURATION_QUERY_VERSION) ?: 0) >= 35
            ) {
                config.sessionParameters = builder.build()
                val supported = runCatching { device.isSessionConfigurationSupported(config) }.getOrNull()
                if (supported == false) {
                    val target = if (file == null) "preview" else "preview and ${profile.size} recorder"
                    failConfiguration(IllegalStateException("Camera2 rejected the $target stream combination."))
                    return
                }
            }
            device.createCaptureSession(config)
        } catch (error: Exception) {
            failConfiguration(error)
        }
    }

    private fun failConfiguration(error: Exception?) {
        closeCaptureSession()
        finishRecording(keep = false)
        reportUnavailable(error)
    }

    private fun recordingFailed() {
        closeCaptureSession()
        finishRecording(keep = false)
        configure(null)
    }

    fun stopRecording() {
        handler.post {
            if (closing || recording == null) return@post
            ++sessionVersion
            closeCaptureSession()
            finishRecording(keep = true)
            configure(null)
        }
    }

    private fun finishRecording(keep: Boolean) {
        val file = recording ?: return
        recording = null
        val saved = keep && file.started && runCatching { file.recorder.stop() }.isSuccess
        runCatching { file.recorder.release() }
        runCatching { file.descriptor.close() }
        val published = saved && hasFullResolution(file.uri) && runCatching {
            val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            resolver.update(file.uri, values, null, null) == 1
        }.getOrDefault(false)
        if (!published) runCatching { resolver.delete(file.uri, null, null) }
        main.execute { onFinished(file.uri.takeIf { published }) }
    }

    private fun hasFullResolution(uri: Uri): Boolean = runCatching {
        resolver.openFileDescriptor(uri, "r")?.use { file ->
            val metadata = MediaMetadataRetriever()
            try {
                metadata.setDataSource(file.fileDescriptor)
                val width = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                val height = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                val duration = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                width == profile.size.width && height == profile.size.height && duration != null && duration > 0
            } finally {
                metadata.release()
            }
        } == true
    }.getOrDefault(false)

    fun setZoom(ratio: Float) {
        pendingZoom.set(ratio.coerceIn(1f, profile.maxZoom.coerceAtLeast(1f)))
        if (zoomScheduled.compareAndSet(false, true)) {
            handler.post {
                zoomScheduled.set(false)
                val latest = pendingZoom.get()
                if (!closing && latest != zoom) {
                    zoom = latest
                    runCatching { submitPreview() }
                }
            }
        }
    }
    fun setTorch(on: Boolean) = updateRequest { torch = profile.torch && on }
    fun setExposure(index: Int) = updateRequest { exposure = index }

    fun focus(x: Float, y: Float, lock: Boolean) {
        handler.post {
            val active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return@post
            val builder = request ?: return@post
            val capture = session ?: return@post
            if (capture is CameraConstrainedHighSpeedCaptureSession) return@post
            val crop = if (usesZoomRatio()) active else crop(active)
            val halfSide = (minOf(crop.width(), crop.height()) / 12).coerceAtLeast(1)
            val cx = crop.left + (crop.width() * x.coerceIn(0f, 1f)).roundToInt()
            val cy = crop.top + (crop.height() * y.coerceIn(0f, 1f)).roundToInt()
            val rect = Rect(cx - halfSide, cy - halfSide, cx + halfSide, cy + halfSide)
            if (!rect.intersect(crop)) return@post
            val region = arrayOf(MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX))
            runCatching {
                if ((chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0) > 0) {
                    builder.set(CaptureRequest.CONTROL_AF_REGIONS, region)
                    builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                }
                if ((chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0) > 0) {
                    builder.set(CaptureRequest.CONTROL_AE_REGIONS, region)
                }
                if (chars.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true) {
                    builder.set(CaptureRequest.CONTROL_AE_LOCK, lock)
                }
                capture.capture(builder.build(), null, handler)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
                submitPreview()
            }
        }
    }

    private fun updateRequest(change: () -> Unit) {
        handler.post {
            if (!closing) {
                change()
                runCatching { submitPreview() }
            }
        }
    }

    private fun submitPreview() {
        val builder = request ?: return
        val capture = session ?: return
        if (usesZoomRatio()) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
        } else {
            chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let {
                builder.set(CaptureRequest.SCALER_CROP_REGION, crop(it))
            }
        }
        if (profile.torch) {
            builder.set(CaptureRequest.FLASH_MODE, if (torch) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
        }
        chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)?.let {
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, exposure.coerceIn(it.lower, it.upper))
        }
        val request = builder.build()
        if (capture is CameraConstrainedHighSpeedCaptureSession) {
            capture.setRepeatingBurst(capture.createHighSpeedRequestList(request), null, handler)
        } else {
            capture.setRepeatingRequest(request, null, handler)
        }
    }

    private fun usesZoomRatio(): Boolean =
        Build.VERSION.SDK_INT >= 30 && chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) != null

    private fun crop(active: Rect): Rect {
        val dx = ((active.width() - active.width() / zoom) / 2).roundToInt()
        val dy = ((active.height() - active.height() / zoom) / 2).roundToInt()
        return Rect(active.left + dx, active.top + dy, active.right - dx, active.bottom - dy)
    }

    private fun closeCaptureSession() {
        request = null
        session?.close()
        session = null
    }

    private fun reportUnavailable(error: Exception? = null) {
        if (closing || unavailableReported) return
        unavailableReported = true
        if (error != null) Log.w(TAG, "Native video unavailable", error)
        val message = error?.message ?: "Camera2 could not open or configure the selected recording session."
        main.execute { onUnavailable(message) }
    }

    fun close(callback: () -> Unit = {}) {
        handler.post {
            if (closing) return@post
            closing = true
            onClosed = callback
            manager.unregisterAvailabilityCallback(availability)
            closeCaptureSession()
            finishRecording(keep = true)
            val camera = device
            if (camera != null) camera.close()
            else if (!opening) finishClose()
        }
    }

    private fun finishClose() {
        viewfinder.release()
        onClosed?.let { callback -> main.execute { callback() } }
        onClosed = null
        worker.quitSafely()
    }

    private companion object {
        const val TAG = "Camera26-native-video"
    }
}
