package net.adnan120hz.camera26

import android.media.MediaFormat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoEvidenceTest {
    private val target = RecordingTarget("4K HDR", "UHD_HLG", 30, true)
    private val hevc = VideoFileEvidence(2160, 3840, "video/hevc", MediaFormat.COLOR_TRANSFER_HLG, 29.97, 120)

    @Test fun checksVideoDimensionsAndPlaybackRateRegardlessOfOrientation() {
        assertTrue(target.describe(hevc).startsWith("File format checked"))
        assertTrue(target.describe(hevc.copy(sampledFps = 24.0)).contains("unexpected playback frame rate"))
        assertTrue(target.describe(hevc.copy(width = 1080)).contains("unexpected dimensions"))
    }

    @Test fun hlgRequiresTransferMetadataAndShortClipsAreNotVerified() {
        assertTrue(target.describe(hevc.copy(colorTransfer = null)).contains("HLG transfer metadata missing"))
        assertFalse(target.describe(hevc.copy(sampleCount = 3)).contains("File format checked"))
        assertTrue(target.describe(null).contains("could not be inspected"))
    }

    @Test fun advancedSizesRestoreCandidatesWithoutMovingSlowMotionIntoVideo() {
        val options = listOf(
            VideoResOption("4K", "UHD", listOf(24, 30)),
            VideoResOption("1080p", "FHD", listOf(24, 30)),
            VideoResOption("720p", "HD", listOf(24, 30)),
            VideoResOption("SD", "SD", listOf(24, 30)),
            VideoResOption("720p · 120", "HIGH_SPEED_1280x720_120", listOf(120))
        )
        assertTrue(standardVideoOptions(options, hdr = false, advancedSizes = false).map { it.qualityName } == listOf("UHD", "FHD"))
        assertTrue(standardVideoOptions(options, hdr = false, advancedSizes = true).map { it.qualityName } == listOf("UHD", "FHD", "HD", "SD"))
    }
}
