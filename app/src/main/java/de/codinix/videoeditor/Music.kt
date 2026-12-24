package de.codinix.videoeditor

import android.content.Context
import android.util.Log
import de.codinix.videoeditor.overlay.VideoOverlay
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Background music from the central BabaCut library (no user files – avoids copyright trouble).
 * The library index lives on the website (`/music/index.json`), tracks are cached in `filesDir/music`.
 * The first [MusicLibrary.FREE_COUNT] tracks of the index are free, the rest need Pro.
 */
object MusicLibrary {
    private const val TAG = "Music"
    const val BASE_URL = "https://babacut.io/music/"
    const val FREE_COUNT = 3

    data class Track(val id: String, val title: String, val durationMs: Long, val file: String, val free: Boolean, val license: String)

    @Volatile var tracks: List<Track> = emptyList(); private set
    @Volatile var lastError: String? = null; private set

    fun dir(ctx: Context): File = File(ctx.filesDir, "music").also { it.mkdirs() }
    /** Library tracks are shared by all projects: never move or delete them together with a project. */
    fun isLibraryFile(ctx: Context, f: File): Boolean = f.absoluteFile.parentFile == dir(ctx).absoluteFile
    private fun indexFile(ctx: Context) = File(dir(ctx), "index.json")
    fun file(ctx: Context, t: Track): File = File(dir(ctx), t.file)
    fun isCached(ctx: Context, t: Track): Boolean = file(ctx, t).let { it.exists() && it.length() > 10_000 }
    fun track(id: String?): Track? = tracks.firstOrNull { it.id == id }

    /** Reads the cached index (if any) without network. */
    fun loadCachedIndex(ctx: Context) {
        try { indexFile(ctx).takeIf { it.exists() }?.let { tracks = parse(it.readText()) } } catch (e: Exception) { Log.w(TAG, "index cache", e) }
    }

    /** Fetches the index from the website; keeps the cached one on failure. Blocking – call off the main thread. */
    fun refreshIndex(ctx: Context): Boolean = try {
        val text = get(BASE_URL + "index.json")
        val parsed = parse(text)
        if (parsed.isNotEmpty()) { indexFile(ctx).writeText(text); tracks = parsed; lastError = null; true } else false
    } catch (e: Exception) { Log.w(TAG, "index", e); lastError = e.message; false }

    /** Downloads one track into the cache. Blocking. */
    fun download(ctx: Context, t: Track, onProgress: (Int) -> Unit = {}): Boolean {
        if (isCached(ctx, t)) return true
        val dest = file(ctx, t); val tmp = File(dest.path + ".part")
        return try {
            val conn = (URL(BASE_URL + t.file).openConnection() as HttpURLConnection).apply { connectTimeout = 15000; readTimeout = 30000 }
            val total = conn.contentLengthLong
            conn.inputStream.use { input -> tmp.outputStream().use { out ->
                val buf = ByteArray(64 * 1024); var done = 0L; var last = -1
                while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); done += n
                    if (total > 0) { val p = (done * 100 / total).toInt(); if (p != last) { last = p; onProgress(p) } } }
            } }
            conn.disconnect()
            if (tmp.length() > 10_000 && tmp.renameTo(dest)) { lastError = null; true } else { tmp.delete(); false }
        } catch (e: Exception) { Log.w(TAG, "download ${t.id}", e); tmp.delete(); lastError = e.message; false }
    }

    private fun get(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 10000; readTimeout = 15000 }
        try { return conn.inputStream.bufferedReader().readText() } finally { conn.disconnect() }
    }

    private fun parse(text: String): List<Track> {
        val arr = JSONObject(text).getJSONArray("tracks")
        val out = ArrayList<Track>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(Track(o.getString("id"), o.getString("title"), (o.optDouble("durationSec", 0.0) * 1000).toLong(),
                o.getString("file"), o.optBoolean("free", i < FREE_COUNT), o.optString("license", "")))
        }
        return out
    }
}

/**
 * A music loop under the recording: starts at [startOffsetMs] of the total recording and loops until the end.
 * [events] is the live log (volume changes, pause/resume) with the same semantics as [VideoOverlay.events];
 * the export mixer and the review follow it. Not visual – it has no overlay on screen.
 */
class MusicLoop(
    val trackId: String,
    val title: String,
    val file: File,
    var durationMs: Long,
    var startOffsetMs: Long = 0L,
    var volume: Float = 0.25f
) {
    val events = mutableListOf<VideoOverlay.Event>()
    val playing: Boolean get() = events.lastOrNull()?.playing ?: true

    fun addEvent(atMs: Long, gain: Float = volume, playing: Boolean = this.playing) {
        if (events.isNotEmpty() && events.last().atMs >= atMs) events.removeAt(events.lastIndex)
        events.add(VideoOverlay.Event(atMs, gain, playing))
    }
    fun timeline(): List<VideoOverlay.Event> =
        if (events.isEmpty()) listOf(VideoOverlay.Event(startOffsetMs, volume, true)) else events.toList()
    fun trimEvents(totalMs: Long) { events.removeAll { it.atMs > totalMs } }
    /** A template of [lenMs] was inserted at [atMs]: the music keeps playing, later changes move with the recording. */
    fun insertGap(atMs: Long, lenMs: Long) {
        startOffsetMs = TimelineRemap.shiftContinuous(startOffsetMs, atMs, lenMs)
        val moved = TimelineRemap.insertGap(events, atMs, lenMs, continuous = true)
        events.clear(); events.addAll(moved)
    }
    fun removeGap(atMs: Long, lenMs: Long) {
        fun back(ms: Long) = if (ms >= atMs + lenMs) ms - lenMs else minOf(ms, atMs)
        startOffsetMs = back(startOffsetMs)
        val moved = events.map { it.copy(atMs = back(it.atMs)) }
        events.clear(); events.addAll(moved)
    }
    val soundOn: Boolean get() = timeline().any { it.playing && it.gain > 0.005f }

    /** Position in the track at recording time [atMs] (sum of the "playing" stretches, looped). */
    fun sourcePositionAt(atMs: Long): Long {
        val tl = timeline(); var pos = 0L
        for (i in tl.indices) {
            val from = tl[i].atMs; if (from >= atMs) break
            tl[i].seekMs?.let { pos = it }
            val to = if (i + 1 < tl.size) minOf(tl[i + 1].atMs, atMs) else atMs
            if (tl[i].playing && to > from) pos += to - from
        }
        return if (durationMs > 0) pos % durationMs else pos
    }
    fun rendererTimeline() = timeline().map { OverlayAudioRenderer.Segment(it.atMs, it.gain, it.playing, it.seekMs) }

    fun toJson(): JSONObject {
        val ev = JSONArray()
        events.forEach { ev.put(JSONObject().put("atMs", it.atMs).put("gain", it.gain.toDouble()).put("playing", it.playing).put("seek", it.seekMs ?: JSONObject.NULL)) }
        return JSONObject().put("trackId", trackId).put("title", title).put("path", file.absolutePath).put("durationMs", durationMs)
            .put("startOffsetMs", startOffsetMs).put("volume", volume.toDouble()).put("events", ev)
    }

    companion object {
        /** Restores a loop; the file must still exist (library cache), otherwise null. */
        fun fromJson(o: JSONObject?): MusicLoop? {
            o ?: return null
            val f = File(o.optString("path")); if (!f.exists()) return null
            val m = MusicLoop(o.optString("trackId"), o.optString("title"), f, o.optLong("durationMs"), o.optLong("startOffsetMs"), o.optDouble("volume", 0.25).toFloat())
            val ev = o.optJSONArray("events") ?: JSONArray()
            for (i in 0 until ev.length()) { val e = ev.getJSONObject(i)
                m.events.add(VideoOverlay.Event(e.getLong("atMs"), e.getDouble("gain").toFloat(), e.optBoolean("playing", true), if (e.isNull("seek")) null else e.getLong("seek"))) }
            return m
        }
    }
}
