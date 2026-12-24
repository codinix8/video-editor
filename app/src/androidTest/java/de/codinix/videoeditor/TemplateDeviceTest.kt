package de.codinix.videoeditor

import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Templates in drafts and in a real export (template recorded in another resolution than the video). */
@RunWith(AndroidJUnit4::class)
class TemplateDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext

    private fun asset(name: String, dest: File) = dest.also { f ->
        f.parentFile!!.mkdirs()
        inst.context.assets.open(name).use { i -> f.outputStream().use { i.copyTo(it) } }
    }

    private fun export(clips: List<Exporter.Clip>, height: Int?, reference: Int = 0): File {
        val out = File(ctx.cacheDir, "tpl_out.mp4").apply { delete() }
        val done = CountDownLatch(1); var error: String? = null
        lateinit var ex: Exporter
        inst.runOnMainSync {
            ex = Exporter(ctx).apply { saveTo = out; hasTemplates = true; referenceIndex = reference }
            ex.exportClips(clips, height, object : Exporter.Listener {
                override fun onProgress(percent: Int) {}
                override fun onDone(u: Uri) { done.countDown() }
                override fun onError(message: String) { error = message; done.countDown() }
            })
        }
        assertTrue("export timed out", done.await(240, TimeUnit.SECONDS))
        inst.runOnMainSync { ex.release() }
        assertEquals(null, error)
        return out
    }

    @Test fun templateInOtherResolutionIsExportedInPlaceAndFullSize() {
        val a = asset("black1.mp4", File(ctx.cacheDir, "tpl_a.mp4")); val b = asset("black2.mp4", File(ctx.cacheDir, "tpl_b.mp4"))
        val t = asset("template_white.mp4", File(ctx.cacheDir, "tpl_t.mp4"))
        val out = export(listOf(Exporter.Clip(a, 0, 2000), Exporter.Clip(t, 0, 1000), Exporter.Clip(b, 0, 2000)), null)
        val r = MediaMetadataRetriever(); r.setDataSource(out.absolutePath)
        val seen = listOf(1000L, 2500L, 4000L).map { ms ->
            val bm = r.getFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST)!!
            assertEquals(360, bm.width); assertEquals(640, bm.height)
            // all four corners: the template must fill the picture
            listOf(6 to 6, 353 to 6, 6 to 633, 353 to 633).count { (x, y) -> Color.green(bm.getPixel(x, y)) > 150 }
        }
        val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong(); r.release(); out.delete()
        Log.i("DeviceTest", "template corners=$seen duration=$ms expected=[0, 4, 0] 5000")
        assertEquals(listOf(0, 4, 0), seen)
        assertTrue("duration $ms", ms in 4850..5150)
    }

    @Test fun introDoesNotChangeTheVideoSize() {
        val a = asset("black1.mp4", File(ctx.cacheDir, "tpl_a.mp4")); val t = asset("template_white.mp4", File(ctx.cacheDir, "tpl_t.mp4"))
        val out = export(listOf(Exporter.Clip(t, 0, 1000), Exporter.Clip(a, 0, 2000)), null, reference = 1)
        val r = MediaMetadataRetriever(); r.setDataSource(out.absolutePath)
        val seen = listOf(500L, 2000L).map { ms ->
            val bm = r.getFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST)!!
            Triple(bm.width, bm.height, listOf(6 to 6, 353 to 6, 6 to 633, 353 to 633).count { (x, y) -> Color.green(bm.getPixel(x, y)) > 150 })
        }
        r.release(); out.delete()
        Log.i("DeviceTest", "intro=$seen expected=[(360, 640, 4), (360, 640, 0)]")
        assertEquals(listOf(Triple(360, 640, 4), Triple(360, 640, 0)), seen)
    }

    @Test fun draftKeepsTemplateAndGarbageCollectionRespectsIt() {
        val templates = TemplateStore(ctx); val store = DraftStore(ctx)
        val file = asset("template_white.mp4", templates.newFile(2)); val orphan = asset("template_white.mp4", File(TemplateStore.dir(ctx), "template_9_1.mp4"))
        val work = File(ctx.filesDir, "tpltest/segments").apply { mkdirs() }
        val own = asset("black1.mp4", File(work, "own.mp4"))
        val info = store.save(listOf(own to 2000L, file to 1000L), emptyList(), 1, null,
            templates = listOf(null, DraftStore.TemplateRef("Follow", 2)), templatesApplied = true)
        try {
            assertTrue("template stays", file.exists())
            assertEquals(setOf(file.name), store.usedTemplateFiles()!!.filter { it.startsWith("template_2_") }.toSet())
            templates.collectGarbage(store.usedTemplateFiles()!!)
            assertTrue(file.exists()); assertTrue(!orphan.exists())
            val loaded = store.load(info, work)
            assertEquals(file, loaded.segments[1].first)
            assertEquals(DraftStore.TemplateRef("Follow", 2), loaded.templates[1])
            assertEquals(null, loaded.templates[0])
            assertTrue(VideoConcat.isPlayable(loaded.segments[1].first))
        } finally { info.dir.deleteRecursively(); work.parentFile!!.deleteRecursively(); file.delete() }
    }
}
