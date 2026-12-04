package de.dtm.sternenkamera

import android.graphics.*
import android.media.FaceDetector
import kotlin.math.*

/** Spaß-Effekte: Spiegel, Kaleidoskop, Tunnel, Linse, Cartoon, Gemälde, Tiere, Alien … */
object Fx {
    val names = arrayOf(
        "Aus", "Spiegel ◧", "Spiegel ◨", "Spiegel oben", "Spiegel unten", "4-fach Spiegel",
        "Doppelung", "Echo", "Kaleidoskop", "Kaleidoskop 12", "Tunnel", "Fischauge", "Wirbel",
        "Ausbeulung", "Einschnürung", "Cartoon", "Comic-Punkte", "Ölgemälde", "Aquarell", "Skizze",
        "Neon-Kanten", "Mosaik", "Glitch", "Thermal", "Röntgen", "Dämmerung-Poster",
        "Alien", "Katze", "Hund", "Hase", "Clown", "Sonnenbrille", "Krone", "Monster")

    fun needsFace(i: Int) = i >= 26

    fun apply(src: Bitmap, id: Int): Bitmap {
        if (id <= 0) return src
        if (needsFace(id)) return FaceFx.apply(src, id)
        val w = src.width; val h = src.height
        val p = IntArray(w * h); src.getPixels(p, 0, w, 0, 0, w, h)
        val o = if (isGeo(id)) { val m = geoMap(id, w, h); IntArray(w * h) { val k = m[it]; if (k >= 0) p[k] else BLACK } } else compute(p, w, h, id)
        if (w * h > 3_000_000) releaseMap()
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(o, 0, w, 0, 0, w, h)
        if (out != src) src.recycle()
        return out
    }

    @Synchronized private fun releaseMap() { mapCache = IntArray(0); mapKey = -1L }

    /** rechenintensive Effekte: in Vorschau und Foto mit weniger Pixeln rechnen */
    fun heavy(id: Int) = id in 15..19
    fun isGeo(id: Int) = id in 1..5 || id in 8..14
    private const val BLACK = 0xFF000000.toInt()

    // Zuordnungstabelle für geometrische Effekte: einmal berechnen, dann nur noch nachschlagen
    private var mapKey = -1L
    private var mapCache = IntArray(0)
    @Synchronized private fun geoMap(id: Int, w: Int, h: Int): IntArray {
        val key = (id.toLong() shl 42) or (w.toLong() shl 21) or h.toLong()
        if (key != mapKey || mapCache.size != w * h) {
            mapCache = compute(IntArray(w * h) { it }, w, h, id)
            mapKey = key
        }
        return mapCache
    }

    private var pBuf = IntArray(0)
    private var oBuf = IntArray(0)

    /** Vorschau: schreibt in das wiederverwendete Bitmap out (gleiche Größe wie src), src bleibt erhalten */
    fun preview(src: Bitmap, id: Int, out: Bitmap, faces: List<FaceFx.Face>) {
        val w = src.width; val h = src.height
        if (needsFace(id)) {
            val cv = Canvas(out); cv.drawBitmap(src, 0f, 0f, null)
            FaceFx.drawAll(cv, out.width, out.height, faces, id, false)
            return
        }
        if (pBuf.size != w * h) { pBuf = IntArray(w * h); oBuf = IntArray(w * h) }
        src.getPixels(pBuf, 0, w, 0, 0, w, h)
        if (isGeo(id)) {
            val m = geoMap(id, w, h); val p = pBuf; val o = oBuf
            for (i in 0 until w * h) { val k = m[i]; o[i] = if (k >= 0) p[k] else BLACK }
            out.setPixels(o, 0, w, 0, 0, w, h)
        } else {
            out.setPixels(compute(pBuf, w, h, id), 0, w, 0, 0, w, h)
        }
    }

    private fun compute(p: IntArray, w: Int, h: Int, id: Int): IntArray = when (id) {
            1 -> mirror(p, w, h, true, false)
            2 -> mirror(p, w, h, true, true)
            3 -> mirror(p, w, h, false, false)
            4 -> mirror(p, w, h, false, true)
            5 -> mirror(mirror(p, w, h, true, false), w, h, false, false)
            6 -> ghost(p, w, h, 0.06f, 0)
            7 -> ghost(p, w, h, 0.045f, 3)
            8 -> kaleido(p, w, h, 6)
            9 -> kaleido(p, w, h, 12)
            10 -> remap(p, w, h) { nx, ny, r, a -> val rr = (1f / (r + 0.15f)) * 0.25f; floatArrayOf(((a / PI.toFloat()) * 0.5f + 0.5f), (rr % 1f)) }
            11 -> remap(p, w, h) { nx, ny, r, a -> val k = r.pow(1.7f) * 1.0f; floatArrayOf(0.5f + cos(a) * k * 0.5f, 0.5f + sin(a) * k * 0.5f) }
            12 -> remap(p, w, h) { nx, ny, r, a -> val aa = a + (1f - r).coerceAtLeast(0f) * 3.5f; floatArrayOf(0.5f + cos(aa) * r * 0.5f, 0.5f + sin(aa) * r * 0.5f) }
            13 -> remap(p, w, h) { nx, ny, r, a -> val k = r.pow(1.8f); floatArrayOf(0.5f + cos(a) * k * 0.5f * 0.9f, 0.5f + sin(a) * k * 0.5f * 0.9f) }
            14 -> remap(p, w, h) { nx, ny, r, a -> val k = r.pow(0.6f); floatArrayOf(0.5f + cos(a) * k * 0.5f, 0.5f + sin(a) * k * 0.5f) }
            15 -> cartoon(p, w, h)
            16 -> halftone(p, w, h)
            17 -> oil(p, w, h, 4)
            18 -> watercolor(p, w, h)
            19 -> sketch(p, w, h)
            20 -> neon(p, w, h)
            21 -> mosaic(p, w, h)
            22 -> glitch(p, w, h)
            23 -> thermal(p, w, h)
            24 -> xray(p, w, h)
            25 -> poster(p, w, h)
        else -> p
    }

    private fun lum(c: Int) = (((c shr 16) and 255) * 77 + ((c shr 8) and 255) * 150 + (c and 255) * 29) shr 8
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    private fun mirror(p: IntArray, w: Int, h: Int, horiz: Boolean, flipSide: Boolean): IntArray {
        val o = p.copyOf()
        if (horiz) for (y in 0 until h) for (x in 0 until w / 2) {
            if (!flipSide) o[y * w + (w - 1 - x)] = p[y * w + x] else o[y * w + x] = p[y * w + (w - 1 - x)]
        } else for (y in 0 until h / 2) for (x in 0 until w) {
            if (!flipSide) o[(h - 1 - y) * w + x] = p[y * w + x] else o[y * w + x] = p[(h - 1 - y) * w + x]
        }
        return o
    }

    private fun ghost(p: IntArray, w: Int, h: Int, shift: Float, copies: Int): IntArray {
        val o = p.copyOf()
        val n = if (copies == 0) 1 else copies
        val dx = (w * shift).toInt()
        for (k in 1..n) {
            val sx = dx * k; val sy = (dx * k * 0.4f).toInt()
            val a = if (copies == 0) 0.5f else 0.45f / k
            for (y in 0 until h) {
                val yy = (y - sy).coerceIn(0, h - 1)
                for (x in 0 until w) {
                    val xx = (x - sx).coerceIn(0, w - 1)
                    val c = o[y * w + x]; val d = p[yy * w + xx]
                    o[y * w + x] = rgb(
                        ((c shr 16 and 255) * (1 - a) + (d shr 16 and 255) * a).toInt(),
                        ((c shr 8 and 255) * (1 - a) + (d shr 8 and 255) * a).toInt(),
                        ((c and 255) * (1 - a) + (d and 255) * a).toInt())
                }
            }
        }
        return o
    }

    private inline fun remap(p: IntArray, w: Int, h: Int, f: (Float, Float, Float, Float) -> FloatArray): IntArray {
        val o = IntArray(w * h)
        val m = min(w, h) / 2f; val cx = w / 2f; val cy = h / 2f
        for (y in 0 until h) for (x in 0 until w) {
            val nx = (x - cx) / m; val ny = (y - cy) / m
            val r = hypot(nx, ny).coerceAtLeast(0.0001f)
            val a = atan2(ny, nx)
            val uv = f(nx, ny, r, a)
            var u = uv[0]; var v = uv[1]
            // Ergebnis in 0..1 bezogen auf kleinere Seite
            val sx = if (uv.size > 1) cx + (u - 0.5f) * 2f * m else 0f
            val sy = cy + (v - 0.5f) * 2f * m
            val xi = sx.roundToInt(); val yi = sy.roundToInt()
            o[y * w + x] = if (xi in 0 until w && yi in 0 until h) p[yi * w + xi] else 0xFF000000.toInt()
        }
        return o
    }

    private fun kaleido(p: IntArray, w: Int, h: Int, seg: Int): IntArray {
        val o = IntArray(w * h)
        val cx = w / 2f; val cy = h / 2f
        val sector = (2 * PI / seg).toFloat()
        for (y in 0 until h) for (x in 0 until w) {
            val dx = x - cx; val dy = y - cy
            val r = hypot(dx, dy)
            var a = atan2(dy, dx) + PI.toFloat()
            a %= sector
            if (a > sector / 2) a = sector - a
            a += 0.6f
            val sx = (cx + cos(a) * r).roundToInt(); val sy = (cy + sin(a) * r).roundToInt()
            o[y * w + x] = if (sx in 0 until w && sy in 0 until h) p[sy * w + sx] else 0xFF000000.toInt()
        }
        return o
    }

    private fun edges(p: IntArray, w: Int, h: Int): IntArray {
        val l = IntArray(w * h) { lum(p[it]) }
        val e = IntArray(w * h)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val gx = -l[i - w - 1] - 2 * l[i - 1] - l[i + w - 1] + l[i - w + 1] + 2 * l[i + 1] + l[i + w + 1]
            val gy = -l[i - w - 1] - 2 * l[i - w] - l[i - w + 1] + l[i + w - 1] + 2 * l[i + w] + l[i + w + 1]
            e[i] = min(255, (abs(gx) + abs(gy)) / 2)
        }
        return e
    }

    private fun quant(c: Int, levels: Int): Int {
        val s = 255f / (levels - 1)
        return ((c / s).roundToInt() * s).toInt()
    }

    private fun cartoon(p: IntArray, w: Int, h: Int): IntArray {
        val s = p.copyOf(); Processing.blur(s, w, h, max(1, min(w, h) / 400))
        val e = edges(s, w, h)
        val o = IntArray(w * h)
        for (i in o.indices) {
            val c = s[i]
            val r = quant(c shr 16 and 255, 5); val g = quant(c shr 8 and 255, 5); val b = quant(c and 255, 5)
            o[i] = if (e[i] > 70) 0xFF101010.toInt() else rgb(min(255, r + 12), min(255, g + 12), min(255, b + 12))
        }
        return o
    }

    private fun halftone(p: IntArray, w: Int, h: Int): IntArray {
        val cell = max(6, min(w, h) / 90)
        val o = IntArray(w * h) { 0xFFF8F4E8.toInt() }
        var cy = 0
        while (cy < h) {
            var cx = 0
            while (cx < w) {
                var sr = 0; var sg = 0; var sb = 0; var n = 0
                for (y in cy until min(h, cy + cell) step 2) for (x in cx until min(w, cx + cell) step 2) {
                    val c = p[y * w + x]; sr += c shr 16 and 255; sg += c shr 8 and 255; sb += c and 255; n++
                }
                if (n > 0) {
                    val r = sr / n; val g = sg / n; val b = sb / n
                    val dark = 1f - lum(rgb(r, g, b)) / 255f
                    val rad = cell * 0.75f * sqrt(dark + 0.08f)
                    val col = rgb(min(255, r + 40), min(255, g + 40), min(255, b + 40))
                    val mx = cx + cell / 2f; val my = cy + cell / 2f
                    for (y in cy until min(h, cy + cell)) for (x in cx until min(w, cx + cell))
                        if (hypot(x - mx, y - my) < rad) o[y * w + x] = col
                }
                cx += cell
            }
            cy += cell
        }
        return o
    }

    private fun oil(p: IntArray, w: Int, h: Int, rad0: Int): IntArray {
        val rad = max(2, min(rad0 + min(w, h) / 500, 5))
        val o = IntArray(w * h)
        val cnt = IntArray(16); val sr = IntArray(16); val sg = IntArray(16); val sb = IntArray(16)
        for (y in 0 until h) for (x in 0 until w) {
            java.util.Arrays.fill(cnt, 0); java.util.Arrays.fill(sr, 0); java.util.Arrays.fill(sg, 0); java.util.Arrays.fill(sb, 0)
            for (dy in -rad..rad step 2) {
                val yy = (y + dy).coerceIn(0, h - 1)
                for (dx in -rad..rad step 2) {
                    val c = p[yy * w + (x + dx).coerceIn(0, w - 1)]
                    val b = lum(c) shr 4
                    cnt[b]++; sr[b] += c shr 16 and 255; sg[b] += c shr 8 and 255; sb[b] += c and 255
                }
            }
            var best = 0
            for (k in 1 until 16) if (cnt[k] > cnt[best]) best = k
            val n = max(1, cnt[best])
            o[y * w + x] = rgb(sr[best] / n, sg[best] / n, sb[best] / n)
        }
        return o
    }

    private fun watercolor(p: IntArray, w: Int, h: Int): IntArray {
        val a = oil(p, w, h, 3)
        Processing.blur(a, w, h, max(1, min(w, h) / 500))
        val e = edges(a, w, h)
        val o = IntArray(w * h)
        for (i in o.indices) {
            val c = a[i]
            var r = quant(c shr 16 and 255, 8); var g = quant(c shr 8 and 255, 8); var b = quant(c and 255, 8)
            r = (r * 0.85f + 38).toInt(); g = (g * 0.85f + 38).toInt(); b = (b * 0.85f + 38).toInt()
            val d = (e[i] / 3)
            o[i] = rgb(r - d, g - d, b - d)
        }
        return o
    }

    private fun sketch(p: IntArray, w: Int, h: Int): IntArray {
        val e = edges(p, w, h)
        return IntArray(w * h) { val v = 255 - min(255, e[it] * 3); rgb(v, v, (v * 0.96f).toInt()) }
    }

    private fun neon(p: IntArray, w: Int, h: Int): IntArray {
        val e = edges(p, w, h)
        val o = IntArray(w * h)
        for (i in o.indices) {
            val v = min(255, e[i] * 3); val c = p[i]
            o[i] = rgb((c shr 16 and 255) * v / 255 + v / 4, (c shr 8 and 255) * v / 255, (c and 255) * v / 255 + v / 3)
        }
        return o
    }

    private fun mosaic(p: IntArray, w: Int, h: Int): IntArray {
        val cell = max(8, min(w, h) / 50)
        val o = IntArray(w * h)
        var cy = 0
        while (cy < h) {
            var cx = 0
            while (cx < w) {
                val c = p[min(h - 1, cy + cell / 2) * w + min(w - 1, cx + cell / 2)]
                for (y in cy until min(h, cy + cell)) for (x in cx until min(w, cx + cell))
                    o[y * w + x] = if (x - cx == 0 || y - cy == 0) rgb((c shr 16 and 255) * 7 / 10, (c shr 8 and 255) * 7 / 10, (c and 255) * 7 / 10) else c
                cx += cell
            }
            cy += cell
        }
        return o
    }

    private fun glitch(p: IntArray, w: Int, h: Int): IntArray {
        val o = IntArray(w * h)
        val sh = max(4, w / 60)
        val rnd = java.util.Random(7)
        var y = 0
        while (y < h) {
            val band = 6 + rnd.nextInt(max(7, h / 20))
            val off = if (rnd.nextInt(4) == 0) rnd.nextInt(sh * 6) - sh * 3 else 0
            for (yy in y until min(h, y + band)) for (x in 0 until w) {
                val xr = (x + sh + off).coerceIn(0, w - 1); val xb = (x - sh + off).coerceIn(0, w - 1); val xg = (x + off).coerceIn(0, w - 1)
                o[yy * w + x] = rgb(p[yy * w + xr] shr 16 and 255, p[yy * w + xg] shr 8 and 255, p[yy * w + xb] and 255)
            }
            y += band
        }
        return o
    }

    private fun thermal(p: IntArray, w: Int, h: Int): IntArray {
        val pal = IntArray(256) { v ->
            val t = v / 255f
            when {
                t < 0.25f -> rgb(0, 0, (t / 0.25f * 200).toInt() + 20)
                t < 0.5f -> rgb(((t - 0.25f) / 0.25f * 200).toInt(), 0, 220 - ((t - 0.25f) / 0.25f * 120).toInt())
                t < 0.75f -> rgb(220 + ((t - 0.5f) / 0.25f * 35).toInt(), ((t - 0.5f) / 0.25f * 160).toInt(), 0)
                else -> rgb(255, 160 + ((t - 0.75f) / 0.25f * 95).toInt(), ((t - 0.75f) / 0.25f * 255).toInt())
            }
        }
        return IntArray(w * h) { pal[lum(p[it])] }
    }

    private fun xray(p: IntArray, w: Int, h: Int): IntArray =
        IntArray(w * h) { val v = 255 - lum(p[it]); rgb(v * 6 / 10, v * 9 / 10, min(255, v + 25)) }

    private fun poster(p: IntArray, w: Int, h: Int): IntArray =
        IntArray(w * h) { val c = p[it]; rgb(quant(c shr 16 and 255, 4), quant(c shr 8 and 255, 4), quant(c and 255, 4)) }

}
