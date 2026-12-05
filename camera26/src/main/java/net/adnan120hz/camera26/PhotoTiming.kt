package net.adnan120hz.camera26

import android.os.SystemClock
import java.util.Locale
import kotlin.math.ceil

internal class PhotoTiming {
    class Shot(var path: String) {
        val requested = SystemClock.elapsedRealtimeNanos()
        var feedback = 0L
        @Volatile var started = 0L
        @Volatile var imageReady = 0L
    }

    private data class Sample(
        val path: String,
        val feedback: Long?,
        val requestToStart: Long?,
        val requestToImage: Long?,
        val save: Long
    )
    private val recent = ArrayDeque<Sample>(32)
    private var failures = 0
    private var rejected = 0

    fun saved(shot: Shot) {
        if (recent.size == 32) recent.removeFirst()
        recent.addLast(Sample(
            shot.path,
            shot.feedback.takeIf { it > 0 }?.minus(shot.requested),
            shot.started.takeIf { it > 0 }?.minus(shot.requested),
            shot.imageReady.takeIf { it > 0 }?.minus(shot.requested),
            SystemClock.elapsedRealtimeNanos() - shot.requested
        ))
    }

    fun failed() { failures++ }
    fun rejected() { rejected++ }

    fun report(): String = buildString {
        appendLine("Photo timings · last ${recent.size} saved photos")
        appendLine("  Failed: $failures · skipped because capture queue was full: $rejected")
        if (recent.isEmpty()) appendLine("  No saved photo timing samples.")
        for ((path, samples) in recent.groupBy { it.path }) {
            appendLine("  $path · ${samples.size} samples")
            appendTiming("Request to shutter feedback frame callback", samples.mapNotNull { it.feedback })
            appendTiming("Request to CameraX capture-start callback", samples.mapNotNull { it.requestToStart })
            appendTiming("Request to source image available", samples.mapNotNull { it.requestToImage })
            appendTiming("Request to published image", samples.map { it.save })
        }
    }.trimEnd()
}

internal class ZoomTiming {
    var enabled = false
        set(value) {
            if (value && !field) {
                recent.clear()
                failures = 0
            }
            field = value
        }
    private val recent = ArrayDeque<Long>(120)
    private var failures = 0

    fun complete(issued: Long, applied: Boolean) {
        if (!enabled) return
        if (!applied) {
            failures++
            return
        }
        if (recent.size == 120) recent.removeFirst()
        recent.addLast(SystemClock.elapsedRealtimeNanos() - issued)
    }

    fun report(): String? = if (!enabled) null else buildString {
        appendLine("CameraX zoom · ${recent.size} recent applied requests · $failures failed")
        appendTiming("Camera request to applied callback", recent.toList())
    }.trimEnd()
}

private fun StringBuilder.appendTiming(label: String, values: List<Long>) {
    if (values.isEmpty()) return
    val sorted = values.sorted()
    fun percentile(fraction: Double) = sorted[ceil(sorted.size * fraction).toInt() - 1] / 1e6
    appendLine(String.format(Locale.US, "    %s: p50 %.1f ms · p95 %.1f ms", label, percentile(0.5), percentile(0.95)))
}
