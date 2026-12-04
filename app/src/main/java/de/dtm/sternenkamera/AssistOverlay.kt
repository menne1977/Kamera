package de.dtm.sternenkamera

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.View
import kotlin.math.*

/** Bildschirm-Hilfen: Fokus-Peaking, Zebra, Histogramm, Wasserwaage, Fokus-Rahmen, Panorama-Führung */
class AssistOverlay(c: Context, private val tex: View, private val topBar: View, private val bottomBar: View) : View(c) {

    class PanoUi(val rel: Float, val next: Float, val done: Int, val total: Int, val pitchDiff: Float, val msg: String)

    var analysis: Processing.Analysis? = null
    var showPeak = false
    var showZebra = false
    var showHist = false
    var showLevel = false
    var upX = 0f
    var upY = 1f
    var focusX = -1f
    var focusY = -1f
    var focusUntil = 0L
    var lockText = ""
    var pano: PanoUi? = null
    var cropAspect = 0f       // Breite/Höhe im Hochformat, 0 = kein Rahmen
    var vignette = false

    private val dp = resources.displayMetrics.density
    private val peakPaint = Paint().apply { color = Color.rgb(255, 40, 90); strokeCap = Paint.Cap.SQUARE }
    private val zebraPaint = Paint().apply { color = Color.argb(170, 255, 255, 0); strokeCap = Paint.Cap.SQUARE }
    private val histBg = Paint().apply { color = Color.argb(120, 0, 0, 0) }
    private val histPaint = Paint().apply { color = Color.argb(220, 255, 255, 255) }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2.5f * dp; style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 14f * dp; textAlign = Paint.Align.CENTER
        setShadowLayer(4f, 0f, 0f, Color.BLACK)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private var pts = FloatArray(0)

    private val shade = Paint().apply { color = Color.argb(150, 0, 0, 0) }
    private val frame = Paint().apply { color = Color.argb(200, 255, 255, 255); style = Paint.Style.STROKE; strokeWidth = 2f }
    private val vigPaint = Paint()

    override fun onDraw(cv: Canvas) {
        val tx = tex.x; val ty = tex.y; val tw = tex.width.toFloat(); val th = tex.height.toFloat()
        if (vignette && tw > 0) {
            vigPaint.shader = RadialGradient(tx + tw / 2, ty + th / 2, hypot(tw, th) / 2,
                intArrayOf(0, 0, Color.argb(150, 0, 0, 0)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            cv.drawRect(tx, ty, tx + tw, ty + th, vigPaint)
        }
        if (cropAspect > 0f && tw > 0) {
            // Zuschnitt-Rahmen: außen abdunkeln
            var cw = tw; var ch = th
            if (tw / th > cropAspect) cw = th * cropAspect else ch = tw / cropAspect
            val l = tx + (tw - cw) / 2; val t = ty + (th - ch) / 2
            cv.drawRect(tx, ty, tx + tw, t, shade)
            cv.drawRect(tx, t + ch, tx + tw, ty + th, shade)
            cv.drawRect(tx, t, l, t + ch, shade)
            cv.drawRect(l + cw, t, tx + tw, t + ch, shade)
            cv.drawRect(l, t, l + cw, t + ch, frame)
        }
        val a = analysis
        if (a != null && tw > 0) {
            val sx = tw / a.w; val sy = th / a.h
            if (showZebra && a.zebraCount > 0) {
                zebraPaint.strokeWidth = max(sx, sy)
                drawIdx(cv, a.zebra, a.zebraCount, a.w, tx, ty, sx, sy, zebraPaint, true)
            }
            if (showPeak && a.peakCount > 0) {
                peakPaint.strokeWidth = max(sx, sy) * 1.1f
                drawIdx(cv, a.peak, a.peakCount, a.w, tx, ty, sx, sy, peakPaint, false)
            }
            if (showHist) {
                val bw = 128 * dp; val bh = 56 * dp
                val left = width - bw - 10 * dp; val top = topBar.height + 10 * dp
                cv.drawRoundRect(left, top, left + bw, top + bh, 6 * dp, 6 * dp, histBg)
                val colW = bw / 64
                for (i in 0 until 64) {
                    val hgt = (a.hist[i].toFloat() / a.histMax) * (bh - 6 * dp)
                    cv.drawRect(left + i * colW, top + bh - 3 * dp - hgt, left + (i + 1) * colW, top + bh - 3 * dp, histPaint)
                }
            }
        }
        // Wasserwaage
        val cx = width / 2f
        val cy = (topBar.height + (height - bottomBar.height)) / 2f
        if (showLevel && pano == null) {
            // Horizont senkrecht zu "oben" (Bildschirm: y nach unten)
            val len = width * 0.22f
            val n = sqrt(upX * upX + upY * upY).coerceAtLeast(0.001f)
            val hx = upY / n; val hy = upX / n
            val deg = Math.toDegrees(atan2(upX.toDouble(), upY.toDouble())).toFloat()
            val ok = abs(deg) < 1f
            line.color = if (ok) Color.rgb(80, 230, 120) else Color.argb(220, 255, 255, 255)
            cv.drawLine(cx - hx * len, cy - hy * len, cx + hx * len, cy + hy * len, line)
            cv.drawLine(cx - len * 1.25f, cy, cx - len * 1.1f, cy, line)
            cv.drawLine(cx + len * 1.1f, cy, cx + len * 1.25f, cy, line)
            if (!ok && abs(deg) < 45) cv.drawText("%.1f°".format(deg), cx, cy - 12 * dp, text)
        }
        // Fokus-Rahmen
        if (focusX >= 0 && SystemClock.uptimeMillis() < focusUntil) {
            line.color = Color.rgb(255, 196, 64)
            val s = 34 * dp
            cv.drawRect(focusX - s, focusY - s, focusX + s, focusY + s, line)
            postInvalidateDelayed(100)
        }
        if (lockText.isNotEmpty()) {
            text.color = Color.rgb(255, 196, 64)
            cv.drawText(lockText, cx, topBar.height + 28 * dp, text)
            text.color = Color.WHITE
        }
        // Panorama-Führung
        val p = pano
        if (p != null) {
            val r = 30 * dp
            val pxPerDeg = 9 * dp
            line.color = Color.WHITE
            cv.drawCircle(cx, cy, r, line)
            val dx = ((p.next - p.rel) * pxPerDeg).coerceIn(-width / 2f + r, width / 2f - r)
            val dy = (p.pitchDiff * pxPerDeg).coerceIn(-height / 3f, height / 3f)
            val aligned = abs(p.next - p.rel) < 2f && abs(p.pitchDiff) < 4f
            fill.color = if (aligned) Color.rgb(80, 230, 120) else Color.rgb(255, 196, 64)
            cv.drawCircle(cx + dx, cy + dy, r * 0.55f, fill)
            if (dx > r * 2) {
                // Pfeil nach rechts
                val ay = cy; val ax = cx + r * 1.6f
                cv.drawLine(ax, ay, ax + 26 * dp, ay, line)
                cv.drawLine(ax + 26 * dp, ay, ax + 16 * dp, ay - 10 * dp, line)
                cv.drawLine(ax + 26 * dp, ay, ax + 16 * dp, ay + 10 * dp, line)
            }
            // Fortschritt
            val bw = width * 0.7f; val left = (width - bw) / 2; val top = topBar.height + 40 * dp
            fill.color = Color.argb(120, 255, 255, 255)
            cv.drawRect(left, top, left + bw, top + 8 * dp, fill)
            fill.color = Color.rgb(80, 230, 120)
            cv.drawRect(left, top, left + bw * p.done / max(1, p.total), top + 8 * dp, fill)
            cv.drawText("${p.done} / ${p.total}  ·  ${p.msg}", cx, top + 30 * dp, text)
        }
    }

    private fun drawIdx(cv: Canvas, idx: IntArray, count: Int, aw: Int, tx: Float, ty: Float, sx: Float, sy: Float,
                        paint: Paint, stripes: Boolean) {
        if (pts.size < count * 2) pts = FloatArray(count * 2)
        var k = 0
        for (q in 0 until count) {
            val i = idx[q]
            val x = i % aw; val y = i / aw
            if (stripes && ((x + y) % 4) >= 2) continue
            pts[k++] = tx + (x + 0.5f) * sx
            pts[k++] = ty + (y + 0.5f) * sy
        }
        cv.drawPoints(pts, 0, k, paint)
    }
}
