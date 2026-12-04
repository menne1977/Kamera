package de.dtm.sternenkamera

import android.graphics.*
import android.os.Build
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import kotlin.math.*

/** Bildverarbeitung: Porträt-Unschärfe, HDR-Fusion, Panorama, Live-Analyse */
object Processing {

    // ------------------------------------------------------------------ Hilfen
    fun rotate(bmp: Bitmap, deg: Int): Bitmap {
        if (deg % 360 == 0) return bmp
        val m = Matrix().apply { postRotate(deg.toFloat()) }
        val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (r != bmp) bmp.recycle()
        return r
    }

    fun decodeRotated(jpeg: ByteArray, rotation: Int, maxPixels: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
        if (o.outWidth <= 0) return null
        var s = 1
        while ((o.outWidth / s).toLong() * (o.outHeight / s) > maxPixels) s *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts) ?: return null
        return rotate(b, rotation)
    }

    /** Box-Blur, 3 Durchgänge ≈ Gauß */
    fun blur(p: IntArray, w: Int, h: Int, r: Int) {
        if (r < 1) return
        val tmp = IntArray(p.size)
        repeat(3) {
            pass(p, tmp, w, h, r, true)
            pass(tmp, p, w, h, r, false)
        }
    }

    private fun pass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horiz: Boolean) {
        val lines = if (horiz) h else w
        val len = if (horiz) w else h
        val div = 2 * r + 1
        for (line in 0 until lines) {
            val base = if (horiz) line * w else line
            val stride = if (horiz) 1 else w
            var sr = 0; var sg = 0; var sb = 0
            for (i in -r..r) {
                val p = src[base + i.coerceIn(0, len - 1) * stride]
                sr += (p shr 16) and 255; sg += (p shr 8) and 255; sb += p and 255
            }
            for (i in 0 until len) {
                dst[base + i * stride] = (0xFF shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                val pOut = src[base + (i - r).coerceIn(0, len - 1) * stride]
                val pIn = src[base + (i + r + 1).coerceIn(0, len - 1) * stride]
                sr += ((pIn shr 16) and 255) - ((pOut shr 16) and 255)
                sg += ((pIn shr 8) and 255) - ((pOut shr 8) and 255)
                sb += (pIn and 255) - (pOut and 255)
            }
        }
    }

    // ------------------------------------------------------------------ Porträt
    /** Person erkennen (ML Kit) und Hintergrund weichzeichnen. strength 1..10 */
    fun portrait(jpeg: ByteArray, rotation: Int, strength: Int): Bitmap? {
        val src = decodeRotated(jpeg, rotation, 8_000_000) ?: return null
        val w = src.width; val h = src.height
        val seg = Segmentation.getClient(
            SelfieSegmenterOptions.Builder()
                .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
                .build()
        )
        // Maske auf verkleinertem Bild berechnen (schneller, genauso gut)
        val segScale = min(1f, 1024f / max(w, h))
        val segBmp = if (segScale < 1f) Bitmap.createScaledBitmap(src, (w * segScale).toInt(), (h * segScale).toInt(), true) else src
        val mask = try {
            Tasks.await(seg.process(InputImage.fromBitmap(segBmp, 0)))
        } finally { seg.close() }
        val mw = mask.width; val mh = mask.height
        val mb = mask.buffer; mb.rewind()
        val m = FloatArray(mw * mh); mb.asFloatBuffer().get(m)
        if (segBmp != src) segBmp.recycle()

        // Maske glätten (weichere Kanten)
        val mi = IntArray(mw * mh) { val v = (m[it] * 255).toInt().coerceIn(0, 255); (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
        blur(mi, mw, mh, 2)

        // Hintergrund: klein rechnen, weichzeichnen, wieder groß
        val down = 4 + strength / 2
        val sw = max(8, w / down); val sh = max(8, h / down)
        val small = Bitmap.createScaledBitmap(src, sw, sh, true)
        val sp = IntArray(sw * sh); small.getPixels(sp, 0, sw, 0, 0, sw, sh); small.recycle()
        // helle Punkte etwas betonen (Bokeh-Lichter)
        for (i in sp.indices) {
            val p = sp[i]
            val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
            if (r + g + b > 600) {
                sp[i] = (0xFF shl 24) or (min(255, r + 20) shl 16) or (min(255, g + 20) shl 8) or min(255, b + 20)
            }
        }
        blur(sp, sw, sh, 1 + strength)
        val blurSmall = Bitmap.createBitmap(sp, sw, sh, Bitmap.Config.ARGB_8888)
        val blurBig = Bitmap.createScaledBitmap(blurSmall, w, h, true)
        blurSmall.recycle()

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val rowS = IntArray(w); val rowB = IntArray(w); val rowO = IntArray(w)
        for (y in 0 until h) {
            src.getPixels(rowS, 0, w, 0, y, w, 1)
            blurBig.getPixels(rowB, 0, w, 0, y, w, 1)
            val my = min(mh - 1, y * mh / h)
            for (x in 0 until w) {
                val mx = min(mw - 1, x * mw / w)
                var a = ((mi[my * mw + mx] and 255) / 255f - 0.3f) / 0.45f
                a = a.coerceIn(0f, 1f); a = a * a * (3 - 2 * a)
                val ps = rowS[x]; val pb = rowB[x]
                val r = (((ps shr 16) and 255) * a + ((pb shr 16) and 255) * (1 - a)).toInt()
                val g = (((ps shr 8) and 255) * a + ((pb shr 8) and 255) * (1 - a)).toInt()
                val b = ((ps and 255) * a + (pb and 255) * (1 - a)).toInt()
                rowO[x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            out.setPixels(rowO, 0, w, 0, y, w, 1)
        }
        src.recycle(); blurBig.recycle()
        return out
    }

    // ------------------------------------------------------------------ HDR
    /** Belichtungsreihe zu einem Bild verschmelzen (Exposure Fusion, streifenweise = wenig Speicher) */
    @Suppress("DEPRECATION")
    fun hdrFuse(jpegs: List<ByteArray>, rotation: Int): Bitmap? {
        if (jpegs.isEmpty()) return null
        val decs = jpegs.map {
            if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(it, 0, it.size)
            else BitmapRegionDecoder.newInstance(it, 0, it.size, false)
        }
        try {
            val w = decs[0].width; val h = decs[0].height
            if (decs.any { it.width != w || it.height != h }) return null
            val lut = FloatArray(256) { val v = it / 255f - 0.5f; exp(-(v * v) / (2 * 0.2f * 0.2f)) + 0.002f }
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val strip = 128
            val n = w * strip
            val px = IntArray(n); val o = IntArray(n)
            val ar = FloatArray(n); val ag = FloatArray(n); val ab = FloatArray(n); val aw = FloatArray(n)
            val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            var y0 = 0
            while (y0 < h) {
                val y1 = min(h, y0 + strip); val sh = y1 - y0; val cnt = w * sh
                java.util.Arrays.fill(ar, 0, cnt, 0f); java.util.Arrays.fill(ag, 0, cnt, 0f)
                java.util.Arrays.fill(ab, 0, cnt, 0f); java.util.Arrays.fill(aw, 0, cnt, 0f)
                for (d in decs) {
                    val b = d.decodeRegion(Rect(0, y0, w, y1), opts) ?: continue
                    b.getPixels(px, 0, w, 0, 0, w, sh); b.recycle()
                    for (i in 0 until cnt) {
                        val p = px[i]
                        val r = (p shr 16) and 255; val g = (p shr 8) and 255; val bl = p and 255
                        val wt = lut[(r * 77 + g * 150 + bl * 29) shr 8]
                        ar[i] += r * wt; ag[i] += g * wt; ab[i] += bl * wt; aw[i] += wt
                    }
                }
                for (i in 0 until cnt) {
                    val ws = aw[i]
                    var r = ar[i] / ws; var g = ag[i] / ws; var b = ab[i] / ws
                    val l = 0.299f * r + 0.587f * g + 0.114f * b
                    r = l + (r - l) * 1.12f; g = l + (g - l) * 1.12f; b = l + (b - l) * 1.12f // etwas mehr Farbe
                    o[i] = (0xFF shl 24) or (r.toInt().coerceIn(0, 255) shl 16) or
                            (g.toInt().coerceIn(0, 255) shl 8) or b.toInt().coerceIn(0, 255)
                }
                out.setPixels(o, 0, w, 0, y0, w, sh)
                y0 = y1
            }
            return rotate(out, rotation)
        } finally {
            decs.forEach { it.recycle() }
        }
    }

    // ------------------------------------------------------------------ Panorama
    class PanoFrame(val jpeg: ByteArray, val yaw: Double, val pitch: Double) // Bogenmaß, yaw relativ & entrollt

    /**
     * Zylindrisches Panorama aus Bildern mit bekannter Drehung (Lagesensor).
     * fPxActive/activeShort: Brennweite in Pixeln des Sensors (falls bekannt), sonst über mm.
     */
    fun panorama(frames: List<PanoFrame>, rotation: Int, fPxActive: Float, activeShort: Int,
                 focalMm: Float, physShortMm: Float, full360: Boolean): Bitmap? {
        if (frames.size < 2) return null
        val n = frames.size
        val maxPix = if (n > 14) 1_500_000 else 3_000_000
        val pix = arrayOfNulls<IntArray>(n)
        var w = 0; var h = 0
        for (i in 0 until n) {
            val b = decodeRotated(frames[i].jpeg, rotation, maxPix) ?: return null
            if (i == 0) { w = b.width; h = b.height }
            if (b.width != w || b.height != h) { b.recycle(); return null }
            val a = IntArray(w * h); b.getPixels(a, 0, w, 0, 0, w, h); b.recycle()
            pix[i] = a
        }
        val shortSide = min(w, h).toFloat()
        val f = if (fPxActive > 0 && activeShort > 0) fPxActive * shortSide / activeShort
                else if (physShortMm > 0) focalMm * shortSide / physShortMm else shortSide * 0.8f
        val cx = (w - 1) / 2f; val cy = (h - 1) / 2f
        val halfFov = atan(cx / f)
        val yaws = DoubleArray(n) { frames[it].yaw }
        val cp = DoubleArray(n) { cos(frames[it].pitch) }
        val spn = DoubleArray(n) { sin(frames[it].pitch) }
        val tz = tan(frames.map { it.pitch }.average())

        val thStart: Double; val W: Int
        if (full360) {
            W = (2 * PI * f).roundToInt(); thStart = yaws[0] - PI
        } else {
            val lo = yaws.minOrNull()!! - halfFov; val hi = yaws.maxOrNull()!! + halfFov
            W = ((hi - lo) * f).roundToInt(); thStart = lo
        }
        val H = h
        if (W <= 0 || W.toLong() * H > 40_000_000L) return null
        val out = IntArray(W * H)
        val idx = IntArray(n); val sph = DoubleArray(n); val cph = DoubleArray(n)
        for (x in 0 until W) {
            val th = thStart + x / f.toDouble()
            var k = 0
            for (i in 0 until n) {
                var ph = th - yaws[i]
                ph -= 2 * PI * floor((ph + PI) / (2 * PI))
                if (abs(ph) < halfFov * 1.2) { idx[k] = i; sph[k] = sin(ph); cph[k] = cos(ph); k++ }
            }
            if (k == 0) continue
            for (y in 0 until H) {
                val z = -(y - cy) / f + tz
                var sr = 0f; var sg = 0f; var sb = 0f; var sw = 0f
                for (q in 0 until k) {
                    val i = idx[q]
                    val fwd = cph[q] * cp[i] + z * spn[i]
                    if (fwd <= 0.01) continue
                    val up = -cph[q] * spn[i] + z * cp[i]
                    val u = (f * sph[q] / fwd).toFloat()
                    val v = (-f * up / fwd).toFloat()
                    val xs = cx + u; val ys = cy + v
                    if (xs < 0 || ys < 0 || xs >= w - 1 || ys >= h - 1) continue
                    val wt = (1f - abs(u) / (cx + 1)).let { it * it } * (1f - 0.5f * abs(v) / (cy + 1)) + 1e-4f
                    // bilinear
                    val x0 = xs.toInt(); val y0 = ys.toInt(); val fx = xs - x0; val fy = ys - y0
                    val a = pix[i]!!
                    val p00 = a[y0 * w + x0]; val p10 = a[y0 * w + x0 + 1]
                    val p01 = a[(y0 + 1) * w + x0]; val p11 = a[(y0 + 1) * w + x0 + 1]
                    val w00 = (1 - fx) * (1 - fy); val w10 = fx * (1 - fy); val w01 = (1 - fx) * fy; val w11 = fx * fy
                    val r = ((p00 shr 16) and 255) * w00 + ((p10 shr 16) and 255) * w10 + ((p01 shr 16) and 255) * w01 + ((p11 shr 16) and 255) * w11
                    val g = ((p00 shr 8) and 255) * w00 + ((p10 shr 8) and 255) * w10 + ((p01 shr 8) and 255) * w01 + ((p11 shr 8) and 255) * w11
                    val b = (p00 and 255) * w00 + (p10 and 255) * w10 + (p01 and 255) * w01 + (p11 and 255) * w11
                    sr += r * wt; sg += g * wt; sb += b * wt; sw += wt
                }
                if (sw > 0f) {
                    out[y * W + x] = (0xFF shl 24) or ((sr / sw).toInt().coerceIn(0, 255) shl 16) or
                            ((sg / sw).toInt().coerceIn(0, 255) shl 8) or (sb / sw).toInt().coerceIn(0, 255)
                }
            }
        }
        for (i in 0 until n) pix[i] = null
        // leere Ränder oben/unten abschneiden
        var top = 0; var bottom = H - 1
        fun rowFull(y: Int): Boolean {
            var c = 0; val base = y * W
            for (x in 0 until W) if ((out[base + x] ushr 24) != 0) c++
            return c >= W * 0.97
        }
        while (top < H / 2 && !rowFull(top)) top++
        while (bottom > H / 2 && !rowFull(bottom)) bottom--
        val hh = max(1, bottom - top + 1)
        val bmp = Bitmap.createBitmap(W, hh, Bitmap.Config.ARGB_8888)
        bmp.setPixels(out, top * W, W, 0, 0, W, hh)
        return bmp
    }

    // ------------------------------------------------------------------ Live-Analyse
    class Analysis(val w: Int, val h: Int, val peak: IntArray, val peakCount: Int,
                   val zebra: IntArray, val zebraCount: Int, val hist: IntArray, val histMax: Int)

    fun analyze(b: Bitmap, wantPeak: Boolean, wantZebra: Boolean): Analysis {
        val w = b.width; val h = b.height
        val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h)
        val lum = IntArray(w * h)
        val hist = IntArray(64)
        for (i in px.indices) {
            val p = px[i]
            val l = (((p shr 16) and 255) * 77 + ((p shr 8) and 255) * 150 + (p and 255) * 29) shr 8
            lum[i] = l; hist[l shr 2]++
        }
        var hm = 1; for (v in hist) if (v > hm) hm = v
        val peak = IntArray(if (wantPeak) w * h / 4 else 0); var pc = 0
        if (wantPeak) {
            val g = IntArray(w * h); var gmax = 1
            for (y in 1 until h - 1) for (x in 1 until w - 1) {
                val i = y * w + x
                val gx = -lum[i - w - 1] - 2 * lum[i - 1] - lum[i + w - 1] + lum[i - w + 1] + 2 * lum[i + 1] + lum[i + w + 1]
                val gy = -lum[i - w - 1] - 2 * lum[i - w] - lum[i - w + 1] + lum[i + w - 1] + 2 * lum[i + w] + lum[i + w + 1]
                val v = abs(gx) + abs(gy)
                g[i] = v; if (v > gmax) gmax = v
            }
            val t = max(120, (gmax * 0.38f).toInt())
            for (i in g.indices) if (g[i] > t && pc < peak.size) peak[pc++] = i
        }
        val zebra = IntArray(if (wantZebra) w * h / 2 else 0); var zc = 0
        if (wantZebra) for (i in lum.indices) if (lum[i] >= 250 && zc < zebra.size) zebra[zc++] = i
        return Analysis(w, h, peak, pc, zebra, zc, hist, hm)
    }
}
