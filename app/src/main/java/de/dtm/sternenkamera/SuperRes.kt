package de.dtm.sternenkamera

import android.graphics.Bitmap
import kotlin.math.*

/** Mehrbild-Zusammenrechnung: ausrichten, mitteln, schärfen (scale 2 = doppelte Pixelzahl pro Seite) */
object SuperRes {

    private fun lumOf(c: Int) = (((c shr 16) and 255) * 77 + ((c shr 8) and 255) * 150 + (c and 255) * 29) shr 8

    private class Fr(val w: Int, val h: Int, val px: IntArray)

    private fun gray(f: Fr, step: Int): IntArray {
        val gw = f.w / step; val gh = f.h / step
        val g = IntArray(gw * gh)
        for (y in 0 until gh) for (x in 0 until gw) {
            var s = 0
            for (dy in 0 until step) for (dx in 0 until step) s += lumOf(f.px[(y * step + dy) * f.w + x * step + dx])
            g[y * gw + x] = s / (step * step)
        }
        return g
    }

    private fun sad(a: IntArray, b: IntArray, w: Int, h: Int, dx: Int, dy: Int, stride: Int): Long {
        var s = 0L; var n = 0
        val m = 12
        var y = m
        while (y < h - m) {
            val yy = y + dy
            if (yy in 0 until h) {
                var x = m
                while (x < w - m) {
                    val xx = x + dx
                    if (xx in 0 until w) { s += abs(a[y * w + x] - b[yy * w + xx]); n++ }
                    x += stride
                }
            }
            y += stride
        }
        return if (n == 0) Long.MAX_VALUE else s * 1000 / n
    }

    /** Verschiebung (in Pixeln des Vollbilds), mit der Frame b auf a passt: b(x+dx) ≈ a(x) */
    private fun align(ref: Fr, fr: Fr, gRef: IntArray, step: Int): FloatArray {
        val gw = ref.w / step; val gh = ref.h / step
        val gb = gray(fr, step)
        var bx = 0; var by = 0; var best = Long.MAX_VALUE
        for (dy in -8..8) for (dx in -8..8) {
            val s = sad(gRef, gb, gw, gh, dx, dy, 1)
            if (s < best) { best = s; bx = dx; by = dy }
        }
        // Feinsuche im Vollbild (Gitter jedes 3. Pixel) um die grobe Schätzung
        val fa = IntArray(ref.w * ref.h) { lumOf(ref.px[it]) }
        val fb = IntArray(fr.w * fr.h) { lumOf(fr.px[it]) }
        val cx = bx * step; val cy = by * step
        val sc = Array(2 * step + 1) { LongArray(2 * step + 1) }
        var fbest = Long.MAX_VALUE; var fx = 0; var fy = 0
        for (j in -step..step) for (i in -step..step) {
            val s = sad(fa, fb, ref.w, ref.h, cx + i, cy + j, 3)
            sc[j + step][i + step] = s
            if (s < fbest) { fbest = s; fx = i; fy = j }
        }
        fun sub(m: Long, c: Long, p: Long): Float {
            val d = (m - 2 * c + p).toFloat()
            return if (abs(d) < 1e-3f || m == Long.MAX_VALUE || p == Long.MAX_VALUE) 0f else (0.5f * (m - p) / d).coerceIn(-0.5f, 0.5f)
        }
        var sx = 0f; var sy = 0f
        if (fx > -step && fx < step) sx = sub(sc[fy + step][fx + step - 1], sc[fy + step][fx + step], sc[fy + step][fx + step + 1])
        if (fy > -step && fy < step) sy = sub(sc[fy + step - 1][fx + step], sc[fy + step][fx + step], sc[fy + step + 1][fx + step])
        return floatArrayOf(cx + fx + sx, cy + fy + sy)
    }

    fun merge(jpegs: List<ByteArray>, rotation: Int, scale: Int, maxSide: Int, sharp: Float): Bitmap? {
        if (jpegs.isEmpty()) return null
        val frames = ArrayList<Fr>()
        for (j in jpegs) {
            val b = Processing.decodeRotated(j, rotation, maxSide * maxSide * 3 / 4) ?: continue
            if (frames.isNotEmpty() && (b.width != frames[0].w || b.height != frames[0].h)) { b.recycle(); continue }
            val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
            frames.add(Fr(b.width, b.height, px)); b.recycle()
        }
        if (frames.isEmpty()) return null
        val ref = frames[0]
        val w = ref.w; val h = ref.h
        val step = 4
        val gRef = gray(ref, step)
        val shifts = ArrayList<FloatArray>()
        shifts.add(floatArrayOf(0f, 0f))
        for (i in 1 until frames.size) shifts.add(try { align(ref, frames[i], gRef, step) } catch (e: Exception) { floatArrayOf(0f, 0f) })
        val W = w * scale; val H = h * scale
        val out = IntArray(W * H)
        val n = frames.size
        val inv = 1f / scale
        for (Y in 0 until H) {
            val fyBase = Y * inv
            for (X in 0 until W) {
                val fxBase = X * inv
                // Referenzwert
                val rx = fxBase.coerceIn(0f, w - 1.001f); val ry = fyBase.coerceIn(0f, h - 1.001f)
                val rc = ref.px[ry.toInt() * w + rx.toInt()]
                val rl = lumOf(rc)
                var sr = 0f; var sg = 0f; var sb = 0f; var sw = 0f
                for (i in 0 until n) {
                    val f = frames[i]; val s = shifts[i]
                    val xs = fxBase + s[0]; val ys = fyBase + s[1]
                    if (xs < 0f || ys < 0f || xs >= w - 1.001f || ys >= h - 1.001f) continue
                    val x0 = xs.toInt(); val y0 = ys.toInt(); val ax = xs - x0; val ay = ys - y0
                    val p = f.px; val i0 = y0 * w + x0
                    val p00 = p[i0]; val p10 = p[i0 + 1]; val p01 = p[i0 + w]; val p11 = p[i0 + w + 1]
                    val w00 = (1 - ax) * (1 - ay); val w10 = ax * (1 - ay); val w01 = (1 - ax) * ay; val w11 = ax * ay
                    val r = ((p00 shr 16) and 255) * w00 + ((p10 shr 16) and 255) * w10 + ((p01 shr 16) and 255) * w01 + ((p11 shr 16) and 255) * w11
                    val g = ((p00 shr 8) and 255) * w00 + ((p10 shr 8) and 255) * w10 + ((p01 shr 8) and 255) * w01 + ((p11 shr 8) and 255) * w11
                    val b = (p00 and 255) * w00 + (p10 and 255) * w10 + (p01 and 255) * w01 + (p11 and 255) * w11
                    val l = (r * 77 + g * 150 + b * 29) / 256f
                    val d = (l - rl) / 28f
                    val wt = 1f / (1f + d * d * d * d)   // Geister (Bewegung) werden ausgeblendet
                    sr += r * wt; sg += g * wt; sb += b * wt; sw += wt
                }
                out[Y * W + X] = if (sw > 0f)
                    (0xFF shl 24) or ((sr / sw).toInt().coerceIn(0, 255) shl 16) or ((sg / sw).toInt().coerceIn(0, 255) shl 8) or (sb / sw).toInt().coerceIn(0, 255)
                else rc
            }
        }
        frames.clear()
        if (sharp > 0f) sharpen(out, W, H, sharp)
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        bmp.setPixels(out, 0, W, 0, 0, W, H)
        return bmp
    }

    /** 4-Nachbarn-Schärfung, Zeilenpuffer, kein zweites Bild nötig */
    fun sharpen(p: IntArray, w: Int, h: Int, amt: Float) {
        var prev = p.copyOfRange(0, w)
        for (y in 1 until h - 1) {
            val cur = p.copyOfRange(y * w, y * w + w)
            for (x in 1 until w - 1) {
                val c = cur[x]; val l = cur[x - 1]; val r = cur[x + 1]; val u = prev[x]; val d = p[(y + 1) * w + x]
                var res = 0xFF shl 24
                var sh = 16
                while (sh >= 0) {
                    val cc = (c shr sh) and 255
                    val nb = (((l shr sh) and 255) + ((r shr sh) and 255) + ((u shr sh) and 255) + ((d shr sh) and 255)) / 4f
                    res = res or (((cc + amt * (cc - nb)).toInt().coerceIn(0, 255)) shl sh)
                    sh -= 8
                }
                p[y * w + x] = res
            }
            prev = cur
        }
    }
}
