package de.dtm.sternenkamera

import android.graphics.*
import android.graphics.pdf.PdfDocument
import java.io.OutputStream
import kotlin.math.*

/** Dokumentenscanner: Blatt finden, entzerren, aufhellen, als PDF speichern; Fotokabine */
object Scan {
    val modeNames = arrayOf("Farbe", "Grau", "S/W Text", "Original")

    private fun lum(c: Int) = (((c shr 16) and 255) * 77 + ((c shr 8) and 255) * 150 + (c and 255) * 29) shr 8

    /** Ecken (oben-links, oben-rechts, unten-rechts, unten-links) normiert 0..1 oder null */
    fun detectQuad(b: Bitmap): FloatArray? {
        val sc = 120f / max(b.width, b.height)
        val w = max(8, (b.width * sc).toInt()); val h = max(8, (b.height * sc).toInt())
        val s = Bitmap.createScaledBitmap(b, w, h, true)
        val px = IntArray(w * h); s.getPixels(px, 0, w, 0, 0, w, h)
        if (s != b) s.recycle()
        val g = IntArray(w * h) { lum(px[it]) }
        // Otsu
        val hist = IntArray(256); for (v in g) hist[v]++
        val tot = w * h; var sum = 0L; for (i in 0..255) sum += i.toLong() * hist[i]
        var sb = 0L; var wb = 0; var best = 0.0; var thr = 128
        for (t in 0..255) {
            wb += hist[t]; if (wb == 0) continue
            val wf = tot - wb; if (wf == 0) break
            sb += t.toLong() * hist[t]
            val mb = sb.toDouble() / wb; val mf = (sum - sb).toDouble() / wf
            val v = wb.toDouble() * wf * (mb - mf) * (mb - mf)
            if (v > best) { best = v; thr = t }
        }
        for (inv in 0..1) {
            val mask = BooleanArray(w * h) { if (inv == 0) g[it] > thr else g[it] <= thr }
            // zusammenhängende Fläche, die der Mitte am nächsten liegt
            val comp = IntArray(w * h)
            var bestId = 0; var bestArea = 0; var id = 0
            val stack = IntArray(w * h)
            for (start in 0 until w * h) {
                if (!mask[start] || comp[start] != 0) continue
                id++
                var sp = 0; stack[sp++] = start; comp[start] = id
                var area = 0; var cxs = 0L; var cys = 0L
                while (sp > 0) {
                    val i = stack[--sp]; area++
                    val x = i % w; val y = i / w; cxs += x; cys += y
                    if (x > 0 && mask[i - 1] && comp[i - 1] == 0) { comp[i - 1] = id; stack[sp++] = i - 1 }
                    if (x < w - 1 && mask[i + 1] && comp[i + 1] == 0) { comp[i + 1] = id; stack[sp++] = i + 1 }
                    if (y > 0 && mask[i - w] && comp[i - w] == 0) { comp[i - w] = id; stack[sp++] = i - w }
                    if (y < h - 1 && mask[i + w] && comp[i + w] == 0) { comp[i + w] = id; stack[sp++] = i + w }
                }
                val cx = cxs / area.toFloat(); val cy = cys / area.toFloat()
                val central = abs(cx - w / 2f) < w * 0.3f && abs(cy - h / 2f) < h * 0.3f
                if (central && area > bestArea) { bestArea = area; bestId = id }
            }
            if (bestId == 0 || bestArea < tot * 0.12 || bestArea > tot * 0.97) continue
            var tl = Int.MAX_VALUE; var br = Int.MIN_VALUE; var tr = Int.MIN_VALUE; var bl = Int.MAX_VALUE
            var ptl = 0; var pbr = 0; var ptr = 0; var pbl = 0
            for (i in 0 until w * h) {
                if (comp[i] != bestId) continue
                val x = i % w; val y = i / w
                if (x + y < tl) { tl = x + y; ptl = i }
                if (x + y > br) { br = x + y; pbr = i }
                if (x - y > tr) { tr = x - y; ptr = i }
                if (x - y < bl) { bl = x - y; pbl = i }
            }
            val q = floatArrayOf(
                (ptl % w) / (w - 1f), (ptl / w) / (h - 1f), (ptr % w) / (w - 1f), (ptr / w) / (h - 1f),
                (pbr % w) / (w - 1f), (pbr / w) / (h - 1f), (pbl % w) / (w - 1f), (pbl / w) / (h - 1f))
            // Fläche des Vierecks prüfen
            var a = 0f
            for (k in 0 until 4) { val k2 = (k + 1) % 4; a += q[2 * k] * q[2 * k2 + 1] - q[2 * k2] * q[2 * k + 1] }
            if (abs(a) / 2f > 0.1f) return q
        }
        return null
    }

    fun process(src: Bitmap, quad: FloatArray?, mode: Int): Bitmap {
        var out = src
        if (quad != null) {
            val w = src.width.toFloat(); val h = src.height.toFloat()
            val p = FloatArray(8) { if (it % 2 == 0) quad[it] * w else quad[it] * h }
            val top = hypot(p[2] - p[0], p[3] - p[1]); val bot = hypot(p[4] - p[6], p[5] - p[7])
            val lef = hypot(p[6] - p[0], p[7] - p[1]); val rig = hypot(p[4] - p[2], p[5] - p[3])
            var dw = (top + bot) / 2f; var dh = (lef + rig) / 2f
            val k = min(1f, 3200f / max(dw, dh)); dw *= k; dh *= k
            val dst = floatArrayOf(0f, 0f, dw, 0f, dw, dh, 0f, dh)
            val m = Matrix(); m.setPolyToPoly(p, 0, dst, 0, 4)
            val o = Bitmap.createBitmap(max(2, dw.toInt()), max(2, dh.toInt()), Bitmap.Config.ARGB_8888)
            Canvas(o).drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            out = o
            if (src != o) src.recycle()
        }
        if (mode == 3) return out
        val w = out.width; val h = out.height
        val px = IntArray(w * h); out.getPixels(px, 0, w, 0, 0, w, h)
        if (mode == 2) {
            val g = IntArray(w * h) { val l = lum(px[it]); (0xFF shl 24) or (l shl 16) or (l shl 8) or l }
            val bl = g.copyOf(); Processing.blur(bl, w, h, max(8, max(w, h) / 40))
            for (i in px.indices) {
                val l = g[i] and 255; val m = bl[i] and 255
                val v = if (l < m * 0.88f - 4) 0 else 255
                px[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        } else {
            // Weißabgleich auf Papier: Hintergrund (stark geglättet) auf Weiß ziehen, dann Kontrast
            val bg = px.copyOf(); Processing.blur(bg, w, h, max(10, max(w, h) / 30))
            for (i in px.indices) {
                val c = px[i]; val b = bg[i]
                var r = (c shr 16 and 255) * 245 / max(40, b shr 16 and 255)
                var gg = (c shr 8 and 255) * 245 / max(40, b shr 8 and 255)
                var bb = (c and 255) * 245 / max(40, b and 255)
                if (mode == 1) { val l = (r * 77 + gg * 150 + bb * 29) shr 8; r = l; gg = l; bb = l }
                fun ct(v: Int) = (((v - 128) * 1.25f) + 128 + 6).toInt().coerceIn(0, 255)
                px[i] = (0xFF shl 24) or (ct(r) shl 16) or (ct(gg) shl 8) or ct(bb)
            }
        }
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }

    fun pdf(bmp: Bitmap, os: OutputStream) {
        val doc = PdfDocument()
        val pw = 595; val ph = max(1, (595f * bmp.height / bmp.width).toInt())
        val page = doc.startPage(PdfDocument.PageInfo.Builder(pw, ph, 1).create())
        page.canvas.drawBitmap(bmp, null, Rect(0, 0, pw, ph), Paint(Paint.FILTER_BITMAP_FLAG))
        doc.finishPage(page)
        doc.writeTo(os)
        doc.close()
    }

    /** Fotokabine: 4 Bilder, layout 0 = 2x2, 1 = Streifen, 2 = 2x2 ohne Rand */
    fun booth(shots: List<Bitmap>, layout: Int, caption: String): Bitmap {
        val n = shots.size
        val strip = layout == 1
        val cw = if (strip) 720 else 640; val ch = if (strip) 540 else 800
        val m = if (layout == 2) 0 else 36
        val cols = if (strip) 1 else 2; val rows = (n + cols - 1) / cols
        val foot = if (layout == 2) 0 else 130
        val W = cols * cw + (cols + 1) * m; val H = rows * ch + (rows + 1) * m + foot
        val o = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val cv = Canvas(o); cv.drawColor(if (strip) Color.rgb(20, 20, 24) else Color.rgb(250, 248, 240))
        val pt = Paint(Paint.FILTER_BITMAP_FLAG)
        for ((i, s) in shots.withIndex()) {
            val c = i % cols; val r = i / cols
            val left = m + c * (cw + m); val top = m + r * (ch + m)
            val ar = cw.toFloat() / ch
            var sw = s.width; var sh = s.height
            if (sw.toFloat() / sh > ar) sw = (sh * ar).toInt() else sh = (sw / ar).toInt()
            val src = Rect((s.width - sw) / 2, (s.height - sh) / 2, (s.width + sw) / 2, (s.height + sh) / 2)
            cv.drawBitmap(s, src, Rect(left, top, left + cw, top + ch), pt)
        }
        if (foot > 0) {
            val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (strip) Color.WHITE else Color.rgb(60, 60, 60); textSize = 46f; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
            cv.drawText(caption, W / 2f, H - foot / 2f + 14f, t)
        }
        return o
    }
}
