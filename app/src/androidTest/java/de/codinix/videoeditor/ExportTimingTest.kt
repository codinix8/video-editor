package de.codinix.videoeditor

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.codinix.videoeditor.whisper.Caption
import de.codinix.videoeditor.whisper.PostOverlaySpec
import de.codinix.videoeditor.whisper.Word
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Exports three black 2 s segments through the real [Exporter] and looks for bright pixels in the result:
 * captions and overlays must sit at their time on the whole timeline, also in the second and third segment.
 */
@RunWith(AndroidJUnit4::class)
class ExportTimingTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext

    private fun clips() = (1..3).map { n ->
        val f = File(ctx.cacheDir, "test_black$n.mp4")
        inst.context.assets.open("black$n.mp4").use { i -> f.outputStream().use { i.copyTo(it) } }
        Exporter.Clip(f, 0L, 2000L)
    }

    private fun export(mix: List<Exporter.AudioMix> = emptyList(), setup: Exporter.() -> Unit): Uri {
        val done = CountDownLatch(1); var uri: Uri? = null; var error: String? = null
        lateinit var ex: Exporter
        inst.runOnMainSync {
            ex = Exporter(ctx).apply(setup)
            ex.exportClips(clips(), null, object : Exporter.Listener {
                override fun onProgress(percent: Int) {}
                override fun onDone(u: Uri) { uri = u; done.countDown() }
                override fun onError(message: String) { error = message; done.countDown() }
            }, mix)
        }
        assertTrue("export timed out", done.await(240, TimeUnit.SECONDS))
        inst.runOnMainSync { ex.release() }
        assertEquals(null, error)
        return uri!!
    }

    /** For each probe time: is anything bright on the (otherwise black) frame? */
    private fun visibleAt(uri: Uri, vararg ms: Long): String {
        val r = MediaMetadataRetriever(); r.setDataSource(ctx, uri)
        val s = ms.joinToString("") { t ->
            val bm = r.getFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST)!!.copy(Bitmap.Config.ARGB_8888, false)
            var bright = 0
            for (y in 0 until bm.height step 4) for (x in 0 until bm.width step 4)
                if (Color.green(bm.getPixel(x, y)) > 150) bright++
            if (bright > 8) "1" else "0"
        }
        r.release(); ctx.contentResolver.delete(uri, null, null)
        return s
    }

    @Test fun captionsFollowTheWholeTimeline() {
        fun cap(from: Long, to: Long) = Caption(from, to, "HELLO", listOf(Word(from, to, "HELLO")))
        val uri = export { captions = listOf(cap(500, 1500), cap(2200, 2800), cap(4500, 5500)) }
        val seen = visibleAt(uri, 200, 1000, 2500, 3000, 4100, 5000)
        Log.i("DeviceTest", "captions seen=$seen expected=011001")
        // a doubled segment offset would show the third caption at 3000 and nothing at 2500 and 5000
        assertEquals("011001", seen)
    }

    @Test fun overlayBeforeInsertionEndsAtItsTime() {
        val white = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val uri = export { postOverlays = listOf(PostOverlaySpec(white, 0.5f, 0.5f, 0.4f, 0f, 3000)) }
        val seen = visibleAt(uri, 1000, 2500, 3500, 5000)
        Log.i("DeviceTest", "overlay seen=$seen expected=1100")
        assertEquals("1100", seen)
    }

    @Test fun exportLeavesNoTempAudio() {
        val src = clips().first().file
        TempFiles.purgeAudio(ctx.cacheDir)
        val uri = export(listOf(Exporter.AudioMix(src, 0L, 2000L, 0.5f))) {}
        ctx.contentResolver.delete(uri, null, null)
        val left = ctx.cacheDir.listFiles()!!.map { it.name }.filter { it.startsWith("ovl_mix_") || it.startsWith("export_") }
        Log.i("DeviceTest", "leftovers=$left")
        assertEquals(emptyList<String>(), left)
    }
}
