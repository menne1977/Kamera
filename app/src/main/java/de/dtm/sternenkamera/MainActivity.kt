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
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.RggbChannelVector
import android.media.ExifInterface
import android.media.Image
import android.media.ImageReader
import android.media.MediaActionSound
import android.media.MediaCodec
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.annotation.SuppressLint
import android.hardware.camera2.params.OutputConfiguration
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

class MainActivity : Activity(), SensorEventListener {

    // ------------------------------------------------------------------ Modi
    enum class Mode(val title: String, val hint: String) {
        AUTO("AUTO", "Automatik – tippen = Fokus/Belichtung, lange drücken = sperren, 2 Finger = Zoom"),
        PORTRAIT("PORTRÄT", "Person wird erkannt, Hintergrund weichgezeichnet (Stärke: UNSCHÄRFE)"),
        LANDSCAPE("LANDSCHAFT", "HDR: 3 Belichtungen werden verschmolzen – Himmel und Schatten mit Zeichnung. Ruhig halten"),
        MACRO("MAKRO", "Nah ran (ca. 3–10 cm). Kamera mit kürzester Naheinstellung wird gewählt, rote Punkte = scharf"),
        PANORAMA("360°", "Auslösen, dann langsam nach rechts drehen – Punkt in den Kreis bringen, Bilder kommen automatisch"),
        NIGHT("NACHT", "Bildstabilisator: 6 Bilder aus der Hand werden ausgerichtet und verrechnet – scharf und rauscharm bei wenig Licht"),
        FUN("SPASS", "Effekt wählen (EFFEKT): Alien, Katze, Hund, Spiegel, Kaleidoskop, Tunnel, Cartoon, Gemälde … live in der Vorschau"),
        ULTRA("ULTRA-RES", "6 Bilder aus der Hand → doppelte Pixelzahl mit mehr Details. Ruhig halten, nicht bewegte Motive"),
        SCAN("SCANNER", "Blatt flach legen und draufhalten: Rahmen wird erkannt, Ergebnis als entzerrtes PDF + JPG (Download/DTM Scans)"),
        BOOTH("KABINE", "Fotokabine: 4 Bilder hintereinander (Pose wechseln!), als Streifen oder 2×2 – Layout unter LAYOUT"),
        MULTI("MEHRFACH", "Mehrfachbelichtung: 2–5 Bilder werden überlagert, zwischen den Bildern ca. 3 s zum Umstellen"),
        SPORT("SPORT", "Bewegung einfrieren: sehr kurze Zeit (STOPP) bei automatisch erhöhter ISO, Serienbilder"),
        MANUAL("MANUELL", "Alles von Hand: ISO, Verschlusszeit, Fokus, Weißabgleich"),
        STARS("STERNE", "Stativ! Fokus ∞, hohe ISO, lange Belichtung. Mehrere Bilder = weniger Rauschen"),
        TRAILS("STERNSPUREN", "Viele Bilder werden aufgehellt übereinandergelegt → Sternspuren / Lichtspuren"),
        LONG("LANGZEIT", "Tagsüber: viele Bilder gemittelt = wie ND-Filter (Wasser weich, Leute verschwinden)"),
        INTERVAL("INTERVALL", "Zeitraffer: Bilder in festem Abstand einzeln speichern"),
        TIMELAPSE("ZEITRAFFER", "Zeitraffer-VIDEO: Bilder im Abstand (ABSTAND) aufnehmen, am Ende als MP4 zusammengesetzt – Stativ!"),
        VIDEO("VIDEO", "Video: Auflösung, Bildrate, Belichtung Auto oder Manuell, Ton, Stabilisierung"),
        SLOWMO("ZEITLUPE", "Zeitlupe: höchste Bildrate der Kamera (60/120 fps), danach auf FAKTOR gedehnt, ohne Ton")
    }

    fun isVid(m: Mode = mode) = m == Mode.VIDEO || m == Mode.SLOWMO
    private var slowFps = 30
    private fun vfps() = if (mode == Mode.SLOWMO) slowFps else fps

    private enum class Param(val title: String) {
        ISO("ISO"), TIME("ZEIT"), FOCUS("FOKUS"), WB("WB"), EV("EV"),
        FRAMES("BILDER"), INTERVAL("ABSTAND"), TIMER("TIMER"), ZOOM("ZOOM"),
        VEXP("BELICHT."), RES("AUFLÖSUNG"), FPS("FPS"),
        HDR("HDR"), BLUR("UNSCHÄRFE"), PANO("PANORAMA"), FILTER("FILTER"), BURST("SERIE"),
        FX("EFFEKT"), PANDIR("RICHTUNG"), SLOWF("FAKTOR"), LAPSE("RAFFER"), SCANM("SCAN"), BOOTHL("LAYOUT"), CLEAR("KLAR-ZOOM"), FREEZE("STOPP")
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

    // Edge-60-Ausbau
    private var filterIdx = 0
    private var contrastK = 0
    private var satK = 0
    private var brightK = 0
    private var warmK = 0
    private var vignetteOn = false
    private var grainOn = false
    private var formatIdx = 0          // 0 = 4:3, 1 = 16:9, 2 = 20:9 (Display), 3 = 1:1
    private var gridType = 1           // 0 aus, 1 Drittel, 2 Goldener Schnitt, 3 Quadrate, 4 Diagonale
    private var shutterSound = true
    private var volZoom = false
    private var burst = 1
    private var gpsOn = false
    private var edgeIdx = 1            // Schärfung 0 aus, 1 normal, 2 hoch
    private var maxResMode = false
    private var maxResFailed = false
    private var zoomMin = 1f
    private var mainCam = -1
    private var uwCam = -1
    private var teleCam = -1
    private lateinit var lensRow: LinearLayout
    private var lastLocation: Location? = null
    private var locListener: LocationListener? = null
    private var sound: MediaActionSound? = null
    private val burstSteps = listOf(1, 3, 5, 10, 20, 30)
    private val formatNames = arrayOf("4:3 (volle Sensorfläche)", "16:9", "20:9 (wie das Display)", "1:1 (quadratisch)")

    // Neue Funktionen
    private var hdrOn = true
    private var blurStrength = 5
    private var pano360 = true
    private var fullscreen = false
    private var wide169 = false
    private var peakingOn = false
    private var zebraOn = false
    private var histOn = true
    private var levelOn = true
    private var keepOriginal = true
    private var prevCamIndex = -1
    private var camMinFocus = listOf<Float>()
    private var camFacing = listOf<Int>()
    private var tapRegion: MeteringRectangle? = null
    private var aeLock = false
    private var maxAfRegions = 0
    private var maxAeRegions = 0
    private var fxActive = 0f
    private var activeShort = 0
    private var focalMm = 0f
    private var physShortMm = 0f
    private lateinit var assist: AssistOverlay
    private lateinit var topBar: View
    private lateinit var bottomBar: View
    private var anaThread: HandlerThread? = null
    private var anaHandler: Handler? = null
    @Volatile private var anaBusy = false
    private var sensorManager: SensorManager? = null
    private val rotM = FloatArray(9)
    private var yawDeg = 0.0
    private var yawUnwrapped = 0.0
    private var lastYaw = Double.NaN
    private var pitchDeg = 0.0
    private var lastSensorMs = 0L
    private var yawRate = 0.0

    private inner class Pano(val targets: List<Double>, val full: Boolean, val dir: Int = 0) {
        val frames = ArrayList<Processing.PanoFrame>()
        var yaw0 = 0.0
        var pitch0 = 0.0
        var next = 0
        var pending = false
        var exp = 0L
        var isoV = 0
        var focus = 0f
        var finished = false
    }
    @Volatile private var pano: Pano? = null

    // Erweiterungen
    private var fxIdx = 0
    private var panDir = 0
    private var slowFactor = 4
    private var lapseFps = 24
    private var scanMode = 0
    private var boothLayout = 0
    private var clearZoom = true
    private var freezeIdx = 2
    private val freezeSteps = listOf(250, 500, 1000, 2000, 4000)
    private var lastLensSwitch = 0L
    private lateinit var fxView: ImageView
    private lateinit var quadView: QuadView
    @Volatile private var fxBusy = false
    @Volatile private var resumed = false
    @Volatile private var camGen = 0
    private var reopenTries = 0
    private var fxThread: HandlerThread? = null
    private var fxHandler: Handler? = null
    private var fxIn: Bitmap? = null
    private val fxOut = arrayOfNulls<Bitmap>(2)
    private var fxFlip = 0
    @Volatile private var fxFaces: List<FaceFx.Face> = emptyList()
    private var fxFaceMs = 0L
    @Volatile private var scanBusy = false
    @Volatile private var scanQuad: FloatArray? = null
    @Volatile private var pitchRate = 0.0
    private var lastPitchMs = 0L

    // Weißabgleich-Referenz (Tageslicht) für Kelvin
    private var refGains: RggbChannelVector? = null
    private var refTransform: ColorSpaceTransform? = null

    // Live-Werte aus der Vorschau
    @Volatile private var liveIso = 0
    @Volatile private var liveExp = 0L
    @Volatile private var liveFocus = 0f
    private var lastInfoUpdate = 0L

    // ------------------------------------------------------------------ Aufnahme
    private inner class Job(val m: Mode, val total: Int, val stack: Stacker?, val wantRaw: Boolean,
                            val kind: Int = 0, val collect: ArrayList<ByteArray>? = null) {
        var baseExp = 0L
        var baseIso = 0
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
        var gapMs = 0L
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
        sound = MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) }
        buildUi()
        startThreads()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 1)
        }
    }

    override fun onRequestPermissionsResult(rc: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(rc, perms, res)
        if (perms.contains(Manifest.permission.ACCESS_FINE_LOCATION)) { startLocation(); return }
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
        resumed = true
        startThreads()
        fxBusy = false; scanBusy = false; anaBusy = false; reopenTries = 0
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        sensorManager?.let { sm ->
            val rv = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            if (rv != null) sm.registerListener(this, rv, SensorManager.SENSOR_DELAY_GAME)
        }
        main.postDelayed(analysisTick, 500)
        main.postDelayed(fxTick, 700)
        main.postDelayed(scanTick, 900)
        startLocation()
        applyRedMode()
        hideSystemBars()
        if (texture.isAvailable) openCamera()
    }

    override fun onPause() {
        if (recording) stopRecording()
        pano = null; assist.pano = null
        sensorManager?.unregisterListener(this)
        stopLocation()
        job?.let { it.cancelled = true }
        job = null
        countdown = 0
        main.removeCallbacksAndMessages(null)
        resumed = false
        closeCamera()
        if (::fxView.isInitialized) { fxView.visibility = View.GONE; fxView.setImageDrawable(null) }
        savePrefs()
        super.onPause()
    }

    override fun onDestroy() {
        sound?.release(); sound = null
        stopThreads()
        super.onDestroy()
    }

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        if (!gpsOn || locListener != null) return
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        try {
            for (pr in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                lm.getLastKnownLocation(pr)?.let { if (lastLocation == null || it.time > lastLocation!!.time) lastLocation = it }
            }
            val l = object : LocationListener {
                override fun onLocationChanged(loc: Location) { lastLocation = loc }
            }
            locListener = l
            for (pr in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                if (lm.isProviderEnabled(pr)) lm.requestLocationUpdates(pr, 10_000L, 10f, l, Looper.getMainLooper())
            }
        } catch (e: Exception) { }
    }

    private fun stopLocation() {
        val l = locListener ?: return
        try { (getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(l) } catch (e: Exception) { }
        locListener = null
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
        if (anaThread == null) {
            anaThread = HandlerThread("analyse").also { it.start(); anaHandler = Handler(it.looper) }
        }
        if (fxThread == null) {
            fxThread = HandlerThread("effekte").also { it.start(); fxHandler = Handler(it.looper) }
        }
        if (procThread == null) {
            procThread = HandlerThread("verarbeitung").also { it.start(); procHandler = Handler(it.looper) }
        }
    }

    private fun stopThreads() {
        camThread?.quitSafely(); camThread = null; camHandler = null
        anaThread?.quitSafely(); anaThread = null; anaHandler = null; anaBusy = false
        fxThread?.quitSafely(); fxThread = null; fxHandler = null; fxBusy = false
        // Verarbeitung darf noch fertig speichern
        procThread?.quitSafely(); procThread = null; procHandler = null
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (volZoom && (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP)) {
            val f = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) 1.1f else 1f / 1.1f
            zoom = (zoom * f).coerceIn(zoomMin, max(zoomMin, zoomMax))
            startPreview(); refreshParamRow(); refreshLensRow(); updateInfo()
            return true
        }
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
        hdrOn = prefs.getBoolean("hdr", true)
        blurStrength = prefs.getInt("blur", 5)
        pano360 = prefs.getBoolean("p360", true)
        fullscreen = prefs.getBoolean("full", false)
        wide169 = prefs.getBoolean("w169", false)
        peakingOn = prefs.getBoolean("peak", false)
        zebraOn = prefs.getBoolean("zebra", false)
        histOn = prefs.getBoolean("hist", true)
        levelOn = prefs.getBoolean("level", true)
        keepOriginal = prefs.getBoolean("orig", true)
        prevCamIndex = prefs.getInt("prevcam", -1)
        filterIdx = prefs.getInt("filter", 0)
        contrastK = prefs.getInt("con", 0); satK = prefs.getInt("sat", 0)
        brightK = prefs.getInt("bri", 0); warmK = prefs.getInt("warm", 0)
        vignetteOn = prefs.getBoolean("vig", false); grainOn = prefs.getBoolean("grain", false)
        formatIdx = prefs.getInt("fmt", if (wide169) 1 else 0)
        gridType = prefs.getInt("gridt", if (showGrid) 1 else 0)
        shutterSound = prefs.getBoolean("snd", true)
        volZoom = prefs.getBoolean("volzoom", false)
        burst = prefs.getInt("burst", 1)
        gpsOn = prefs.getBoolean("gps", false)
        edgeIdx = prefs.getInt("edge", 1)
        fxIdx = prefs.getInt("fx", 0).coerceIn(0, Fx.names.size - 1); panDir = prefs.getInt("pandir", 0)
        slowFactor = prefs.getInt("slowf", 4); lapseFps = prefs.getInt("lapsefps", 24); scanMode = prefs.getInt("scanm", 0)
        boothLayout = prefs.getInt("boothl", 0); clearZoom = prefs.getBoolean("clear", true); freezeIdx = prefs.getInt("freeze", 2).coerceIn(0, 4)
        if (prefs.getInt("ver", 0) < 3) fullscreen = true   // Edge 60: 20:9-Display ganz nutzen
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
            .putBoolean("hdr", hdrOn).putInt("blur", blurStrength).putBoolean("p360", pano360)
            .putBoolean("full", fullscreen).putBoolean("w169", wide169).putBoolean("peak", peakingOn)
            .putBoolean("zebra", zebraOn).putBoolean("hist", histOn).putBoolean("level", levelOn)
            .putBoolean("orig", keepOriginal).putInt("prevcam", prevCamIndex)
            .putInt("filter", filterIdx).putInt("con", contrastK).putInt("sat", satK).putInt("bri", brightK)
            .putInt("warm", warmK).putBoolean("vig", vignetteOn).putBoolean("grain", grainOn)
            .putInt("fmt", formatIdx).putInt("gridt", gridType).putBoolean("snd", shutterSound)
            .putBoolean("volzoom", volZoom).putInt("burst", burst).putBoolean("gps", gpsOn)
            .putInt("edge", edgeIdx).putInt("ver", 3).putInt("fx", fxIdx).putInt("pandir", panDir).putInt("slowf", slowFactor)
            .putInt("lapsefps", lapseFps).putInt("scanm", scanMode).putInt("boothl", boothLayout).putBoolean("clear", clearZoom).putInt("freeze", freezeIdx)
            .apply()
    }

    // ================================================================== Kameras finden
    private fun findCameras() {
        val ids = ArrayList<String>(); val names = ArrayList<String>()
        val mf = ArrayList<Float>(); val fc = ArrayList<Int>(); val fl = ArrayList<Float>()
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
                val minF = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
                val near = if (minF > 0f) " · ab ${(100f / minF).roundToInt()} cm" else ""
                ids.add(id); names.add(label + extra + near)
                mf.add(minF); fc.add(facing ?: -1); fl.add(f ?: 0f)
            }
        } catch (e: Exception) { }
        cameraIds = ids; cameraNames = names; camMinFocus = mf; camFacing = fc
        mainCam = fc.indexOf(CameraCharacteristics.LENS_FACING_BACK)
        uwCam = -1; teleCam = -1
        if (mainCam >= 0) {
            val mainF = fl[mainCam]
            for (i in fl.indices) {
                if (fc[i] != CameraCharacteristics.LENS_FACING_BACK || i == mainCam || fl[i] <= 0f) continue
                if (fl[i] < mainF * 0.75f && (uwCam < 0 || fl[i] < fl[uwCam])) uwCam = i
                if (fl[i] > mainF * 1.8f && (teleCam < 0 || fl[i] > fl[teleCam])) teleCam = i
            }
        }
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
        zoomMin = if (Build.VERSION.SDK_INT >= 30) {
            c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.lower ?: 1f
        } else 1f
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
        maxAfRegions = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
        maxAeRegions = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        val act = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        activeShort = if (act != null) min(act.width(), act.height()) else 0
        fxActive = c.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)?.getOrNull(0) ?: 0f
        focalMm = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f
        physShortMm = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.let { min(it.width, it.height) } ?: 0f
        tapRegion = null; aeLock = false
        if (::assist.isInitialized) assist.lockText = ""
        iso = iso.coerceIn(isoRange.lower, isoRange.upper)
        expNs = expNs.coerceIn(expRange.lower, expRange.upper)
        focusD = focusD.coerceIn(0f, max(minFocus, 0f))
        evIndex = evIndex.coerceIn(evRange.lower, evRange.upper)
        zoom = zoom.coerceIn(zoomMin, max(zoomMin, zoomMax))
        if (minFocus <= 0f) afAuto = true
        if (!manualOk && needsManual(mode)) mode = Mode.AUTO
        refGains = null; refTransform = null
        isoSteps = buildIsoSteps(); timeSteps = buildTimeSteps()
    }

    // ================================================================== Kamera öffnen
    private fun openCamera() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        if (!resumed || device != null || opening || cameraIds.isEmpty()) return
        val gen = camGen
        val h = camHandler ?: return
        opening = true
        val id = cameraIds[camIndex]
        try {
            val c = cm.getCameraCharacteristics(id)
            chars = c
            readCharacteristics(c)
            val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
            val jpegSizes = map.getOutputSizes(ImageFormat.JPEG)
            val hiRes = map.getHighResolutionOutputSizes(ImageFormat.JPEG) ?: arrayOf()
            val biggest = jpegSizes.maxByOrNull { it.width.toLong() * it.height }!!
            val wantAspect = if (formatIdx == 1 || formatIdx == 2) 16f / 9f else biggest.width.toFloat() / biggest.height
            fun pick(l: List<Size>) = l.filter { abs(it.width.toFloat() / it.height - wantAspect) < 0.03f }
                .maxByOrNull { it.width.toLong() * it.height }
            val big = pick(jpegSizes.toList() + hiRes.toList()) ?: biggest
            maxResMode = false
            var maxResSize: Size? = null
            if (fullRes && !maxResFailed && Build.VERSION.SDK_INT >= 31) {
                val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
                if (caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR)) {
                    val mm = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
                    val ms = mm?.getOutputSizes(ImageFormat.JPEG)?.toList()?.let { pick(it) }
                    if (ms != null && ms.width.toLong() * ms.height > big.width.toLong() * big.height * 1.2) maxResSize = ms
                }
            }
            val aspect = big.width.toFloat() / big.height
            val jpegSize = if (maxResSize != null) { maxResMode = true; maxResSize } else if (fullRes) big else {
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
                val opts = listOf(24, 25, 30, 60, 90, 120, 240).filter { f ->
                    fpsRanges.any { it.upper == f } && (minDur <= 0L || minDur <= 1_000_000_000L / f + 100_000L)
                }
                fpsOptions = opts.ifEmpty { listOf(30) }
                slowFps = fpsOptions.maxOrNull() ?: 30
                if (fps !in fpsOptions) fps = if (30 in fpsOptions) 30 else fpsOptions.last()
            }
            val videoNow = isVid() && vSize != null
            val pAspect = if (videoNow) vSize!!.width.toFloat() / vSize.height else aspect

            val prevSizes = map.getOutputSizes(SurfaceTexture::class.java)
            previewSize = prevSizes.filter {
                it.width <= 1920 && it.height <= 1440 && abs(it.width.toFloat() / it.height - pAspect) < 0.02f
            }.maxByOrNull { it.width * it.height } ?: prevSizes.minByOrNull { abs(it.width - 1440) }!!

            jpegReader?.close(); rawReader?.close(); rawReader = null
            jpegReader = ImageReader.newInstance(jpegSize.width, jpegSize.height, ImageFormat.JPEG, 3).also {
                it.setOnImageAvailableListener({ r -> onJpeg(r) }, h)
            }
            if (rawOk && !maxResMode) {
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
                override fun onOpened(d: CameraDevice) {
                    if (gen != camGen || !resumed) { try { d.close() } catch (e: Exception) { }; return }
                    opening = false; device = d; reopenTries = 0; createSession()
                }
                override fun onDisconnected(d: CameraDevice) {
                    try { d.close() } catch (e: Exception) { }
                    if (gen != camGen) return
                    opening = false; device = null; session = null
                    retryOpen()
                }
                override fun onError(d: CameraDevice, error: Int) {
                    try { d.close() } catch (e: Exception) { }
                    if (gen != camGen) return
                    opening = false; device = null; session = null
                    if (!retryOpen()) main.post { toast("Kamera-Fehler $error – App neu starten") }
                }
            }, h)
        } catch (e: Exception) {
            opening = false
            toast("Kamera lässt sich nicht öffnen: ${e.message}")
        }
    }

    private fun closeCamera() {
        camGen++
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

    /** nach Kamera-Fehler bis zu 3× neu öffnen */
    private fun retryOpen(): Boolean {
        if (!resumed || reopenTries >= 3) return false
        reopenTries++
        main.postDelayed({ if (resumed && device == null) { closeCamera(); openCamera() } }, 600L * reopenTries)
        return true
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
        val outs = if (isVid() && vsurf != null) arrayListOf(ps, vsurf)
        else arrayListOf(ps, jpegReader!!.surface).also { o -> rawReader?.let { o.add(it.surface) } }
        val cb = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (device !== d || !resumed) { try { s.close() } catch (e: Exception) { }; return }
                    session = s
                    startPreview()
                }
                override fun onConfigureFailed(s: CameraCaptureSession) {
                    if (device !== d) return
                    if (maxResMode && !isVid()) {
                        maxResFailed = true
                        main.post { toast("50 MP hier nicht möglich – höchste normale Auflösung"); reopenCamera() }
                    } else if (rawReader != null && !isVid()) {
                        // manche Kameras schaffen RAW + JPEG + Vorschau nicht gleichzeitig
                        rawReader?.close(); rawReader = null; rawOk = false
                        createSession()
                    } else main.post { toast("Kamera-Sitzung fehlgeschlagen") }
                }
            }
        try {
            if (maxResMode && !isVid() && Build.VERSION.SDK_INT >= 31) {
                val cfgs = outs.map { OutputConfiguration(it) }
                cfgs[1].addSensorPixelModeUsed(CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                d.createCaptureSessionByOutputConfigurations(cfgs, cb, camHandler)
            } else d.createCaptureSession(outs, cb, camHandler)
        } catch (e: Exception) {
            if (maxResMode) { maxResFailed = true; main.post { reopenCamera() } }
            else main.post { toast("Sitzung: ${e.message}") }
        }
    }

    // ================================================================== Anfragen bauen
    private fun isManual(m: Mode = mode) = manualOk && when (m) {
        Mode.MANUAL, Mode.STARS, Mode.TRAILS, Mode.LONG, Mode.INTERVAL -> true
        Mode.VIDEO, Mode.SLOWMO -> videoManual
        else -> false
    }
    private fun needsManual(m: Mode) = m == Mode.MANUAL || m == Mode.STARS || m == Mode.TRAILS || m == Mode.LONG
    private fun frameNs() = 1_000_000_000L / max(1, vfps())
    private fun curTimeSteps(): List<Long> =
        if (isVid()) timeSteps.filter { it <= frameNs() }.ifEmpty { listOf(frameNs()) } else timeSteps

    private fun applyCommon(b: CaptureRequest.Builder, still: Boolean) {
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        val video = isVid()
        if (video) {
            fpsRanges.firstOrNull { it.lower == vfps() && it.upper == vfps() }
                ?.let { b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
        }
        if (isManual() && video) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, min(expNs, frameNs()))
            b.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, frameNs())
        } else if (pano != null && manualOk && pano!!.exp > 0) {
            val pz = pano!!
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, pz.exp)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, pz.isoV)
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, max(pz.exp, 33_000_000L))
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
        val tr = tapRegion
        if (pano != null && minFocus > 0f) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, pano!!.focus)
        } else if (afAuto && tr != null && maxAfRegions > 0) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(tr))
        } else if (afAuto && mode == Mode.MACRO && afModes().contains(CaptureRequest.CONTROL_AF_MODE_MACRO)) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_MACRO)
        } else if (afAuto || minFocus <= 0f) {
            b.set(CaptureRequest.CONTROL_AF_MODE, if (video) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                else CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        } else {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusD)
        }
        applyWb(b)
        if (tr != null && maxAeRegions > 0 && !isManual()) b.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(tr))
        if (aeLock || pano != null) {
            b.set(CaptureRequest.CONTROL_AE_LOCK, true)
            b.set(CaptureRequest.CONTROL_AWB_LOCK, true)
        }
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
        // Schärfung
        val edgeModes = chars?.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: intArrayOf()
        val ew = when (edgeIdx) {
            0 -> CaptureRequest.EDGE_MODE_OFF
            1 -> CaptureRequest.EDGE_MODE_FAST
            else -> if (still) CaptureRequest.EDGE_MODE_HIGH_QUALITY else CaptureRequest.EDGE_MODE_FAST
        }
        if (edgeModes.contains(ew)) b.set(CaptureRequest.EDGE_MODE, ew)
        // Hotpixel-Korrektur für Nacht/Sterne
        if (still && (mode == Mode.STARS || mode == Mode.TRAILS || mode == Mode.LONG)) {
            val hp = chars?.get(CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES) ?: intArrayOf()
            if (hp.contains(CaptureRequest.HOT_PIXEL_MODE_HIGH_QUALITY)) b.set(CaptureRequest.HOT_PIXEL_MODE, CaptureRequest.HOT_PIXEL_MODE_HIGH_QUALITY)
        }
        // Zoom
        if (abs(zoom - 1f) > 0.001f) {
            if (Build.VERSION.SDK_INT >= 30) {
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
            } else if (zoom > 1f) chars?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let { a ->
                val cw = (a.width() / zoom).toInt(); val ch = (a.height() / zoom).toInt()
                val l = (a.width() - cw) / 2; val t = (a.height() - ch) / 2
                b.set(CaptureRequest.SCALER_CROP_REGION, Rect(l, t, l + cw, t + ch))
            }
        }
        if (flashOk) b.set(CaptureRequest.FLASH_MODE,
            if (torch) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
    }

    private fun applyStillExtras(b: CaptureRequest.Builder) {
        if (maxResMode && Build.VERSION.SDK_INT >= 31) {
            b.set(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
            if (Build.VERSION.SDK_INT >= 30) b.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1f)
        }
        if (gpsOn) lastLocation?.let { b.set(CaptureRequest.JPEG_GPS_LOCATION, it) }
    }

    private fun afModes(): IntArray = chars?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()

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
        if (pano != null) { finishPano(); return }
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
        if (isVid()) { startRecording(); return }
        if (mode == Mode.PANORAMA) { startPano(); return }
        val s = session ?: return
        val m = mode
        // kind: 0 normal, 1 Porträt, 2 HDR
        val kind = when {
            m == Mode.PORTRAIT -> 1
            m == Mode.BOOTH -> 3
            m == Mode.ULTRA -> 4
            m == Mode.MULTI -> 5
            m == Mode.NIGHT -> 6
            m == Mode.SCAN -> 7
            m == Mode.TIMELAPSE -> 8
            m == Mode.SPORT -> if (manualOk && liveExp > 0) 9 else 0
            (m == Mode.AUTO || m == Mode.LANDSCAPE) && clearZoom && zoom >= 1.9f -> 6
            (m == Mode.LANDSCAPE || m == Mode.AUTO) && hdrOn && manualOk && liveExp > 0 -> 2
            else -> 0
        }
        val total = if (kind == 2) 3 else if (kind == 6 && (m == Mode.AUTO || m == Mode.LANDSCAPE)) 5 else when (m) {
            Mode.NIGHT, Mode.ULTRA -> 6
            Mode.SCAN, Mode.FUN, Mode.SLOWMO -> 1
            Mode.BOOTH -> 4
            Mode.MULTI -> frames.coerceIn(2, 5)
            Mode.SPORT -> burst
            Mode.TIMELAPSE -> frames
            Mode.AUTO, Mode.MANUAL, Mode.MACRO -> burst
            Mode.PORTRAIT, Mode.LANDSCAPE, Mode.PANORAMA -> 1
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
        val wantRaw = saveRaw && rawReader != null && total == 1 && kind == 0
        val j = Job(m, total, stack, wantRaw, kind, if (kind in 1..7) ArrayList() else null)
        j.baseExp = liveExp; j.baseIso = liveIso
        j.gapMs = when (m) { Mode.BOOTH -> 2600L; Mode.MULTI -> 3500L; else -> 0L }
        if (kind == 8) { lapseDir().listFiles()?.forEach { it.delete() } }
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
        applyStillExtras(b)
        if (!isManual()) b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        if (j.kind == 2) {
            // Belichtungsreihe: normal, -2 EV, +2 EV
            val factor = when (j.taken) { 1 -> 0.25; 2 -> 4.0; else -> 1.0 }
            var e = (j.baseExp * factor).toLong()
            var isoV = j.baseIso
            if (e > expRange.upper) { isoV = (isoV * e.toDouble() / expRange.upper).toInt(); e = expRange.upper }
            e = e.coerceIn(expRange.lower, expRange.upper)
            isoV = isoV.coerceIn(isoRange.lower, isoRange.upper)
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, e)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, isoV)
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, e)
        }
        if (j.kind == 9) {
            val prod = j.baseExp.toDouble() * j.baseIso
            val e = (1_000_000_000.0 / freezeSteps[freezeIdx]).toLong().coerceIn(expRange.lower, expRange.upper)
            val isoV = (prod / e).toInt().coerceIn(isoRange.lower, isoRange.upper)
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, e)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, isoV)
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, e)
        }
        b.set(CaptureRequest.JPEG_ORIENTATION, if (j.stack != null || j.collect != null) 0 else sensorOrientation)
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
            click()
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
        val pz = pano
        if (pz != null) { onPanoJpeg(pz, bytes); return }
        val j = job ?: return
        j.received++
        val st = j.stack
        val col = j.collect
        if (j.kind == 8) {
            val idx = j.received
            procHandler?.post { saveLapseFrame(bytes, idx) }
        } else if (col != null) {
            col.add(bytes)
        } else if (st != null) {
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
        if ((j.m == Mode.INTERVAL || j.m == Mode.TIMELAPSE) && !j.cancelled && j.taken < j.total) {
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
        } else if (j.gapMs > 0 && !j.cancelled && j.taken < j.total) {
            startPreviewDuringJob()
            camHandler?.postDelayed({
                if (job === j) {
                    try { session?.stopRepeating() } catch (e: Exception) { }
                    captureNext(j)
                }
            }, j.gapMs)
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
        val col = j.collect
        if (j.kind == 8 && ph != null) {
            main.post { setBig("Zeitraffer-Video wird erstellt …") }
            ph.post {
                try { finishLapse() } catch (e: Exception) { main.post { toast("Zeitraffer-Fehler: ${e.message}") } }
                done.run()
            }
        } else if (col != null && ph != null && j.kind >= 3) {
            main.post { setBig("Wird berechnet …") }
            ph.post {
                try { if (col.isNotEmpty()) processExtra(j, col) }
                catch (e: OutOfMemoryError) { main.post { toast("Zu wenig Speicher") } }
                catch (e: Exception) { main.post { toast("Fehler: ${e.message}") } }
                done.run()
            }
        } else if (col != null && ph != null) {
            main.post { setBig(if (j.kind == 1) "Porträt wird berechnet …" else "HDR wird berechnet …") }
            ph.post {
                try {
                    if (col.isNotEmpty()) {
                        if (keepOriginal) saveOriginalRotated(col[0], stamp(j.startWall))
                        val bmp = if (j.kind == 1) Processing.portrait(col[0], sensorOrientation, blurStrength)
                                  else Processing.hdrFuse(col, sensorOrientation)
                        if (bmp != null) saveBitmap(bmp, "${stamp(j.startWall)}_${if (j.kind == 1) "Portraet" else "HDR"}")
                        else main.post { toast("Berechnung nicht möglich") }
                    }
                } catch (e: OutOfMemoryError) {
                    main.post { toast("Zu wenig Speicher") }
                } catch (e: Exception) {
                    main.post { toast("Fehler: ${e.message}") }
                }
                done.run()
            }
        } else if (st != null && ph != null) {
            main.post { setBig("Verrechne ${j.received} Bilder …") }
            ph.post {
                try {
                    val bmp = st.result(sensorOrientation)
                    if (bmp != null) saveBitmap(bmp, "${stamp(j.startWall)}_${if (j.m == Mode.TRAILS) "Spuren" else "Stack"}${st.count}")
                } catch (e: OutOfMemoryError) {
                    main.post { toast("Zu wenig Speicher – Auflösung in Einstellungen senken") }
                } catch (e: Exception) {
                    main.post { toast("Stack-Fehler: ${e.message}") }
                }
                done.run()
            }
        } else if (ph != null) {
            done.run() // Speichern läuft im Hintergrund weiter
        } else done.run()
    }


    // ================================================================== Erweiterungen: Berechnen & Speichern
    private fun applyFx(b: Bitmap): Bitmap {
        if (fxIdx <= 0) return b
        val limit = if (Fx.heavy(fxIdx)) 3_000_000L else 12_000_000L
        var src = b
        val px = b.width.toLong() * b.height
        if (px > limit) {
            val k = sqrt(limit.toDouble() / px)
            src = Bitmap.createScaledBitmap(b, max(2, (b.width * k).toInt()), max(2, (b.height * k).toInt()), true)
            if (src != b) b.recycle()
        }
        return try { Fx.apply(src, fxIdx) } catch (e: OutOfMemoryError) { src }
    }

    private fun thumbFrom(bmp: Bitmap) {
        val sc = 200f / max(bmp.width, bmp.height)
        val t = Bitmap.createScaledBitmap(bmp, max(1, (bmp.width * sc).toInt()), max(1, (bmp.height * sc).toInt()), true)
        main.post { thumb.setImageBitmap(t) }
    }

    private fun processExtra(j: Job, col: ArrayList<ByteArray>) {
        val base = stamp(j.startWall)
        when (j.kind) {
            3 -> {
                val shots = ArrayList<Bitmap>()
                for (b in col) {
                    val d = Processing.decodeRotated(b, sensorOrientation, 2_500_000) ?: continue
                    shots.add(Processing.stylize(applyFx(d), currentLook(), vignetteOn, grainOn, 0f))
                }
                if (shots.size < 2) { main.post { toast("Zu wenig Bilder") }; return }
                val cap = "DTM Kabine · " + SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY).format(Date(j.startWall))
                val bmp = Scan.booth(shots, boothLayout, cap)
                shots.forEach { it.recycle() }
                saveBitmap(bmp, "${base}_Kabine", false, false)
            }
            4 -> SuperRes.merge(col, sensorOrientation, 2, 2400, 0.55f)?.let { saveBitmap(it, "${base}_UltraRes") }
                ?: main.post { toast("Berechnung nicht möglich") }
            5 -> {
                val st = Stacker(lighten = false)
                for (b in col) st.add(b)
                st.result(sensorOrientation)?.let { saveBitmap(it, "${base}_Mehrfach") }
            }
            6 -> SuperRes.merge(col, sensorOrientation, 1, 3200, 0.6f)?.let { saveBitmap(it, "${base}_Klar") }
                ?: main.post { toast("Berechnung nicht möglich") }
            7 -> {
                val src = Processing.decodeRotated(col[0], sensorOrientation, 12_000_000) ?: return
                val q = Scan.detectQuad(src) ?: scanQuad
                val out = Scan.process(src, q, scanMode)
                saveScan(out, q != null)
                out.recycle()
            }
        }
    }

    private fun saveScan(bmp: Bitmap, found: Boolean) {
        val base = stamp(System.currentTimeMillis()) + "_Scan"
        insertMedia("$base.jpg", "image/jpeg")?.let { u ->
            contentResolver.openOutputStream(u)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            publish(u)
        }
        try {
            val v = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "$base.pdf")
                put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/DTM Scans")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val u = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
            if (u != null) {
                contentResolver.openOutputStream(u)?.use { Scan.pdf(bmp, it) }
                contentResolver.update(u, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            }
        } catch (e: Exception) { main.post { toast("PDF-Fehler: ${e.message}") } }
        thumbFrom(bmp)
        main.post { toast(if (found) "Scan gespeichert: PDF in Download/DTM Scans + JPG" else "Kein Blattrand gefunden – ganzes Bild aufgehellt gespeichert (PDF + JPG)") }
    }

    private fun lapseDir() = java.io.File(cacheDir, "lapse").also { it.mkdirs() }

    private fun saveLapseFrame(bytes: ByteArray, idx: Int) {
        try {
            val b = Processing.decodeRotated(bytes, exifRotation(bytes), 2_100_000) ?: return
            val s = Processing.stylize(applyFx(b), currentLook(), vignetteOn, grainOn, cropAspectFor())
            java.io.FileOutputStream(java.io.File(lapseDir(), "f%04d.jpg".format(idx))).use { s.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            if (idx == 1) thumbFrom(s)
            s.recycle()
        } catch (e: Exception) { }
    }

    private fun finishLapse() {
        val files = lapseDir().listFiles()?.filter { it.name.endsWith(".jpg") }?.sortedBy { it.name } ?: emptyList()
        if (files.size < 2) { main.post { toast("Zu wenig Bilder für ein Video") }; return }
        val v = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "${stamp(System.currentTimeMillis())}_Zeitraffer.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/DTM Sternenkamera")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v) ?: return
        val pfd = contentResolver.openFileDescriptor(uri, "w") ?: return
        val ok = VideoTools.encodeLapse(files, pfd.fileDescriptor, lapseFps)
        try { pfd.close() } catch (e: Exception) { }
        if (ok) {
            contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            lastUri = uri; lastMime = "video/*"
            try { val t = contentResolver.loadThumbnail(uri, Size(240, 240), null); main.post { thumb.setImageBitmap(t) } } catch (e: Exception) { }
            main.post { toast("Zeitraffer gespeichert (${files.size} Bilder, ${files.size / max(1, lapseFps)} s)") }
        } else {
            try { contentResolver.delete(uri, null, null) } catch (e: Exception) { }
            main.post { toast("Zeitraffer konnte nicht erstellt werden") }
        }
        files.forEach { it.delete() }
    }

    /** Zeitlupe: aufgenommene Datei mit gedehnten Zeitstempeln neu verpacken */
    private fun makeSlow(src: Uri) {
        val v = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "${stamp(System.currentTimeMillis())}_Zeitlupe.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/DTM Sternenkamera")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val dst = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v) ?: return
        var ok = false
        try {
            contentResolver.openFileDescriptor(src, "r")?.use { i ->
                contentResolver.openFileDescriptor(dst, "rw")?.use { o ->
                    ok = VideoTools.slowRemux(i.fileDescriptor, o.fileDescriptor, slowFactor, sensorOrientation)
                }
            }
        } catch (e: Exception) { ok = false }
        if (ok) {
            contentResolver.update(dst, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            try { contentResolver.delete(src, null, null) } catch (e: Exception) { }
            lastUri = dst; lastMime = "video/*"
            try { val t = contentResolver.loadThumbnail(dst, Size(240, 240), null); main.post { thumb.setImageBitmap(t) } } catch (e: Exception) { }
            main.post { toast("Zeitlupe ×$slowFactor gespeichert") }
        } else {
            try { contentResolver.delete(dst, null, null) } catch (e: Exception) { }
            main.post { toast("Zeitlupe nicht möglich – Original bleibt erhalten") }
        }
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
            } else if ((j.m == Mode.INTERVAL || j.m == Mode.TIMELAPSE) && j.taken == j.received && j.taken < j.total) {
                val due = j.startMs + j.taken.toLong() * intervalS * 1000L
                val left = ((due - SystemClock.uptimeMillis()) / 1000.0).coerceAtLeast(0.0)
                sb.append("\nnächstes in %.0f s".format(ceil(left)))
            }
            if (j.gapMs > 0 && j.taken == j.received && j.taken < j.total) sb.append("\nnächste Pose …")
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
        var br = if (vfps() >= 50) base * 3 / 2 else base
        if (hevc) br = br * 6 / 10
        r.setVideoEncodingBitRate(br)
        r.setVideoFrameRate(vfps())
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
            val r = buildRecorder(vsurf, pfd.fileDescriptor, null, audioAllowed() && mode != Mode.SLOWMO)
            r.prepare()
            recorder = r; recPfd = pfd; recUri = uri
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            b.addTarget(ps); b.addTarget(vsurf)
            applyCommon(b, false)
            s.setRepeatingRequest(b.build(), previewCallback, camHandler)
            r.start()
            if (shutterSound) sound?.play(MediaActionSound.START_VIDEO_RECORDING)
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
        if (shutterSound) sound?.play(MediaActionSound.STOP_VIDEO_RECORDING)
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
            if (mode == Mode.SLOWMO) { main.post { setBig("Zeitlupe wird erstellt …") }; procHandler?.post { makeSlow(uri); setBig("") }; return }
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
            infoText.text = "● REC  %02d:%02d".format(sec / 60, sec % 60) + "\n" + videoLabel() + " · ${vfps()} fps"
            main.postDelayed(this, 500)
        }
    }

    private fun videoLabel(): String {
        val v = videoSizes.getOrNull(videoResIndex) ?: return "–"
        return when (v.height) { 2160 -> "4K"; 1440 -> "1440p"; 1080 -> "1080p"; 720 -> "720p"; else -> "${v.width}×${v.height}" }
    }

    private val reopenLater = Runnable { reopenCamera() }

    // ================================================================== Panorama
    private fun hfovDeg(): Double {
        // horizontaler Bildwinkel im Hochformat (kurze Sensorseite)
        val f = if (fxActive > 0 && activeShort > 0) fxActive.toDouble() / activeShort
                else if (physShortMm > 0 && focalMm > 0) focalMm.toDouble() / physShortMm else 0.8
        return Math.toDegrees(2 * atan(0.5 / f))
    }

    private fun startPano() {
        if (session == null) return
        if (lastYaw.isNaN()) { toast("Kein Lagesensor – Panorama nicht möglich"); return }
        val vert = panDir >= 2
        val fovShort = hfovDeg()
        val ratio = jpegReader?.let { max(it.width, it.height).toDouble() / min(it.width, it.height) } ?: 1.333
        val fov = if (vert) Math.toDegrees(2 * atan(ratio * tan(Math.toRadians(fovShort) / 2))) else fovShort
        val step = fov * 0.55
        val targets = ArrayList<Double>()
        if (pano360 && !vert) {
            val n = ceil(360.0 / step).toInt().coerceAtLeast(3)
            for (k in 0 until n) targets.add(k * 360.0 / n)
        } else {
            val span = max(0.0, (if (vert) 130.0 else 180.0) - fov)
            val n = (ceil(span / step).toInt() + 1).coerceAtLeast(2)
            for (k in 0 until n) targets.add(k * span / (n - 1))
        }
        val p = Pano(targets, pano360 && !vert, panDir)
        p.yaw0 = yawUnwrapped; p.pitch0 = pitchDeg
        p.exp = liveExp; p.isoV = liveIso; p.focus = liveFocus
        zoom = 1f
        pano = p
        shutter.state = 1
        startPreview()
        updatePanoUi()
    }

    private fun scanRel(p: Pano): Double = when (p.dir) {
        0 -> yawUnwrapped - p.yaw0
        1 -> -(yawUnwrapped - p.yaw0)
        2 -> pitchDeg - p.pitch0
        else -> -(pitchDeg - p.pitch0)
    }
    private fun perpDrift(p: Pano): Double = if (p.dir >= 2) (yawUnwrapped - p.yaw0) else (pitchDeg - p.pitch0)

    private fun checkPanoCapture() {
        val p = pano ?: return
        if (p.finished || p.pending) return
        if (p.next >= p.targets.size) { finishPano(); return }
        val rel = scanRel(p)
        val diff = p.targets[p.next] - rel
        val pd = perpDrift(p)
        val rate = if (p.dir >= 2) pitchRate else yawRate
        if (abs(diff) < 2.0 && abs(pd) < 4.0 && abs(rate) < 20.0) capturePano(p, rel, pitchDeg)
    }

    private fun capturePano(p: Pano, relDeg: Double, pitch: Double) {
        val s = session ?: return; val d = device ?: return
        p.pending = true
        val yawR = if (p.dir >= 2) Math.toRadians(pitchDeg - p.pitch0) else Math.toRadians(yawUnwrapped - p.yaw0)
        val pitchR = if (p.dir >= 2) 0.0 else Math.toRadians(pitch - p.pitch0)
        camHandler?.post {
            try {
                val b = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                b.addTarget(jpegReader!!.surface)
                applyCommon(b, true)
                applyStillExtras(b)
                b.set(CaptureRequest.JPEG_ORIENTATION, 0)
                b.set(CaptureRequest.JPEG_QUALITY, 92.toByte())
                panoMeta = doubleArrayOf(yawR, pitchR)
                s.capture(b.build(), null, camHandler)
                click()
            } catch (e: Exception) {
                p.pending = false
            }
        }
    }

    @Volatile private var panoMeta = doubleArrayOf(0.0, 0.0)

    /** Kamera-Thread */
    private fun onPanoJpeg(p: Pano, bytes: ByteArray) {
        if (p.finished) return
        val meta = panoMeta
        p.frames.add(Processing.PanoFrame(bytes, meta[0], meta[1]))
        main.post {
            p.next++
            p.pending = false
            updatePanoUi()
            if (p.next >= p.targets.size) finishPano()
        }
    }

    private fun updatePanoUi() {
        val p = pano
        if (p == null) { assist.pano = null; assist.invalidate(); return }
        val rel = scanRel(p).toFloat()
        val next = if (p.next < p.targets.size) p.targets[p.next].toFloat() else rel
        val pd = perpDrift(p).toFloat()
        val msg = when {
            p.pending -> "Aufnahme …"
            rel < next - 25 -> "langsam nach " + arrayOf("rechts", "links", "oben", "unten")[p.dir] + " bewegen"
            rel > next + 3 -> "zu weit – etwas zurück"
            abs(pd) > 4 -> if (p.dir >= 2) "seitlich nicht abdriften" else if (pd > 0) "etwas tiefer halten" else "etwas höher halten"
            else -> "ruhig halten"
        }
        assist.pano = AssistOverlay.PanoUi(rel, next, p.frames.size, p.targets.size, -pd, msg)
        assist.invalidate()
    }

    private fun finishPano() {
        val p = pano ?: return
        if (p.finished) return
        p.finished = true
        pano = null
        assist.pano = null; assist.invalidate()
        shutter.state = 0
        startPreview()
        if (p.frames.size < 2) { toast("Zu wenig Bilder für ein Panorama"); return }
        setBig("Panorama wird berechnet …")
        val fr = ArrayList(p.frames)
        val full = p.full && p.next >= p.targets.size
        procHandler?.post {
            try {
                val bmp = Processing.panorama(fr, if (p.dir >= 2) (sensorOrientation + 90) % 360 else sensorOrientation, fxActive, activeShort, focalMm, physShortMm, full)
                if (bmp != null) saveBitmap(if (p.dir >= 2) Processing.rotate(bmp, 270) else bmp, "${stamp(System.currentTimeMillis())}_Panorama${if (full) "360" else if (p.dir >= 2) "_vertikal" else ""}", false, false)
                else main.post { toast("Panorama nicht möglich") }
            } catch (e: OutOfMemoryError) {
                main.post { toast("Zu wenig Speicher für das Panorama") }
            } catch (e: Exception) {
                main.post { toast("Panorama-Fehler: ${e.message}") }
            }
            setBig("")
        }
    }

    // ================================================================== Lagesensor
    override fun onSensorChanged(e: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rotM, e.values)
        // Blickrichtung der Rückkamera = -Z des Geräts
        val fx = -rotM[2]; val fy = -rotM[5]; val fz = -rotM[8]
        val yaw = Math.toDegrees(atan2(fx.toDouble(), fy.toDouble()))
        val now = SystemClock.uptimeMillis()
        if (!lastYaw.isNaN()) {
            var d = yaw - lastYaw
            if (d > 180) d -= 360; if (d < -180) d += 360
            yawUnwrapped += d
            val dt = (now - lastSensorMs).coerceAtLeast(1)
            yawRate = yawRate * 0.7 + (d / dt * 1000.0) * 0.3
        }
        lastYaw = yaw; yawDeg = yaw; lastSensorMs = now
        val np = Math.toDegrees(asin(fz.toDouble().coerceIn(-1.0, 1.0)))
        val dtp = (now - lastPitchMs).coerceAtLeast(1)
        if (lastPitchMs > 0) pitchRate = pitchRate * 0.7 + ((np - pitchDeg) / dtp * 1000.0) * 0.3
        lastPitchMs = now
        pitchDeg = np
        // "oben" im Gerätesystem für die Wasserwaage
        assist.upX = rotM[6]; assist.upY = rotM[7]
        if (pano != null) { checkPanoCapture(); updatePanoUi() }
        else if (levelOn) assist.invalidate()
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    // ================================================================== Live-Analyse
    private fun peakingActive() = peakingOn || mode == Mode.MACRO || (!afAuto && openParam == Param.FOCUS)

    private val analysisTick = object : Runnable {
        override fun run() {
            main.postDelayed(this, 220)
            val wantPeak = peakingActive(); val wantZebra = zebraOn; val wantHist = histOn
            assist.showPeak = wantPeak; assist.showZebra = wantZebra; assist.showHist = wantHist
            assist.showLevel = levelOn
            if (!(wantPeak || wantZebra || wantHist) || !texture.isAvailable || job != null) {
                if (assist.analysis != null) { assist.analysis = null; assist.invalidate() }
                return
            }
            if (anaBusy) return
            val h = anaHandler ?: return
            val tw = texture.width; val th = texture.height
            if (tw <= 0 || th <= 0) return
            val aw = 220; val ah = (aw.toLong() * th / tw).toInt().coerceAtLeast(1)
            val bmp = try { texture.getBitmap(aw, ah) } catch (e: Exception) { null } ?: return
            anaBusy = true
            h.post {
                try {
                    val a = Processing.analyze(bmp, wantPeak, wantZebra)
                    main.post { assist.analysis = a; assist.invalidate() }
                } catch (e: Exception) { }
                bmp.recycle()
                anaBusy = false
            }
        }
    }

    // ================================================================== Effekt- und Scanner-Vorschau
    private fun applyFxLook() {
        if (!::fxView.isInitialized) return
        val look = currentLook()
        fxView.colorFilter = if (look != null) ColorMatrixColorFilter(look) else null
    }

    private val fxTick = object : Runnable {
        override fun run() {
            main.postDelayed(this, 30)
            val want = resumed && fxIdx > 0 && !isVid() && pano == null && job == null && !recording &&
                    texture.isAvailable && mode != Mode.SCAN && session != null
            if (!want) { if (fxView.visibility != View.GONE) fxView.visibility = View.GONE; return }
            if (fxBusy) return
            val h = fxHandler ?: return
            val tw = texture.width; val th = texture.height
            if (tw <= 0 || th <= 0) return
            val id = fxIdx
            val aw = when { Fx.heavy(id) -> 200; Fx.needsFace(id) -> 360; else -> 320 }
            val ah = (aw.toLong() * th / tw).toInt().coerceAtLeast(2)
            var inp = fxIn
            if (inp == null || inp.width != aw || inp.height != ah) {
                inp = Bitmap.createBitmap(aw, ah, Bitmap.Config.ARGB_8888); fxIn = inp
                fxOut[0] = Bitmap.createBitmap(aw, ah, Bitmap.Config.ARGB_8888)
                fxOut[1] = Bitmap.createBitmap(aw, ah, Bitmap.Config.ARGB_8888)
            }
            try { texture.getBitmap(inp) } catch (e: Exception) { return }
            val out = fxOut[fxFlip] ?: return
            val src = inp
            fxBusy = true
            h.post {
                var ok = false
                try {
                    if (Fx.needsFace(id)) {
                        val now = SystemClock.uptimeMillis()
                        if (now - fxFaceMs > 300) { fxFaces = FaceFx.detect(src); fxFaceMs = now }
                    }
                    Fx.preview(src, id, out, fxFaces)
                    ok = true
                } catch (e: Throwable) { }
                main.post {
                    if (ok && resumed && fxIdx == id) {
                        fxView.setImageBitmap(out); applyFxLook(); fxView.visibility = View.VISIBLE
                        fxFlip = 1 - fxFlip
                    }
                    fxBusy = false
                }
            }
        }
    }

    private val scanTick = object : Runnable {
        override fun run() {
            main.postDelayed(this, 350)
            if (mode != Mode.SCAN || job != null || !texture.isAvailable) {
                if (quadView.quad != null) { quadView.quad = null; quadView.invalidate() }
                return
            }
            if (scanBusy) return
            val h = anaHandler ?: return
            val tw = texture.width; val th = texture.height
            if (tw <= 0 || th <= 0) return
            val ah = (160L * th / tw).toInt().coerceAtLeast(1)
            val bmp = try { texture.getBitmap(160, ah) } catch (e: Exception) { null } ?: return
            scanBusy = true
            h.post {
                try {
                    val q = Scan.detectQuad(bmp)
                    scanQuad = q
                    main.post { quadView.quad = q; quadView.invalidate() }
                } catch (e: Throwable) { } finally { bmp.recycle(); scanBusy = false }
            }
        }
    }

    // ================================================================== Tippen / Zoom
    private fun tapFocus(x: Float, y: Float) {
        val c = chars ?: return
        val act = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        val tw = texture.width.toFloat(); val th = texture.height.toFloat()
        if (tw <= 0 || th <= 0) return
        val nx = (x / tw).coerceIn(0f, 1f); val ny = (y / th).coerceIn(0f, 1f)
        // Bildschirm (hochkant) -> Sensor (quer)
        val (sx, sy) = when (sensorOrientation) {
            90 -> ny to (1 - nx)
            270 -> (1 - ny) to nx
            180 -> (1 - nx) to (1 - ny)
            else -> nx to ny
        }
        val half = (min(act.width(), act.height()) * 0.08f).toInt()
        val cx = (sx * act.width()).toInt(); val cy = (sy * act.height()).toInt()
        val l = (cx - half).coerceIn(0, act.width() - 1); val t = (cy - half).coerceIn(0, act.height() - 1)
        val r = (cx + half).coerceIn(l + 1, act.width()); val btm = (cy + half).coerceIn(t + 1, act.height())
        tapRegion = MeteringRectangle(l, t, r - l, btm - t, MeteringRectangle.METERING_WEIGHT_MAX - 1)
        afAuto = true
        assist.focusX = texture.x + x; assist.focusY = texture.y + y
        assist.focusUntil = SystemClock.uptimeMillis() + 1500
        assist.invalidate()
        refreshParamRow()
        // Fokus auslösen
        val s = session ?: return; val d = device ?: return; val ps = previewSurface ?: return
        if (job != null || recording) { startPreview(); return }
        camHandler?.post {
            try {
                val b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                b.addTarget(ps); applyCommon(b, false)
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
                s.capture(b.build(), null, camHandler)
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                if (!isManual()) b.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START)
                s.capture(b.build(), null, camHandler)
                main.post { startPreview() }
            } catch (e: Exception) { }
        }
    }

    private fun clearTapFocus() {
        tapRegion = null
        startPreview()
    }

    // ================================================================== Speichern
    private fun saveBitmap(src: Bitmap, baseName: String, allowCrop: Boolean = true, useFx: Boolean = true) {
        val bmp = try {
            Processing.stylize(if (useFx) applyFx(src) else src, currentLook(), vignetteOn, grainOn, if (allowCrop) cropAspectFor() else 0f)
        } catch (e: OutOfMemoryError) { src }
        val uri = insertMedia("$baseName.jpg", "image/jpeg")
        if (uri != null) {
            contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality, it) }
            writeExif(uri, null)
            publish(uri)
            val sc = 200f / max(bmp.width, bmp.height)
            val t = Bitmap.createScaledBitmap(bmp, max(1, (bmp.width * sc).toInt()), max(1, (bmp.height * sc).toInt()), true)
            main.post { thumb.setImageBitmap(t) }
        }
        bmp.recycle()
    }

    /** Original (ohne Drehung aufgenommen) mit EXIF-Drehung speichern */
    private fun saveOriginalRotated(bytes: ByteArray, baseName: String) {
        try {
            val uri = insertMedia("${baseName}_Original.jpg", "image/jpeg") ?: return
            contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            try {
                contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                    val ex = ExifInterface(pfd.fileDescriptor)
                    ex.setAttribute(ExifInterface.TAG_ORIENTATION, exifOrientation(sensorOrientation).toString())
                    ex.saveAttributes()
                }
            } catch (e: Exception) { }
            publish(uri)
        } catch (e: Exception) { }
    }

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

    private fun click() { if (shutterSound) sound?.play(MediaActionSound.SHUTTER_CLICK) }

    private fun currentLook() = if (isVid()) null else Processing.lookMatrix(filterIdx, contrastK, satK, brightK, warmK)
    private fun cropAspectFor(): Float = when (formatIdx) { 2 -> 9f / 20f; 3 -> 1f; else -> 0f }
    private fun maxPostPixels(): Int = (Runtime.getRuntime().maxMemory() * 0.45 / 12).toLong().coerceIn(8_000_000L, 52_000_000L).toInt()

    private fun exifRotation(bytes: ByteArray) = try {
        when (ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    } catch (e: Exception) { 0 }

    private val exifTags = arrayOf(
        ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
        ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_ISO_SPEED_RATINGS,
        ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_WHITE_BALANCE, ExifInterface.TAG_FLASH,
        ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP)

    /** EXIF in eine gespeicherte Datei schreiben (aus Original übernehmen oder nur Standort) */
    private fun writeExif(uri: Uri, src: ByteArray?) {
        try {
            contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                val ex = ExifInterface(pfd.fileDescriptor)
                if (src != null) {
                    val se = ExifInterface(ByteArrayInputStream(src))
                    for (t in exifTags) se.getAttribute(t)?.let { ex.setAttribute(t, it) }
                } else {
                    val loc = lastLocation
                    if (gpsOn && loc != null) {
                        fun dms(v: Double): String {
                            val x = abs(v); val d = x.toInt(); val mF = (x - d) * 60; val m = mF.toInt()
                            val sec = ((mF - m) * 60 * 1000).roundToInt()
                            return "$d/1,$m/1,$sec/1000"
                        }
                        ex.setAttribute(ExifInterface.TAG_GPS_LATITUDE, dms(loc.latitude))
                        ex.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, if (loc.latitude >= 0) "N" else "S")
                        ex.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, dms(loc.longitude))
                        ex.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, if (loc.longitude >= 0) "E" else "W")
                    }
                    ex.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
                    ex.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
                }
                ex.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                ex.setAttribute(ExifInterface.TAG_SOFTWARE, "DTM Sternenkamera")
                ex.saveAttributes()
            }
        } catch (e: Exception) { }
    }

    private fun saveJpeg(bytes: ByteArray, baseName: String) {
        val look = currentLook()
        val crop = cropAspectFor()
        if (look != null || vignetteOn || grainOn || crop > 0f || fxIdx > 0) {
            try {
                val styled = Processing.decodeRotated(bytes, exifRotation(bytes), if (fxIdx > 0) min(maxPostPixels(), 12_000_000) else maxPostPixels())
                if (styled != null) {
                    if (keepOriginal && (look != null || vignetteOn || grainOn || fxIdx > 0)) {
                        insertMedia("${baseName}_Original.jpg", "image/jpeg")?.let { u ->
                            contentResolver.openOutputStream(u)?.use { it.write(bytes) }; publish(u)
                        }
                    }
                    val out = Processing.stylize(applyFx(styled), look, vignetteOn, grainOn, crop)
                    val uri = insertMedia("$baseName.jpg", "image/jpeg")
                    if (uri != null) {
                        contentResolver.openOutputStream(uri)?.use { out.compress(Bitmap.CompressFormat.JPEG, jpegQuality, it) }
                        writeExif(uri, bytes)
                        publish(uri)
                        val sc = 200f / max(out.width, out.height)
                        val t = Bitmap.createScaledBitmap(out, max(1, (out.width * sc).toInt()), max(1, (out.height * sc).toInt()), true)
                        main.post { thumb.setImageBitmap(t) }
                    }
                    out.recycle()
                    return
                }
            } catch (e: OutOfMemoryError) {
                main.post { toast("Zu wenig Speicher für Filter – ohne Filter gespeichert") }
            } catch (e: Exception) { }
        }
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
        if (!manualOk && needsManual(m)) {
            toast("Diese Kamera erlaubt keine manuelle Belichtung – andere Kamera in ⚙ wählen")
            return
        }
        var sessionChange = isVid(m) != isVid() || m == Mode.SLOWMO || mode == Mode.SLOWMO
        val old = mode
        tapRegion = null
        // Makro: Kamera mit kürzester Naheinstellung wählen, beim Verlassen zurück
        if (m == Mode.MACRO && old != Mode.MACRO) {
            var best = camIndex
            for (i in cameraIds.indices) {
                if (camFacing.getOrNull(i) == CameraCharacteristics.LENS_FACING_BACK &&
                    (camMinFocus.getOrNull(i) ?: 0f) > (camMinFocus.getOrNull(best) ?: 0f) * 1.2f) best = i
            }
            if (best != camIndex) { prevCamIndex = camIndex; camIndex = best; sessionChange = true }
        } else if (old == Mode.MACRO && m != Mode.MACRO && prevCamIndex in cameraIds.indices) {
            camIndex = prevCamIndex; prevCamIndex = -1; sessionChange = true
        }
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
            Mode.PORTRAIT -> {
                afAuto = true
                if (zoomMax >= 2f) zoom = 2f
            }
            Mode.LANDSCAPE -> { afAuto = true; zoom = 1f }
            Mode.MACRO -> { afAuto = true; zoom = 1f }
            Mode.PANORAMA -> { afAuto = true; zoom = 1f; timerS = 0 }
            Mode.FUN -> { afAuto = true; if (fxIdx == 0) fxIdx = 8 }
            Mode.NIGHT, Mode.ULTRA -> { afAuto = true; zoom = 1f }
            Mode.SCAN -> { afAuto = true; zoom = 1f; timerS = 0 }
            Mode.BOOTH -> { afAuto = true; zoom = 1f; if (timerS == 0) timerS = 3 }
            Mode.MULTI -> { afAuto = true; if (frames < 2 || frames > 5) frames = 2 }
            Mode.SPORT -> { afAuto = true; if (burst < 3) burst = 5 }
            Mode.TIMELAPSE -> { afAuto = true; if (frames < 10) frames = 60; if (intervalS < 2) intervalS = 5; if (timerS == 0) timerS = 2 }
            Mode.SLOWMO -> {
                val i = videoSizes.indexOfFirst { it.height <= 1080 }
                if (i >= 0) videoResIndex = i
            }
            Mode.AUTO -> afAuto = true
            else -> {}
        }
        closePanel()
        refreshAllUi()
        if (sessionChange) reopenCamera() else startPreview()
        savePrefs()
    }

    private fun paramsFor(m: Mode): List<Param> {
        val l = ArrayList<Param>()
        if (m == Mode.SLOWMO) {
            l.add(Param.SLOWF); l.add(Param.EV); l.add(Param.WB); l.add(Param.TIMER)
            if (zoomMax - zoomMin > 0.01f) l.add(Param.ZOOM)
            return l
        }
        if (isVid(m)) {
            if (manualOk) l.add(Param.VEXP)
            if (isManual(m)) { l.add(Param.ISO); l.add(Param.TIME) } else l.add(Param.EV)
            if (minFocus > 0f) l.add(Param.FOCUS)
            l.add(Param.WB)
            if (videoSizes.size > 1) l.add(Param.RES)
            if (fpsOptions.size > 1) l.add(Param.FPS)
            l.add(Param.TIMER)
            if (zoomMax - zoomMin > 0.01f) l.add(Param.ZOOM)
            return l
        }
        if (m == Mode.PANORAMA) { l.add(Param.PANDIR); if (panDir < 2) l.add(Param.PANO); l.add(Param.EV); l.add(Param.WB); l.add(Param.FILTER); return l }
        if (m == Mode.SCAN) { l.add(Param.SCANM); l.add(Param.EV); l.add(Param.WB); l.add(Param.TIMER); return l }
        if (isManual(m)) { l.add(Param.ISO); l.add(Param.TIME) } else l.add(Param.EV)
        l.add(Param.FILTER); l.add(Param.FX)
        if (m == Mode.BOOTH) l.add(Param.BOOTHL)
        if (m == Mode.SPORT) l.add(Param.FREEZE)
        if (m == Mode.AUTO) l.add(Param.CLEAR)
        if (m == Mode.AUTO || m == Mode.MANUAL || m == Mode.MACRO || m == Mode.SPORT) l.add(Param.BURST)
        if (m == Mode.PORTRAIT) l.add(Param.BLUR)
        if ((m == Mode.LANDSCAPE || m == Mode.AUTO) && manualOk) l.add(Param.HDR)
        if (minFocus > 0f) l.add(Param.FOCUS)
        l.add(Param.WB)
        if (m == Mode.STARS || m == Mode.TRAILS || m == Mode.LONG || m == Mode.INTERVAL || m == Mode.TIMELAPSE || m == Mode.MULTI) l.add(Param.FRAMES)
        if (m == Mode.INTERVAL || m == Mode.TIMELAPSE) l.add(Param.INTERVAL)
        if (m == Mode.TIMELAPSE) l.add(Param.LAPSE)
        l.add(Param.TIMER)
        if (zoomMax - zoomMin > 0.01f) l.add(Param.ZOOM)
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
        Param.HDR -> if (hdrOn) "AN" else "AUS"
        Param.BLUR -> "$blurStrength"
        Param.PANO -> if (pano360) "360°" else "180°"
        Param.FILTER -> Processing.filterNames[filterIdx]
        Param.BURST -> if (burst <= 1) "aus" else "$burst×"
        Param.FX -> Fx.names[fxIdx]
        Param.PANDIR -> arrayOf("→ rechts", "← links", "↑ oben", "↓ unten")[panDir]
        Param.SLOWF -> "×$slowFactor"
        Param.LAPSE -> "$lapseFps fps"
        Param.SCANM -> Scan.modeNames[scanMode]
        Param.BOOTHL -> arrayOf("2×2", "Streifen", "randlos")[boothLayout]
        Param.CLEAR -> if (clearZoom) "AN" else "AUS"
        Param.FREEZE -> "1/${freezeSteps[freezeIdx]}"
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
        Param.ZOOM -> ((zoomMax - zoomMin) * 10).roundToInt() + 1
        Param.VEXP -> 2
        Param.RES -> videoSizes.size
        Param.FPS -> fpsOptions.size
        Param.HDR -> 2
        Param.BLUR -> 10
        Param.PANO -> 2
        Param.FILTER -> Processing.filterNames.size
        Param.BURST -> burstSteps.size
        Param.FX -> Fx.names.size
        Param.PANDIR -> 4
        Param.SLOWF -> 3
        Param.LAPSE -> 3
        Param.SCANM -> Scan.modeNames.size
        Param.BOOTHL -> 3
        Param.CLEAR -> 2
        Param.FREEZE -> freezeSteps.size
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
        Param.ZOOM -> ((zoom - zoomMin) * 10).roundToInt()
        Param.VEXP -> if (videoManual) 1 else 0
        Param.RES -> videoResIndex
        Param.FPS -> nearestIdxI(fpsOptions, fps)
        Param.HDR -> if (hdrOn) 1 else 0
        Param.BLUR -> blurStrength - 1
        Param.PANO -> if (pano360) 1 else 0
        Param.FILTER -> filterIdx
        Param.BURST -> nearestIdxI(burstSteps, burst)
        Param.FX -> fxIdx
        Param.PANDIR -> panDir
        Param.SLOWF -> nearestIdxI(listOf(2, 4, 8), slowFactor)
        Param.LAPSE -> nearestIdxI(listOf(12, 24, 30), lapseFps)
        Param.SCANM -> scanMode
        Param.BOOTHL -> boothLayout
        Param.CLEAR -> if (clearZoom) 1 else 0
        Param.FREEZE -> freezeIdx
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
            Param.ZOOM -> { zoom = (zoomMin + i / 10f).coerceIn(zoomMin, zoomMax); refreshLensRow() }
            Param.VEXP -> videoManual = i == 1
            Param.RES -> if (i != videoResIndex) {
                videoResIndex = i
                main.removeCallbacks(reopenLater); main.postDelayed(reopenLater, 700)
            }
            Param.FPS -> { fps = fpsOptions[i]; if (expNs > frameNs()) expNs = frameNs() }
            Param.HDR -> hdrOn = i == 1
            Param.BLUR -> blurStrength = i + 1
            Param.PANO -> pano360 = i == 1
            Param.FILTER -> { filterIdx = i; applyLook() }
            Param.BURST -> burst = burstSteps[i]
            Param.FX -> fxIdx = i
            Param.PANDIR -> panDir = i
            Param.SLOWF -> slowFactor = listOf(2, 4, 8)[i]
            Param.LAPSE -> lapseFps = listOf(12, 24, 30)[i]
            Param.SCANM -> scanMode = i
            Param.BOOTHL -> boothLayout = i
            Param.CLEAR -> clearZoom = i == 1
            Param.FREEZE -> freezeIdx = i
        }
        updatePanelValue()
        refreshParamRow()
        updateInfo()
        if (p == Param.FOCUS) tapRegion = null
        if (p != Param.FRAMES && p != Param.INTERVAL && p != Param.TIMER && p != Param.RES &&
            p != Param.HDR && p != Param.BLUR && p != Param.PANO && p != Param.FILTER && p != Param.BURST && p != Param.FX && p != Param.PANDIR &&
            p != Param.SLOWF && p != Param.LAPSE && p != Param.SCANM && p != Param.BOOTHL && p != Param.CLEAR && p != Param.FREEZE) startPreview()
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
        fxView = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_XY; visibility = View.GONE }
        root.addView(fxView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        quadView = QuadView(this)
        root.addView(quadView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))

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
        topBar = top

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

        lensRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, dpi(4), 0, 0) }
        bottom.addView(lensRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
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
        bottomBar = bottom
        assist = AssistOverlay(this, texture, top, bottom)
        root.addView(assist, 4, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)

        // Doppeltipp auf Vorschau = Fokus ∞ (schnell für Sterne)
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (minFocus > 0f) { afAuto = false; focusD = 0f; refreshAllUi(); startPreview(); toast("Fokus auf Unendlich") }
                return true
            }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (openParam != null) closePanel()
                else if (mode != Mode.PANORAMA && job == null) tapFocus(e.x, e.y)
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                if (isManual() || pano != null) return
                aeLock = !aeLock
                assist.lockText = if (aeLock) "AE/AWB GESPERRT" else ""
                assist.invalidate()
                toast(if (aeLock) "Belichtung & Weißabgleich gesperrt" else "Sperre aufgehoben")
                startPreview(); updateInfo()
            }
        })
        val sgd = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                if (zoomMax - zoomMin <= 0.01f) return true
                val nz = zoom * d.scaleFactor
                val nowMs = SystemClock.uptimeMillis()
                if (mode != Mode.MACRO && !recording && job == null && pano == null && nowMs - lastLensSwitch > 1500) {
                    if (!onUw() && uwCam >= 0 && zoomMin >= 0.99f && nz < 0.99f) { lastLensSwitch = nowMs; zoom = 1f; switchCam(uwCam); return true }
                    if (onUw() && mainCam >= 0 && nz > 1.9f) { lastLensSwitch = nowMs; zoom = 1f; switchCam(mainCam); return true }
                }
                zoom = nz.coerceIn(zoomMin, zoomMax)
                startPreview(); refreshParamRow(); refreshLensRow(); updateInfo()
                return true
            }
        })
        texture.setOnTouchListener { _, ev ->
            sgd.onTouchEvent(ev)
            if (!sgd.isInProgress && ev.pointerCount == 1) gd.onTouchEvent(ev)
            true
        }
        refreshAllUi()
    }

    private fun layoutTexture() {
        val w = root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        // Hochformat: Puffer ist quer, also Höhe = Breite * (lang/kurz)
        val longS = max(previewSize.width, previewSize.height); val shortS = min(previewSize.width, previewSize.height)
        var vw = w
        var h = (w.toLong() * longS / shortS).toInt()
        val rh = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        if (fullscreen && h < rh) {
            // Bildschirm ganz füllen (Ränder werden abgeschnitten)
            val sc = rh.toFloat() / h
            vw = (w * sc).toInt(); h = rh
        }
        texture.layoutParams = FrameLayout.LayoutParams(vw, h, Gravity.CENTER)
        grid.layoutParams = FrameLayout.LayoutParams(vw, h, Gravity.CENTER)
        if (::fxView.isInitialized) {
            fxView.layoutParams = FrameLayout.LayoutParams(vw, h, Gravity.CENTER)
            quadView.layoutParams = FrameLayout.LayoutParams(vw, h, Gravity.CENTER)
        }
    }

    private fun refreshAllUi() {
        for ((m, v) in modeViews) {
            val on = m == mode
            v.background = chipBg(on)
            v.setTextColor(if (on) Color.BLACK else Color.WHITE)
            v.alpha = if (manualOk || !needsManual(m)) 1f else 0.35f
        }
        hintText.text = mode.hint + if (!manualOk) "\n⚠ Diese Kamera meldet keine manuelle Belichtung" else ""
        grid.visibility = if (gridType > 0) View.VISIBLE else View.GONE
        grid.invalidate()
        shutter.invalidate()
        applyLook()
        refreshLensRow()
        refreshParamRow()
        updateInfo()
    }

    private fun applyLook() {
        if (!::assist.isInitialized) return
        val look = currentLook()
        texture.setLayerPaint(if (look != null) Paint().apply { colorFilter = ColorMatrixColorFilter(look) } else null)
        applyFxLook()
        assist.vignette = vignetteOn && !isVid()
        assist.cropAspect = if (isVid() || mode == Mode.PANORAMA) 0f else cropAspectFor()
        assist.invalidate()
    }

    private fun onUw() = uwCam >= 0 && camIndex == uwCam && uwCam != mainCam
    private fun onTele() = teleCam >= 0 && camIndex == teleCam && teleCam != mainCam
    private fun effZoom() = if (onUw()) 0.5f * zoom else if (onTele()) 3f * zoom else zoom

    private fun refreshLensRow() {
        if (!::lensRow.isInitialized) return
        lensRow.removeAllViews()
        val back = camFacing.getOrNull(camIndex) == CameraCharacteristics.LENS_FACING_BACK
        if (!back || mode == Mode.PANORAMA) { lensRow.visibility = View.GONE; return }
        lensRow.visibility = View.VISIBLE
        val opts = ArrayList<Float>()
        if (zoomMin < 0.9f || uwCam >= 0) opts.add(if (zoomMin < 0.9f && !onUw()) max(0.5f, zoomMin) else 0.5f)
        opts.add(1f)
        if (zoomMax >= 2f || teleCam >= 0) opts.add(2f)
        if (zoomMax >= 3f || teleCam >= 0) opts.add(3f)
        if (zoomMax >= 6f || (teleCam >= 0 && onTele() && zoomMax >= 2f)) opts.add(6f)
        val ez = effZoom()
        val nearest = opts.minByOrNull { abs(it - ez) }
        for (o in opts) {
            val on = o == nearest && abs(o - ez) < 0.15f
            val tv = TextView(this).apply {
                text = if (on && abs(o - ez) > 0.04f) "%.1f×".format(ez) else (if (o < 1f) ".5" else "${o.roundToInt()}×")
                textSize = 12f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                setTextColor(if (on) Color.BLACK else Color.WHITE)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (on) accent else Color.argb(150, 30, 30, 30))
                    setStroke(dpi(1), Color.argb(120, 255, 255, 255))
                }
                setOnClickListener { setLens(o) }
            }
            lensRow.addView(tv, LinearLayout.LayoutParams(dpi(42), dpi(42)).apply { marginStart = dpi(5); marginEnd = dpi(5) })
        }
    }

    private fun switchCam(i: Int) {
        if (i !in cameraIds.indices || i == camIndex) return
        camIndex = i
        savePrefs()
        reopenCamera()
    }

    private fun setLens(t: Float) {
        if (job != null || recording || pano != null) return
        if (t < 1f) {
            if (!onUw() && zoomMin <= 0.65f) { zoom = max(zoomMin, t) }
            else if (uwCam >= 0 && !onUw()) { zoom = 1f; switchCam(uwCam); return }
        } else if (t >= 3f && zoomMax < 2.9f && teleCam >= 0 && !onTele()) {
            zoom = t / 3f; switchCam(teleCam); return
        } else if (onUw() || onTele()) {
            if (onTele() && t >= 3f) zoom = (t / 3f).coerceIn(zoomMin, zoomMax)
            else { zoom = t; switchCam(mainCam); return }
        } else zoom = t.coerceIn(zoomMin, zoomMax)
        startPreview(); refreshParamRow(); refreshLensRow(); updateInfo()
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
            if (p == Param.FOCUS) { afAuto = true; tapRegion = null } else wbIndex = 0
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
        if (isVid()) sb.append("Video ${videoLabel()} · ${vfps()} fps${if (hevc) " · HEVC" else ""}${if (audioAllowed()) " · Ton" else " · ohne Ton"}\n")
        if (isManual() && isVid()) {
            sb.append("ISO $iso · ${fmtTime(min(expNs, frameNs()))}")
        } else if (isManual()) {
            sb.append("ISO $iso · ${fmtTime(expNs)}")
            val n = when (mode) { Mode.STARS -> frames; Mode.TRAILS, Mode.LONG -> max(2, frames); else -> 1 }
            if (n > 1) sb.append(" · ${n}× = gesamt ${fmtTime(expNs * n)}")
        } else {
            sb.append("Auto: ISO $liveIso · ${if (liveExp > 0) fmtTime(liveExp) else "–"} · EV ${fmtEv(evIndex)}")
        }
        sb.append("\nFokus ${if (afAuto) "AF " + fmtFocus(liveFocus) else fmtFocus(focusD)} · WB ${wbLabel(wbIndex)}")
        if (abs(zoom - 1f) > 0.01f) sb.append(" · %.1f×".format(zoom))
        if (filterIdx != 0 && !isVid()) sb.append(" · ${Processing.filterNames[filterIdx]}")
        if (fxIdx != 0 && !isVid()) sb.append(" · ${Fx.names[fxIdx]}")
        if (maxResMode) sb.append(" · 50 MP")
        if (gpsOn && lastLocation != null) sb.append(" · GPS")
        if ((mode == Mode.LANDSCAPE || mode == Mode.AUTO) && hdrOn && manualOk) sb.append(" · HDR")
        if (aeLock) sb.append(" · AE-L")
        if (saveRaw && rawReader != null) sb.append(" · RAW")
        if (!isVid()) sb.append("\nmax. Belichtung: ${fmtTime(expRange.upper)} · ISO ${isoRange.lower}–${isoRange.upper}")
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
        if (job != null || recording || pano != null) return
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
        sw("50 MP volle Auflösung (sonst 12,5 MP – heller & rauschärmer bei Nacht)", fullRes) { fullRes = it; maxResFailed = false; needReopen = true }
        sw("Vollbild-Vorschau (ganzer Bildschirm)", fullscreen) { fullscreen = it; needReopen = true }
        sw("Klar-Zoom: ab 2× werden 5 Bilder verrechnet (schärfer)", clearZoom) { clearZoom = it }

        fun radios(title: String, names: Array<String>, sel: Int, base: Int, onSel: (Int) -> Unit) {
            label(title)
            val g = RadioGroup(this)
            names.forEachIndexed { i, n -> g.addView(RadioButton(this).apply { text = n; id = base + i; isChecked = i == sel }) }
            g.setOnCheckedChangeListener { _, id -> onSel(id - base) }
            box.addView(g)
        }
        radios("Bildformat", formatNames, formatIdx, 300) { formatIdx = it; needReopen = true }
        radios("Raster", arrayOf("Aus", "Drittel", "Goldener Schnitt", "Quadrate", "Diagonale"), gridType, 320) { gridType = it }
        radios("Schärfung", arrayOf("Aus", "Normal", "Hoch"), edgeIdx, 340) { edgeIdx = it }

        label("Filter & Bildstil (live in der Vorschau)")
        radios("Filter", Processing.filterNames, filterIdx, 400) { filterIdx = it; applyLook() }
        fun slider(title: String, value: Int, onChange: (Int) -> Unit) {
            val t = TextView(this).apply { text = "$title: ${if (value > 0) "+" else ""}$value"; setPadding(0, dpi(8), 0, 0) }
            val sb = SeekBar(this).apply {
                max = 6; progress = value + 3
                setPadding(dpi(16), dpi(10), dpi(16), dpi(10))
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, v: Int, f: Boolean) {
                        val x = v - 3; t.text = "$title: ${if (x > 0) "+" else ""}$x"; onChange(x); applyLook()
                    }
                    override fun onStartTrackingTouch(s: SeekBar) { s.parent?.requestDisallowInterceptTouchEvent(true) }
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            }
            box.addView(t); box.addView(sb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        slider("Kontrast", contrastK) { contrastK = it }
        slider("Sättigung", satK) { satK = it }
        slider("Helligkeit", brightK) { brightK = it }
        slider("Wärme", warmK) { warmK = it }
        sw("Vignette (dunkle Ecken)", vignetteOn) { vignetteOn = it; applyLook() }
        sw("Filmkorn", grainOn) { grainOn = it }

        label("Bedienung")
        sw("Auslösegeräusch", shutterSound) { shutterSound = it }
        sw("Lautstärketasten zoomen (statt auslösen)", volZoom) { volZoom = it }
        sw("Standort (GPS) in Fotos speichern", gpsOn) {
            gpsOn = it
            if (it) {
                if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 3)
                else startLocation()
            } else stopLocation()
        }

        label("Profi-Hilfen")
        sw("Fokus-Peaking (scharfe Kanten rot) – im Makro immer an", peakingOn) { peakingOn = it }
        sw("Zebra (überbelichtete Stellen gelb)", zebraOn) { zebraOn = it }
        sw("Histogramm", histOn) { histOn = it }
        sw("Wasserwaage", levelOn) { levelOn = it }
        sw("Bei Porträt/HDR/Filter auch Original speichern", keepOriginal) { keepOriginal = it }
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
        val qText = TextView(this).apply {
            text = "$jpegQuality %"; textSize = 18f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        }
        val qSeek = SeekBar(this).apply {
            max = 50; progress = jpegQuality - 50
            setPadding(dpi(16), dpi(12), dpi(16), dpi(12))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, v: Int, f: Boolean) { jpegQuality = 50 + v; qText.text = "$jpegQuality %" }
                override fun onStartTrackingTouch(sb: SeekBar) { sb.parent?.requestDisallowInterceptTouchEvent(true) }
                override fun onStopTrackingTouch(sb: SeekBar) { savePrefs() }
            })
        }
        fun setQ(v: Int) { jpegQuality = v.coerceIn(50, 100); qSeek.progress = jpegQuality - 50; qText.text = "$jpegQuality %"; savePrefs() }
        val qRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val qMinus = Button(this).apply { text = "−"; textSize = 20f; setOnClickListener { setQ(jpegQuality - 1) } }
        val qPlus = Button(this).apply { text = "+"; textSize = 20f; setOnClickListener { setQ(jpegQuality + 1) } }
        qRow.addView(qMinus, LinearLayout.LayoutParams(dpi(56), dpi(48)))
        qRow.addView(qText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        qRow.addView(qPlus, LinearLayout.LayoutParams(dpi(56), dpi(48)))
        box.addView(qRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(qSeek, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val qPresets = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (v in intArrayOf(80, 90, 95, 100)) {
            qPresets.addView(Button(this).apply { text = "$v"; setOnClickListener { setQ(v) } },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        box.addView(qPresets, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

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
                   "• Objektiv-Knöpfe .5× / 1× / 2× / 3×: Ultraweitwinkel, Hauptkamera, Tele (Edge 60: 3×-Tele)\n" +
                   "• 50 MP lohnt sich bei Tageslicht; nachts 12,5 MP (4 Pixel zu einem = heller)\n" +
                   "• 20:9 und 1:1 werden aus dem Bild zugeschnitten, der Rahmen ist in der Vorschau zu sehen\n" +
                   "• Tippen = Fokus + Belichtung auf die Stelle, lange drücken = Belichtung sperren, 2 Finger = Zoom\n" +
                   "• 360°: auslösen, langsam nach rechts drehen, den gelben Punkt in den Kreis bringen – Auslöser beendet früher\n" +
                   "• Porträt erkennt Personen; HDR braucht ruhige Hand oder Stativ\n" +
                   "• SPASS/EFFEKT: Tier- und Alien-Masken brauchen ein Gesicht von vorn; Spiegel, Kaleidoskop, Tunnel, Cartoon, Gemälde gehen immer\n" +
                   "• ZEITLUPE: nur so flüssig wie die Bildrate der Kamera (60/120 fps); FAKTOR größer = langsamer, aber ruckeliger\n" +
                   "• SCANNER: dunkler Untergrund, gutes Licht – das Blatt wird entzerrt und als PDF gespeichert\n" +
                   "• Pinch-Zoom wechselt automatisch zwischen Ultraweitwinkel und Hauptkamera\n" +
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
    inner class QuadView(c: Context) : View(c) {
        var quad: FloatArray? = null
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(80, 230, 120); style = Paint.Style.STROKE; strokeWidth = dp(3f) }
        private val fill = Paint().apply { color = Color.argb(50, 80, 230, 120) }
        override fun onDraw(cv: Canvas) {
            val q = quad ?: return
            val path = Path()
            for (k in 0 until 4) {
                val x = q[2 * k] * width; val y = q[2 * k + 1] * height
                if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            cv.drawPath(path, fill); cv.drawPath(path, line)
        }
    }

    inner class StarGrid(c: Context) : View(c) {
        private val p = Paint().apply { color = Color.argb(90, 255, 255, 255); strokeWidth = 2f }
        override fun onDraw(cv: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            when (gridType) {
                1 -> for (i in 1..2) {
                    cv.drawLine(w * i / 3, 0f, w * i / 3, h, p); cv.drawLine(0f, h * i / 3, w, h * i / 3, p)
                }
                2 -> { // Goldener Schnitt
                    val g = 0.382f
                    cv.drawLine(w * g, 0f, w * g, h, p); cv.drawLine(w * (1 - g), 0f, w * (1 - g), h, p)
                    cv.drawLine(0f, h * g, w, h * g, p); cv.drawLine(0f, h * (1 - g), w, h * (1 - g), p)
                }
                3 -> for (i in 1..3) {
                    cv.drawLine(w * i / 4, 0f, w * i / 4, h, p); cv.drawLine(0f, h * i / 4, w, h * i / 4, p)
                }
                4 -> {
                    cv.drawLine(0f, 0f, w, h, p); cv.drawLine(w, 0f, 0f, h, p)
                    for (i in 1..2) { cv.drawLine(w * i / 3, 0f, w * i / 3, h, p); cv.drawLine(0f, h * i / 3, w, h * i / 3, p) }
                }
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
                    fill.color = if (isVid()) Color.rgb(230, 40, 40) else if (isManual()) accent else Color.WHITE
                    cv.drawCircle(cx, cy, r - dp(if (isVid()) 14f else 8f), fill)
                }
                1 -> { fill.color = Color.rgb(230, 50, 50); val s = r * 0.45f; cv.drawRoundRect(cx - s, cy - s, cx + s, cy + s, dp(6f), dp(6f), fill) }
                else -> { fill.color = Color.rgb(230, 120, 50); cv.drawCircle(cx, cy, r - dp(8f), fill) }
            }
        }
    }
}
