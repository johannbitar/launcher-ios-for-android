package net.adnan120hz.camera26

import android.os.SystemClock
import java.util.Locale
import kotlin.math.ceil

internal class PhotoTiming {
    class Shot(var path: String, val shutterDown: Long = 0L, val touchReleased: Long = 0L) {
        val requested = SystemClock.elapsedRealtimeNanos()
        var feedback = 0L
        @Volatile var submitted = 0L
        @Volatile var published = 0L
        @Volatile var started = 0L
        @Volatile var imageReady = 0L
        @Volatile var processStarted = 0L
        @Volatile var processed = 0L
        var thumbnail = 0L
    }

    private data class Sample(val shot: Shot, val published: Long)
    private val recent = ArrayDeque<Sample>(32)
    private var failures = 0
    private var rejected = 0

    fun saved(shot: Shot) {
        if (recent.size == 32) recent.removeFirst()
        recent.addLast(Sample(shot, shot.published.takeIf { it > 0 } ?: SystemClock.elapsedRealtimeNanos()))
    }

    fun clear() {
        recent.clear()
        failures = 0
        rejected = 0
    }

    fun failed() { failures++ }
    fun rejected() { rejected++ }

    fun report(): String = buildString {
        appendLine("Photo timings · last ${recent.size} saved photos")
        appendLine("  Failed: $failures · skipped because capture queue was full: $rejected")
        if (recent.isEmpty()) appendLine("  No saved photo timing samples.")
        for ((path, samples) in recent.groupBy { it.shot.path }) {
            appendLine("  $path · ${samples.size} samples")
            fun interval(from: Long, to: Long) = if (from > 0L && to >= from) to - from else null
            appendTiming("Touch-down to capture request (includes time holding the shutter)", samples.mapNotNull { interval(it.shot.shutterDown, it.shot.requested) })
            appendTiming("Touch-release handler to CameraX submission", samples.mapNotNull { interval(it.shot.touchReleased, it.shot.submitted) })
            appendTiming("Queue entry to CameraX submission", samples.mapNotNull { interval(it.shot.requested, it.shot.submitted) })
            appendTiming("Request to shutter feedback frame callback", samples.mapNotNull { interval(it.shot.requested, it.shot.feedback) })
            appendTiming("Request to CameraX capture-start callback", samples.mapNotNull { interval(it.shot.requested, it.shot.started) })
            appendTiming("Request to source image available", samples.mapNotNull { interval(it.shot.requested, it.shot.imageReady) })
            appendTiming("Source image to software worker start", samples.mapNotNull { interval(it.shot.imageReady, it.shot.processStarted) })
            appendTiming("Software worker start to processing complete", samples.mapNotNull { interval(it.shot.processStarted, it.shot.processed) })
            appendTiming("Source image to software processing complete", samples.mapNotNull { interval(it.shot.imageReady, it.shot.processed) })
            appendTiming("Software processing to published image", samples.mapNotNull { interval(it.shot.processed, it.published) })
            appendTiming("Request to published image", samples.map { it.published - it.shot.requested })
            appendTiming("Published image to thumbnail available", samples.mapNotNull { interval(it.published, it.shot.thumbnail) })
        }
    }.trimEnd()
}

internal class ZoomTiming {
    var enabled = false
        set(value) {
            if (value && !field) clear()
            field = value
        }
    private val recent = ArrayDeque<Long>(240)
    private val outcomes = IntArray(ZoomOutcome.entries.size)

    fun clear() {
        recent.clear()
        outcomes.fill(0)
    }

    fun complete(issued: Long, outcome: ZoomOutcome) {
        if (!enabled) return
        outcomes[outcome.ordinal]++
        if (outcome != ZoomOutcome.APPLIED) return
        if (recent.size == 240) recent.removeFirst()
        recent.addLast(SystemClock.elapsedRealtimeNanos() - issued)
    }

    fun report(): String? = if (!enabled) null else buildString {
        fun count(outcome: ZoomOutcome) = outcomes[outcome.ordinal]
        appendLine("CameraX zoom acknowledgements · ${count(ZoomOutcome.APPLIED)} applied")
        appendLine("  Superseded: ${count(ZoomOutcome.SUPERSEDED)} · Session changed: ${count(ZoomOutcome.SESSION_CHANGED)}")
        appendLine("  Cancelled without a replacement: ${count(ZoomOutcome.CANCELLED)} · Failed: ${count(ZoomOutcome.FAILED)}")
        appendTiming("Submit to CameraX acknowledgement", recent.toList())
    }.trimEnd()
}

internal fun StringBuilder.appendTiming(label: String, values: List<Long>) {
    if (values.isEmpty()) return
    val sorted = values.sorted()
    fun percentile(fraction: Double) = sorted[ceil(sorted.size * fraction).toInt() - 1] / 1e6
    appendLine(String.format(Locale.US, "    %s: n=%d · p50 %.1f ms · p95 %.1f ms · max %.1f ms",
        label, sorted.size, percentile(0.5), percentile(0.95), sorted.last() / 1e6))
}
