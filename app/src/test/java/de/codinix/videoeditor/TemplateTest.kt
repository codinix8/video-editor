package de.codinix.videoeditor

import de.codinix.videoeditor.overlay.VideoOverlay.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Placement of prerecorded sequences and what happens to the sound tracks around them (1.4.0). */
class TemplateTest {
    private val last = TemplateStore.POS_LAST

    @Test fun templatesTakeTheirPositionInTheFinishedVideo() {
        assertEquals(listOf("1", "F", "2", "K", "3"), TemplateStore.arrange(listOf("1", "2", "3"), listOf("K" to 4, "F" to 2)))
        assertEquals(listOf("1", "F", "2", "3", "T"), TemplateStore.arrange(listOf("1", "2", "3"), listOf("T" to last, "F" to 2)))
    }

    @Test fun tooFewSegments_templateGoesToTheEnd() {
        assertEquals(listOf("1", "2", "K"), TemplateStore.arrange(listOf("1", "2"), listOf("K" to 4)))
        assertEquals(listOf("1", "F", "K", "T"), TemplateStore.arrange(listOf("1"), listOf("T" to last, "K" to 4, "F" to 2)))
    }

    @Test fun introComesFirstAndIsNotCounted() {
        val first = TemplateStore.POS_FIRST
        assertEquals(listOf("I", "1", "F", "2", "O"), TemplateStore.arrange(listOf("1", "2"), listOf("O" to last, "F" to 2, "I" to first)))
        assertEquals(listOf("I", "1"), TemplateStore.arrange(listOf("1"), listOf("I" to first)))
    }

    @Test fun introMovesOverlaySoundButMusicStartsWithIt() {
        assertEquals(listOf(Event(3000, 1f, true)), TimelineRemap.insertGap(listOf(Event(0, 1f, true)), 0, 3000, continuous = false))
        val m = MusicLoop("a", "A", File("x"), 30_000, 0).apply { insertGap(0, 3000) }
        assertEquals(0L, m.startOffsetMs)
    }

    @Test fun everyLanguageHasOneLabelPerPosition() {
        val res = listOf("src/main/res", "app/src/main/res").map(::File).first { File(it, "values/strings.xml").isFile }
        for (d in listOf("values", "values-de", "values-tr", "values-es", "values-fr", "values-fa", "values-ar")) {
            val block = File(res, "$d/strings.xml").readText().substringAfter("name=\"template_positions\"").substringBefore("</string-array>")
            assertEquals(d, TemplateStore.POSITIONS.size, block.split("<item>").size - 1)
        }
    }

    @Test fun samePosition_keepsSlotOrder() {
        assertEquals(listOf("1", "A", "B", "2"), TemplateStore.arrange(listOf("1", "2"), listOf("A" to 2, "B" to 2)))
    }

    @Test fun overlaySoundPausesInTheTemplateAndContinuesWhereItWas() {
        val before = listOf(Event(1000, 0.8f, true))
        val ev = TimelineRemap.insertGap(before, 5000, 2000, continuous = false)
        assertEquals(listOf(Event(1000, 0.8f, true), Event(5000, 0.8f, false), Event(7000, 0.8f, true)), ev)
        for (t in listOf(5000L, 6000L, 9000L)) // recorded time t is now t+2000 and must have the same source position
            assertEquals(TimelineRemap.sourcePosAt(before, 60_000, t), TimelineRemap.sourcePosAt(ev, 60_000, t + 2000))
    }

    @Test fun laterEventsMoveWithTheRecording_pausedStaysPaused() {
        assertEquals(listOf(Event(0, 1f, true), Event(3000, 1f, false), Event(8000, 1f, true)),
            TimelineRemap.insertGap(listOf(Event(0, 1f, true), Event(3000, 1f, false), Event(6000, 1f, true)), 5000, 2000, continuous = false))
        assertEquals(listOf(Event(8000, 1f, true)), TimelineRemap.insertGap(listOf(Event(6000, 1f, true)), 5000, 2000, continuous = false))
    }

    @Test fun musicPlaysThrough() {
        val ev = listOf(Event(0, 0.2f, true), Event(6000, 0.5f, true))
        val moved = TimelineRemap.insertGap(ev, 5000, 2000, continuous = true)
        assertEquals(listOf(Event(0, 0.2f, true), Event(8000, 0.5f, true)), moved)
        assertEquals(0L, TimelineRemap.insertGap(ev, 0, 2000, continuous = true).first().atMs) // template first: music starts with it
    }

    @Test fun musicLoop_insertAndRemoveGapIsNeutral() {
        val m = MusicLoop("a", "A", File("x"), 30_000, 0).apply { addEvent(2000, 0.3f); addEvent(6000, 0.6f) }
        val before = m.events.toList()
        m.insertGap(5000, 2000); m.removeGap(5000, 2000)
        assertEquals(before, m.events.toList())
    }

    @Test fun templateAtTheEnd_overlayStillRunsForTheNextRecording() {
        val ev = TimelineRemap.insertGap(listOf(Event(0, 1f, true)), 4000, 1000, continuous = false)
        val moved = TimelineRemap(listOf(4000L, 1000L, 3000L), listOf(0, 2, 1)).timeline(ev, 60_000, null)
        assertTrue(moved.last().playing)
        assertEquals(8000L, moved.last().atMs)
        // and after removing the template nothing is left of the pause
        val removed = TimelineRemap(listOf(4000L, 1000L), listOf(0)).timeline(ev, 60_000, null)
        assertTrue(removed.last().playing)
    }

    @Test fun mixIsSilentExactlyDuringTheTemplate() {
        val pcm = File.createTempFile("tone", ".raw").apply { deleteOnExit() }
        val b = ByteBuffer.allocate(48000 * 2 * 4).order(ByteOrder.LITTLE_ENDIAN); repeat(48000 * 4) { b.putShort(1000) }; pcm.writeBytes(b.array())
        val out = File.createTempFile("mix", ".wav").apply { deleteOnExit() }
        val ev = TimelineRemap.insertGap(listOf(Event(0, 1f, true)), 1033, 777, continuous = false)
        OverlayAudioRenderer.renderMix(listOf(OverlayAudioRenderer.Track(OverlayAudioRenderer.Decoded(pcm, 48000, 1),
            ev.map { OverlayAudioRenderer.Segment(it.atMs, it.gain, it.playing, it.seekMs) })), 3000, out)
        val s = ByteBuffer.wrap(out.readBytes()).order(ByteOrder.LITTLE_ENDIAN).apply { position(44) }.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        assertEquals(3000 * 48 * 2, s.remaining())
        for (f in 0 until 3000 * 48) {
            val inTemplate = f >= 1033 * 48 && f < (1033 + 777) * 48
            assertEquals("frame $f", if (inTemplate) 0 else 1000, s.get(f * 2).toInt())
        }
    }
}
