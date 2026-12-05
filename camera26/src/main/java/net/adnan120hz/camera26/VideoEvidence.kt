package net.adnan120hz.camera26

import android.content.Context
import android.media.MediaFormat
import android.net.Uri
import java.util.Locale
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

internal data class VideoFileEvidence(
    val width: Int,
    val height: Int,
    val mime: String,
    val colorTransfer: Int?,
    val sampledFps: Double?,
    val sampleCount: Int
) {
    val longEdge get() = maxOf(width, height)
    val shortEdge get() = minOf(width, height)
}

internal data class RecordingTarget(
    val title: String,
    val quality: String?,
    val playbackFps: Int?,
    val hlg: Boolean,
    val width: Int? = null,
    val height: Int? = null
) {
    fun describe(file: VideoFileEvidence?): String {
        if (file == null) return "Saved file could not be inspected"
        val dimensionsMatch = if (width != null && height != null) {
            file.longEdge == maxOf(width, height) && file.shortEdge == minOf(width, height)
        } else {
            when (quality?.substringBefore('_')) {
                "UHD" -> file.longEdge == 3840 && file.shortEdge == 2160
                "FHD" -> file.longEdge == 1920 && file.shortEdge == 1080
                "HD" -> file.longEdge == 1280 && file.shortEdge == 720
                "SD" -> file.longEdge in 640..960 && file.shortEdge in 360..576
                else -> true
            }
        }
        val measuredFps = file.sampledFps
        val enoughFrames = file.sampleCount >= 12 && measuredFps != null
        val frameRateMatches = playbackFps == null || !enoughFrames ||
            abs(checkNotNull(measuredFps) - playbackFps) <= playbackFps * 0.06
        val flags = listOfNotNull(
            "unexpected dimensions".takeUnless { dimensionsMatch },
            "unexpected playback frame rate".takeUnless { frameRateMatches },
            "HLG transfer metadata missing".takeIf { hlg && file.colorTransfer != MediaFormat.COLOR_TRANSFER_HLG }
        )
        val verdict = when {
            flags.isNotEmpty() -> flags.joinToString(prefix = "Mismatch (", postfix = ")")
            !enoughFrames -> "File read, too few frames for verification"
            quality == null && width == null -> "File sampled, automatic format"
            else -> "File format checked"
        }
        val rate = measuredFps?.let { String.format(Locale.US, " · %.2f playback fps (%d frames)", it, file.sampleCount) }.orEmpty()
        val transfer = file.colorTransfer?.let { " · transfer $it" }.orEmpty()
        return "$verdict · ${file.longEdge}×${file.shortEdge} · ${file.mime}$rate$transfer"
    }
}

internal class VideoEvidenceLog(context: Context) {
    private val preferences = context.getSharedPreferences("aperture_video_evidence", Context.MODE_PRIVATE)
    private val entries = LinkedHashMap<String, JSONObject>()

    init {
        val stored = runCatching { JSONArray(preferences.getString("entries", "[]")) }.getOrNull()
        if (stored != null) for (index in 0 until stored.length()) {
            val entry = stored.optJSONObject(index) ?: continue
            val key = entry.optString("target")
            if (key.isNotEmpty()) entries[key] = entry
        }
    }

    @Synchronized
    fun opened(target: RecordingTarget) {
        val entry = entries.remove(target.title) ?: JSONObject().put("target", target.title)
        entry.put("starts", entry.optInt("starts") + 1)
        entries[target.title] = entry
        if (entries.size > 30) entries.remove(entries.keys.first())
        save()
    }

    fun checkFile(context: Context, target: RecordingTarget, uri: Uri) {
        var file: VideoFileEvidence? = null
        inspectClip(context, uri) { file = it }
        synchronized(this) {
            val entry = entries[target.title] ?: return
            entry.put("file", target.describe(file))
            save()
        }
    }

    @Synchronized
    fun report(): String = buildString {
        appendLine("Recording evidence on this installation")
        if (entries.isEmpty()) appendLine("  No recording starts observed.")
        for ((name, entry) in entries) {
            appendLine("  $name · recorder starts ${entry.optInt("starts")} · ${entry.optString("file", "no checked file")}")
        }
        append("  Playback samples check the saved format. High-speed sensor cadence, HDR appearance and long-run stability require separate tests.")
    }

    private fun save() {
        val serialized = JSONArray()
        entries.values.forEach { serialized.put(it) }
        preferences.edit().putString("entries", serialized.toString()).apply()
    }
}
