package de.codinix.videoeditor

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Saving and opening drafts must never leave the open project without its segment files (crash of 2026-12-24). */
@RunWith(AndroidJUnit4::class)
class DraftFilesTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val work = File(ctx.filesDir, "drafttest/segments")
    private val store = DraftStore(ctx)
    private val song = File(MusicLibrary.dir(ctx), "drafttest.ogg")
    private val created = ArrayList<DraftStore.Info>()

    @Before fun setUp() { work.mkdirs(); song.writeBytes(ByteArray(20_000) { 1 }) }
    @After fun tearDown() { work.parentFile!!.deleteRecursively(); song.delete(); created.forEach { it.dir.deleteRecursively() } }

    private fun segment(name: String) = File(work, name).also { f ->
        inst.context.assets.open("black1.mp4").use { i -> f.outputStream().use { i.copyTo(it) } }
    }
    private fun track(f: File, from: Long) = DraftStore.AudioTrack(f, from, from + 500, 1f, 1000L, emptyList())

    @Test fun sameSongTwiceSavesAndStaysInLibrary() {
        val seg = segment("a.mp4")
        val info = store.save(listOf(seg to 1000L), emptyList(), 1, null, listOf(track(song, 0), track(song, 500))).also { created.add(it) }
        assertTrue("library track must stay", song.exists())
        val loaded = store.load(info, work)
        assertEquals(2, loaded.audioTracks.size)
        assertTrue(loaded.audioTracks.all { it.file.length() == 20_000L })
        assertTrue(VideoConcat.isPlayable(loaded.segments.single().first))
        assertTrue(song.exists())
    }

    @Test fun missingAudioTrackDoesNotBlockSaving() {
        val info = store.save(listOf(segment("a.mp4") to 1000L), emptyList(), 1, null, listOf(track(File(work, "gone.mp4"), 0))).also { created.add(it) }
        assertTrue(store.load(info, work).audioTracks.isEmpty())
    }

    @Test fun failedSavePutsSegmentsBack() {
        val seg = segment("a.mp4")
        try {
            created.add(store.save(listOf(seg to 1000L, File(work, "gone.mp4") to 1000L), emptyList(), 1, null))
            fail("saving a missing segment must throw")
        } catch (_: java.io.IOException) { }
        assertTrue("segment must be back in the project", VideoConcat.isPlayable(seg))
    }

    @Test fun failedLoadKeepsDraft() {
        val info = store.save(listOf(segment("a.mp4") to 1000L, segment("b.mp4") to 1000L), emptyList(), 1, null).also { created.add(it) }
        File(info.dir, "seg_1.mp4").delete()
        try { store.load(info, work); fail("must throw") } catch (_: java.io.IOException) { }
        assertTrue(VideoConcat.isPlayable(File(info.dir, "seg_0.mp4")))
    }

    @Test fun brokenRecordingsAreRecognised() {
        val good = segment("a.mp4")
        assertTrue(VideoConcat.isPlayable(good))
        val cut = File(work, "cut.mp4").apply { writeBytes(good.readBytes().copyOf(64)) }
        assertFalse(VideoConcat.isPlayable(cut))
        assertFalse(VideoConcat.isPlayable(File(work, "gone.mp4")))
    }
}
