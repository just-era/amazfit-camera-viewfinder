package id.amazfit.cameraviewfinder

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.RenderEffect
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.ExifInterface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Amazfit & Wear OS Camera Viewfinder Companion (CameraX 1.4).
 * Supports Fujifilm/Leica film simulations, aspect ratios, grain/vignette, watermark frame,
 * tap-to-focus, EV control, torch, burst, intervalometer, horizon tilt, screen-dim, and quick review.
 */
class MainActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var rootContainer: FrameLayout
    private lateinit var previewContainer: FrameLayout
    private lateinit var previewView: PreviewView
    private lateinit var ivPhoneFilterPreview: ImageView
    private lateinit var viewFocusRing: View
    private lateinit var viewShutterFlash: View
    private lateinit var viewDimOverlay: View
    private lateinit var tvCountdown: TextView
    private lateinit var tvWatchStatus: TextView
    private lateinit var btnFlash: TextView
    private lateinit var btnTimer: TextView
    private lateinit var btnDim: TextView
    private lateinit var btnFilter: TextView
    private lateinit var btnRatio: TextView
    private lateinit var btnGrain: TextView
    private lateinit var btnWatermark: TextView
    private lateinit var btnEvDown: TextView
    private lateinit var tvEvLabel: TextView
    private lateinit var btnEvUp: TextView
    private lateinit var btnInterval: TextView
    private lateinit var btnMirror: TextView
    private lateinit var tvRecBadge: TextView
    private lateinit var tvZoomLabel: TextView
    private lateinit var btnRecordVideo: TextView

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null

    private var useFrontCamera = false
    // 0 = OFF, 1 = ON, 2 = AUTO, 3 = TORCH
    private var flashState = 0
    private var timerSeconds = 0
    private var currentZoom = 1.0f
    private var evIndex = 0
    private var currentPreset = FilmPreset.NORMAL
    private var currentAspect = AspectMode.RATIO_4_3
    private var grainEnabled = false
    private var watermarkEnabled = false
    private var mirrorFrontPreview = true
    private var dimEnabled = false

    private var isCountingDown = false
    private var isBurstRunning = false
    private var intervalSeconds = 0
    private var intervalShotCount = 0
    private var intervalRunnable: Runnable? = null
    private var recStartMs = 0L

    private var sensorManager: SensorManager? = null
    private var accelSensor: Sensor? = null

    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val captureExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val lastFrameSentMs = AtomicLong(0L)
    private val lastWearFrameSentMs = AtomicLong(0L)
    private val lastPhoneFilterMs = AtomicLong(0L)
    private var lastPhoneFilterBmp: Bitmap? = null
    private val uiHandler = Handler(Looper.getMainLooper())

    private val statusTicker = object : Runnable {
        override fun run() {
            val amazfitOk = CameraLocalServer.isWatchRecentlyConnected()
            val wearOk = WearOsCameraBridge.isWearOsConnected()
            tvWatchStatus.text = when {
                amazfitOk && wearOk -> "⌚ Amazfit & Wear OS"
                amazfitOk -> "⌚ Amazfit Terhubung"
                wearOk -> "⌚ Wear OS Terhubung"
                else -> "⌚ Menunggu Jam..."
            }
            tvWatchStatus.setTextColor(
                if (amazfitOk || wearOk) Color.parseColor("#00FF88") else Color.parseColor("#E2E8F0")
            )

            if (activeRecording != null && recStartMs > 0L) {
                val sec = ((System.currentTimeMillis() - recStartMs) / 1000L).toInt().coerceAtLeast(0)
                CameraLocalServer.recSeconds = sec
                tvRecBadge.visibility = View.VISIBLE
                tvRecBadge.text = String.format(Locale.US, "● REC %02d:%02d", sec / 60, sec % 60)
            } else {
                CameraLocalServer.recSeconds = 0
                tvRecBadge.visibility = View.GONE
            }
            if (wearOk) {
                WearOsCameraBridge.sendStatusJson(this@MainActivity, CameraLocalServer.buildStatusJson())
            }
            uiHandler.postDelayed(this, 650L)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val camOk = results[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (camOk) {
            startCamera()
        } else {
            Toast.makeText(this, "Izin Kamera wajib diaktifkan untuk Viewfinder Jam", Toast.LENGTH_LONG).show()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        rootContainer = findViewById(R.id.rootContainer)
        previewContainer = findViewById(R.id.previewContainer)
        previewView = findViewById(R.id.previewView)
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        ivPhoneFilterPreview = findViewById(R.id.ivPhoneFilterPreview)
        viewFocusRing = findViewById(R.id.viewFocusRing)
        rootContainer.post { applyPhoneAspectRatio() }
        viewShutterFlash = findViewById(R.id.viewShutterFlash)
        viewDimOverlay = findViewById(R.id.viewDimOverlay)
        tvCountdown = findViewById(R.id.tvCountdown)
        tvWatchStatus = findViewById(R.id.tvWatchStatus)
        btnFlash = findViewById(R.id.btnFlash)
        btnTimer = findViewById(R.id.btnTimer)
        btnDim = findViewById(R.id.btnDim)
        btnFilter = findViewById(R.id.btnFilter)
        btnRatio = findViewById(R.id.btnRatio)
        btnGrain = findViewById(R.id.btnGrain)
        btnWatermark = findViewById(R.id.btnWatermark)
        btnEvDown = findViewById(R.id.btnEvDown)
        tvEvLabel = findViewById(R.id.tvEvLabel)
        btnEvUp = findViewById(R.id.btnEvUp)
        btnInterval = findViewById(R.id.btnInterval)
        btnMirror = findViewById(R.id.btnMirror)
        tvRecBadge = findViewById(R.id.tvRecBadge)
        tvZoomLabel = findViewById(R.id.tvZoomLabel)
        btnRecordVideo = findViewById(R.id.btnRecordVideo)

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        findViewById<View>(R.id.btnShutter).setOnClickListener { triggerPhotoWithTimer(timerSeconds) }
        findViewById<View>(R.id.btnFlipCamera).setOnClickListener { toggleLens() }
        findViewById<View>(R.id.btnZoomIn).setOnClickListener { adjustZoom(+0.5f) }
        findViewById<View>(R.id.btnZoomOut).setOnClickListener { adjustZoom(-0.5f) }
        tvZoomLabel.setOnClickListener { cycleLensZoomPreset() }
        btnRecordVideo.setOnClickListener { toggleVideoRecording() }
        btnFlash.setOnClickListener { cycleFlashMode() }
        btnTimer.setOnClickListener { cycleTimerMode() }
        btnDim.setOnClickListener { toggleDimMode() }
        viewDimOverlay.setOnClickListener { toggleDimMode() }
        btnFilter.setOnClickListener { cycleFilterPreset() }
        btnRatio.setOnClickListener { cycleAspectRatio() }
        btnGrain.setOnClickListener { toggleGrain() }
        btnWatermark.setOnClickListener { toggleWatermark() }
        btnEvDown.setOnClickListener { adjustEv(-1) }
        btnEvUp.setOnClickListener { adjustEv(+1) }
        btnInterval.setOnClickListener { cycleIntervalometer() }
        btnMirror.setOnClickListener { toggleMirrorFront() }

        previewView.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_UP && v.width > 0 && v.height > 0) {
                val nx = (event.x / v.width.toFloat()).coerceIn(0f, 1f)
                val ny = (event.y / v.height.toFloat()).coerceIn(0f, 1f)
                focusAtNormalizedPoint(nx, ny, showOnPhone = true)
            }
            true
        }

        syncServerState()

        CameraLocalServer.onWatchCommand = { action ->
            uiHandler.post { handleRemoteWatchCommand(action) }
        }
        CameraLocalServer.start()
        WearOsCameraBridge.start(this) { action ->
            uiHandler.post { handleRemoteWatchCommand(action) }
        }
        uiHandler.post(statusTicker)

        ensurePermissionsAndStart()
    }

    override fun onResume() {
        super.onResume()
        accelSensor?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onPause() {
        super.onPause()
        sensorManager?.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type != Sensor.TYPE_ACCELEROMETER) return
        val x = event.values[0]
        val y = event.values[1]
        val deg = Math.toDegrees(atan2(x.toDouble(), y.toDouble())).roundToInt()
        CameraLocalServer.tiltDeg = deg.coerceIn(-45, 45)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun ensurePermissionsAndStart() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (needed.isEmpty()) {
            startCamera()
        } else {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                cameraProvider = future.get()
                bindCameraUseCases()
            } catch (_: Exception) {
                Toast.makeText(this, "Gagal membuka kamera perangkat", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCameraUseCases() {
        val provider = cameraProvider ?: return
        val selector = if (useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA

        val preview = Preview.Builder().build().also {
            it.surfaceProvider = previewView.surfaceProvider
        }

        val icFlash = when (flashState) {
            1 -> ImageCapture.FLASH_MODE_ON
            2 -> ImageCapture.FLASH_MODE_AUTO
            else -> ImageCapture.FLASH_MODE_OFF
        }
        val imgCap = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setFlashMode(icFlash)
            .build()
        imageCapture = imgCap

        val analysis = ImageAnalysis.Builder()
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()

        analysis.setAnalyzer(analysisExecutor) { imageProxy ->
            try {
                val now = System.currentTimeMillis()
                val sendAmazfit = (now - lastFrameSentMs.get()) >= 340L
                val sendWear = WearOsCameraBridge.isWearOsConnected() && (now - lastWearFrameSentMs.get()) >= 120L
                val needPhoneFallback = Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
                    currentPreset != FilmPreset.NORMAL &&
                    (now - lastPhoneFilterMs.get()) >= 75L

                if (sendAmazfit || sendWear || needPhoneFallback) {
                    val srcBmp = imageProxy.toBitmap()
                    val rot = imageProxy.imageInfo.rotationDegrees
                    val mirror = useFrontCamera && mirrorFrontPreview

                    if (needPhoneFallback) {
                        lastPhoneFilterMs.set(now)
                        val phoneBmp = buildWatchPreviewBitmap(srcBmp, rot, mirror, currentAspect, targetSize = 480)
                        val phoneFiltered = FilmFilterEngine.applyPreviewFilter(phoneBmp, currentPreset, grainEnabled)
                        if (phoneFiltered != phoneBmp) phoneBmp.recycle()
                        uiHandler.post {
                            if (!isFinishing && !isDestroyed && ivPhoneFilterPreview.visibility == View.VISIBLE) {
                                val old = lastPhoneFilterBmp
                                lastPhoneFilterBmp = phoneFiltered
                                ivPhoneFilterPreview.setImageBitmap(phoneFiltered)
                                if (old != null && old != phoneFiltered && !old.isRecycled) {
                                    old.recycle()
                                }
                            } else {
                                phoneFiltered.recycle()
                            }
                        }
                    }

                    if (sendAmazfit || sendWear) {
                        val cropped = buildWatchPreviewBitmap(srcBmp, rot, mirror, currentAspect, targetSize = 220)
                        val filtered = FilmFilterEngine.applyPreviewFilter(cropped, currentPreset, grainEnabled)
                        if (filtered != cropped) cropped.recycle()

                        if (sendAmazfit) {
                            lastFrameSentMs.set(now)
                            val pngOut = ByteArrayOutputStream(24576)
                            filtered.compress(Bitmap.CompressFormat.PNG, 85, pngOut)
                            CameraLocalServer.updateFramePng(pngOut.toByteArray())
                        }
                        if (sendWear) {
                            lastWearFrameSentMs.set(now)
                            val jpgOut = ByteArrayOutputStream(12288)
                            filtered.compress(Bitmap.CompressFormat.JPEG, 68, jpgOut)
                            WearOsCameraBridge.sendFrameJpeg(this, jpgOut.toByteArray())
                        }
                        filtered.recycle()
                    }
                    srcBmp.recycle()
                }
            } catch (_: Exception) {
            } finally {
                imageProxy.close()
            }
        }

        val recorder = Recorder.Builder()
            .setQualitySelector(QualitySelector.from(Quality.HD))
            .build()
        val vidCap = VideoCapture.withOutput(recorder)
        videoCapture = vidCap

        provider.unbindAll()
        camera = try {
            provider.bindToLifecycle(this, selector, preview, imgCap, analysis, vidCap)
        } catch (_: Exception) {
            videoCapture = null
            provider.bindToLifecycle(this, selector, preview, imgCap, analysis)
        }

        val zs = camera?.cameraInfo?.zoomState?.value
        CameraLocalServer.minZoom = zs?.minZoomRatio ?: 1.0f
        CameraLocalServer.maxZoom = (zs?.maxZoomRatio ?: 4.0f).coerceAtMost(8.0f)

        currentZoom = 1.0f.coerceIn(CameraLocalServer.minZoom, CameraLocalServer.maxZoom)
        camera?.cameraControl?.setZoomRatio(currentZoom)
        evIndex = 0
        camera?.cameraControl?.setExposureCompensationIndex(0)
        if (!useFrontCamera && flashState == 3) {
            camera?.cameraControl?.enableTorch(true)
        } else {
            camera?.cameraControl?.enableTorch(false)
            if (useFrontCamera && flashState == 3) {
                flashState = 0
                updateFlashUi()
            }
        }

        applyPhonePreviewFilter()
        applyPhoneMirror()
        syncServerState()
        tvZoomLabel.text = String.format(Locale.US, "%.1fx", currentZoom)
        tvEvLabel.text = "EV 0.0"
    }

    private fun buildWatchPreviewBitmap(
        src: Bitmap,
        rotationDeg: Int,
        mirrorX: Boolean,
        aspectMode: AspectMode,
        targetSize: Int
    ): Bitmap {
        val m = Matrix()
        if (rotationDeg != 0) m.postRotate(rotationDeg.toFloat())
        if (mirrorX) m.postScale(-1f, 1f)
        val oriented = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        val aspectCropped = FilmFilterEngine.cropToAspect(oriented, aspectMode)
        if (aspectCropped != oriented && oriented != src) oriented.recycle()

        // Fit into square 220x220 canvas (letterboxed cleanly for 16:9 / 4:3 or full for 1:1)
        val out = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        canvas.drawColor(Color.BLACK)
        val scale = min(targetSize.toFloat() / aspectCropped.width, targetSize.toFloat() / aspectCropped.height)
        val dw = (aspectCropped.width * scale).roundToInt()
        val dh = (aspectCropped.height * scale).roundToInt()
        val left = (targetSize - dw) / 2
        val top = (targetSize - dh) / 2
        val destRect = android.graphics.Rect(left, top, left + dw, top + dh)
        canvas.drawBitmap(aspectCropped, null, destRect, null)
        if (aspectCropped != src) aspectCropped.recycle()
        return out
    }

    private fun applyPhonePreviewFilter() {
        val cm = FilmFilterEngine.buildColorMatrix(currentPreset)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ivPhoneFilterPreview.visibility = View.GONE
            if (cm != null) {
                previewView.setRenderEffect(
                    RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(cm))
                )
            } else {
                previewView.setRenderEffect(null)
            }
        } else {
            ivPhoneFilterPreview.visibility = if (cm != null) View.VISIBLE else View.GONE
        }
    }

    private fun applyPhoneMirror() {
        // CameraX PreviewView mirrors front camera by default.
        // Mirror ON  -> scaleX =  1f (mirrored selfie preview)
        // Mirror OFF -> scaleX = -1f (un-mirrored real orientation)
        previewView.scaleX = if (useFrontCamera && !mirrorFrontPreview) -1f else 1f
    }

    private fun applyPhoneAspectRatio() {
        val rw = rootContainer.width
        val rh = rootContainer.height
        if (rw <= 0 || rh <= 0) return

        val targetW: Int
        val targetH: Int
        when (currentAspect) {
            AspectMode.RATIO_1_1 -> {
                val side = min(rw, rh)
                targetW = side
                targetH = side
            }
            AspectMode.RATIO_4_3 -> {
                // Portrait phone: 3:4
                val ratio = 3f / 4f
                if (rw.toFloat() / rh.toFloat() > ratio) {
                    targetH = rh
                    targetW = (rh * ratio).roundToInt()
                } else {
                    targetW = rw
                    targetH = (rw / ratio).roundToInt()
                }
            }
            AspectMode.RATIO_16_9 -> {
                // Portrait phone: 9:16
                val ratio = 9f / 16f
                if (rw.toFloat() / rh.toFloat() > ratio) {
                    targetH = rh
                    targetW = (rh * ratio).roundToInt()
                } else {
                    targetW = rw
                    targetH = (rw / ratio).roundToInt()
                }
            }
        }

        val lp = previewContainer.layoutParams as FrameLayout.LayoutParams
        lp.width = targetW
        lp.height = targetH
        lp.gravity = Gravity.CENTER
        previewContainer.layoutParams = lp
        previewContainer.requestLayout()
    }

    private fun handleRemoteWatchCommand(action: String) {
        if (action.startsWith("tap:")) {
            val coords = action.removePrefix("tap:").split(',')
            val nx = coords.getOrNull(0)?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.5f
            val ny = coords.getOrNull(1)?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.5f
            focusAtNormalizedPoint(nx, ny, showOnPhone = true)
            return
        }
        when (action) {
            "shutter" -> triggerPhotoWithTimer(timerSeconds)
            "shutter_now" -> triggerPhotoWithTimer(0)
            "timer" -> cycleTimerMode()
            "timer3" -> triggerPhotoWithTimer(3)
            "timer5" -> triggerPhotoWithTimer(5)
            "burst" -> triggerBurstCapture()
            "interval" -> cycleIntervalometer()
            "flip" -> toggleLens()
            "flash" -> cycleFlashMode()
            "zoom_in" -> adjustZoom(+0.5f)
            "zoom_out" -> adjustZoom(-0.5f)
            "lens_zoom" -> cycleLensZoomPreset()
            "ev_up" -> adjustEv(+1)
            "ev_down" -> adjustEv(-1)
            "filter" -> cycleFilterPreset()
            "ratio" -> cycleAspectRatio()
            "grain" -> toggleGrain()
            "watermark" -> toggleWatermark()
            "mirror" -> toggleMirrorFront()
            "dim" -> toggleDimMode()
            "record" -> toggleVideoRecording()
        }
    }

    private fun focusAtNormalizedPoint(nx: Float, ny: Float, showOnPhone: Boolean) {
        val cam = camera ?: return
        val pw = previewView.width
        val ph = previewView.height
        val point = if (pw > 0 && ph > 0) {
            val mappedX = if (previewView.scaleX < 0f) (1f - nx) * pw else nx * pw
            previewView.meteringPointFactory.createPoint(mappedX, ny * ph)
        } else {
            SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(nx, ny)
        }
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
        CameraLocalServer.statusText = "Fokus ${(nx * 100).roundToInt()}%,${(ny * 100).roundToInt()}%"

        if (showOnPhone && pw > 0 && ph > 0) {
            viewFocusRing.animate().cancel()
            val px = nx * pw - viewFocusRing.width / 2f
            val py = ny * ph - viewFocusRing.height / 2f
            viewFocusRing.x = px.coerceIn(0f, (pw - viewFocusRing.width).toFloat().coerceAtLeast(0f))
            viewFocusRing.y = py.coerceIn(0f, (ph - viewFocusRing.height).toFloat().coerceAtLeast(0f))
            viewFocusRing.visibility = View.VISIBLE
            viewFocusRing.alpha = 1f
            viewFocusRing.scaleX = 1.25f
            viewFocusRing.scaleY = 1.25f
            viewFocusRing.animate()
                .scaleX(1f).scaleY(1f)
                .setDuration(180L)
                .withEndAction {
                    viewFocusRing.animate().alpha(0f).setStartDelay(900L).setDuration(250L).withEndAction {
                        viewFocusRing.visibility = View.GONE
                    }.start()
                }.start()
        }
    }

    private fun triggerPhotoWithTimer(delaySec: Int) {
        if (isCountingDown || isBurstRunning) return
        if (delaySec <= 0) {
            captureFullResPhoto()
            return
        }
        isCountingDown = true
        var rem = delaySec
        val tick = object : Runnable {
            override fun run() {
                if (rem > 0) {
                    CameraLocalServer.countdownSec = rem
                    CameraLocalServer.statusText = "Timer ${rem}s..."
                    tvCountdown.visibility = View.VISIBLE
                    tvCountdown.text = rem.toString()
                    rem--
                    uiHandler.postDelayed(this, 1000L)
                } else {
                    CameraLocalServer.countdownSec = 0
                    tvCountdown.visibility = View.GONE
                    isCountingDown = false
                    captureFullResPhoto()
                }
            }
        }
        uiHandler.post(tick)
    }

    private fun triggerBurstCapture() {
        if (isCountingDown || isBurstRunning) return
        isBurstRunning = true
        var remaining = 3
        val burstTick = object : Runnable {
            override fun run() {
                if (remaining > 0) {
                    CameraLocalServer.statusText = "Burst ${4 - remaining}/3..."
                    captureFullResPhoto()
                    remaining--
                    if (remaining > 0) {
                        uiHandler.postDelayed(this, 500L)
                    } else {
                        isBurstRunning = false
                    }
                } else {
                    isBurstRunning = false
                }
            }
        }
        uiHandler.post(burstTick)
    }

    private fun cycleIntervalometer() {
        intervalSeconds = when (intervalSeconds) {
            0 -> 3
            3 -> 5
            5 -> 10
            else -> 0
        }
        intervalRunnable?.let { uiHandler.removeCallbacks(it) }
        intervalRunnable = null
        intervalShotCount = 0

        if (intervalSeconds > 0) {
            btnInterval.text = "Int: ${intervalSeconds}s"
            btnInterval.setTextColor(Color.parseColor("#00FF88"))
            CameraLocalServer.statusText = "Interval ${intervalSeconds}s aktif"
            val r = object : Runnable {
                override fun run() {
                    if (intervalSeconds <= 0) return
                    intervalShotCount++
                    CameraLocalServer.intervalCount = intervalShotCount
                    CameraLocalServer.statusText = "Int #${intervalShotCount} (${intervalSeconds}s)"
                    captureFullResPhoto()
                    uiHandler.postDelayed(this, intervalSeconds * 1000L)
                }
            }
            intervalRunnable = r
            uiHandler.postDelayed(r, intervalSeconds * 1000L)
        } else {
            btnInterval.text = "Int: OFF"
            btnInterval.setTextColor(Color.parseColor("#94A3B8"))
            CameraLocalServer.intervalCount = 0
            CameraLocalServer.statusText = "Interval OFF"
        }
        syncServerState()
    }

    private fun captureFullResPhoto() {
        val cap = imageCapture ?: return
        CameraLocalServer.statusText = "Memotret..."
        flashShutterEffect()

        val needsMirrorPhoto = useFrontCamera && mirrorFrontPreview
        val needsProcessing = currentPreset != FilmPreset.NORMAL ||
            currentAspect != AspectMode.RATIO_4_3 ||
            grainEnabled ||
            watermarkEnabled ||
            needsMirrorPhoto

        if (!needsProcessing) {
            cap.takePicture(
                captureExecutor,
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        try {
                            val buffer = image.planes[0].buffer
                            val bytes = ByteArray(buffer.remaining())
                            buffer.get(bytes)
                            saveJpegBytesToMediaStore(bytes)
                            pushQuickReviewFromBytes(bytes)
                        } catch (e: Exception) {
                            notifyCaptureError(e.message)
                        } finally {
                            image.close()
                        }
                    }

                    override fun onError(exc: ImageCaptureException) {
                        notifyCaptureError(exc.message)
                    }
                }
            )
            return
        }

        val presetSnap = currentPreset
        val aspectSnap = currentAspect
        val grainSnap = grainEnabled
        val watermarkSnap = watermarkEnabled
        val zoomSnap = currentZoom

        cap.takePicture(
            captureExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    try {
                        val buffer = image.planes[0].buffer
                        val bytes = ByteArray(buffer.remaining())
                        buffer.get(bytes)
                        val rawBmp = decodeSampledBitmap(bytes, 3200)
                            ?: throw IllegalStateException("Decode foto gagal")
                        val oriented = applyExifOrientation(rawBmp, bytes)
                        if (oriented != rawBmp) rawBmp.recycle()

                        val mirrored = if (needsMirrorPhoto) {
                            val fm = Matrix().apply { postScale(-1f, 1f) }
                            val flipped = Bitmap.createBitmap(oriented, 0, 0, oriented.width, oriented.height, fm, true)
                            if (flipped != oriented) oriented.recycle()
                            flipped
                        } else {
                            oriented
                        }

                        val processed = FilmFilterEngine.processCapturedPhoto(
                            mirrored,
                            presetSnap,
                            aspectSnap,
                            grainSnap,
                            watermarkSnap,
                            zoomSnap
                        )
                        if (processed != mirrored) mirrored.recycle()

                        val outStream = ByteArrayOutputStream(1024 * 512)
                        processed.compress(Bitmap.CompressFormat.JPEG, 94, outStream)
                        val finalBytes = outStream.toByteArray()
                        saveJpegBytesToMediaStore(finalBytes)
                        pushQuickReviewFromBitmap(processed)
                        processed.recycle()
                    } catch (e: Exception) {
                        notifyCaptureError(e.message)
                    } finally {
                        image.close()
                    }
                }

                override fun onError(exc: ImageCaptureException) {
                    notifyCaptureError(exc.message)
                }
            }
        )
    }

    private fun decodeSampledBitmap(jpegBytes: ByteArray, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, opts)
    }

    private fun applyExifOrientation(src: Bitmap, jpegBytes: ByteArray): Bitmap {
        val orientation = try {
            ExifInterface(ByteArrayInputStream(jpegBytes))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                m.postRotate(90f)
                m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                m.postRotate(270f)
                m.postScale(-1f, 1f)
            }
            else -> return src
        }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    private fun saveJpegBytesToMediaStore(bytes: ByteArray) {
        val name = "AmazfitCam_${SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())}.jpg"
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AmazfitCamera")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
            ?: throw IllegalStateException("MediaStore insert gagal")
        contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            cv.clear()
            cv.put(MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(uri, cv, null, null)
        }
        uiHandler.post {
            CameraLocalServer.statusText = "Foto tersimpan!"
            CameraLocalServer.notifyPhotoCaptured()
            Toast.makeText(this@MainActivity, "📸 Foto HD tersimpan di Galeri!", Toast.LENGTH_SHORT).show()
        }
    }

    private fun pushQuickReviewFromBytes(jpegBytes: ByteArray) {
        val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
        val bmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, opts) ?: return
        val oriented = applyExifOrientation(bmp, jpegBytes)
        if (oriented != bmp) bmp.recycle()
        pushQuickReviewFromBitmap(oriented)
        oriented.recycle()
    }

    private fun pushQuickReviewFromBitmap(bmp: Bitmap) {
        val thumbSize = 160
        val scale = min(thumbSize.toFloat() / bmp.width, thumbSize.toFloat() / bmp.height)
        val tw = (bmp.width * scale).roundToInt().coerceAtLeast(1)
        val th = (bmp.height * scale).roundToInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bmp, tw, th, true)

        val pngOut = ByteArrayOutputStream(16384)
        scaled.compress(Bitmap.CompressFormat.PNG, 85, pngOut)
        CameraLocalServer.updateReviewPng(pngOut.toByteArray())

        if (WearOsCameraBridge.isWearOsConnected()) {
            val jpgOut = ByteArrayOutputStream(10240)
            scaled.compress(Bitmap.CompressFormat.JPEG, 70, jpgOut)
            WearOsCameraBridge.sendReviewJpeg(this, jpgOut.toByteArray())
        }
        if (scaled != bmp) scaled.recycle()
    }

    private fun notifyCaptureError(msg: String?) {
        uiHandler.post {
            CameraLocalServer.statusText = "Gagal memotret"
            Toast.makeText(this@MainActivity, "Gagal mengambil foto: $msg", Toast.LENGTH_SHORT).show()
        }
    }

    private fun flashShutterEffect() {
        viewShutterFlash.visibility = View.VISIBLE
        viewShutterFlash.alpha = 0.85f
        viewShutterFlash.animate().alpha(0f).setDuration(220L).withEndAction {
            viewShutterFlash.visibility = View.GONE
        }.start()
    }

    private fun toggleLens() {
        if (activeRecording != null) {
            Toast.makeText(this, "Hentikan rekaman video dulu sebelum ganti lensa", Toast.LENGTH_SHORT).show()
            return
        }
        useFrontCamera = !useFrontCamera
        CameraLocalServer.statusText = if (useFrontCamera) "Kamera Depan" else "Kamera Belakang"
        bindCameraUseCases()
    }

    private fun cycleTimerMode() {
        timerSeconds = when (timerSeconds) {
            0 -> 3
            3 -> 5
            5 -> 10
            else -> 0
        }
        btnTimer.text = "⏱${timerSeconds}s"
        btnTimer.setTextColor(if (timerSeconds > 0) Color.parseColor("#FF8A65") else Color.parseColor("#E2E8F0"))
        CameraLocalServer.statusText = if (timerSeconds > 0) "Timer ${timerSeconds}s" else "Timer OFF"
        syncServerState()
    }

    private fun cycleFlashMode() {
        flashState = (flashState + 1) % 4
        if (useFrontCamera && flashState == 3) {
            flashState = 0
        }
        val icFlash = when (flashState) {
            1 -> ImageCapture.FLASH_MODE_ON
            2 -> ImageCapture.FLASH_MODE_AUTO
            else -> ImageCapture.FLASH_MODE_OFF
        }
        imageCapture?.flashMode = icFlash
        camera?.cameraControl?.enableTorch(flashState == 3)
        updateFlashUi()
        syncServerState()
    }

    private fun updateFlashUi() {
        val (lbl, col, code) = when (flashState) {
            1 -> Triple("⚡ON", "#FFD60A", "on")
            2 -> Triple("⚡A", "#00E5FF", "auto")
            3 -> Triple("🔦", "#FF8A65", "torch")
            else -> Triple("⚡", "#94A3B8", "off")
        }
        btnFlash.text = lbl
        btnFlash.setTextColor(Color.parseColor(col))
        CameraLocalServer.flashName = code
        CameraLocalServer.statusText = "Flash: ${code.uppercase(Locale.US)}"
    }

    private fun adjustZoom(delta: Float) {
        val cam = camera ?: return
        val zs = cam.cameraInfo.zoomState.value
        val minZ = zs?.minZoomRatio ?: 1.0f
        val maxZ = (zs?.maxZoomRatio ?: 4.0f).coerceAtMost(8.0f)
        currentZoom = (currentZoom + delta).coerceIn(minZ, maxZ)
        cam.cameraControl.setZoomRatio(currentZoom)
        CameraLocalServer.zoomRatio = currentZoom
        tvZoomLabel.text = String.format(Locale.US, "%.1fx", currentZoom)
    }

    private fun cycleLensZoomPreset() {
        val cam = camera ?: return
        val zs = cam.cameraInfo.zoomState.value
        val minZ = zs?.minZoomRatio ?: 1.0f
        val maxZ = (zs?.maxZoomRatio ?: 4.0f).coerceAtMost(8.0f)
        val presets = buildList {
            if (minZ < 0.85f) add(minZ)
            add(1.0f.coerceIn(minZ, maxZ))
            if (maxZ >= 2.0f) add(2.0f)
        }.distinct()
        val nextIdx = (presets.indexOfFirst { kotlin.math.abs(it - currentZoom) < 0.15f } + 1) % presets.size
        currentZoom = presets[nextIdx]
        cam.cameraControl.setZoomRatio(currentZoom)
        CameraLocalServer.zoomRatio = currentZoom
        tvZoomLabel.text = String.format(Locale.US, "%.1fx", currentZoom)
        CameraLocalServer.statusText = String.format(Locale.US, "Lensa %.1fx", currentZoom)
    }

    private fun adjustEv(stepDelta: Int) {
        val cam = camera ?: return
        val state = cam.cameraInfo.exposureState
        if (!state.isExposureCompensationSupported) return
        val range = state.exposureCompensationRange
        val step = state.exposureCompensationStep.toFloat()
        evIndex = (evIndex + stepDelta).coerceIn(range.lower, range.upper)
        cam.cameraControl.setExposureCompensationIndex(evIndex)
        val evVal = evIndex * step
        CameraLocalServer.evValue = evVal
        val sign = if (evVal > 0.05f) "+" else ""
        tvEvLabel.text = String.format(Locale.US, "EV %s%.1f", sign, evVal)
        CameraLocalServer.statusText = tvEvLabel.text.toString()
    }

    private fun cycleFilterPreset() {
        currentPreset = currentPreset.next()
        btnFilter.text = "🎨 ${currentPreset.displayName}"
        btnFilter.setTextColor(
            if (currentPreset == FilmPreset.NORMAL) Color.parseColor("#E2E8F0") else Color.parseColor("#00E5FF")
        )
        applyPhonePreviewFilter()
        CameraLocalServer.statusText = "Filter: ${currentPreset.displayName}"
        syncServerState()
    }

    private fun cycleAspectRatio() {
        currentAspect = currentAspect.next()
        btnRatio.text = currentAspect.label
        applyPhoneAspectRatio()
        CameraLocalServer.statusText = "Rasio: ${currentAspect.label}"
        syncServerState()
    }

    private fun toggleGrain() {
        grainEnabled = !grainEnabled
        btnGrain.setTextColor(if (grainEnabled) Color.parseColor("#FFD60A") else Color.parseColor("#94A3B8"))
        CameraLocalServer.statusText = if (grainEnabled) "Grain & Vignette ON" else "Grain OFF"
        syncServerState()
    }

    private fun toggleWatermark() {
        watermarkEnabled = !watermarkEnabled
        btnWatermark.setTextColor(if (watermarkEnabled) Color.parseColor("#FFD60A") else Color.parseColor("#94A3B8"))
        CameraLocalServer.statusText = if (watermarkEnabled) "Film Frame ON" else "Film Frame OFF"
        syncServerState()
    }

    private fun toggleMirrorFront() {
        mirrorFrontPreview = !mirrorFrontPreview
        btnMirror.text = if (mirrorFrontPreview) "Mirror: ON" else "Mirror: OFF"
        btnMirror.setTextColor(if (mirrorFrontPreview) Color.parseColor("#00E5FF") else Color.parseColor("#94A3B8"))
        applyPhoneMirror()
        if (!useFrontCamera) {
            Toast.makeText(this, "Mirror berlaku saat memakai Kamera Depan (Flip)", Toast.LENGTH_SHORT).show()
        }
        CameraLocalServer.statusText = btnMirror.text.toString()
        syncServerState()
    }

    private fun toggleDimMode() {
        dimEnabled = !dimEnabled
        viewDimOverlay.visibility = if (dimEnabled) View.VISIBLE else View.GONE
        CameraLocalServer.statusText = if (dimEnabled) "Layar HP Redup" else "Layar HP Normal"
        syncServerState()
    }

    private fun syncServerState() {
        CameraLocalServer.lensName = if (useFrontCamera) "front" else "back"
        CameraLocalServer.timerSec = timerSeconds
        CameraLocalServer.filterCode = currentPreset.code
        CameraLocalServer.filterName = currentPreset.displayName
        CameraLocalServer.aspectRatio = currentAspect.label
        CameraLocalServer.grainEnabled = grainEnabled
        CameraLocalServer.watermarkEnabled = watermarkEnabled
        CameraLocalServer.mirrorFront = mirrorFrontPreview
        CameraLocalServer.intervalSec = intervalSeconds
        CameraLocalServer.dimScreen = dimEnabled
        CameraLocalServer.zoomRatio = currentZoom
    }

    @SuppressLint("MissingPermission")
    private fun toggleVideoRecording() {
        val cur = activeRecording
        if (cur != null) {
            cur.stop()
            activeRecording = null
            CameraLocalServer.isRecording = false
            CameraLocalServer.statusText = "Video tersimpan!"
            btnRecordVideo.text = "🎥 Rec"
            btnRecordVideo.setTextColor(Color.WHITE)
            return
        }
        val vidCap = videoCapture
        if (vidCap == null) {
            Toast.makeText(this, "Video bersamaan tidak didukung di perangkat ini", Toast.LENGTH_SHORT).show()
            return
        }
        val name = "AmazfitVid_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.mp4"
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/AmazfitCamera")
            }
        }
        val mediaOpts = MediaStoreOutputOptions.Builder(
            contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(cv).build()

        val hasAudio = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val pending = vidCap.output.prepareRecording(this, mediaOpts).apply {
            if (hasAudio) withAudioEnabled()
        }
        activeRecording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    recStartMs = System.currentTimeMillis()
                    CameraLocalServer.isRecording = true
                    CameraLocalServer.statusText = "Merekam Video..."
                    btnRecordVideo.text = "⏹ Stop"
                    btnRecordVideo.setTextColor(Color.parseColor("#FF5252"))
                }
                is VideoRecordEvent.Finalize -> {
                    activeRecording = null
                    recStartMs = 0L
                    CameraLocalServer.isRecording = false
                    btnRecordVideo.text = "🎥 Rec"
                    btnRecordVideo.setTextColor(Color.WHITE)
                    if (!event.hasError()) {
                        Toast.makeText(this, "🎥 Video HD tersimpan di Galeri!", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        uiHandler.removeCallbacksAndMessages(null)
        isCountingDown = false
        isBurstRunning = false
        activeRecording?.stop()
        ivPhoneFilterPreview.setImageBitmap(null)
        lastPhoneFilterBmp?.let { if (!it.isRecycled) it.recycle() }
        lastPhoneFilterBmp = null
        CameraLocalServer.onWatchCommand = null
        CameraLocalServer.stop()
        WearOsCameraBridge.stop(this)
        analysisExecutor.shutdown()
        captureExecutor.shutdown()
    }
}
