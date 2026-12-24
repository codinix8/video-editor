package de.codinix.videoeditor

import de.codinix.videoeditor.overlay.VideoOverlay
import de.codinix.videoeditor.whisper.Caption

/**
 * Rechnet zeitgebundene Daten um, wenn Segmente umgeordnet oder gelöscht werden.
 *
 * [oldDurations] = Dauern der Segmente in alter Reihenfolge, [newOrder] = alte Indizes in
 * neuer Reihenfolge (fehlende Indizes = gelöscht). Alles außerhalb der behaltenen Segmente
 * fällt weg; innerhalb eines Segments verschiebt sich die Zeit um eine Konstante.
 */
class TimelineRemap private constructor(private val spans: List<Span>, private val oldTotal: Long) {

    private class Span(val oldStart: Long, val oldEnd: Long, val newStart: Long)

    constructor(oldDurations: List<Long>, newOrder: List<Int>) : this(buildSpans(oldDurations, newOrder), oldDurations.sum())

    companion object {
        private fun buildSpans(oldDurations: List<Long>, newOrder: List<Int>): List<Span> {
            val oldStarts = LongArray(oldDurations.size)
            var acc = 0L
            oldDurations.forEachIndexed { i, d -> oldStarts[i] = acc; acc += d }
            var newAcc = 0L
            return newOrder.map { i ->
                val sp = Span(oldStarts[i], oldStarts[i] + oldDurations[i], newAcc)
                newAcc += oldDurations[i]
                sp
            }
        }

        /**
         * Zuschnitt: Segment [index] wird vorn um [cutStartMs] und hinten um [cutEndMs] gekürzt,
         * alle anderen Segmente bleiben. Zeiten in den weggeschnittenen Bereichen fallen weg.
         */
        fun trim(oldDurations: List<Long>, index: Int, cutStartMs: Long, cutEndMs: Long): TimelineRemap {
            var acc = 0L; var newAcc = 0L
            val spans = oldDurations.mapIndexed { i, d ->
                val start = acc + if (i == index) cutStartMs else 0L
                val end = acc + d - if (i == index) cutEndMs else 0L
                val sp = Span(start, end, newAcc)
                newAcc += end - start; acc += d
                sp
            }
            return TimelineRemap(spans, acc)
        }

        /**
         * Eine Vorlage von [lenMs] wird bei [atMs] eingeschoben. Normale Spuren (Overlay, Kachel) pausieren darin und
         * laufen danach an derselben Stelle weiter; [continuous] (Hintergrundmusik) läuft durch, nur spätere
         * Ereignisse verschieben sich.
         */
        fun insertGap(events: List<VideoOverlay.Event>, atMs: Long, lenMs: Long, continuous: Boolean): List<VideoOverlay.Event> {
            if (continuous) return events.map { it.copy(atMs = shiftContinuous(it.atMs, atMs, lenMs)) }
            val before = events.filter { it.atMs < atMs }
            val after = events.filter { it.atMs >= atMs }.map { it.copy(atMs = it.atMs + lenMs) }
            val state = before.lastOrNull()
            if (state == null || !state.playing) return before + after
            val resume = if (after.firstOrNull()?.atMs == atMs + lenMs) emptyList() else listOf(VideoOverlay.Event(atMs + lenMs, state.gain, true))
            return before + VideoOverlay.Event(atMs, state.gain, false) + resume + after
        }

        /** Musik, die ganz am Anfang beginnt, beginnt auch vor einer vorangestellten Vorlage bei 0. */
        fun shiftContinuous(ms: Long, atMs: Long, lenMs: Long): Long = if (ms > atMs || (ms == atMs && atMs > 0)) ms + lenMs else ms

        /** Quellposition zur Zeit [atMs] laut Protokoll (mit Sprüngen). */
        fun sourcePosAt(events: List<VideoOverlay.Event>, durationMs: Long, atMs: Long): Long {
            var pos = 0L
            for (i in events.indices) {
                val from = events[i].atMs
                if (from >= atMs) break
                events[i].seekMs?.let { pos = it }
                val to = if (i + 1 < events.size) minOf(events[i + 1].atMs, atMs) else atMs
                if (events[i].playing && to > from) pos += to - from
            }
            return if (durationMs > 0) pos % durationMs else pos
        }
    }

    val totalMs: Long get() = spans.lastOrNull()?.let { it.newStart + (it.oldEnd - it.oldStart) } ?: 0L

    /** Neue Zeit für eine alte Zeit oder null, wenn sie in einem gelöschten Segment lag. */
    fun map(oldMs: Long): Long? {
        for (sp in spans) if (oldMs >= sp.oldStart && oldMs < sp.oldEnd) return sp.newStart + (oldMs - sp.oldStart)
        // Genau am Ende der letzten Aufnahme
        spans.lastOrNull()?.let { if (oldMs == it.oldEnd) return it.newStart + (it.oldEnd - it.oldStart) }
        return null
    }

    fun captions(list: List<Caption>): List<Caption> = list.mapNotNull { c ->
        val sp = spans.firstOrNull { c.startMs >= it.oldStart && c.startMs < it.oldEnd } ?: return@mapNotNull null
        val d = sp.newStart - sp.oldStart
        // Block bleibt in seinem Segment: Ende höchstens am neuen Segmentende
        val segEndNew = sp.newStart + (sp.oldEnd - sp.oldStart)
        val newEnd = minOf(c.endMs + d, segEndNew - 20).coerceAtLeast(c.startMs + d + 300)
        c.copy(startMs = c.startMs + d, endMs = newEnd,
            words = c.words.map { it.copy(startMs = it.startMs + d, endMs = minOf(it.endMs + d, newEnd)) })
    }.sortedBy { it.startMs }

    /**
     * Ton-Protokoll umrechnen. Pro neuem Segment: Zustand am alten Segmentanfang (Lautstärke,
     * läuft/pausiert, Quellposition) als Startereignis mit Sprung, dann die Ereignisse des
     * Segments verschoben. [endMs] = altes Ende der Spur (Overlay entfernt) oder null.
     */
    fun timeline(events: List<VideoOverlay.Event>, durationMs: Long, endMs: Long?): List<VideoOverlay.Event> {
        if (events.isEmpty()) return events
        val out = ArrayList<VideoOverlay.Event>()
        for (sp in spans) {
            val len = sp.oldEnd - sp.oldStart
            // Zustand am alten Segmentanfang
            val before = events.filter { it.atMs <= sp.oldStart }
            val active = before.isNotEmpty() && (endMs == null || sp.oldStart < endMs)
            if (active) {
                val st = before.last()
                out.add(VideoOverlay.Event(sp.newStart, st.gain, st.playing, sourcePosAt(events, durationMs, sp.oldStart)))
            } else if (out.isNotEmpty()) {
                out.add(VideoOverlay.Event(sp.newStart, 0f, false))
            }
            // Ereignisse innerhalb des Segments
            events.filter { it.atMs > sp.oldStart && it.atMs < sp.oldEnd }.forEach { e ->
                if (endMs == null || e.atMs < endMs)
                    out.add(VideoOverlay.Event(sp.newStart + (e.atMs - sp.oldStart), e.gain, e.playing, e.seekMs))
            }
            // Spurende innerhalb des Segments
            if (endMs != null && endMs > sp.oldStart && endMs < sp.oldEnd) {
                out.add(VideoOverlay.Event(sp.newStart + (endMs - sp.oldStart), 0f, false))
            }
            if (len <= 0) continue
        }
        // Aktuellen Stand am Ende erhalten (z. B. Vorlage steht hinten: Overlay läuft bei der nächsten Aufnahme weiter)
        if (endMs == null && out.isNotEmpty() && out.last().playing != events.last().playing)
            out.add(VideoOverlay.Event(totalMs, events.last().gain, events.last().playing, sourcePosAt(events, durationMs, oldTotal)))
        // Führende „inaktiv“-Einträge entfernen
        while (out.isNotEmpty() && !out.first().playing && out.first().gain == 0f) out.removeAt(0)
        return out
    }
}
