package de.codinix.videoeditor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import de.codinix.videoeditor.overlay.ImageOverlay
import de.codinix.videoeditor.overlay.TextOverlay
import de.codinix.videoeditor.overlay.Overlay
import de.codinix.videoeditor.overlay.VideoOverlay
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Entwürfe: eine Aufnahme-Sitzung (Segmente + Overlays + Kameraeinstellungen) wird in
 * den privaten App-Speicher verschoben und kann später wieder geöffnet werden.
 * Dateien werden verschoben, nicht kopiert – 4K-Segmente sind groß.
 */
class DraftStore(private val context: Context) {

    private val root = File(context.filesDir, "drafts").apply { mkdirs() }

    data class Info(
        val id: String,
        val dir: File,
        val createdAt: Long,
        val segmentCount: Int,
        val durationMs: Long,
        /** Automatische Export-Sicherung (wird nach Anzahl/Alter ersetzt). */
        val auto: Boolean = false
    ) {
        val thumb: File get() = File(dir, "thumb.jpg")
        val sizeBytes: Long get() = dir.listFiles()?.sumOf { it.length() } ?: 0L
    }

    /** Sicherung zu einem normalen Entwurf machen (nicht mehr automatisch löschen). */
    fun keep(info: Info) {
        val meta = File(info.dir, "meta.json"); if (!meta.exists()) return
        val j = JSONObject(meta.readText()); j.put("auto", false); meta.writeText(j.toString())
    }

    /** Export-Sicherungen aufräumen: höchstens [keep] behalten, keine älter als [maxAgeDays]. */
    fun pruneAuto(keep: Int, maxAgeDays: Int = 7): Int {
        val autos = list().filter { it.auto }
        val now = System.currentTimeMillis()
        var removed = 0
        autos.forEachIndexed { i, info ->
            if (i >= keep || now - info.createdAt > maxAgeDays * 86_400_000L) { delete(info); removed++ }
        }
        return removed
    }

    /** Älteste Sicherung löschen (bei Speichermangel). */
    fun dropOldestAuto(): Boolean { val a = list().filter { it.auto }.lastOrNull() ?: return false; delete(a); return true }

    /**
     * Vorschaubild aus der Mitte des ersten Segments (bereits fertig gerendert, also inklusive
     * Overlays), auf ca. 360 px Höhe verkleinert, als JPEG im Entwurfsordner.
     */
    private fun writeThumbnail(dir: File, firstSegment: File, durationMs: Long) {
        try {
            val mmr = android.media.MediaMetadataRetriever()
            mmr.setDataSource(firstSegment.absolutePath)
            val atUs = (durationMs.coerceAtLeast(1) * 1000 / 2)
            val frame = mmr.getFrameAtTime(atUs, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            mmr.release()
            if (frame == null) return
            val scale = 360f / frame.height.coerceAtLeast(1)
            val small = if (scale < 1f) Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt().coerceAtLeast(1), 360, true) else frame
            File(dir, "thumb.jpg").outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 82, it) }
        } catch (e: Exception) {
            android.util.Log.w("DraftStore", "Vorschaubild fehlgeschlagen", e)
        }
    }

    /** Tonspur eines bereits entfernten Video-Overlays. */
    data class AudioTrack(val file: File, val startOffsetMs: Long, val endOffsetMs: Long, val volume: Float, val durationMs: Long,
                          val events: List<VideoOverlay.Event> = emptyList())

    private fun eventsToJson(events: List<VideoOverlay.Event>): JSONArray {
        val a = JSONArray()
        events.forEach { a.put(JSONObject().put("atMs", it.atMs).put("gain", it.gain.toDouble()).put("playing", it.playing).put("seek", it.seekMs ?: JSONObject.NULL)) }
        return a
    }
    private fun eventsFromJson(a: JSONArray?): List<VideoOverlay.Event> {
        if (a == null) return emptyList()
        val out = ArrayList<VideoOverlay.Event>()
        for (i in 0 until a.length()) {
            val e = a.getJSONObject(i)
            out.add(VideoOverlay.Event(e.getLong("atMs"), e.getDouble("gain").toFloat(), e.optBoolean("playing", true), if (e.isNull("seek")) null else e.getLong("seek")))
        }
        return out
    }

    /** Zuschnitt eines Segments: Startversatz in der Datei und Dateilänge (0 / = Dauer = ungekürzt). */
    data class Trim(val inMs: Long, val srcDurationMs: Long)

    /** Segment aus einer Vorlage: Name für die Leiste und automatische Position (0 = von Hand gesetzt). */
    data class TemplateRef(val name: String, val autoPos: Int)

    /** Von Entwürfen benutzte Vorlagendateien; null, wenn ein Entwurf nicht lesbar ist (dann nichts aufräumen). */
    fun usedTemplateFiles(): Set<String>? = try {
        root.listFiles().orEmpty().map { File(it, "meta.json") }.filter { it.exists() }.flatMap { m ->
            val a = JSONObject(m.readText()).getJSONArray("segments")
            (0 until a.length()).map { a.getJSONObject(it).optString("shared") }.filter { it.isNotEmpty() }
        }.toSet()
    } catch (e: Exception) { null }

    private fun segmentFile(dir: File, o: JSONObject): File =
        o.optString("shared").takeIf { it.isNotEmpty() }?.let { File(TemplateStore.dir(context), it) } ?: File(dir, o.getString("file"))
    /** Vorschaubild aus der ersten eigenen Aufnahme, sonst zeigten alle Entwürfe dasselbe Intro. */
    private fun writeThumbnail(dir: File, segArr: JSONArray) {
        val all = (0 until segArr.length()).map { segArr.getJSONObject(it) }
        val o = all.firstOrNull { templateRef(it) == null } ?: all.firstOrNull() ?: return
        writeThumbnail(dir, segmentFile(dir, o), o.getLong("durationMs"))
    }
    private fun templateRef(o: JSONObject): TemplateRef? =
        o.optString("template").takeIf { it.isNotEmpty() }?.let { TemplateRef(it, o.optInt("autoPos", 0)) }

    class Loaded(
        val segments: List<Pair<File, Long>>,
        val micGains: List<Float>,
        val overlays: List<Overlay>,
        val lensFacing: Int,
        val qualityLabel: String?,
        val audioTracks: List<AudioTrack> = emptyList(),
        val captions: List<de.codinix.videoeditor.whisper.Caption> = emptyList(),
        val captionSettings: de.codinix.videoeditor.whisper.CaptionSettings = de.codinix.videoeditor.whisper.CaptionSettings(),
        val mosaic: de.codinix.videoeditor.overlay.Mosaic? = null,
        val reviewTexts: List<de.codinix.videoeditor.whisper.ReviewText> = emptyList(),
        val trims: List<Trim> = emptyList(),
        /** Background music loop (see MusicLoop.toJson), null = none. */
        val music: JSONObject? = null,
        val templates: List<TemplateRef?> = emptyList(),
        /** Vorlagen wurden schon eingefügt (ältere Entwürfe: true, sie bleiben unverändert). */
        val templatesApplied: Boolean = true
    )

    fun list(): List<Info> = root.listFiles()?.mapNotNull { dir ->
        val meta = File(dir, "meta.json")
        if (!meta.exists()) return@mapNotNull null
        try {
            val j = JSONObject(meta.readText())
            val segs = j.getJSONArray("segments")
            var dur = 0L
            for (i in 0 until segs.length()) dur += segs.getJSONObject(i).getLong("durationMs")
            Info(dir.name, dir, j.getLong("createdAt"), segs.length(), dur, j.optBoolean("auto", false))
        } catch (e: Exception) { null }
    }?.sortedByDescending { it.createdAt } ?: emptyList()

    fun save(
        segments: List<Pair<File, Long>>,
        overlays: List<Overlay>,
        lensFacing: Int,
        qualityLabel: String?,
        audioTracks: List<AudioTrack> = emptyList(),
        captions: List<de.codinix.videoeditor.whisper.Caption> = emptyList(),
        captionSettings: de.codinix.videoeditor.whisper.CaptionSettings = de.codinix.videoeditor.whisper.CaptionSettings(),
        mosaic: de.codinix.videoeditor.overlay.Mosaic? = null,
        reviewTexts: List<de.codinix.videoeditor.whisper.ReviewText> = emptyList(),
        micGains: List<Float> = emptyList(),
        auto: Boolean = false,
        trims: List<Trim> = emptyList(),
        music: JSONObject? = null,
        templates: List<TemplateRef?> = emptyList(),
        templatesApplied: Boolean = true
    ): Info {
        val id = System.currentTimeMillis().toString()
        val dir = File(root, id).apply { mkdirs() }
        // Schlägt etwas fehl, kommen die Dateien zurück ins offene Projekt – sonst hinge es an verschobenen Segmenten.
        val files = FileMoves(context)
        try {

        val segArr = JSONArray()
        segments.forEachIndexed { i, (file, dur) ->
            val dest = File(dir, "seg_$i.mp4")
            val shared = TemplateStore.isTemplateFile(context, file)
            if (!shared) files.move(file, dest)
            segArr.put(JSONObject().apply {
                if (shared) put("shared", file.name)
                templates.getOrNull(i)?.let { put("template", it.name).put("autoPos", it.autoPos) }
            }.put("file", dest.name).put("durationMs", dur).put("micGain", (micGains.getOrNull(i) ?: 1f).toDouble())
                .put("inMs", trims.getOrNull(i)?.inMs ?: 0L).put("srcDurationMs", trims.getOrNull(i)?.srcDurationMs ?: dur))
        }

        val ovArr = JSONArray()
        overlays.forEachIndexed { i, o ->
            val j = JSONObject()
                .put("cx", o.cx.toDouble()).put("cy", o.cy.toDouble())
                .put("widthFrac", o.widthFrac.toDouble())
                .put("rotationDeg", o.rotationDeg.toDouble())
                .put("createdAtMs", o.createdAtMs)
            when (o) {
                is ImageOverlay -> {
                    val png = File(dir, "overlay_$i.png")
                    png.outputStream().use { o.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    j.put("type", "image").put("file", png.name)
                }
                is de.codinix.videoeditor.overlay.CameraOverlay -> {
                    j.put("type", "camera").put("shape", o.shape).put("border", o.border)
                }
                is TextOverlay -> {
                    j.put("type", "text").put("text", o.text).put("color", o.colorArgb)
                        .put("background", o.background).put("bgColor", o.bgColorArgb ?: JSONObject.NULL)
                }
                is VideoOverlay -> {
                    val dest = File(dir, "overlay_$i.mp4")
                    files.move(o.file, dest)
                    j.put("type", "video").put("file", dest.name)
                        .put("volume", o.volume.toDouble())
                        .put("startOffsetMs", o.startOffsetMs)
                        .put("isBackground", o.isBackground)
                        .put("events", eventsToJson(o.events))
                }
            }
            ovArr.put(j)
        }

        val trArr = JSONArray()
        audioTracks.forEachIndexed { i, t ->
            if (!files.available(t.file)) return@forEachIndexed   // fehlende Tonspur darf das Projekt nicht aufhalten
            val dest = File(dir, "audio_$i.mp4")
            files.move(t.file, dest)
            trArr.put(JSONObject().put("file", dest.name)
                .put("startOffsetMs", t.startOffsetMs).put("endOffsetMs", t.endOffsetMs)
                .put("volume", t.volume.toDouble()).put("durationMs", t.durationMs)
                .put("events", eventsToJson(t.events)))
        }

        val meta = JSONObject()
            .put("createdAt", id.toLong())
            .put("lensFacing", lensFacing)
            .put("quality", qualityLabel ?: JSONObject.NULL)
            .put("segments", segArr)
            .put("overlays", ovArr)
            .put("audioTracks", trArr)
            .put("music", music ?: JSONObject.NULL)
            .put("captions", de.codinix.videoeditor.whisper.Caption.listToJson(captions))
            .put("captionSettings", captionSettings.toJson())
            .put("reviewTexts", de.codinix.videoeditor.whisper.ReviewText.listToJson(reviewTexts))
            .put("auto", auto)
            .put("templatesApplied", templatesApplied)
        if (mosaic != null) {
            val tileFiles = mosaic.tiles.mapIndexed { i, t ->
                t.video?.let { v ->
                    val dest = File(dir, "tile_$i.mp4")
                    files.move(v.file, dest)
                    dest.name
                } ?: t.bitmap?.let { b ->
                    val png = File(dir, "tile_$i.png")
                    png.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    png.name
                }
            }
            meta.put("mosaic", mosaic.toJson(tileFiles))
        }
        File(dir, "meta.json").writeText(meta.toString())
        writeThumbnail(dir, segArr)

        val dur = segments.sumOf { it.second }
        return Info(id, dir, id.toLong(), segments.size, dur)
        } catch (e: Exception) {
            if (files.rollback()) dir.deleteRecursively()
            throw e
        }
    }

    /**
     * Stellt aus einer Sitzungsdatei (absolute Pfade, geschrieben während der Arbeit) einen
     * Entwurf her – nach einem Absturz. Segment- und Overlay-Dateien werden verschoben.
     */
    fun recoverFromSession(session: JSONObject): Info? {
        val segs = session.optJSONArray("segments") ?: return null
        if (segs.length() == 0) return null
        val id = System.currentTimeMillis().toString()
        val dir = File(root, id).apply { mkdirs() }
        val segArr = JSONArray()
        for (i in 0 until segs.length()) {
            val o = segs.getJSONObject(i)
            val src = File(o.getString("path"))
            if (!src.exists()) continue
            val dest = File(dir, "seg_$i.mp4")
            val shared = TemplateStore.isTemplateFile(context, src)
            if (!shared && !src.renameTo(dest)) { src.copyTo(dest, overwrite = true); src.delete() }
            segArr.put(JSONObject().apply {
                if (shared) put("shared", src.name)
                templateRef(o)?.let { put("template", it.name).put("autoPos", it.autoPos) }
            }.put("file", dest.name).put("durationMs", o.getLong("durationMs")).put("micGain", o.optDouble("micGain", 1.0))
                .put("inMs", o.optLong("inMs", 0L)).put("srcDurationMs", o.optLong("srcDurationMs", o.getLong("durationMs"))))
        }
        if (segArr.length() == 0) { dir.deleteRecursively(); return null }
        val ovArr = JSONArray()
        val ovs = session.optJSONArray("overlays") ?: JSONArray()
        for (i in 0 until ovs.length()) {
            val o = ovs.getJSONObject(i)
            if (o.optString("type") == "text" || o.optString("type") == "camera") { ovArr.put(o); continue }
            val src = File(o.getString("path"))
            if (!src.exists()) continue
            val ext = if (o.getString("type") == "video") "mp4" else "png"
            val dest = File(dir, "overlay_$i.$ext")
            if (!src.renameTo(dest)) { src.copyTo(dest, overwrite = true); src.delete() }
            val j = JSONObject(o.toString())
            j.remove("path"); j.put("file", dest.name)
            ovArr.put(j)
        }
        val trArr = JSONArray()
        val trs = session.optJSONArray("audioTracks") ?: JSONArray()
        for (i in 0 until trs.length()) {
            val t = trs.getJSONObject(i)
            val src = File(t.getString("path"))
            if (!src.exists()) continue
            val dest = File(dir, "audio_$i.mp4")
            if (MusicLibrary.isLibraryFile(context, src)) src.copyTo(dest, overwrite = true)
            else if (!src.renameTo(dest)) { src.copyTo(dest, overwrite = true); src.delete() }
            val j = JSONObject(t.toString()); j.remove("path"); j.put("file", dest.name)
            trArr.put(j)
        }
        val meta = JSONObject()
            .put("createdAt", id.toLong())
            .put("lensFacing", session.optInt("lensFacing", 1))
            .put("quality", session.opt("quality") ?: JSONObject.NULL)
            .put("segments", segArr)
            .put("overlays", ovArr)
            .put("audioTracks", trArr)
            .put("music", session.optJSONObject("music") ?: JSONObject.NULL)
            .put("captions", session.optJSONArray("captions") ?: JSONArray())
            .put("captionSettings", session.optJSONObject("captionSettings") ?: JSONObject())
            .put("reviewTexts", session.optJSONArray("reviewTexts") ?: JSONArray())
            .put("templatesApplied", session.optBoolean("templatesApplied", true))
        session.optJSONObject("mosaic")?.let { mj ->
            val tiles = mj.optJSONArray("tiles") ?: JSONArray()
            for (i in 0 until tiles.length()) {
                val t = tiles.getJSONObject(i)
                if (!t.isNull("file")) {
                    val src = File(t.getString("file"))
                    val ext = if (t.optInt("kind", 0) == de.codinix.videoeditor.overlay.Mosaic.KIND_VIDEO) "mp4" else "png"
                    if (src.exists()) {
                        val dest = File(dir, "tile_$i.$ext")
                        if (!src.renameTo(dest)) src.copyTo(dest, overwrite = true)
                        t.put("file", dest.name)
                    } else t.put("file", JSONObject.NULL)
                }
            }
            meta.put("mosaic", mj)
        }
        File(dir, "meta.json").writeText(meta.toString())
        if (segArr.length() > 0) {
            writeThumbnail(dir, segArr)
        }
        var dur = 0L
        for (i in 0 until segArr.length()) dur += segArr.getJSONObject(i).getLong("durationMs")
        return Info(id, dir, id.toLong(), segArr.length(), dur)
    }

    /** Verschiebt die Segmente nach [targetDir] und löscht den Entwurf anschließend. */
    fun load(info: Info, targetDir: File): Loaded {
        val j = JSONObject(File(info.dir, "meta.json").readText())
        val files = FileMoves(context)
        try {
        val segs = j.getJSONArray("segments")
        val segments = ArrayList<Pair<File, Long>>()
        val micGains = ArrayList<Float>()
        val trims = ArrayList<Trim>()
        val templates = ArrayList<TemplateRef?>()
        for (i in 0 until segs.length()) {
            val o = segs.getJSONObject(i)
            val src = segmentFile(info.dir, o)
            val shared = TemplateStore.isTemplateFile(context, src)
            val dest = if (shared) src else File(targetDir, "seg_${System.currentTimeMillis()}_$i.mp4")
            if (!shared) files.move(src, dest)
            templates.add(templateRef(o))
            segments.add(dest to o.getLong("durationMs"))
            micGains.add(o.optDouble("micGain", 1.0).toFloat())
            trims.add(Trim(o.optLong("inMs", 0L), o.optLong("srcDurationMs", o.getLong("durationMs"))))
        }
        val ovs = j.getJSONArray("overlays")
        val overlays = ArrayList<Overlay>()
        for (i in 0 until ovs.length()) {
            val o = ovs.getJSONObject(i)
            val cx = o.getDouble("cx").toFloat(); val cy = o.getDouble("cy").toFloat()
            val w = o.getDouble("widthFrac").toFloat(); val rot = o.getDouble("rotationDeg").toFloat()
            if (o.optString("type", "image") == "camera") {
                overlays.add(de.codinix.videoeditor.overlay.CameraOverlay(Overlay.newId(), cx, cy, w, rot,
                    o.optInt("shape", 0), o.optBoolean("border", true)))
                continue
            }
            if (o.optString("type", "image") == "text") {
                val bg: Int? = if (o.has("bgColor") && !o.isNull("bgColor")) o.getInt("bgColor")
                    else if (o.optBoolean("background", false)) 0xC8000000.toInt() else null
                overlays.add(TextOverlay(Overlay.newId(), o.getString("text"), o.getInt("color"), bg, cx, cy, w, rot).also { it.createdAtMs = o.optLong("createdAtMs", 0L) })
                continue
            }
            val src = File(info.dir, o.getString("file"))
            if (o.optString("type", "image") == "video") {
                if (!src.exists()) continue
                val dest = File(targetDir.parentFile ?: targetDir, "overlay_video_${System.currentTimeMillis()}_$i.mp4")
                files.move(src, dest)
                val vo = VideoOverlay(Overlay.newId(), dest, cx, cy, w, rot,
                    volume = if (o.has("volume")) o.getDouble("volume").toFloat() else (if (o.optBoolean("soundOn", true)) 1f else 0f),
                    startOffsetMs = o.optLong("startOffsetMs", 0L))
                vo.isBackground = o.optBoolean("isBackground", false)
                vo.events.addAll(eventsFromJson(o.optJSONArray("events")))
                overlays.add(vo)
            } else {
                val bmp = BitmapFactory.decodeFile(src.absolutePath) ?: continue
                overlays.add(ImageOverlay(Overlay.newId(), bmp, cx, cy, w, rot).also { it.createdAtMs = o.optLong("createdAtMs", 0L) })
            }
        }
        val quality = if (j.isNull("quality")) null else j.getString("quality")
        val tracks = ArrayList<AudioTrack>()
        val trs = j.optJSONArray("audioTracks") ?: JSONArray()
        for (i in 0 until trs.length()) {
            val t = trs.getJSONObject(i)
            val src = File(info.dir, t.getString("file"))
            if (!src.exists()) continue
            val dest = File(targetDir.parentFile ?: targetDir, "overlay_videos/hist_${System.currentTimeMillis()}_$i.mp4")
            dest.parentFile?.mkdirs()
            files.move(src, dest)
            tracks.add(AudioTrack(dest, t.getLong("startOffsetMs"), t.getLong("endOffsetMs"),
                t.getDouble("volume").toFloat(), t.getLong("durationMs"), eventsFromJson(t.optJSONArray("events"))))
        }
        val mosaic = j.optJSONObject("mosaic")?.let { mj ->
            de.codinix.videoeditor.overlay.Mosaic.fromJson(mj,
                loadBitmap = { name -> BitmapFactory.decodeFile(File(info.dir, name).absolutePath) },
                resolveVideo = { name ->
                    val src = File(info.dir, name)
                    if (!src.exists()) null else {
                        val dest = File(targetDir.parentFile ?: targetDir, "overlay_videos/tile_${System.currentTimeMillis()}_${name}")
                        dest.parentFile?.mkdirs()
                        files.move(src, dest)
                        dest
                    }
                })
        }
        val loaded = Loaded(segments, micGains, overlays, j.getInt("lensFacing"), quality, tracks,
            de.codinix.videoeditor.whisper.Caption.listFromJson(j.optJSONArray("captions")),
            de.codinix.videoeditor.whisper.CaptionSettings.fromJson(j.optJSONObject("captionSettings")), mosaic,
            de.codinix.videoeditor.whisper.ReviewText.listFromJson(j.optJSONArray("reviewTexts")), trims,
            music = j.optJSONObject("music"), templates = templates, templatesApplied = j.optBoolean("templatesApplied", true))
        delete(info)
        return loaded
        } catch (e: Exception) {
            files.rollback()   // Entwurf bleibt vollständig
            throw e
        }
    }

    fun delete(info: Info) {
        info.dir.deleteRecursively()
    }
}

/** Moves project files and can undo it. Shared files (music library, one file used twice) are copied. */
internal class FileMoves(private val context: Context) {
    private val moved = LinkedHashMap<File, File>()

    fun available(src: File): Boolean = src.exists() || moved.containsKey(src)

    fun move(src: File, dest: File) {
        val earlier = moved[src]
        when {
            earlier != null -> earlier.copyTo(dest, overwrite = true)
            MusicLibrary.isLibraryFile(context, src) -> src.copyTo(dest, overwrite = true)
            else -> {
                if (!src.renameTo(dest)) { src.copyTo(dest, overwrite = true); src.delete() }
                moved[src] = dest
            }
        }
    }

    /** Puts everything back. False if a file could not be returned; it then still exists at its new place. */
    fun rollback(): Boolean {
        var ok = true
        moved.entries.toList().asReversed().forEach { (src, dest) ->
            try { if (!dest.renameTo(src)) { dest.copyTo(src, overwrite = true); dest.delete() } } catch (_: Exception) { ok = false }
        }
        return ok
    }
}
