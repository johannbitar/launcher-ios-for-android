package net.adnan120hz.camera26

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import java.util.Locale
import kotlin.math.ceil

/** Opt-in window timing, independent of preview and encoder timestamps. */
internal class CameraTiming(window: Window) : AutoCloseable {
    private val window = window
    private val worker = HandlerThread("Camera26-frame-timing").apply { start() }
    private val durations = LongArray(2048)
    private var samples = 0L
    private var missedDeadlines = 0L
    private var droppedReports = 0L
    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
        val duration = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        val deadline = if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.DEADLINE) else -1
        synchronized(durations) {
            if (duration > 0) {
                durations[(samples % durations.size).toInt()] = duration
                samples++
                if (deadline > 0 && duration > deadline) missedDeadlines++
            }
            droppedReports += dropped
        }
    }

    init {
        window.addOnFrameMetricsAvailableListener(listener, Handler(worker.looper))
    }

    fun report(): String {
        val (frames, missed, dropped) = synchronized(durations) {
            Triple(durations.copyOf(minOf(samples, durations.size.toLong()).toInt()), missedDeadlines, droppedReports)
        }
        if (frames.isEmpty()) return "No window frame timings collected."
        frames.sort()
        fun percentile(fraction: Double) = frames[ceil(frames.size * fraction).toInt() - 1] / 1e6
        return String.format(
            Locale.US, "Window frames (last %d): median %.2f ms, p95 %.2f ms. " +
                "Session: %d frame deadlines missed, %d metric callbacks dropped.",
            frames.size, percentile(0.50), percentile(0.95), missed, dropped
        )
    }

    override fun close() {
        window.removeOnFrameMetricsAvailableListener(listener)
        worker.quitSafely()
    }
}
