package net.adnan120hz.camera26

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import java.util.Locale

/** Opt-in window timing, independent of preview and encoder timestamps. */
internal class CameraTiming(window: Window) : AutoCloseable {
    private val window = window
    private val worker = HandlerThread("Camera26-frame-timing").apply { start() }
    private val durations = LongArray(2048)
    private var samples = 0L
    private var missedDeadlines = 0L
    private var droppedReports = 0L
    private var deadlineSamples = 0L
    private var label = "General use"
    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
        val duration = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        val deadline = if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.DEADLINE) else -1
        synchronized(durations) {
            if (duration > 0) {
                durations[(samples % durations.size).toInt()] = duration
                samples++
                if (deadline > 0) {
                    deadlineSamples++
                    if (duration > deadline) missedDeadlines++
                }
            }
            droppedReports += dropped
        }
    }

    init {
        window.addOnFrameMetricsAvailableListener(listener, Handler(worker.looper))
    }

    fun startSample(name: String) {
        synchronized(durations) {
            label = name
            samples = 0L
            missedDeadlines = 0L
            droppedReports = 0L
            deadlineSamples = 0L
        }
    }

    fun report(): String = synchronized(durations) {
        val frames = durations.copyOf(minOf(samples, durations.size.toLong()).toInt())
        buildString {
            appendLine("Window frame timing · $label")
            appendTiming("Total render duration", frames.toList())
            val missed = if (deadlineSamples == 0L) "unavailable"
                else String.format(Locale.US, "%.1f%%", 100.0 * missedDeadlines / deadlineSamples)
            append("  Missed deadlines: $missedDeadlines / $deadlineSamples ($missed) · callbacks dropped: $droppedReports")
        }
    }

    override fun close() {
        window.removeOnFrameMetricsAvailableListener(listener)
        worker.quitSafely()
    }
}
