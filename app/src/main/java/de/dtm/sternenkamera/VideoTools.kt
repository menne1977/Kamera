package de.dtm.sternenkamera

import android.graphics.*
import android.media.*
import java.io.File
import java.nio.ByteBuffer

/** Zeitlupe (Zeitstempel dehnen) und Zeitraffer (Bilder -> MP4) */
object VideoTools {

    /** Video-Spur aus in dehnen: Faktor 4 = 4x langsamer. Ton wird weggelassen. */
    fun slowRemux(inFd: java.io.FileDescriptor, outFd: java.io.FileDescriptor, factor: Int, rotation: Int): Boolean {
        val ex = MediaExtractor()
        var mux: MediaMuxer? = null
        try {
            ex.setDataSource(inFd)
            var vt = -1
            for (i in 0 until ex.trackCount) {
                val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("video/")) { vt = i; break }
            }
            if (vt < 0) return false
            val fmt = ex.getTrackFormat(vt)
            ex.selectTrack(vt)
            mux = MediaMuxer(outFd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            mux.setOrientationHint(rotation)
            val ti = mux.addTrack(fmt)
            mux.start()
            val size = if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
            val buf = ByteBuffer.allocate(maxOf(size, 3_000_000))
            val info = MediaCodec.BufferInfo()
            while (true) {
                buf.clear()
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                info.set(0, n, ex.sampleTime * factor, if ((ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                mux.writeSampleData(ti, buf, info)
                ex.advance()
            }
            mux.stop()
            return true
        } catch (e: Exception) {
            return false
        } finally {
            try { mux?.release() } catch (e: Exception) { }
            ex.release()
        }
    }

    /** JPEG-Dateien (gleich groß) zu einem MP4 mit fps Bildern pro Sekunde */
    fun encodeLapse(files: List<File>, outFd: java.io.FileDescriptor, fps: Int): Boolean {
        if (files.isEmpty()) return false
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(files[0].absolutePath, o)
        val w = o.outWidth and 1.inv(); val h = o.outHeight and 1.inv()
        if (w <= 0 || h <= 0) return false
        var codec: MediaCodec? = null
        var mux: MediaMuxer? = null
        var started = false
        try {
            val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, (w.toLong() * h * 4).coerceAtMost(30_000_000L).toInt())
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val cd = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec = cd
            cd.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surf = cd.createInputSurface()
            cd.start()
            val mx = MediaMuxer(outFd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            mux = mx
            var track = -1
            var outN = 0L
            val info = MediaCodec.BufferInfo()
            fun drain(end: Boolean) {
                while (true) {
                    val i = cd.dequeueOutputBuffer(info, if (end) 10_000 else 0)
                    if (i == MediaCodec.INFO_TRY_AGAIN_LATER) { if (!end) return else continue }
                    if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = mx.addTrack(cd.outputFormat); mx.start(); started = true
                    } else if (i >= 0) {
                        val b = cd.getOutputBuffer(i)!!
                        if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0
                        if (info.size > 0 && started) { info.presentationTimeUs = outN * 1_000_000L / fps; outN++; b.position(info.offset); b.limit(info.offset + info.size); mx.writeSampleData(track, b, info) }
                        cd.releaseOutputBuffer(i, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                    }
                }
            }
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            for ((n, f) in files.withIndex()) {
                val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: continue
                val c = surf.lockCanvas(null)
                c.drawBitmap(bmp, null, Rect(0, 0, w, h), paint)
                surf.unlockCanvasAndPost(c)
                bmp.recycle()
                drain(false)
            }
            cd.signalEndOfInputStream()
            drain(true)
            return started
        } catch (e: Exception) {
            return false
        } finally {
            try { codec?.stop() } catch (e: Exception) { }
            try { codec?.release() } catch (e: Exception) { }
            try { if (started) mux?.stop() } catch (e: Exception) { }
            try { mux?.release() } catch (e: Exception) { }
        }
    }
}
