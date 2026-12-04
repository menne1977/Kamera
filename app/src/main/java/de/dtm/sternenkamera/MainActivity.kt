@file:Suppress("DEPRECATION")

package de.dtm.sternenkamera

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.*
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.media.ExifInterface
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.util.TypedValue
import android.view.*
import android.widget.*
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.*

class MainActivity : Activity() {

    // ------------------------------------------------------------------ Modi
    enum class Mode(val title: String, val hint: String) {
        AUTO("AUTO", "Automatik – Kamera regelt alles, Belichtung mit EV korrigieren"),
        MANUAL("MANUELL", "Alles von Hand: ISO, Verschlusszeit, Fokus, Weißabgleich"),
        STARS("STERNE", "Stativ! Fokus ∞, hohe ISO, lange Belichtung. Mehrere Bilder = weniger Rauschen"),
        TRAILS("STERNSPUREN", "Viele Bilder werden aufgehellt übereinandergelegt → Sternspuren / Lichtspuren"),
        LONG("LANGZEIT", "Tagsüber: viele Bilder gemittelt = wie ND-Filter (Wasser weich, Leute verschwinden)"),
        INTERVAL("INTERVALL", "Zeitraffer: Bilder in festem Abstand einzeln speichern"),
        VIDEO("VIDEO", "Video: Auflösung, Bildrate, Belichtung Auto oder Manuell, Ton, Stabilisierung")
    }

    private enum class Param(val title: String) {
        ISO("ISO"), TIME("ZEIT"), FOCUS("FOKUS"), WB("WB"), EV("EV"),
        FRAMES("BILDER"), INTERVAL("ABSTAND"), TIMER("TIMER"), ZOOM("ZOOM"),
        VEXP("BELICHT."), RES("AUFLÖSUNG"), FPS("FPS")
    }

    // ------------------------------------------------------------------ Kamera
    private lateinit var cm: CameraManager
    private var camThread: HandlerThread? = null
    private var camHandler: Handler? = null
    private var procThread: HandlerThread? = null
    private var procHandler: Handler? = null
    private val main = Handler(Looper.getMainLooper())

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var chars: CameraCharacteristics? = null
    private var jpegReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var previewSize = Size(1440, 1080)
    private var cameraIds = listOf<String>()
    private var cameraNames = listOf<String>()
    private var opening = false

    // Fähigkeiten
    private var manualOk = false
    private var rawOk = false
    private var isoRange = Range(100, 3200)
    private var expRange = Range(100_000L, 1_000_000_000L)
    private var minFocus = 0f
    private var evRange = Range(0, 0)
    private var evStep = 1f
    private var zoomMax = 1f
    private var sensorOrientation = 90
    private var nrModes = intArrayOf()
    private var awbModes = intArrayOf()
    private var flashOk = false

    // ------------------------------------------------------------------ Einstellungen
    private lateinit var prefs: android.content.SharedPreferences
    private var mode = Mode.AUTO
    private var iso = 800
    private var expNs = 1_000_000_000L / 30
    private var afAuto = true
    private var focusD = 0f          // Dioptrien, 0 = unendlich
    private var wbIndex = 0          // 0..5 Presets, ab 6 Kelvin
    private var evIndex = 0
    private var frames = 1
    private var intervalS = 5
    private var timerS = 0
    private var zoom = 1f
    private var saveRaw = false
    private var fullRes = false
    private var jpegQuality = 95
    private var nrIndex = 2          // 0 aus, 1 schnell, 2 hoch
    private var showGrid = true
    private var redMode = false
    private var torch = false
    private var volumeShutter = true
    private var camIndex = 0

    // Video
    private var videoManual = false
    private var videoResIndex = 0
    private var fps = 30
    private var recordAudio = true
    private var stabilize = true
    private var hevc = false
    private var videoSizes = listOf<Size>()
    private var fpsOptions = listOf(30)
    private var vstabModes = intArrayOf()
    private var oisModes = intArrayOf()
    private var fpsRanges = arrayOf<Range<Int>>()
    private var videoSurface: Surface? = null
    private var recorder: MediaRecorder? = null
    private var recPfd: ParcelFileDescriptor? = null
    private var recUri: Uri? = null
    @Volatile private var recording = false
    private var recStartMs = 0L
    private var lastMime = "image/*"

    // Weißabgleich-Referenz (Tageslicht) für Kelvin
    private var refGains: RggbChannelVector? = null
    private var refTransform: ColorSpaceTransform? = null

    // Live-Werte aus der Vorschau
    @Volatile private var liveIso = 0
    @Volatile private var liveExp = 0L
    @Volatile private var liveFocus = 0f
    private var lastInfoUpdate = 0L

    // ------------------------------------------------------------------ Aufnahme
    private inner class Job(val m: Mode, val total: Int, val stack: Stacker?, val wantRaw: Boolean) {
        var taken = 0
        var received = 0
        var saved = 0
        @Volatile var cancelled = false
        var finished = false
        var startMs = 0L
        var startWall = 0L
        var expStartMs = 0L
        var rawResult: TotalCaptureResult? = null
        var rawImage: Image? = null
        var rawDone = !wantRaw
        var jpegDone = false
    }

    @Volatile private var job: Job? = null
    private var countdown = 0
    private var lastUri: Uri? = null

    // ------------------------------------------------------------------ UI
    private lateinit var root: FrameLayout
    private lateinit var texture: TextureView
    private lateinit var grid: StarGrid
    private lateinit var modeRow: LinearLayout
    private lateinit var paramRow: LinearLayout
    private lateinit var panel: LinearLayout
    private lateinit var panelTitle: TextView
    private lateinit var panelValue: TextView
    private lateinit var panelSeek: SeekBar
    private lateinit var panelAuto: TextView
    private lateinit var infoText: TextView
    private lateinit var hintText: TextView
    private lateinit var bigText: TextView
    private lateinit var shutter: ShutterView
    private lateinit var thumb: ImageView
    private var openParam: Param? = null
    private val paramViews = HashMap<Param, TextView>()
    private val modeViews = HashMap<Mode, TextView>()

    private val accent = Color.rgb(255, 196, 64)

    // ================================================================== Lebenszyklus
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        prefs = getSharedPreferences("einstellungen", MODE_PRIVATE)
        loadPrefs()
        findCameras()
        buildUi()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 1)
        }
    }

    override fun onRequestPermissionsResult(rc: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(rc, perms, res)
        val ci = perms.indexOf(Manifest.permission.CAMERA)
        if (ci < 0) return
        if (res.size > ci && res[ci] == PackageManager.PERMISSION_GRANTED) {
            if (texture.isAvailable) openCamera()
        } else {
            toast("Ohne Kamera-Erlaubnis geht es nicht")
        }
    }

    override fun onResume() {
        super.onResume()
        startThreads()
        applyRedMode()
        hideSystemBars()
        if (texture.isAvailable) openCamera()
    }

    override fun onPause() {
        if (recording) stopRecording()
        job?.let { it.cancelled = true }
        job = null
        countdown = 0
        main.removeCallbacksAndMessages(null)
        closeCamera()
        stopThreads()
        savePrefs()
        super.onPause()
    }

    private fun hideSystemBars() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
    }

    private fun startThreads() {
        if (camThread == null) {
            camThread = HandlerThread("kamera").also { it.start(); camHandler = Handler(it.looper) }
        }
        if (procThread == null) {
            procThread = HandlerThread("verarbeitung").also { it.start(); procHandler = Handler(it.looper) }
        }
    }

    private fun stopThreads() {
        camThread?.quitSafely(); camThread = null; camHandler = null
        // Verarbeitung darf noch fertig speichern
        procThread?.quitSafely(); procThread = null; procHandler = null
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (volumeShutter && (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                    keyCode == KeyEvent.KEYCODE_CAMERA)) {
            if (event?.repeatCount == 0) onShutter()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    // ================================================================== Einstellungen speichern
    private fun loadPrefs() {
        mode = try { Mode.valueOf(prefs.getString("mode", "AUTO")!!) } catch (e: Exception) { Mode.AUTO }
        iso = prefs.getInt("iso", 800)
        expNs = prefs.getLong("exp", 1_000_000_000L / 30)
        afAuto = prefs.getBoolean("af", true)
        focusD = prefs.getFloat("focus", 0f)
        wbIndex = prefs.getInt("wb", 0)
        evIndex = prefs.getInt("ev", 0)
        frames = prefs.getInt("frames", 1)
        intervalS = prefs.getInt("interval", 5)
        timerS = prefs.getInt("timer", 0)
        saveRaw = prefs.getBoolean("raw", false)
        fullRes = prefs.getBoolean("fullres", false)
        jpegQuality = prefs.getInt("q", 95)
        nrIndex = prefs.getInt("nr", 2)
        showGrid = prefs.getBoolean("grid", true)
        redMode = prefs.getBoolean("red", false)
        volumeShutter = prefs.getBoolean("vol", true)
        camIndex = prefs.getInt("cam", 0)
        videoManual = prefs.getBoolean("vman", false)
        videoResIndex = prefs.getInt("vres", 0)
        fps = prefs.getInt("fps", 30)
        recordAudio = prefs.getBoolean("audio", true)
        stabilize = prefs.getBoolean("stab", true)
        hevc = prefs.getBoolean("hevc", false)
    }

    private fun savePrefs() {
        prefs.edit()
            .putString("mode", mode.name).putInt("iso", iso).putLong("exp", expNs)
            .putBoolean("af", afAuto).putFloat("focus", focusD).putInt("wb", wbIndex)
            .putInt("ev", evIndex).putInt("frames", frames).putInt("interval", intervalS)
            .putInt("timer", timerS).putBoolean("raw", saveRaw).putBoolean("fullres", fullRes)
            .putInt("q", jpegQuality).putInt("nr", nrIndex).putBoolean("grid", showGrid)
            .putBoolean("red", redMode).putBoolean("vol", volumeShutter).putInt("cam", camIndex)
            .putBoolean("vman", videoManual).putInt("vres", videoResIndex).putInt("fps", fps)
            .putBoolean("audio", recordAudio).putBoolean("stab", stabilize).putBoolean("hevc", hevc)
            .apply()
    }

    // ================================================================== Kameras finden
    private fun findCameras() {
        val ids = ArrayList<String>(); val names = ArrayList<String>()
        var back = 0; var front = 0
        try {
            for (id in cm.cameraIdList) {
                val c = cm.getCameraCharacteristics(id)
                val facing = c.get(CameraCharacteristics.LENS_FACING)
                val f = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
                val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
                val man = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
                val label = when (facing) {
                    CameraCharacteristics.LENS_FACING_BACK -> { back++; "Hinten $back" }
                    CameraCharacteristics.LENS_FACING_FRONT -> { front++; "Vorne $front" }
                    else -> "Extern"
                }
                val extra = (if (f != null) " · %.1f mm".format(f) else "") + (if (man) " · manuell" else " · nur Auto")
                ids.add(id); names.add(label + extra)
            }
        } catch (e: Exception) { }
        cameraIds = ids; cameraNames = names
        if (camIndex !in cameraIds.indices) camIndex = 0
    }

    private fun readCharacteristics(c: CameraCharacteristics) {
        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        manualOk = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
        rawOk = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)
        isoRange = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: Range(100, 3200)
        val er = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: Range(100_000L, 1_000_000_000L)
        val maxFrame = c.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION) ?: er.upper
        expRange = Range(er.lower, min(er.upper, max(maxFrame, er.lower)))
        minFocus = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        evRange = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
        evStep = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 1f
        zoomMax = if (Build.VERSION.SDK_INT >= 30) {
            c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.upper ?: 1f
        } else c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
        sensorOrientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        nrModes = c.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: intArrayOf()
        awbModes = c.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) ?: intArrayOf()
        flashOk = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) ?: false
        vstabModes = c.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: intArrayOf()
        oisModes = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: intArrayOf()
        fpsRanges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: arrayOf()
        iso = iso.coerceIn(isoRange.lower, isoRange.upper)
        expNs = expNs.coerceIn(expRange.lower, expRange.upper)
        focusD = focusD.coerceIn(0f, max(minFocus, 0f))
        evIndex = evIndex.coerceIn(evRange.lower, evRange.upper)
        zoom = zoom.coerceIn(1f, max(1f, zoomMax))
        if (minFocus <= 0f) afAuto = true
        if (!manualOk && mode != Mode.AUTO && mode != Mode.INTERVAL && mode != Mode.VIDEO) mode = Mode.AUTO
        refGains = null; refTransform = null
        isoSteps = buildIsoSteps(); timeSteps = buildTimeSteps()
    }

    // ================================================================== Kamera öffnen
    private fun openCamera() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        if (device != null || opening || cameraIds.isEmpty()) return
        val h = camHandler ?: return
        opening = true
        val id = cameraIds[camIndex]
        try {
            val c = cm.getCameraCharacteristics(id)
            chars = c
            readCharacteristics(c)
            val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
            val jpegSizes = map.getOutputSizes(ImageFormat.JPEG)
            val big = jpegSizes.maxByOrNull { it.width.toLong() * it.height }!!
            val aspect = big.width.toFloat() / big.height
            val jpegSize = if (fullRes) big else {
                jpegSizes.filter { it.width.toLong() * it.height <= 13_000_000L && abs(it.width.toFloat() / it.height - aspect) < 0.02f }
                    .maxByOrNull { it.width.toLong() * it.height } ?: big
            }
            // ---- Video
            val recSizes = map.getOutputSizes(MediaRecorder::class.java) ?: arrayOf()
            val vs = ArrayList<Size>()
            for (want in listOf(Size(3840, 2160), Size(2560, 1440), Size(1920, 1080), Size(1280, 720))) {
                if (recSizes.any { it.width == want.width && it.height == want.height }) vs.add(want)
            }
            if (vs.isEmpty()) recSizes.filter { it.width <= 3840 }.maxByOrNull { it.width * it.height }?.let { vs.add(it) }
            videoSizes = vs
            if (videoResIndex !in videoSizes.indices) videoResIndex = max(0, videoSizes.indexOfFirst { it.width == 1920 })
            val vSize = videoSizes.getOrNull(videoResIndex)
            if (vSize != null) {
                val minDur = try { map.getOutputMinFrameDuration(MediaRecorder::class.java, vSize) } catch (e: Exception) { 0L }
                val opts = listOf(24, 25, 30, 60).filter { f ->
                    fpsRanges.any { it.upper == f } && (minDur <= 0L || minDur <= 1_000_000_000L / f + 100_000L)
                }
                fpsOptions = opts.ifEmpty { listOf(30) }
                if (fps !in fpsOptions) fps = if (30 in fpsOptions) 30 else fpsOptions.last()
            }
            val videoNow = mode == Mode.VIDEO && vSize != null
            val pAspect = if (videoNow) vSize!!.width.toFloat() / vSize.height else aspect

            val prevSizes = map.getOutputSizes(SurfaceTexture::class.java)
            previewSize = prevSizes.filter {
                it.width <= 1920 && it.height <= 1440 && abs(it.width.toFloat() / it.height - pAspect) < 0.02f
            }.maxByOrNull { it.width * it.height } ?: prevSizes.minByOrNull { abs(it.width - 1440) }!!

            jpegReader?.close(); rawReader?.close(); rawReader = null
            jpegReader = ImageReader.newInstance(jpegSize.width, jpegSize.height, ImageFormat.JPEG, 3).also {
                it.setOnImageAvailableListener({ r -> onJpeg(r) }, h)
            }
            if (rawOk) {
                val rawSize = map.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width.toLong() * it.height }
                if (rawSize != null) {
                    rawReader = ImageReader.newInstance(rawSize.width, rawSize.height, ImageFormat.RAW_SENSOR, 2).also {
                        it.setOnImageAvailableListener({ r -> onRaw(r) }, h)
                    }
                } else rawOk = false
            }
            videoSurface?.release(); videoSurface = null
            if (videoNow) {
                val surf = MediaCodec.createPersistentInputSurface()
                // Oberfläche einmal mit einem Probe-Recorder vorbereiten
                val dummy = java.io.File(cacheDir, "probe.mp4")
                try {
                    buildRecorder(surf, null, dummy.absolutePath, false).apply { prepare(); release() }
                    videoSurface = surf
                } catch (e: Exception) {
                    surf.release()
                    main.post { toast("Video wird nicht unterstützt: ${e.message}") }
                }
                dummy.delete()
            }
            main.post { layoutTexture(); refreshAllUi() }
            cm.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) { opening = false; device = d; createSession() }
                override fun onDisconnected(d: CameraDevice) { opening = false; d.close(); device = null }
                override fun onError(d: CameraDevice, error: Int) {
                    opening = false; d.close(); device = null
                    main.post { toast("Kamera-Fehler $error") }
                }
            }, h)
        } catch (e: Exception) {
            opening = false
            toast("Kamera lässt sich nicht öffnen: ${e.message}")
        }
    }

    private fun closeCamera() {
        try { session?.close() } catch (e: Exception) { }
        session = null
        try { device?.close() } catch (e: Exception) { }
        device = null
        jpegReader?.close(); jpegReader = null
        rawReader?.close(); rawReader = null
        previewSurface?.release(); previewSurface = null
        videoSurface?.release(); videoSurface = null
        opening = false
    }

    private fun reopenCamera() {
        job?.cancelled = true; job = null
        closeCamera()
        camHandler?.post { main.post { openCamera() } }
    }

    private fun createSession() {
        val d = device ?: return
        val st = texture.surfaceTexture ?: return
        st.setDefaultBufferSize(previewSize.width, previewSize.height)
        previewSurface?.release()
        val ps = Surface(st)
        previewSurface = ps
        val vsurf = videoSurface
        val outs = if (mode == Mode.VIDEO && vsurf != null) arrayListOf(ps, vsurf)
        else arrayListOf(ps, jpegReader!!.surface).also { o -> rawReader?.let { o.add(it.surface) } }
        try {
            d.createCaptureSession(outs, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    session = s
                    startPreview()
                }
                override fun onConfigureFailed(s: CameraCaptureSession) {
                    if (rawReader != null && mode != Mode.VIDEO) {
                        // manche Kameras schaffen RAW + JPEG + Vorschau nicht gleichzeitig
                        rawReader?.close(); rawReader = null; rawOk = false
                        createSession()
                    } else main.post { toast("Kamera-Sitzung fehlgeschlagen") }
                }
            }, camHandler)
        } catch (e: Exception) {
            main.post { toast("Sitzung: ${e.message}") }
        }
    }

    // ================================================================== Anfragen bauen
    private fun isManual(m: Mode = mode) = manualOk && m != Mode.AUTO && (m != Mode.VIDEO || videoManual)
    private fun frameNs() = 1_000_000_000L / max(1, fps)
    private fun curTimeSteps(): List<Long> =
        if (mode == Mode.VIDEO) timeSteps.filter { it <= frameNs() }.ifEmpty { listOf(frameNs()) } else timeSteps

    private fun applyCommon(b: CaptureRequest.Builder, still: Boolean) {
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        val video = mode == Mode.VIDEO
        if (video) {
            fpsRanges.firstOrNull { it.lower == fps && it.upper == fps }
                ?.let { b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
        }
        if (isManual() && video) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, min(expNs, frameNs()))
            b.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, frameNs())
        } else if (isManual()) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            if (still) {
                b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, expNs)
                b.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
                b.set(CaptureRequest.SENSOR_FRAME_DURATION, expNs)
            } else {
                // Vorschau: max. 1/15 s, Helligkeit über ISO ausgleichen
                val pe = min(expNs, 66_000_000L)
                val pIso = (iso.toDouble() * expNs / pe).roundToInt().coerceIn(isoRange.lower, isoRange.upper)
                b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, pe)
                b.set(CaptureRequest.SENSOR_SENSITIVITY, pIso)
                b.set(CaptureRequest.SENSOR_FRAME_DURATION, pe)
            }
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, evIndex)
        }
        // Fokus
        if (afAuto || minFocus <= 0f) {
            b.set(CaptureRequest.CONTROL_AF_MODE, if (video) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                else CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        } else {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusD)
        }
        applyWb(b)
        // Stabilisierung: im Video an (wenn gewünscht), bei Stativ-Modi aus
        if (video && stabilize && vstabModes.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON))
            b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)
        else if (vstabModes.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF))
            b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        if (oisModes.size > 1) {
            val tripod = mode == Mode.STARS || mode == Mode.TRAILS || mode == Mode.LONG
            val ois = if (tripod || (video && !stabilize)) CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
                      else CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
            if (oisModes.contains(ois)) b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, ois)
        }
        // Rauschunterdrückung
        val nrWanted = when (nrIndex) {
            0 -> CaptureRequest.NOISE_REDUCTION_MODE_OFF
            1 -> CaptureRequest.NOISE_REDUCTION_MODE_FAST
            else -> CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
        }
        if (nrModes.contains(nrWanted)) b.set(CaptureRequest.NOISE_REDUCTION_MODE, nrWanted)
        // Zoom
        if (zoom > 1.001f) {
            if (Build.VERSION.SDK_INT >= 30) {
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
            } else chars?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let { a ->
                val cw = (a.width() / zoom).toInt(); val ch = (a.height() / zoom).toInt()
                val l = (a.width() - cw) / 2; val t = (a.height() - ch) / 2
                b.set(CaptureRequest.SCALER_CROP_REGION, Rect(l, t, l + cw, t + ch))
            }
        }
        if (flashOk) b.set(CaptureRequest.FLASH_MODE,
            if (torch) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
    }

    private val wbPresetModes = intArrayOf(
        CaptureRequest.CONTROL_AWB_MODE_AUTO, CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT,
        CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT, CaptureRequest.CONTROL_AWB_MODE_SHADE,
        CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT, CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT
    )
    private val wbPresetNames = arrayOf("Auto", "Tageslicht", "Bewölkt", "Schatten", "Glühlampe", "Leuchtstoff")
    private val kelvinMin = 2000
    private val kelvinStep = 100
    private val kelvinCount = 81 // 2000..10000
    private fun wbCount() = wbPresetModes.size + kelvinCount
    private fun kelvinOf(i: Int) = kelvinMin + (i - wbPresetModes.size) * kelvinStep
    private fun wbLabel(i: Int) = if (i < wbPresetModes.size) wbPresetNames[i] else "${kelvinOf(i)} K"

    private fun applyWb(b: CaptureRequest.Builder) {
        if (wbIndex < wbPresetModes.size) {
            val m = wbPresetModes[wbIndex]
            b.set(CaptureRequest.CONTROL_AWB_MODE, if (awbModes.contains(m)) m else CaptureRequest.CONTROL_AWB_MODE_AUTO)
            return
        }
        val rg = refGains; val rt = refTransform
        if (!manualOk || rg == null || rt == null) {
            // zuerst Tageslicht-Referenz einmessen
            b.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT)
            return
        }
        val k = kelvinOf(wbIndex).toDouble()
        val ref = kelvinRgb(5500.0); val cur = kelvinRgb(k)
        val fr = (ref[0] / ref[1]) / (cur[0] / cur[1])
        val fb = (ref[2] / ref[1]) / (cur[2] / cur[1])
        val gr = (rg.red * fr).toFloat().coerceIn(0.2f, 8f)
        val gb = (rg.blue * fb).toFloat().coerceIn(0.2f, 8f)
        b.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
        b.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
        b.set(CaptureRequest.COLOR_CORRECTION_GAINS, RggbChannelVector(gr, rg.greenEven, rg.greenOdd, gb))
        b.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, rt)
    }

    /** Farbe eines schwarzen Strahlers (Näherung nach Tanner Helland), Werte 1..255 */
    private fun kelvinRgb(k: Double): DoubleArray {
        val t = k / 100.0
        val r = if (t <= 66) 255.0 else 329.698727446 * (t - 60).pow(-0.1332047592)
        val g = if (t <= 66) 99.4708025861 * ln(t) - 161.1195681661 else 288.1221695283 * (t - 60).pow(-0.0755148492)
        val b = if (t >= 66) 255.0 else if (t <= 19) 1.0 else 138.5177312231 * ln(t - 10) - 305.0447927307
        return doubleArrayOf(r.coerceIn(1.0, 255.0), g.coerceIn(1.0, 255.0), b.coerceIn(1.0, 255.0))
    }

    private val previewCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, res: TotalCaptureResult) {
            liveIso = res.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0
            liveExp = res.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
            liveFocus = res.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f
            if (res.get(CaptureResult.CONTROL_AWB_MODE) == CaptureResult.CONTROL_AWB_MODE_DAYLIGHT) {
                val g = res.get(CaptureResult.COLOR_CORRECTION_GAINS)
                val t = res.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)
                if (g != null && t != null) {
                    val needed = refGains == null
                    refGains = g; refTransform = t
                    if (needed && wbIndex >= wbPresetModes.size) main.post { startPreview() }
                }
            }
            val now = SystemClock.uptimeMillis()
            if (now - lastInfoUpdate > 300) { lastInfoUpdate = now; main.post { updateInfo() } }
        }
    }

    private fun startPreview() {
        val s = session ?: return
        val d = device ?: return
        val ps = previewSurface ?: return
        if (job != null || recording) return
        try {
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            b.addTarget(ps)
            applyCommon(b, false)
            s.setRepeatingRequest(b.build(), previewCallback, camHandler)
        } catch (e: Exception) { }
    }

    // ================================================================== Auslöser
    private fun onShutter() {
        if (recording) { stopRecording(); return }
        val j = job
        if (j != null) { cancelJob(j); return }
        if (countdown > 0 || shutter.state == 2) {
            countdown = 0; main.removeCallbacks(countdownTick); main.removeCallbacks(startAfterCountdown)
            setBig(""); shutter.state = 0; return
        }
        if (session == null) { toast("Kamera nicht bereit"); return }
        closePanel()
        if (timerS > 0) {
            countdown = timerS
            shutter.state = 2
            main.post(countdownTick)
        } else startJob()
    }

    private val countdownTick = object : Runnable {
        override fun run() {
            if (countdown <= 0) return
            setBig(countdown.toString())
            countdown--
            if (countdown == 0) main.postDelayed(startAfterCountdown, 1000)
            else main.postDelayed(this, 1000)
        }
    }

    private val startAfterCountdown = Runnable { setBig(""); startJob() }

    private fun startJob() {
        countdown = 0
        if (mode == Mode.VIDEO) { startRecording(); return }
        val s = session ?: return
        val m = mode
        val total = when (m) {
            Mode.AUTO, Mode.MANUAL -> 1
            Mode.STARS -> frames
            Mode.TRAILS, Mode.LONG -> max(2, frames)
            Mode.INTERVAL -> frames
            Mode.VIDEO -> 1
        }.coerceIn(1, Stacker.MAX_FRAMES)
        val stack = when {
            m == Mode.TRAILS -> Stacker(lighten = true)
            (m == Mode.LONG || m == Mode.STARS) && total > 1 -> Stacker(lighten = false)
            else -> null
        }
        val wantRaw = saveRaw && rawReader != null && total == 1
        val j = Job(m, total, stack, wantRaw)
        j.startMs = SystemClock.uptimeMillis()
        j.startWall = System.currentTimeMillis()
        job = j
        shutter.state = 1
        main.post(progressTick)
        camHandler?.post {
            try { s.stopRepeating() } catch (e: Exception) { }
            captureNext(j)
        }
    }

    private fun buildStill(j: Job): CaptureRequest {
        val b = device!!.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
        b.addTarget(jpegReader!!.surface)
        if (j.wantRaw) b.addTarget(rawReader!!.surface)
        applyCommon(b, true)
        if (!isManual()) b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        b.set(CaptureRequest.JPEG_ORIENTATION, if (j.stack != null) 0 else sensorOrientation)
        b.set(CaptureRequest.JPEG_QUALITY, jpegQuality.toByte())
        if (rawOk) b.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,
            if (j.wantRaw) CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON else CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_OFF)
        return b.build()
    }

    /** läuft im Kamera-Thread */
    private fun captureNext(j: Job) {
        if (job !== j || j.finished) return
        if (j.cancelled || j.taken >= j.total) {
            if (j.received >= j.taken) finishJob(j)
            return
        }
        val s = session ?: run { finishJob(j); return }
        try {
            val req = buildStill(j)
            j.taken++
            j.expStartMs = SystemClock.uptimeMillis()
            s.capture(req, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(cs: CameraCaptureSession, r: CaptureRequest, res: TotalCaptureResult) {
                    if (j.wantRaw) { j.rawResult = res; tryWriteDng(j) }
                }
                override fun onCaptureFailed(cs: CameraCaptureSession, r: CaptureRequest, f: CaptureFailure) {
                    main.post { toast("Aufnahme fehlgeschlagen") }
                    j.received++
                    j.jpegDone = true; j.rawDone = true
                    afterFrame(j)
                }
            }, camHandler)
        } catch (e: Exception) {
            main.post { toast("Fehler: ${e.message}") }
            finishJob(j)
        }
    }

    private fun onJpeg(r: ImageReader) {
        val img = try { r.acquireNextImage() } catch (e: Exception) { null } ?: return
        val buf = img.planes[0].buffer
        val bytes = ByteArray(buf.remaining()); buf.get(bytes)
        img.close()
        val j = job ?: return
        j.received++
        val st = j.stack
        if (st != null) {
            procHandler?.post { st.add(bytes) }
        } else {
            val idx = j.received
            procHandler?.post {
                val name = if (j.total > 1) "${stamp(j.startWall)}_%03d".format(idx) else stamp(System.currentTimeMillis())
                saveJpeg(bytes, name)
            }
        }
        j.jpegDone = true
        afterFrame(j)
    }

    /** läuft im Kamera-Thread */
    private fun afterFrame(j: Job) {
        if (j.total == 1) {
            if (j.jpegDone && j.rawDone) finishJob(j)
            return
        }
        if (j.m == Mode.INTERVAL && !j.cancelled && j.taken < j.total) {
            val due = j.startMs + j.taken.toLong() * intervalS * 1000L
            val wait = max(0L, due - SystemClock.uptimeMillis())
            if (wait > 1500) {
                // zwischendurch Vorschau zeigen
                startPreviewDuringJob()
            }
            camHandler?.postDelayed({
                if (job === j) {
                    try { session?.stopRepeating() } catch (e: Exception) { }
                    captureNext(j)
                }
            }, wait)
        } else captureNext(j)
    }

    private fun startPreviewDuringJob() {
        val s = session ?: return; val d = device ?: return; val ps = previewSurface ?: return
        try {
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            b.addTarget(ps); applyCommon(b, false)
            s.setRepeatingRequest(b.build(), null, camHandler)
        } catch (e: Exception) { }
    }

    private fun onRaw(r: ImageReader) {
        val img = try { r.acquireNextImage() } catch (e: Exception) { null } ?: return
        val j = job
        if (j == null || !j.wantRaw || j.rawImage != null) { img.close(); return }
        j.rawImage = img
        tryWriteDng(j)
    }

    private fun tryWriteDng(j: Job) {
        val img = j.rawImage ?: return
        val res = j.rawResult ?: return
        val c = chars ?: return
        j.rawImage = null
        try {
            val uri = insertMedia("${stamp(System.currentTimeMillis())}.dng", "image/x-adobe-dng")
            if (uri != null) {
                contentResolver.openOutputStream(uri)?.use { out ->
                    DngCreator(c, res).use { dng ->
                        dng.setOrientation(exifOrientation(sensorOrientation))
                        dng.writeImage(out, img)
                    }
                }
                publish(uri)
            }
        } catch (e: Exception) {
            main.post { toast("RAW nicht gespeichert: ${e.message}") }
        } finally {
            img.close()
        }
        j.rawDone = true
        afterFrame(j)
    }

    private fun cancelJob(j: Job) {
        j.cancelled = true
        setBig("Stopp …")
        camHandler?.post {
            if (job === j && j.received >= j.taken) finishJob(j)
        }
    }

    /** läuft im Kamera-Thread */
    private fun finishJob(j: Job) {
        if (j.finished) return
        j.finished = true
        val st = j.stack
        val ph = procHandler
        val done = Runnable {
            main.post {
                if (job === j) job = null
                shutter.state = 0
                setBig("")
                startPreview()
            }
        }
        if (st != null && ph != null) {
            main.post { setBig("Verrechne ${j.received} Bilder …") }
            ph.post {
                try {
                    val bmp = st.result(sensorOrientation)
                    if (bmp != null) {
                        val uri = insertMedia("${stamp(j.startWall)}_${if (j.m == Mode.TRAILS) "Spuren" else "Stack"}${st.count}.jpg", "image/jpeg")
                        if (uri != null) {
                            contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality, it) }
                            publish(uri)
                            val t = Bitmap.createScaledBitmap(bmp, max(1, bmp.width / 16), max(1, bmp.height / 16), true)
                            main.post { thumb.setImageBitmap(t) }
                        }
                        bmp.recycle()
                    }
                } catch (e: OutOfMemoryError) {
                    main.post { toast("Zu wenig Speicher – Auflösung in Einstellungen senken") }
                } catch (e: Exception) {
                    main.post { toast("Stack-Fehler: ${e.message}") }
                }
                done.run()
            }
        } else if (ph != null) {
            ph.post(done) // nach dem Speichern
        } else done.run()
    }

    private val progressTick = object : Runnable {
        override fun run() {
            val j = job ?: return
            if (j.finished) return
            val sb = StringBuilder()
            if (j.total > 1) sb.append("Bild ${min(j.taken, j.total)} / ${j.total}")
            val e = if (isManual(j.m)) expNs else 0L
            if (e >= 1_000_000_000L && j.taken > j.received) {
                val left = ((j.expStartMs + e / 1_000_000L - SystemClock.uptimeMillis()) / 1000.0).coerceAtLeast(0.0)
                if (sb.isNotEmpty()) sb.append("\n")
                sb.append("Belichtung … noch %.0f s".format(ceil(left)))
            } else if (j.m == Mode.INTERVAL && j.taken == j.received && j.taken < j.total) {
                val due = j.startMs + j.taken.toLong() * intervalS * 1000L
                val left = ((due - SystemClock.uptimeMillis()) / 1000.0).coerceAtLeast(0.0)
                sb.append("\nnächstes in %.0f s".format(ceil(left)))
            }
            if (!j.cancelled) setBig(sb.toString())
            main.postDelayed(this, 250)
        }
    }

    // ================================================================== Video
    private fun audioAllowed() = recordAudio &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun buildRecorder(surface: Surface, fd: java.io.FileDescriptor?, path: String?, audio: Boolean): MediaRecorder {
        val size = videoSizes.getOrNull(videoResIndex) ?: Size(1920, 1080)
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
        if (audio) r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
        r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        if (fd != null) r.setOutputFile(fd) else r.setOutputFile(path)
        val px = size.width.toLong() * size.height
        val base = when {
            px >= 3840L * 2160 -> 45_000_000
            px >= 2560L * 1440 -> 30_000_000
            px >= 1920L * 1080 -> 18_000_000
            else -> 10_000_000
        }
        var br = if (fps >= 50) base * 3 / 2 else base
        if (hevc) br = br * 6 / 10
        r.setVideoEncodingBitRate(br)
        r.setVideoFrameRate(fps)
        r.setVideoSize(size.width, size.height)
        r.setVideoEncoder(if (hevc) MediaRecorder.VideoEncoder.HEVC else MediaRecorder.VideoEncoder.H264)
        if (audio) {
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(192_000)
            r.setAudioSamplingRate(48_000)
            r.setAudioChannels(2)
        }
        r.setOrientationHint(sensorOrientation)
        r.setInputSurface(surface)
        return r
    }

    private fun startRecording() {
        val s = session; val d = device; val ps = previewSurface; val vsurf = videoSurface
        if (s == null || d == null || ps == null || vsurf == null) { toast("Video nicht bereit"); shutter.state = 0; return }
        try {
            val v = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "${stamp(System.currentTimeMillis())}.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/DTM Sternenkamera")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v) ?: throw Exception("kein Speicherplatz")
            val pfd = contentResolver.openFileDescriptor(uri, "w") ?: throw Exception("Datei")
            val r = buildRecorder(vsurf, pfd.fileDescriptor, null, audioAllowed())
            r.prepare()
            recorder = r; recPfd = pfd; recUri = uri
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            b.addTarget(ps); b.addTarget(vsurf)
            applyCommon(b, false)
            s.setRepeatingRequest(b.build(), previewCallback, camHandler)
            r.start()
            recording = true
            recStartMs = SystemClock.uptimeMillis()
            shutter.state = 1
            main.post(recTick)
        } catch (e: Exception) {
            toast("Aufnahme-Fehler: ${e.message}")
            cleanupRecorder(false)
            shutter.state = 0
            startPreview()
        }
    }

    private fun stopRecording() {
        if (!recording) return
        recording = false
        main.removeCallbacks(recTick)
        var ok = true
        try { session?.stopRepeating() } catch (e: Exception) { }
        try { recorder?.stop() } catch (e: Exception) { ok = false; toast("Video zu kurz") }
        cleanupRecorder(ok)
        shutter.state = 0
        setBig("")
        refreshAllUi()
        startPreview()
    }

    private fun cleanupRecorder(ok: Boolean) {
        try { recorder?.release() } catch (e: Exception) { }
        recorder = null
        try { recPfd?.close() } catch (e: Exception) { }
        recPfd = null
        val uri = recUri ?: return
        recUri = null
        if (ok) {
            val v = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            contentResolver.update(uri, v, null, null)
            lastUri = uri; lastMime = "video/*"
            procHandler?.post {
                try {
                    val t = contentResolver.loadThumbnail(uri, Size(240, 240), null)
                    main.post { thumb.setImageBitmap(t) }
                } catch (e: Exception) { }
            }
        } else {
            try { contentResolver.delete(uri, null, null) } catch (e: Exception) { }
        }
    }

    private val recTick = object : Runnable {
        override fun run() {
            if (!recording) return
            val sec = (SystemClock.uptimeMillis() - recStartMs) / 1000
            infoText.text = "● REC  %02d:%02d".format(sec / 60, sec % 60) + "\n" + videoLabel() + " · ${fps} fps"
            main.postDelayed(this, 500)
        }
    }

    private fun videoLabel(): String {
        val v = videoSizes.getOrNull(videoResIndex) ?: return "–"
        return when (v.height) { 2160 -> "4K"; 1440 -> "1440p"; 1080 -> "1080p"; 720 -> "720p"; else -> "${v.width}×${v.height}" }
    }

    private val reopenLater = Runnable { reopenCamera() }

    // ================================================================== Speichern
    private fun stamp(ms: Long) = "DTM_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.GERMANY).format(Date(ms))

    private fun insertMedia(name: String, mime: String): Uri? {
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/DTM Sternenkamera")
            put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        return contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
    }

    private fun publish(uri: Uri) {
        val v = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
        contentResolver.update(uri, v, null, null)
        lastUri = uri
        lastMime = "image/*"
    }

    private fun saveJpeg(bytes: ByteArray, baseName: String) {
        try {
            val uri = insertMedia("$baseName.jpg", "image/jpeg") ?: return
            contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            publish(uri)
            // Vorschaubild
            val o = BitmapFactory.Options().apply { inSampleSize = 16 }
            var t = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            if (t != null) {
                val rot = try {
                    when (ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270
                        else -> 0
                    }
                } catch (e: Exception) { 0 }
                if (rot != 0) {
                    val m = Matrix().apply { postRotate(rot.toFloat()) }
                    t = Bitmap.createBitmap(t, 0, 0, t.width, t.height, m, true)
                }
                val tt = t
                main.post { thumb.setImageBitmap(tt) }
            }
        } catch (e: Exception) {
            main.post { toast("Speichern fehlgeschlagen: ${e.message}") }
        }
    }

    private fun exifOrientation(deg: Int) = when ((deg % 360 + 360) % 360) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }

    private fun openGallery() {
        val u = lastUri
        try {
            val i = if (u != null) Intent(Intent.ACTION_VIEW).setDataAndType(u, lastMime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            else Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            startActivity(i)
        } catch (e: Exception) { toast("Keine Galerie-App gefunden") }
    }

    // ================================================================== Werte-Listen
    private var isoSteps = listOf(100, 200, 400, 800, 1600, 3200)
    private var timeSteps = listOf(1_000_000_000L / 30)

    private fun buildIsoSteps(): List<Int> {
        val nice = intArrayOf(25, 32, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250,
            1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800, 16000, 20000, 25600, 32000, 40000, 51200)
        val l = nice.filter { it > isoRange.lower && it < isoRange.upper }.toMutableList()
        l.add(0, isoRange.lower); l.add(isoRange.upper)
        return l.distinct()
    }

    private fun buildTimeSteps(): List<Long> {
        val s = 1_000_000_000.0
        val denoms = intArrayOf(32000, 16000, 8000, 6400, 5000, 4000, 3200, 2500, 2000, 1600, 1250, 1000, 800, 640, 500,
            400, 320, 250, 200, 160, 125, 100, 80, 60, 50, 40, 30, 25, 20, 15, 13, 10, 8, 6, 5, 4, 3)
        val secs = doubleArrayOf(0.4, 0.5, 0.6, 0.8, 1.0, 1.3, 1.6, 2.0, 2.5, 3.2, 4.0, 5.0, 6.0, 8.0, 10.0, 13.0,
            15.0, 20.0, 25.0, 30.0, 40.0, 50.0, 60.0, 90.0, 120.0, 180.0, 240.0, 300.0)
        val all = denoms.map { (s / it).toLong() } + secs.map { (s * it).toLong() }
        val l = all.filter { it > expRange.lower && it < expRange.upper }.toMutableList()
        l.add(0, expRange.lower); l.add(expRange.upper)
        return l.distinct().sorted()
    }

    private val frameSteps = listOf(1, 2, 3, 4, 5, 6, 8, 10, 12, 15, 20, 25, 30, 40, 50, 60, 80, 100, 120)
    private val intervalSteps = listOf(1, 2, 3, 4, 5, 8, 10, 15, 20, 30, 45, 60, 90, 120, 180, 300, 600)
    private val timerSteps = listOf(0, 2, 3, 5, 10, 15, 30, 60)

    private fun fmtTime(ns: Long): String {
        val s = ns / 1e9
        return when {
            s >= 1.0 -> if (abs(s - s.roundToInt()) < 0.05) "${s.roundToInt()} s" else "%.1f s".format(s)
            s >= 0.3 -> "%.1f s".format(s)
            else -> "1/${(1.0 / s).roundToInt()}"
        }
    }

    private fun fmtFocus(d: Float) = if (d <= 0.001f) "∞" else {
        val m = 1f / d
        if (m >= 1f) "%.1f m".format(m) else "${(m * 100).roundToInt()} cm"
    }

    private fun fmtEv(i: Int): String {
        val v = i * evStep
        return (if (v > 0) "+" else "") + "%.1f".format(v)
    }

    private fun nearestIdx(list: List<Long>, v: Long) = list.indices.minByOrNull { abs(list[it] - v) } ?: 0
    private fun nearestIdxI(list: List<Int>, v: Int) = list.indices.minByOrNull { abs(list[it] - v) } ?: 0

    // ================================================================== Modus wechseln
    private fun setMode(m: Mode) {
        if (job != null || recording) return
        if (!manualOk && m != Mode.AUTO && m != Mode.INTERVAL && m != Mode.VIDEO) {
            toast("Diese Kamera erlaubt keine manuelle Belichtung – andere Kamera in ⚙ wählen")
            return
        }
        val sessionChange = (m == Mode.VIDEO) != (mode == Mode.VIDEO)
        mode = m
        when (m) {
            Mode.STARS -> {
                if (minFocus > 0f) { afAuto = false; focusD = 0f }
                iso = isoSteps[nearestIdxI(isoSteps, 1600)]
                expNs = timeSteps[nearestIdx(timeSteps, 15_000_000_000L)]
                if (timerS == 0) timerS = 3
                nrIndex = 2
                torch = false
            }
            Mode.TRAILS -> {
                if (minFocus > 0f) { afAuto = false; focusD = 0f }
                iso = isoSteps[nearestIdxI(isoSteps, 800)]
                expNs = timeSteps[nearestIdx(timeSteps, 20_000_000_000L)]
                if (frames < 10) frames = 60
                if (timerS == 0) timerS = 3
                torch = false
            }
            Mode.LONG -> {
                iso = isoRange.lower
                if (frames < 8) frames = 20
                if (timerS == 0) timerS = 2
            }
            Mode.INTERVAL -> {
                if (frames < 5) frames = 30
            }
            Mode.VIDEO -> {
                if (expNs > frameNs()) expNs = frameNs() / 2
                if (iso > 3200) iso = isoSteps[nearestIdxI(isoSteps, 400)]
            }
            else -> {}
        }
        closePanel()
        refreshAllUi()
        if (sessionChange) reopenCamera() else startPreview()
        savePrefs()
    }

    private fun paramsFor(m: Mode): List<Param> {
        val l = ArrayList<Param>()
        if (m == Mode.VIDEO) {
            if (manualOk) l.add(Param.VEXP)
            if (isManual(m)) { l.add(Param.ISO); l.add(Param.TIME) } else l.add(Param.EV)
            if (minFocus > 0f) l.add(Param.FOCUS)
            l.add(Param.WB)
            if (videoSizes.size > 1) l.add(Param.RES)
            if (fpsOptions.size > 1) l.add(Param.FPS)
            l.add(Param.TIMER)
            if (zoomMax > 1.01f) l.add(Param.ZOOM)
            return l
        }
        if (isManual(m)) { l.add(Param.ISO); l.add(Param.TIME) } else l.add(Param.EV)
        if (minFocus > 0f) l.add(Param.FOCUS)
        l.add(Param.WB)
        if (m == Mode.STARS || m == Mode.TRAILS || m == Mode.LONG || m == Mode.INTERVAL) l.add(Param.FRAMES)
        if (m == Mode.INTERVAL) l.add(Param.INTERVAL)
        l.add(Param.TIMER)
        if (zoomMax > 1.01f) l.add(Param.ZOOM)
        return l
    }

    private fun paramValue(p: Param): String = when (p) {
        Param.ISO -> iso.toString()
        Param.TIME -> fmtTime(expNs)
        Param.FOCUS -> if (afAuto) "AF" else fmtFocus(focusD)
        Param.WB -> wbLabel(wbIndex)
        Param.EV -> fmtEv(evIndex)
        Param.FRAMES -> "${if (mode == Mode.TRAILS || mode == Mode.LONG) max(2, frames) else frames}×"
        Param.INTERVAL -> "$intervalS s"
        Param.TIMER -> if (timerS == 0) "aus" else "$timerS s"
        Param.ZOOM -> "%.1f×".format(zoom)
        Param.VEXP -> if (videoManual) "MANUELL" else "AUTO"
        Param.RES -> videoLabel()
        Param.FPS -> "$fps"
    }

    // Slider: Anzahl Schritte, aktueller Index, Setzen
    private fun paramCount(p: Param) = when (p) {
        Param.ISO -> isoSteps.size
        Param.TIME -> curTimeSteps().size
        Param.FOCUS -> 201
        Param.WB -> wbCount()
        Param.EV -> evRange.upper - evRange.lower + 1
        Param.FRAMES -> frameSteps.size
        Param.INTERVAL -> intervalSteps.size
        Param.TIMER -> timerSteps.size
        Param.ZOOM -> ((zoomMax - 1f) * 10).roundToInt() + 1
        Param.VEXP -> 2
        Param.RES -> videoSizes.size
        Param.FPS -> fpsOptions.size
    }

    private fun paramIndex(p: Param) = when (p) {
        Param.ISO -> nearestIdxI(isoSteps, iso)
        Param.TIME -> nearestIdx(curTimeSteps(), expNs)
        Param.FOCUS -> if (minFocus > 0) ((focusD / minFocus).toDouble().pow(0.5) * 200).roundToInt() else 0
        Param.WB -> wbIndex
        Param.EV -> evIndex - evRange.lower
        Param.FRAMES -> nearestIdxI(frameSteps, frames)
        Param.INTERVAL -> nearestIdxI(intervalSteps, intervalS)
        Param.TIMER -> nearestIdxI(timerSteps, timerS)
        Param.ZOOM -> ((zoom - 1f) * 10).roundToInt()
        Param.VEXP -> if (videoManual) 1 else 0
        Param.RES -> videoResIndex
        Param.FPS -> nearestIdxI(fpsOptions, fps)
    }

    private fun setParamIndex(p: Param, i: Int) {
        when (p) {
            Param.ISO -> iso = isoSteps[i]
            Param.TIME -> expNs = curTimeSteps()[i]
            Param.FOCUS -> { afAuto = false; focusD = ((i / 200.0).pow(2) * minFocus).toFloat() }
            Param.WB -> wbIndex = i
            Param.EV -> evIndex = evRange.lower + i
            Param.FRAMES -> frames = frameSteps[i]
            Param.INTERVAL -> intervalS = intervalSteps[i]
            Param.TIMER -> timerS = timerSteps[i]
            Param.ZOOM -> zoom = 1f + i / 10f
            Param.VEXP -> videoManual = i == 1
            Param.RES -> if (i != videoResIndex) {
                videoResIndex = i
                main.removeCallbacks(reopenLater); main.postDelayed(reopenLater, 700)
            }
            Param.FPS -> { fps = fpsOptions[i]; if (expNs > frameNs()) expNs = frameNs() }
        }
        updatePanelValue()
        refreshParamRow()
        updateInfo()
        if (p != Param.FRAMES && p != Param.INTERVAL && p != Param.TIMER && p != Param.RES) startPreview()
    }

    // ================================================================== UI bauen
    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
    private fun dpi(v: Int) = dp(v.toFloat()).roundToInt()

    private fun chipBg(active: Boolean) = GradientDrawable().apply {
        cornerRadius = dp(18f)
        setColor(if (active) accent else Color.argb(150, 30, 30, 30))
        setStroke(dpi(1), if (active) accent else Color.argb(120, 255, 255, 255))
    }

    private fun chip(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dpi(14), dpi(8), dpi(14), dpi(8))
        background = chipBg(false)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { marginEnd = dpi(6) }
    }

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        texture = TextureView(this)
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { openCamera() }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        root.addView(texture, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))

        grid = StarGrid(this)
        root.addView(grid, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))

        // ---- oben: Modi + Info
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(8), dpi(30), dpi(8), dpi(6))
            setBackgroundColor(Color.argb(110, 0, 0, 0))
        }
        val modeScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (m in Mode.values()) {
            val c = chip(m.title)
            c.setOnClickListener { setMode(m) }
            modeViews[m] = c
            modeRow.addView(c)
        }
        modeScroll.addView(modeRow)
        top.addView(modeScroll)
        infoText = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 13f; setPadding(dpi(4), dpi(6), dpi(4), 0)
            typeface = Typeface.MONOSPACE
        }
        hintText = TextView(this).apply {
            setTextColor(Color.argb(200, 255, 255, 255)); textSize = 11f; setPadding(dpi(4), dpi(2), dpi(4), 0)
        }
        top.addView(infoText); top.addView(hintText)
        root.addView(top, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // ---- Mitte: Countdown / Fortschritt
        bigText = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 34f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setShadowLayer(8f, 0f, 0f, Color.BLACK)
        }
        root.addView(bigText, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        // ---- unten
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(140, 0, 0, 0))
            setPadding(dpi(8), dpi(6), dpi(8), dpi(18))
        }

        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(10), dpi(8), dpi(10), dpi(8))
            background = GradientDrawable().apply { cornerRadius = dp(14f); setColor(Color.argb(200, 20, 20, 20)) }
            visibility = View.GONE
        }
        val pHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        panelTitle = TextView(this).apply { setTextColor(accent); textSize = 13f; typeface = Typeface.DEFAULT_BOLD }
        panelValue = TextView(this).apply { setTextColor(Color.WHITE); textSize = 20f; typeface = Typeface.DEFAULT_BOLD; setPadding(dpi(12), 0, 0, 0) }
        val spacer = View(this)
        panelAuto = chip("AUTO")
        val minus = chip("−").apply { setOnClickListener { stepParam(-1) } }
        val plus = chip("+").apply { setOnClickListener { stepParam(1) } }
        pHead.addView(panelTitle); pHead.addView(panelValue)
        pHead.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))
        pHead.addView(panelAuto); pHead.addView(minus); pHead.addView(plus)
        panelSeek = SeekBar(this).apply { setPadding(dpi(8), dpi(14), dpi(8), dpi(8)) }
        panelSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, v: Int, fromUser: Boolean) {
                val p = openParam ?: return
                if (fromUser) setParamIndex(p, v)
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) { savePrefs() }
        })
        panel.addView(pHead); panel.addView(panelSeek)
        bottom.addView(panel)

        val paramScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; setPadding(0, dpi(8), 0, dpi(8)) }
        paramRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        paramScroll.addView(paramRow)
        bottom.addView(paramScroll)

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { cornerRadius = dp(10f); setColor(Color.DKGRAY); setStroke(dpi(2), Color.WHITE) }
            clipToOutline = true
            setOnClickListener { openGallery() }
        }
        shutter = ShutterView(this).apply { setOnClickListener { onShutter() } }
        val gear = TextView(this).apply {
            text = "⚙"; textSize = 30f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setOnClickListener { showSettings() }
        }
        actions.addView(thumb, LinearLayout.LayoutParams(dpi(56), dpi(56)))
        actions.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        actions.addView(shutter, LinearLayout.LayoutParams(dpi(84), dpi(84)))
        actions.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        actions.addView(gear, LinearLayout.LayoutParams(dpi(56), dpi(56)))
        bottom.addView(actions)

        root.addView(bottom, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)

        // Doppeltipp auf Vorschau = Fokus ∞ (schnell für Sterne)
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (minFocus > 0f) { afAuto = false; focusD = 0f; refreshAllUi(); startPreview(); toast("Fokus auf Unendlich") }
                return true
            }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean { closePanel(); return true }
        })
        texture.setOnTouchListener { _, ev -> gd.onTouchEvent(ev); true }
        refreshAllUi()
    }

    private fun layoutTexture() {
        val w = root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        // Hochformat: Puffer ist quer, also Höhe = Breite * (lang/kurz)
        val longS = max(previewSize.width, previewSize.height); val shortS = min(previewSize.width, previewSize.height)
        val h = (w.toLong() * longS / shortS).toInt()
        val lp = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
        texture.layoutParams = lp
        grid.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
    }

    private fun refreshAllUi() {
        for ((m, v) in modeViews) {
            val on = m == mode
            v.background = chipBg(on)
            v.setTextColor(if (on) Color.BLACK else Color.WHITE)
            v.alpha = if (manualOk || m == Mode.AUTO || m == Mode.INTERVAL || m == Mode.VIDEO) 1f else 0.35f
        }
        hintText.text = mode.hint + if (!manualOk) "\n⚠ Diese Kamera meldet keine manuelle Belichtung" else ""
        grid.visibility = if (showGrid) View.VISIBLE else View.GONE
        shutter.invalidate()
        refreshParamRow()
        updateInfo()
    }

    private fun refreshParamRow() {
        val list = paramsFor(mode)
        if (paramViews.keys != list.toSet() || paramRow.childCount != list.size) {
            paramRow.removeAllViews(); paramViews.clear()
            for (p in list) {
                val c = chip("")
                c.setOnClickListener { if (openParam == p) closePanel() else openPanel(p) }
                paramViews[p] = c
                paramRow.addView(c)
            }
        }
        for ((p, v) in paramViews) {
            v.text = "${p.title}\n${paramValue(p)}"
            v.setLineSpacing(0f, 0.9f)
            val on = p == openParam
            v.background = chipBg(on)
            v.setTextColor(if (on) Color.BLACK else Color.WHITE)
        }
        if (openParam != null && openParam !in list) closePanel()
    }

    private fun openPanel(p: Param) {
        openParam = p
        panel.visibility = View.VISIBLE
        panelTitle.text = p.title
        panelSeek.max = max(0, paramCount(p) - 1)
        panelSeek.progress = paramIndex(p)
        val autoAvail = p == Param.FOCUS || p == Param.WB
        panelAuto.visibility = if (autoAvail) View.VISIBLE else View.GONE
        panelAuto.text = if (p == Param.FOCUS) "AF" else "AUTO"
        panelAuto.setOnClickListener {
            if (p == Param.FOCUS) afAuto = true else wbIndex = 0
            panelSeek.progress = paramIndex(p)
            updatePanelValue(); refreshParamRow(); updateInfo(); startPreview(); savePrefs()
        }
        updatePanelValue()
        refreshParamRow()
    }

    private fun closePanel() {
        openParam = null
        if (::panel.isInitialized) panel.visibility = View.GONE
        if (::paramRow.isInitialized) refreshParamRow()
    }

    private fun stepParam(d: Int) {
        val p = openParam ?: return
        val n = (paramIndex(p) + d).coerceIn(0, paramCount(p) - 1)
        panelSeek.progress = n
        setParamIndex(p, n)
        savePrefs()
    }

    private fun updatePanelValue() {
        val p = openParam ?: return
        panelValue.text = paramValue(p) + when (p) {
            Param.TIME -> if (expNs >= expRange.upper) "  (Maximum dieser Kamera)" else ""
            Param.FOCUS -> if (!afAuto && focusD <= 0.001f) "  Unendlich – für Sterne" else ""
            else -> ""
        }
    }

    private fun updateInfo() {
        if (!::infoText.isInitialized) return
        if (recording) return
        val sb = StringBuilder()
        if (mode == Mode.VIDEO) sb.append("Video ${videoLabel()} · $fps fps${if (hevc) " · HEVC" else ""}${if (audioAllowed()) " · Ton" else " · ohne Ton"}\n")
        if (isManual() && mode == Mode.VIDEO) {
            sb.append("ISO $iso · ${fmtTime(min(expNs, frameNs()))}")
        } else if (isManual()) {
            sb.append("ISO $iso · ${fmtTime(expNs)}")
            val n = when (mode) { Mode.STARS -> frames; Mode.TRAILS, Mode.LONG -> max(2, frames); else -> 1 }
            if (n > 1) sb.append(" · ${n}× = gesamt ${fmtTime(expNs * n)}")
        } else {
            sb.append("Auto: ISO $liveIso · ${if (liveExp > 0) fmtTime(liveExp) else "–"} · EV ${fmtEv(evIndex)}")
        }
        sb.append("\nFokus ${if (afAuto) "AF " + fmtFocus(liveFocus) else fmtFocus(focusD)} · WB ${wbLabel(wbIndex)}")
        if (zoom > 1.01f) sb.append(" · %.1f×".format(zoom))
        if (saveRaw && rawReader != null) sb.append(" · RAW")
        if (mode != Mode.VIDEO) sb.append("\nmax. Belichtung: ${fmtTime(expRange.upper)} · ISO ${isoRange.lower}–${isoRange.upper}")
        infoText.text = sb.toString()
    }

    private fun setBig(t: String) { main.post { bigText.text = t } }

    private fun toast(t: String) { main.post { Toast.makeText(this, t, Toast.LENGTH_SHORT).show() } }

    // ================================================================== Rotlicht-Nachtmodus
    private fun applyRedMode() {
        if (!::root.isInitialized) return
        if (redMode) {
            val cmx = ColorMatrix(floatArrayOf(
                0.33f, 0.33f, 0.33f, 0f, 0f,
                0f, 0f, 0f, 0f, 0f,
                0f, 0f, 0f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f))
            val p = Paint().apply { colorFilter = ColorMatrixColorFilter(cmx) }
            root.setLayerType(View.LAYER_TYPE_HARDWARE, p)
            window.attributes = window.attributes.apply { screenBrightness = 0.05f }
        } else {
            root.setLayerType(View.LAYER_TYPE_NONE, null)
            window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        }
    }

    // ================================================================== Einstellungen
    private fun showSettings() {
        if (job != null || recording) return
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(20), dpi(10), dpi(20), dpi(10)) }
        fun sw(title: String, value: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
            val s = Switch(this).apply {
                text = title; isChecked = value; isEnabled = enabled; textSize = 15f
                setPadding(0, dpi(10), 0, dpi(10))
                setOnCheckedChangeListener { _, b -> onChange(b) }
            }
            box.addView(s)
        }
        fun label(t: String) = box.addView(TextView(this).apply { text = t; textSize = 13f; setPadding(0, dpi(14), 0, dpi(2)); setTextColor(accent) })

        var needReopen = false
        sw("RAW (DNG) zusätzlich speichern" + if (!rawOk) " – nicht unterstützt" else "", saveRaw, rawOk) { saveRaw = it }
        sw("Volle Auflösung (sonst ca. 12 MP, besser bei Nacht)", fullRes) { fullRes = it; needReopen = true }
        sw("Raster (Drittel-Linien)", showGrid) { showGrid = it }
        sw("Rotlicht-Nachtmodus (schont die Augen)", redMode) { redMode = it }
        sw("Taschenlampe", torch, flashOk) { torch = it }
        sw("Lautstärketaste = Auslöser", volumeShutter) { volumeShutter = it }

        label("Video")
        sw("Ton aufnehmen", recordAudio) {
            recordAudio = it
            if (it && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
        }
        sw("Video-Stabilisierung", stabilize) { stabilize = it }
        sw("HEVC / H.265 (kleinere Dateien)", hevc) { hevc = it }

        label("Rauschunterdrückung")
        val nrGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        arrayOf("Aus", "Schnell", "Hoch").forEachIndexed { i, t ->
            nrGroup.addView(RadioButton(this).apply { text = t; id = 100 + i; isChecked = nrIndex == i })
        }
        nrGroup.setOnCheckedChangeListener { _, id -> nrIndex = id - 100 }
        box.addView(nrGroup)

        label("JPEG-Qualität")
        val qText = TextView(this).apply { text = "$jpegQuality %" }
        val qSeek = SeekBar(this).apply {
            max = 50; progress = jpegQuality - 50
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, v: Int, f: Boolean) { jpegQuality = 50 + v; qText.text = "$jpegQuality %" }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
        }
        box.addView(qText); box.addView(qSeek)

        label("Kamera / Objektiv")
        val camGroup = RadioGroup(this)
        cameraNames.forEachIndexed { i, n ->
            camGroup.addView(RadioButton(this).apply { text = n; id = 200 + i; isChecked = i == camIndex })
        }
        camGroup.setOnCheckedChangeListener { _, id -> if (id - 200 != camIndex) { camIndex = id - 200; needReopen = true } }
        box.addView(camGroup)

        label("Tipps")
        box.addView(TextView(this).apply {
            textSize = 12f
            text = "• Sterne: Stativ, STERNE-Modus, Doppeltipp auf Bild = Fokus ∞ (dann mit Zoom prüfen und Fokus fein einstellen)\n" +
                   "• Ist die max. Belichtung deiner Kamera kurz, nimm mehrere BILDER – sie werden gemittelt (wie eine lange Belichtung, aber weniger Rauschen)\n" +
                   "• 500er-Regel gegen Strich-Sterne: Weitwinkel ca. 15–20 s\n" +
                   "• LANGZEIT tagsüber: niedrige ISO, kurze Zeit, 20–60 Bilder\n" +
                   "• Video: BELICHT. auf MANUELL = feste ISO/Zeit (Zeit max. 1/Bildrate); für flüssige Bewegung ca. 1/(2×fps)\n" +
                   "• Bilder: Pictures/DTM Sternenkamera · Videos: Movies/DTM Sternenkamera"
        })

        val scroll = ScrollView(this).apply { addView(box) }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Einstellungen")
            .setView(scroll)
            .setPositiveButton("Fertig", null)
            .setOnDismissListener {
                savePrefs()
                applyRedMode()
                hideSystemBars()
                if (needReopen) reopenCamera() else { refreshAllUi(); startPreview() }
            }
            .show()
    }

    // ================================================================== eigene Views
    inner class StarGrid(c: Context) : View(c) {
        private val p = Paint().apply { color = Color.argb(90, 255, 255, 255); strokeWidth = 2f }
        override fun onDraw(cv: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            for (i in 1..2) {
                cv.drawLine(w * i / 3, 0f, w * i / 3, h, p)
                cv.drawLine(0f, h * i / 3, w, h * i / 3, p)
            }
            // Mitte-Kreuz zum Ausrichten auf einen Stern
            val cx = w / 2; val cy = h / 2; val s = dp(10f)
            cv.drawLine(cx - s, cy, cx + s, cy, p); cv.drawLine(cx, cy - s, cx, cy + s, p)
        }
    }

    /** state: 0 bereit, 1 Aufnahme läuft (Stopp), 2 Countdown */
    inner class ShutterView(c: Context) : View(c) {
        var state = 0
            set(v) { field = v; postInvalidate() }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(5f); color = Color.WHITE }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(cv: Canvas) {
            val cx = width / 2f; val cy = height / 2f; val r = min(cx, cy) - dp(4f)
            cv.drawCircle(cx, cy, r, ring)
            when (state) {
                0 -> {
                    fill.color = if (mode == Mode.VIDEO) Color.rgb(230, 40, 40) else if (isManual()) accent else Color.WHITE
                    cv.drawCircle(cx, cy, r - dp(if (mode == Mode.VIDEO) 14f else 8f), fill)
                }
                1 -> { fill.color = Color.rgb(230, 50, 50); val s = r * 0.45f; cv.drawRoundRect(cx - s, cy - s, cx + s, cy + s, dp(6f), dp(6f), fill) }
                else -> { fill.color = Color.rgb(230, 120, 50); cv.drawCircle(cx, cy, r - dp(8f), fill) }
            }
        }
    }
}
