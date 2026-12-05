package net.adnan120hz.camera26

import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.os.SystemClock
import java.util.Locale

/** Diagnostic timestamps from Camera2 metadata. Sensor intervals are separate from display frame times. */
internal class CameraFrames {
    @Volatile var enabled = false
    private var liveSession = 0
    private var firstSessionFrameMs: Long? = null
    private var firstCameraFrameMs: Long? = null
    private var lastSensor = 0L
    private var lastMember: String? = null
    private var lastIso: Int? = null
    private var lastExposure: Long? = null
    private var transitions = 0
    private val sensorIntervals = ArrayDeque<Long>(240)
    private val switchIntervals = ArrayDeque<String>(32)
    private val focusTimes = ArrayDeque<Long>(16)

    @Synchronized
    fun newSession(cameraScreenStarted: Long): CameraCaptureSession.CaptureCallback {
        val generation = ++liveSession
        val start = SystemClock.elapsedRealtimeNanos()
        firstSessionFrameMs = null
        lastSensor = 0L
        lastMember = null
        return object : CameraCaptureSession.CaptureCallback() {
            private var first = true

            override fun onCaptureCompleted(
                session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult
            ) {
                if (!first && !enabled) return
                val intent = result.get(CaptureResult.CONTROL_CAPTURE_INTENT)
                if (intent != null && intent != CaptureRequest.CONTROL_CAPTURE_INTENT_PREVIEW &&
                    intent != CaptureRequest.CONTROL_CAPTURE_INTENT_VIDEO_RECORD
                ) return
                val sensor = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
                val member = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
                val zoom = if (Build.VERSION.SDK_INT >= 30) result.get(CaptureResult.CONTROL_ZOOM_RATIO) else null
                synchronized(this@CameraFrames) {
                    if (generation != liveSession) return
                    if (first) {
                        first = false
                        val arrived = SystemClock.elapsedRealtimeNanos()
                        firstSessionFrameMs = (arrived - start) / 1_000_000
                        if (firstCameraFrameMs == null) firstCameraFrameMs = (arrived - cameraScreenStarted) / 1_000_000
                    }
                    if (!enabled) return
                    val previousMember = lastMember
                    if (sensor > lastSensor && lastSensor > 0) {
                        val gap = sensor - lastSensor
                        if (sensorIntervals.size == 240) sensorIntervals.removeFirst()
                        sensorIntervals.addLast(gap)
                        if (previousMember != null && member != null && member != previousMember) {
                            transitions++
                            if (switchIntervals.size == 32) switchIntervals.removeFirst()
                            switchIntervals.addLast(String.format(Locale.US, "%s → %s at %.2f×, sensor gap %.1f ms",
                                previousMember, member, zoom ?: 1f, gap / 1e6))
                        }
                    }
                    lastSensor = sensor
                    lastMember = member
                    lastIso = result.get(CaptureResult.SENSOR_SENSITIVITY)
                    lastExposure = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                }
            }
        }
    }

    @Synchronized
    fun endSession() {
        liveSession++
    }

    @Synchronized
    fun clear() {
        transitions = 0
        sensorIntervals.clear()
        switchIntervals.clear()
        focusTimes.clear()
        lastSensor = 0L
        lastMember = null
    }

    @Synchronized
    fun focusCompleted(start: Long) {
        if (focusTimes.size == 16) focusTimes.removeFirst()
        focusTimes.addLast(SystemClock.elapsedRealtimeNanos() - start)
    }

    @Synchronized
    fun report(): String = buildString {
        appendLine("Camera2 preview-result diagnostics")
        firstCameraFrameMs?.let { appendLine("  Camera screen to first completed preview result: $it ms") }
        firstSessionFrameMs?.let { appendLine("  Last bind to first completed preview result: $it ms") }
        appendTiming("Camera sensor intervals", sensorIntervals.toList())
        appendTiming("Tap-to-focus request to successful callback", focusTimes.toList())
        appendLine("  Physical lens changes observed: $transitions")
        appendLine("  Active physical ID: ${lastMember ?: "not reported in this sample"}")
        if (lastExposure != null && lastIso != null) {
            appendLine(String.format(Locale.US, "  Latest ISO %d · exposure %.2f ms", lastIso, checkNotNull(lastExposure) / 1e6))
        }
        switchIntervals.forEach { appendLine("  $it") }
    }.trimEnd()
}
