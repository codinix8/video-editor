package de.codinix.videoeditor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TempAudioTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun purgeRemovesOnlyTempAudio() {
        val gone = listOf("ovl_mix_1.wav", "ovl_pcm_1.raw", "pcm_a.mp4_9.raw", "pcm_a.mp4_9.meta", "review_ovl_3.wav", "silence_1_48000_2.wav")
        val kept = listOf("session.json", "tile_1.mp4", "overlay_video_1.mp4", "export_1.mp4")
        (gone + kept).forEach { File(tmp.root, it).writeText("x") }
        File(tmp.root, "segments").mkdirs()
        TempFiles.purgeAudio(tmp.root)
        gone.forEach { assertFalse(it, File(tmp.root, it).exists()) }
        (kept + "segments").forEach { assertTrue(it, File(tmp.root, it).exists()) }
    }

    @Test fun gapIsFilledUpToTheTimestamp() {
        // one second is missing: 3 s timestamp, 2 s written
        assertEquals(48_000L, OverlayAudioRenderer.gapFrames(3_000_000, 96_000, 48_000, 10_000_000))
        // late start of the audio track
        assertEquals(9_600L, OverlayAudioRenderer.gapFrames(200_000, 0, 48_000, 10_000_000))
    }

    @Test fun smallDeviationsAndBadTimestampsAreIgnored() {
        assertEquals(0L, OverlayAudioRenderer.gapFrames(0, 0, 48_000, 10_000_000))
        assertEquals(0L, OverlayAudioRenderer.gapFrames(50_000, 0, 48_000, 10_000_000))       // 50 ms
        assertEquals(0L, OverlayAudioRenderer.gapFrames(1_000_000, 50_000, 48_000, 10_000_000)) // audio is ahead
        assertEquals(0L, OverlayAudioRenderer.gapFrames(99_000_000, 0, 48_000, 10_000_000))   // past the end
    }
}
