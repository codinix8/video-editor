package de.codinix.videoeditor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration

/**
 * Zuschnitt-Leiste für ein Segment: Filmstreifen mit zwei großen Griffen (Anfang/Ende).
 * Der Griff folgt dem Finger 1:1; zieht man den Finger nach oben vom Streifen weg,
 * wird die Bewegung feiner (wie Apples Scrubber). Zeiten über den Griffen, Haptik je Zehntel.
 */
class TrimBarView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var srcDurationMs = 1L
        set(v) { field = v.coerceAtLeast(1); invalidate() }
    var inMs = 0L
        set(v) { field = v; invalidate() }
    var outMs = 0L
        set(v) { field = v; invalidate() }
    var thumbnails: List<Bitmap> = emptyList()
        set(v) { field = v; invalidate() }

    /** Mindestlänge, die übrig bleiben muss. */
    var minLengthMs = 500L

    /** Wird während des Ziehens aufgerufen: (inMs, outMs, aktiver Griff 0=Anfang 1=Ende). */
    var onChange: ((Long, Long, Int) -> Unit)? = null
    var onDragStart: ((Int) -> Unit)? = null
    var onDragEnd: ((Long, Long) -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private val handleW = 28 * dp
    private val labelH = 26 * dp
    private val radius = 10 * dp
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val dim = Paint().apply { color = 0x99000000.toInt() }
    private val frame = Paint().apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 3 * dp }
    private val handle = Paint().apply { color = Color.WHITE }
    private val grip = Paint().apply { color = 0xFF2A2A34.toInt(); strokeWidth = 2 * dp; strokeCap = Paint.Cap.ROUND }
    private val labelBg = Paint().apply { color = 0xE6000000.toInt() }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 13 * resources.displayMetrics.scaledDensity; typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER; fontFeatureSettings = "tnum"
    }
    private val bg = Paint().apply { color = 0xFF1C1D26.toInt() }

    private var active = -1          // 0 Anfang, 1 Ende
    private var downX = 0f; private var downY = 0f
    private var grabOffset = 0f      // Abstand Finger ↔ Griffkante beim Anfassen
    private var lastTickMs = -1L
    private var dragging = false

    private val stripTop get() = labelH
    private val stripBottom get() = height.toFloat()
    private val stripLeft get() = handleW
    private val stripRight get() = width - handleW

    private fun xOf(ms: Long) = stripLeft + (stripRight - stripLeft) * ms / srcDurationMs.toFloat()
    private fun msOf(x: Float) = ((x - stripLeft) / (stripRight - stripLeft) * srcDurationMs).toLong().coerceIn(0, srcDurationMs)

    override fun onDraw(c: Canvas) {
        val top = stripTop; val bottom = stripBottom
        c.drawRoundRect(RectF(stripLeft, top, stripRight, bottom), radius, radius, bg)
        // Filmstreifen
        if (thumbnails.isNotEmpty()) {
            val w = (stripRight - stripLeft) / thumbnails.size
            thumbnails.forEachIndexed { i, b ->
                val dst = RectF(stripLeft + i * w, top, stripLeft + (i + 1) * w, bottom)
                c.drawBitmap(b, null, dst, null)
            }
        }
        // Abgeschnittene Bereiche abdunkeln
        val xi = xOf(inMs); val xo = xOf(outMs)
        c.drawRect(stripLeft, top, xi, bottom, dim)
        c.drawRect(xo, top, stripRight, bottom, dim)
        // Rahmen um den behaltenen Teil
        c.drawRect(xi, top + frame.strokeWidth / 2, xo, bottom - frame.strokeWidth / 2, frame)
        // Griffe
        drawHandle(c, xi - handleW, xi, top, bottom, left = true)
        drawHandle(c, xo, xo + handleW, top, bottom, left = false)
        // Zeiten
        drawLabel(c, xi - handleW / 2, fmt(inMs))
        drawLabel(c, xo + handleW / 2, fmt(outMs))
    }

    private fun drawHandle(c: Canvas, l: Float, r: Float, top: Float, bottom: Float, left: Boolean) {
        val rr = RectF(l, top, r, bottom)
        val path = android.graphics.Path().apply {
            addRoundRect(rr, if (left) floatArrayOf(radius, radius, 0f, 0f, 0f, 0f, radius, radius) else floatArrayOf(0f, 0f, radius, radius, radius, radius, 0f, 0f), android.graphics.Path.Direction.CW)
        }
        c.drawPath(path, handle)
        val cx = (l + r) / 2; val cy = (top + bottom) / 2
        c.drawLine(cx - 3 * dp, cy - 10 * dp, cx - 3 * dp, cy + 10 * dp, grip)
        c.drawLine(cx + 3 * dp, cy - 10 * dp, cx + 3 * dp, cy + 10 * dp, grip)
    }

    private fun drawLabel(c: Canvas, cx: Float, text: String) {
        val w = label.measureText(text) + 16 * dp
        val x = cx.coerceIn(w / 2, width - w / 2)
        c.drawRoundRect(RectF(x - w / 2, 0f, x + w / 2, labelH - 4 * dp), 6 * dp, 6 * dp, labelBg)
        c.drawText(text, x, labelH - 11 * dp, label)
    }

    private fun fmt(ms: Long): String {
        val s = ms / 1000; val t = (ms % 1000) / 100
        return "%d:%02d.%d".format(s / 60, s % 60, t)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y
                val xi = xOf(inMs); val xo = xOf(outMs)
                // Großzügige Trefferfläche (44 dp) um jeden Griff; näherer Griff gewinnt
                val di = kotlin.math.abs(e.x - (xi - handleW / 2)); val doo = kotlin.math.abs(e.x - (xo + handleW / 2))
                active = when {
                    di <= 22 * dp && di <= doo -> 0
                    doo <= 22 * dp -> 1
                    else -> -1
                }
                if (active < 0) return false
                grabOffset = e.x - (if (active == 0) xi else xo)
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (active < 0) return false
                if (!dragging) {
                    if (kotlin.math.abs(e.x - downX) < touchSlop) return true
                    dragging = true; onDragStart?.invoke(active)
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                // Feinsteuerung: je weiter der Finger über dem Streifen, desto langsamer
                val lift = (stripTop - e.y).coerceAtLeast(0f)
                val fine = 1f / (1f + lift / (60 * dp))
                val base = if (active == 0) xOf(inMs) else xOf(outMs)
                val target = base + ((e.x - grabOffset) - base) * fine
                val ms = msOf(target)
                if (active == 0) inMs = ms.coerceIn(0, outMs - minLengthMs)
                else outMs = ms.coerceIn(inMs + minLengthMs, srcDurationMs)
                val tick = (if (active == 0) inMs else outMs) / 100
                if (tick != lastTickMs) { lastTickMs = tick; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                onChange?.invoke(inMs, outMs, active)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (active >= 0) { if (dragging) onDragEnd?.invoke(inMs, outMs); active = -1; dragging = false }
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(e)
    }
}
