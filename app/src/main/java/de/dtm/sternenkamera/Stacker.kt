package de.dtm.sternenkamera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix

/**
 * Legt mehrere JPEG-Bilder übereinander.
 *  - MEAN    = Mittelwert  -> weniger Rauschen / simulierte Langzeitbelichtung (z. B. Wasser weich)
 *  - LIGHTEN = Aufhellen   -> jeder Pixel behält den hellsten Wert (Sternspuren, Lichtspuren)
 */
class Stacker(private val lighten: Boolean, private val maxPixels: Int = 13_000_000) {

    var count = 0
        private set
    private var w = 0
    private var h = 0
    private var sample = 1
    private var buf: IntArray? = null
    private var accR: ShortArray? = null
    private var accG: ShortArray? = null
    private var accB: ShortArray? = null
    private var maxPix: IntArray? = null

    fun add(jpeg: ByteArray): Boolean {
        if (count == 0) {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
            if (o.outWidth <= 0) return false
            sample = 1
            while ((o.outWidth / sample).toLong() * (o.outHeight / sample) > maxPixels) sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts) ?: return false
        if (count == 0) {
            w = bmp.width; h = bmp.height
            val n = w * h
            buf = IntArray(n)
            if (lighten) maxPix = IntArray(n) else {
                accR = ShortArray(n); accG = ShortArray(n); accB = ShortArray(n)
            }
        } else if (bmp.width != w || bmp.height != h) {
            bmp.recycle(); return false
        }
        val b = buf!!
        bmp.getPixels(b, 0, w, 0, 0, w, h)
        bmp.recycle()
        val n = w * h
        if (lighten) {
            val m = maxPix!!
            if (count == 0) {
                System.arraycopy(b, 0, m, 0, n)
            } else {
                for (i in 0 until n) {
                    val p = b[i]; val q = m[i]
                    val r = maxOf((p shr 16) and 255, (q shr 16) and 255)
                    val g = maxOf((p shr 8) and 255, (q shr 8) and 255)
                    val bl = maxOf(p and 255, q and 255)
                    m[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
                }
            }
        } else {
            val ar = accR!!; val ag = accG!!; val ab = accB!!
            for (i in 0 until n) {
                val p = b[i]
                ar[i] = (ar[i] + ((p shr 16) and 255)).toShort()
                ag[i] = (ag[i] + ((p shr 8) and 255)).toShort()
                ab[i] = (ab[i] + (p and 255)).toShort()
            }
        }
        count++
        return true
    }

    /** Ergebnis-Bitmap, bereits richtig gedreht. */
    fun result(rotation: Int): Bitmap? {
        if (count == 0) return null
        val n = w * h
        val out: IntArray
        if (lighten) {
            out = maxPix!!
        } else {
            out = buf!!
            val ar = accR!!; val ag = accG!!; val ab = accB!!
            val c = count
            for (i in 0 until n) {
                val r = ar[i].toInt() / c
                val g = ag[i].toInt() / c
                val bl = ab[i].toInt() / c
                out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
            }
            accR = null; accG = null; accB = null
        }
        var bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(out, 0, w, 0, 0, w, h)
        buf = null; maxPix = null
        if (rotation % 360 != 0) {
            val m = Matrix().apply { postRotate(rotation.toFloat()) }
            val rot = Bitmap.createBitmap(bmp, 0, 0, w, h, m, true)
            if (rot != bmp) bmp.recycle()
            bmp = rot
        }
        return bmp
    }

    companion object {
        const val MAX_FRAMES = 120 // 255 * 120 passt noch in Short
    }
}
