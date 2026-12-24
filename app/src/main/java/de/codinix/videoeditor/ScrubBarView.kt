package de.codinix.videoeditor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import java.util.Locale

/**
 * Spulleiste der Review: Segmente als Blöcke, Abspielkopf, Zeitangaben. Ziehen spult,
 * Tippen auf ein Segment springt an dessen Anfang. Beim Halten ohne Bewegung wird das
 * Spulen feiner (Verhältnis Fingerweg → Zeit sinkt), um in langen Videos zu treffen.
 * Zwei Finger zoomen die Leiste (bis 12×), damit kurze Segmente in langen Videos greifbar
 * bleiben; der sichtbare Ausschnitt folgt dem Abspielkopf. Tippen setzt erst beim Loslassen,
 * damit der Beginn einer Zoom-Geste nicht springt.
 */
class ScrubBarView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var segmentsMs: List<Long> = emptyList()
        set(v) { field = v; clampView(); invalidate() }
    /** Name je Segment, wenn es aus einer Vorlage stammt, sonst null. */
    var templateNames: List<String?> = emptyList()
        set(v) { if (field != v) { field = v; invalidate() } }
    private fun isTemplate(i: Int) = templateNames.getOrNull(i) != null
    var positionMs: Long = 0
        set(v) { if (!scrubbing) { field = v; ensureVisible(v); invalidate() } }

    /** Zoomfaktor (1 = ganzes Video sichtbar) und Beginn des sichtbaren Ausschnitts. */
    private var zoom = 1f
    private var viewStartMs = 0L
    private val visibleMs: Long get() = (total / zoom).toLong().coerceAtLeast(1000L)
    private fun msToX(ms: Long): Float = (ms - viewStartMs).toFloat() / visibleMs * width
    private fun xToMs(x: Float): Long = viewStartMs + (x / width * visibleMs).toLong()
    private fun clampView() { viewStartMs = viewStartMs.coerceIn(0L, (total - visibleMs).coerceAtLeast(0L)) }
    private fun ensureVisible(ms: Long) {
        if (zoom <= 1f) { viewStartMs = 0; return }
        val margin = visibleMs / 10
        if (ms < viewStartMs + margin || ms > viewStartMs + visibleMs - margin) viewStartMs = ms - visibleMs / 2
        clampView()
    }
    private var scaling = false
    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            scaling = true; longPressPending = false; removeCallbacks(longPress); dragging = -1
            if (scrubbing) { scrubbing = false; onScrubEnd?.invoke(positionMs) }
            return true
        }
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val focusMs = xToMs(d.focusX)
            zoom = (zoom * d.scaleFactor).coerceIn(1f, 12f)
            if (zoom < 1.05f) zoom = 1f
            viewStartMs = focusMs - (d.focusX / width * visibleMs).toLong()
            clampView(); invalidate(); return true
        }
        override fun onScaleEnd(d: ScaleGestureDetector) { scaling = false }
    })

    /** Während des Ziehens: neue Position (ms). */
    var onScrub: ((Long) -> Unit)? = null
    var onScrubStart: (() -> Unit)? = null
    var onScrubEnd: ((Long) -> Unit)? = null
    /** Segment [from] vor Position [to] einordnen (Indizes der alten Liste). */
    var onReorder: ((Int, Int) -> Unit)? = null
    var onDelete: ((Int) -> Unit)? = null

    private var dragging = -1          // Index des angehobenen Segments
    private var dragX = 0f
    private var dragY = 0f
    private var downX = 0f
    private var downY = 0f
    private var longPressPending = false
    private val longPress = Runnable {
        val idx = segmentAt(downX)
        if (idx >= 0) {
            dragging = idx; dragX = downX; dragY = downY; scrubbing = false
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            onScrubEnd?.invoke(positionMs)
            invalidate()
        }
    }
    private val trashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF3B4E.toInt() }

    private fun segmentAt(x: Float): Int {
        var acc = 0L
        segmentsMs.forEachIndexed { i, ms -> val x0 = msToX(acc); val x1 = msToX(acc + ms); if (x >= x0 && x < x1) return i; acc += ms }
        return -1
    }

    /** Einfügeposition (0..n) für die aktuelle Zieh-X. */
    private fun insertIndexAt(x: Float): Int {
        var acc = 0L
        segmentsMs.forEachIndexed { i, ms ->
            if (x < msToX(acc + ms / 2)) return i
            acc += ms
        }
        return segmentsMs.size
    }
    private val inTrash: Boolean get() = dragging >= 0 &&
        kotlin.math.hypot(dragX - trashCx, dragY - trashCy) < trashR * 1.6f

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66FFFFFF }
    private val segPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF.toInt() }
    private val playedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF3B4E.toInt() }
    private val templatePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = TEMPLATE_COLOR }
    private val templatePlayedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = TEMPLATE_PLAYED_COLOR }
    private val namePaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 11f * resources.displayMetrics.density; typeface = android.graphics.Typeface.DEFAULT_BOLD
        setShadowLayer(3f, 0f, 0f, 0xFF3A2A66.toInt())
    }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 12f * resources.displayMetrics.density
        setShadowLayer(4f, 0f, 0f, Color.BLACK)
    }
    private val rect = RectF()

    private var scrubbing = false
    private var scrubPos = 0L
    private var lastX = 0f
    private var fine = 1f
    private var lastMoveAt = 0L

    private val total get() = segmentsMs.sum().coerceAtLeast(1)
    private val dp get() = resources.displayMetrics.density
    /** Die Leiste liegt in den unteren 56 dp; darüber ist Platz für Ziehen und Papierkorb. */
    private val barTop get() = height - 32f * dp
    private val barBottom get() = height - 12f * dp
    private val trashCx get() = width / 2f
    private val trashCy get() = 40f * dp
    private val trashR get() = 26f * dp

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val pos = if (scrubbing) scrubPos else positionMs
        if (dragging >= 0) { drawReorder(canvas); return }
        val r = (barBottom - barTop) / 2
        rect.set(0f, barTop, w, barBottom)
        canvas.drawRoundRect(rect, r, r, trackPaint)

        val gap = 3f * resources.displayMetrics.density
        var acc = 0L
        canvas.save(); canvas.clipRect(0f, barTop - 8f, w, barBottom + 8f)
        segmentsMs.forEachIndexed { i, ms ->
            val x0 = msToX(acc); val x1 = msToX(acc + ms)
            rect.set(x0, barTop, (x1 - gap).coerceAtLeast(x0 + 1f), barBottom)
            canvas.drawRoundRect(rect, r, r, if (isTemplate(i)) templatePaint else segPaint)
            acc += ms
        }
        // Abgespielter Anteil
        val px = msToX(pos).coerceIn(0f, w)
        canvas.clipRect(0f, barTop, px, barBottom)
        acc = 0L
        segmentsMs.forEachIndexed { i, ms ->
            val x0 = msToX(acc); val x1 = msToX(acc + ms)
            rect.set(x0, barTop, (x1 - gap).coerceAtLeast(x0 + 1f), barBottom)
            canvas.drawRoundRect(rect, r, r, if (isTemplate(i)) templatePlayedPaint else playedPaint)
            acc += ms
        }
        canvas.restore()
        // Namen der Vorlagen
        acc = 0L
        segmentsMs.forEachIndexed { i, ms ->
            val x0 = msToX(acc).coerceAtLeast(0f); val x1 = (msToX(acc + ms) - gap).coerceAtMost(w)
            templateNames.getOrNull(i)?.takeIf { x1 - x0 > 26f * dp }?.let { name ->
                val t = android.text.TextUtils.ellipsize(name, namePaint, x1 - x0 - 10f * dp, android.text.TextUtils.TruncateAt.END).toString()
                canvas.drawText(t, (x0 + x1 - namePaint.measureText(t)) / 2, (barTop + barBottom) / 2 - (namePaint.ascent() + namePaint.descent()) / 2, namePaint)
            }
            acc += ms
        }
        // Abspielkopf
        val headW = 4f * resources.displayMetrics.density
        rect.set(px - headW / 2, barTop - 6f, px + headW / 2, barBottom + 6f)
        canvas.drawRoundRect(rect, headW / 2, headW / 2, headPaint)
        // Zeiten
        val y = barTop - 8f * resources.displayMetrics.density
        canvas.drawText(fmt(pos), 0f, y, textPaint)
        val totalText = fmt(total)
        canvas.drawText(totalText, w - textPaint.measureText(totalText), y, textPaint)
        if (scrubbing && fine < 1f) {
            val hint = context.getString(R.string.fine_scrub)
            canvas.drawText(hint, (w - textPaint.measureText(hint)) / 2, y, textPaint)
        } else if (zoom > 1f) {
            val hint = String.format(Locale.ROOT, "%.1f×", zoom)
            canvas.drawText(hint, (w - textPaint.measureText(hint)) / 2, y, textPaint)
        }
    }

    private fun drawReorder(canvas: Canvas) {
        val w = width.toFloat()
        val r = (barBottom - barTop) / 2
        val gap = 3f * dp
        val dragMs = segmentsMs[dragging]
        val dragLen = dragMs.toFloat() / visibleMs * w
        val insert = insertIndexAt(dragX)
        var acc = 0L
        var placed = false
        canvas.save(); canvas.clipRect(0f, barTop - 8f, w, barBottom + 8f)
        segmentsMs.forEachIndexed { i, ms ->
            if (i == dragging) return@forEachIndexed
            if (!placed && i >= insert) { acc += dragMs; placed = true }   // Lücke für das angehobene Segment
            val x0 = msToX(acc); val x1 = msToX(acc + ms)
            rect.set(x0, barTop, (x1 - gap).coerceAtLeast(x0 + 1f), barBottom)
            canvas.drawRoundRect(rect, r, r, if (isTemplate(i)) templatePaint else segPaint)
            acc += ms
        }
        canvas.restore()
        // Papierkorb oben mit Abstand zur Leiste
        val over = inTrash
        canvas.drawCircle(trashCx, trashCy, trashR * (if (over) 1.2f else 1f), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (over) 0xFFFF3B4E.toInt() else 0x99000000.toInt() })
        drawTrashIcon(canvas, trashCx, trashCy, trashR * 0.55f)
        // Angehobenes Segment folgt dem Finger, deutlich vergrößert
        val hh = (barBottom - barTop) * 0.9f
        val len = dragLen.coerceAtLeast(40f * dp)
        rect.set(dragX - len / 2, dragY - hh, dragX + len / 2, dragY + hh)
        canvas.drawRoundRect(rect, hh, hh, if (over) trashPaint else if (isTemplate(dragging)) templatePlayedPaint else playedPaint)
        val hint = if (over) context.getString(R.string.drop_delete) else context.getString(R.string.drag_hint)
        canvas.drawText(hint, (w - textPaint.measureText(hint)) / 2, barTop - 10f * dp, textPaint)
    }

    private fun drawTrashIcon(canvas: Canvas, cx: Float, cy: Float, s: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2.2f * dp; strokeCap = Paint.Cap.ROUND }
        // Deckel, Körper, Streifen
        canvas.drawLine(cx - s, cy - s * 0.65f, cx + s, cy - s * 0.65f, p)
        canvas.drawLine(cx - s * 0.35f, cy - s * 0.65f, cx - s * 0.25f, cy - s * 0.95f, p)
        canvas.drawLine(cx + s * 0.35f, cy - s * 0.65f, cx + s * 0.25f, cy - s * 0.95f, p)
        canvas.drawLine(cx - s * 0.25f, cy - s * 0.95f, cx + s * 0.25f, cy - s * 0.95f, p)
        val body = RectF(cx - s * 0.75f, cy - s * 0.65f, cx + s * 0.75f, cy + s)
        canvas.drawRoundRect(body, s * 0.2f, s * 0.2f, p)
        canvas.drawLine(cx - s * 0.3f, cy - s * 0.3f, cx - s * 0.3f, cy + s * 0.7f, p)
        canvas.drawLine(cx + s * 0.3f, cy - s * 0.3f, cx + s * 0.3f, cy + s * 0.7f, p)
    }

    private fun fmt(ms: Long): String {
        val s = ms / 1000
        return String.format(Locale.GERMANY, "%d:%02d.%d", s / 60, s % 60, (ms % 1000) / 100)
    }

    /** Tippen springt erst beim Loslassen (oder bei der ersten Bewegung), nicht schon beim Aufsetzen. */
    private var scrubApplied = false
    /** Nach einer Zoom-Geste bleibt der letzte Finger wirkungslos, bis er abgehoben wird. */
    private var ignoreUntilUp = false
    private fun beginScrub() {
        if (scrubApplied) return
        scrubApplied = true; scrubbing = true
        onScrubStart?.invoke(); onScrub?.invoke(scrubPos)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.pointerCount > 1 || scaling) {
            scaleDetector.onTouchEvent(e)
            ignoreUntilUp = true
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { scaling = false; ignoreUntilUp = false }
            return true
        }
        if (ignoreUntilUp) {
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) ignoreUntilUp = false
            return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (e.y < barTop - 16f * dp) return false   // oberer Bereich gehört dem Video (Play/Pause)
                scaleDetector.onTouchEvent(e)
                downX = e.x; downY = e.y; dragging = -1
                if (segmentsMs.size >= 1) { longPressPending = true; postDelayed(longPress, 450) }
                scrubApplied = false; scrubbing = false; fine = 1f; lastX = e.x; lastMoveAt = System.currentTimeMillis()
                scrubPos = xToMs(e.x).coerceIn(0, total - 1)
                invalidate()
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging >= 0) { dragX = e.x; dragY = e.y; invalidate(); return true }
                val moved = kotlin.math.abs(e.x - downX) > 12f || kotlin.math.abs(e.y - downY) > 12f
                if (longPressPending && moved) { longPressPending = false; removeCallbacks(longPress) }
                if (!scrubApplied) { if (!moved) return true; beginScrub() }
                val now = System.currentTimeMillis()
                // Lange still gehalten → feiner
                if (now - lastMoveAt > 600 && fine > 0.2f) fine = if (fine > 0.5f) 0.35f else 0.15f
                val dx = e.x - lastX
                if (dx != 0f) {
                    scrubPos = (scrubPos + (dx / width * visibleMs * fine).toLong()).coerceIn(0, total - 1)
                    lastX = e.x; lastMoveAt = now
                    if (zoom > 1f) { val m = visibleMs / 10; if (scrubPos < viewStartMs + m || scrubPos > viewStartMs + visibleMs - m) { viewStartMs = scrubPos - visibleMs / 2; clampView() } }
                    onScrub?.invoke(scrubPos); invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                longPressPending = false; removeCallbacks(longPress)
                if (dragging >= 0) {
                    val wasInTrash = inTrash          // vor dem Zurücksetzen prüfen!
                    val from = dragging; dragging = -1
                    if (e.actionMasked == MotionEvent.ACTION_UP) {
                        if (wasInTrash) onDelete?.invoke(from)
                        else { val to = insertIndexAt(e.x); if (to != from && to != from + 1) onReorder?.invoke(from, to) }
                    }
                    invalidate()
                    return true
                }
                if (!scrubApplied) {
                    if (e.actionMasked != MotionEvent.ACTION_UP) { invalidate(); return true }
                    beginScrub()   // Tippen: jetzt springen
                }
                scrubbing = false
                positionMs = scrubPos
                onScrubEnd?.invoke(scrubPos)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    companion object {
        /** Vorlagen-Segmente: hell = noch nicht abgespielt, kräftig = abgespielt. */
        const val TEMPLATE_COLOR = 0xFFB69CFF.toInt()
        const val TEMPLATE_PLAYED_COLOR = 0xFF7A4DF0.toInt()
    }
}
