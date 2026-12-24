package de.codinix.videoeditor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** A source shorter than the video must sound the same in every pass (owner report 2026-12-24: ticking from pass 2 on). */
class AudioLoopTest {
    private fun source(rate: Int, channels: Int): OverlayAudioRenderer.Decoded {
        val frames = rate                                      // exactly 1 s, 440 Hz: seamless loop
        val b = ByteBuffer.allocate(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) { val v = (8000 * sin(2 * PI * 440 * i / rate)).toInt().toShort(); repeat(channels) { b.putShort(v) } }
        val f = File.createTempFile("loop", ".raw").apply { deleteOnExit(); writeBytes(b.array()) }
        return OverlayAudioRenderer.Decoded(f, rate, channels)
    }

    private fun check(rate: Int, channels: Int) {
        val out = File.createTempFile("mix", ".wav").apply { deleteOnExit() }
        OverlayAudioRenderer.renderMix(
            listOf(OverlayAudioRenderer.Track(source(rate, channels), listOf(OverlayAudioRenderer.Segment(0, 1f, true)))), 3500, out)
        val s = ByteBuffer.wrap(out.readBytes()).order(ByteOrder.LITTLE_ENDIAN).apply { position(44) }.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        assertEquals(3500 * 48 * 2, s.remaining())
        val pass = 48000 * 2
        var worst = 0
        for (i in pass until s.remaining()) worst = maxOf(worst, abs(s.get(i) - s.get(i % pass)))
        assertTrue("rate=$rate ch=$channels: later passes differ from the first by $worst", worst <= 600)
    }

    @Test fun stereo48k() = check(48000, 2)
    @Test fun stereo44k() = check(44100, 2)
    @Test fun mono44k() = check(44100, 1)
}
