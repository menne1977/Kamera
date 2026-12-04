package de.dtm.sternenkamera

import android.graphics.*
import android.media.FaceDetector
import kotlin.math.*

/** Gesichts-Effekte mit dem eingebauten FaceDetector (nur Gesichter von vorn) */
object FaceFx {
    class Face(val cx: Float, val cy: Float, val eye: Float, val angle: Float)

    fun detect(src: Bitmap): List<Face> {
        val sc = min(1f, 480f / max(src.width, src.height))
        var sw = (src.width * sc).toInt(); val sh = (src.height * sc).toInt()
        if (sw % 2 == 1) sw--
        if (sw < 16 || sh < 16) return emptyList()
        val small = Bitmap.createScaledBitmap(src, sw, sh, true).copy(Bitmap.Config.RGB_565, false)
        val res = ArrayList<Face>()
        try {
            val fd = FaceDetector(small.width, small.height, 4)
            val faces = arrayOfNulls<FaceDetector.Face>(4)
            val n = fd.findFaces(small, faces)
            for (i in 0 until n) {
                val f = faces[i] ?: continue
                if (f.confidence() < 0.4f) continue
                val mid = PointF(); f.getMidPoint(mid)
                res.add(Face(mid.x / sc, mid.y / sc + f.eyesDistance() / sc * 0.35f, f.eyesDistance() / sc, f.pose(FaceDetector.Face.EULER_Z) ))
            }
        } catch (e: Exception) { }
        small.recycle()
        return res
    }

    fun apply(src: Bitmap, id: Int): Bitmap {
        val faces = detect(src)
        val out = if (src.isMutable) src else src.copy(Bitmap.Config.ARGB_8888, true).also { src.recycle() }
        drawAll(Canvas(out), out.width, out.height, faces, id, true)
        return out
    }

    fun drawAll(cv: Canvas, w: Int, h: Int, faces: List<Face>, id: Int, hint: Boolean) {
        if (faces.isEmpty()) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 255, 255, 255); textSize = w / 16f; textAlign = Paint.Align.CENTER
                setShadowLayer(6f, 0f, 0f, Color.BLACK) }
            cv.drawText(if (hint) "Kein Gesicht gefunden" else "Gesicht von vorn zeigen", w / 2f, h * 0.12f, p)
            return
        }
        for (f in faces) {
            cv.save(); cv.rotate(f.angle, f.cx, f.cy)
            draw(cv, f, id)
            cv.restore()
        }
    }

    private fun paint(c: Int, style: Paint.Style = Paint.Style.FILL, sw: Float = 0f) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c; this.style = style; strokeWidth = sw; strokeCap = Paint.Cap.ROUND }

    private fun draw(cv: Canvas, f: Face, id: Int) {
        val e = f.eye; val x = f.cx; val y = f.cy
        val eyeY = y - e * 0.35f
        when (id) {
            26 -> { // Alien
                val skin = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 90, 220, 90); xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP) }
                cv.drawOval(RectF(x - e * 1.3f, y - e * 2.3f, x + e * 1.3f, y + e * 1.5f), paint(Color.argb(135, 80, 210, 100)))
                // Riesenaugen
                for (s in intArrayOf(-1, 1)) {
                    val ex = x + s * e * 0.5f
                    cv.save(); cv.rotate(s * 18f, ex, eyeY)
                    cv.drawOval(RectF(ex - e * 0.42f, eyeY - e * 0.26f, ex + e * 0.42f, eyeY + e * 0.26f), paint(Color.BLACK))
                    cv.drawOval(RectF(ex - e * 0.2f, eyeY - e * 0.17f, ex - e * 0.08f, eyeY - e * 0.05f), paint(Color.WHITE))
                    cv.restore()
                }
                cv.drawLine(x - e * 0.18f, y + e * 0.55f, x + e * 0.18f, y + e * 0.55f, paint(Color.rgb(20, 70, 30), Paint.Style.STROKE, e * 0.05f))
                // Antennen
                for (s in intArrayOf(-1, 1)) {
                    val bx = x + s * e * 0.5f; val by = y - e * 2.0f
                    cv.drawLine(bx, by, bx + s * e * 0.5f, by - e * 0.7f, paint(Color.rgb(60, 180, 80), Paint.Style.STROKE, e * 0.08f))
                    cv.drawCircle(bx + s * e * 0.5f, by - e * 0.75f, e * 0.15f, paint(Color.rgb(255, 230, 60)))
                }
            }
            27 -> animal(cv, x, y, e, eyeY, Color.rgb(230, 170, 90), true)  // Katze
            28 -> animal(cv, x, y, e, eyeY, Color.rgb(150, 100, 60), false) // Hund
            29 -> { // Hase
                for (s in intArrayOf(-1, 1)) {
                    val ex = x + s * e * 0.55f
                    cv.drawOval(RectF(ex - e * 0.28f, y - e * 3.3f, ex + e * 0.28f, y - e * 1.2f), paint(Color.rgb(245, 240, 240)))
                    cv.drawOval(RectF(ex - e * 0.14f, y - e * 3.0f, ex + e * 0.14f, y - e * 1.4f), paint(Color.rgb(250, 160, 180)))
                }
                cv.drawOval(RectF(x - e * 0.2f, y + e * 0.1f, x + e * 0.2f, y + e * 0.4f), paint(Color.rgb(250, 130, 160)))
                cv.drawRoundRect(RectF(x - e * 0.2f, y + e * 0.6f, x - e * 0.02f, y + e * 1.05f), 6f, 6f, paint(Color.WHITE))
                cv.drawRoundRect(RectF(x + e * 0.02f, y + e * 0.6f, x + e * 0.2f, y + e * 1.05f), 6f, 6f, paint(Color.WHITE))
                whiskers(cv, x, y + e * 0.3f, e)
            }
            30 -> { // Clown
                cv.drawCircle(x, y + e * 0.1f, e * 0.34f, paint(Color.rgb(230, 30, 40)))
                cv.drawCircle(x - e * 0.08f, y, e * 0.08f, paint(Color.argb(180, 255, 255, 255)))
                for (s in intArrayOf(-1, 1)) {
                    cv.drawCircle(x + s * e * 1.05f, y + e * 0.1f, e * 0.28f, paint(Color.argb(150, 240, 60, 80)))
                    val hx = x + s * e * 1.3f; val hy = y - e * 1.5f
                    cv.drawCircle(hx, hy, e * 0.7f, paint(if (s < 0) Color.rgb(250, 90, 40) else Color.rgb(60, 140, 250)))
                }
            }
            31 -> { // Sonnenbrille
                val r = e * 0.5f
                val dark = paint(Color.argb(235, 15, 15, 20))
                cv.drawRoundRect(RectF(x - e * 1.0f, eyeY - r * 0.7f, x - e * 0.08f, eyeY + r * 0.8f), r * 0.5f, r * 0.5f, dark)
                cv.drawRoundRect(RectF(x + e * 0.08f, eyeY - r * 0.7f, x + e * 1.0f, eyeY + r * 0.8f), r * 0.5f, r * 0.5f, dark)
                cv.drawLine(x - e * 0.08f, eyeY - r * 0.2f, x + e * 0.08f, eyeY - r * 0.2f, paint(Color.BLACK, Paint.Style.STROKE, e * 0.07f))
                cv.drawLine(x - e * 1.0f, eyeY - r * 0.1f, x - e * 1.5f, eyeY - r * 0.3f, paint(Color.BLACK, Paint.Style.STROKE, e * 0.07f))
                cv.drawLine(x + e * 1.0f, eyeY - r * 0.1f, x + e * 1.5f, eyeY - r * 0.3f, paint(Color.BLACK, Paint.Style.STROKE, e * 0.07f))
                cv.drawLine(x - e * 0.85f, eyeY - r * 0.5f, x - e * 0.55f, eyeY - r * 0.1f, paint(Color.argb(160, 255, 255, 255), Paint.Style.STROKE, e * 0.05f))
            }
            32 -> { // Krone
                val by = y - e * 1.7f
                val path = Path().apply {
                    moveTo(x - e * 0.9f, by); lineTo(x - e * 0.9f, by - e * 0.8f); lineTo(x - e * 0.45f, by - e * 0.4f)
                    lineTo(x, by - e * 1.0f); lineTo(x + e * 0.45f, by - e * 0.4f); lineTo(x + e * 0.9f, by - e * 0.8f)
                    lineTo(x + e * 0.9f, by); close()
                }
                cv.drawPath(path, paint(Color.rgb(255, 210, 40)))
                cv.drawPath(path, paint(Color.rgb(190, 130, 10), Paint.Style.STROKE, e * 0.05f))
                for (i in -1..1) cv.drawCircle(x + i * e * 0.45f, by - e * 0.15f, e * 0.09f, paint(Color.rgb(220, 30, 60)))
            }
            33 -> { // Monster
                cv.drawOval(RectF(x - e * 1.25f, y - e * 2.2f, x + e * 1.25f, y + e * 1.7f), paint(Color.argb(120, 150, 70, 210)))
                cv.drawCircle(x, eyeY - e * 0.3f, e * 0.55f, paint(Color.WHITE))
                cv.drawCircle(x, eyeY - e * 0.25f, e * 0.25f, paint(Color.BLACK))
                for (s in intArrayOf(-1, 1)) {
                    cv.drawCircle(x + s * e * 0.95f, eyeY + e * 0.1f, e * 0.28f, paint(Color.WHITE))
                    cv.drawCircle(x + s * e * 0.95f, eyeY + e * 0.1f, e * 0.12f, paint(Color.BLACK))
                    val h = Path().apply { moveTo(x + s * e * 0.6f, y - e * 1.8f); lineTo(x + s * e * 0.9f, y - e * 2.7f); lineTo(x + s * e * 1.1f, y - e * 1.7f); close() }
                    cv.drawPath(h, paint(Color.rgb(250, 240, 200)))
                }
                val m = Path().apply { moveTo(x - e * 0.7f, y + e * 0.75f); quadTo(x, y + e * 1.4f, x + e * 0.7f, y + e * 0.75f); close() }
                cv.drawPath(m, paint(Color.rgb(70, 10, 40)))
                for (i in -2..2) cv.drawRect(x + i * e * 0.25f - e * 0.07f, y + e * 0.8f, x + i * e * 0.25f + e * 0.07f, y + e * 1.0f, paint(Color.WHITE))
            }
        }
    }

    private fun whiskers(cv: Canvas, x: Float, y: Float, e: Float) {
        val p = paint(Color.argb(230, 255, 255, 255), Paint.Style.STROKE, e * 0.035f)
        val d = paint(Color.argb(80, 0, 0, 0), Paint.Style.STROKE, e * 0.06f)
        for (s in intArrayOf(-1, 1)) for (k in -1..1) {
            cv.drawLine(x + s * e * 0.25f, y + k * e * 0.08f, x + s * e * 1.4f, y + k * e * 0.3f - e * 0.05f, d)
            cv.drawLine(x + s * e * 0.25f, y + k * e * 0.08f, x + s * e * 1.4f, y + k * e * 0.3f - e * 0.05f, p)
        }
    }

    private fun animal(cv: Canvas, x: Float, y: Float, e: Float, eyeY: Float, fur: Int, cat: Boolean) {
        if (cat) {
            for (s in intArrayOf(-1, 1)) {
                val t = Path().apply {
                    moveTo(x + s * e * 0.35f, y - e * 1.5f); lineTo(x + s * e * 0.95f, y - e * 2.5f); lineTo(x + s * e * 1.35f, y - e * 1.2f); close()
                }
                cv.drawPath(t, paint(fur))
                val t2 = Path().apply {
                    moveTo(x + s * e * 0.6f, y - e * 1.55f); lineTo(x + s * e * 0.95f, y - e * 2.15f); lineTo(x + s * e * 1.18f, y - e * 1.4f); close()
                }
                cv.drawPath(t2, paint(Color.rgb(250, 160, 175)))
            }
            val n = Path().apply { moveTo(x - e * 0.15f, y + e * 0.1f); lineTo(x + e * 0.15f, y + e * 0.1f); lineTo(x, y + e * 0.3f); close() }
            cv.drawPath(n, paint(Color.rgb(240, 110, 140)))
            whiskers(cv, x, y + e * 0.3f, e)
        } else {
            for (s in intArrayOf(-1, 1)) {
                cv.save(); cv.rotate(s * 14f, x + s * e * 1.35f, y - e * 1.4f)
                cv.drawOval(RectF(x + s * e * 1.35f - e * 0.4f, y - e * 1.6f, x + s * e * 1.35f + e * 0.4f, y + e * 0.2f), paint(fur))
                cv.restore()
            }
            cv.drawOval(RectF(x - e * 0.28f, y - e * 0.02f, x + e * 0.28f, y + e * 0.32f), paint(Color.rgb(30, 25, 25)))
            cv.drawOval(RectF(x - e * 0.1f, y + e * 0.05f, x - e * 0.0f, y + e * 0.12f), paint(Color.argb(160, 255, 255, 255)))
            val tg = Path().apply { addRoundRect(RectF(x - e * 0.2f, y + e * 0.7f, x + e * 0.2f, y + e * 1.35f), e * 0.2f, e * 0.2f, Path.Direction.CW) }
            cv.drawPath(tg, paint(Color.rgb(240, 100, 130)))
            cv.drawLine(x, y + e * 0.75f, x, y + e * 1.2f, paint(Color.rgb(190, 60, 90), Paint.Style.STROKE, e * 0.03f))
        }
    }
}
