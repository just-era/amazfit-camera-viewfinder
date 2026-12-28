package id.amazfit.cameraviewfinder

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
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
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

/**
 * Amazfit Camera Viewfinder Companion (CameraX 1.4).
 * Streams live 220x220 PNG viewfinder frames to 28+ Amazfit Zepp OS 3.0+ watches via CameraLocalServer
 * and captures full-resolution photos / HD videos to Android MediaStore Gallery on remote watch command.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var viewShutterFlash: View
    private lateinit var tvCountdown: TextView
    private lateinit var tvWatchStatus: TextView
    private lateinit var btnFlash: TextView
    private lateinit var btnTimer: TextView
    private lateinit var tvRecBadge: TextView
    private lateinit var tvZoomLabel: TextView
    private lateinit var btnRecordVideo: TextView

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null

    private var useFrontCamera = false
    private var flashMode = ImageCapture.FLASH_MODE_OFF
    private var timerSeconds = 0
    private var currentZoom = 1.0f
    private var isCountingDown = false
    private var recStartMs = 0L

    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val lastFrameSentMs = AtomicLong(0L)
    private val lastWearFrameSentMs = AtomicLong(0L)
    private val uiHandler = Handler(Looper.getMainLooper())

    private val statusTicker = object : Runnable {
        override fun run() {
            val amazfitOk = CameraLocalServer.isWatchRecentlyConnected()
            val wearOk = WearOsCameraBridge.isWearOsConnected()
            tvWatchStatus.text = when {
                amazfitOk && wearOk -> "⌚ Amazfit & Wear OS Terhubung"
                amazfitOk -> "⌚ Amazfit Terhubung"
                wearOk -> "⌚ Wear OS Terhubung"
                else -> "⌚ Menunggu Jam (Amazfit / Wear OS)..."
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
            uiHandler.postDelayed(this, 750L)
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        viewShutterFlash = findViewById(R.id.viewShutterFlash)
        tvCountdown = findViewById(R.id.tvCountdown)
        tvWatchStatus = findViewById(R.id.tvWatchStatus)
        btnFlash = findViewById(R.id.btnFlash)
        btnTimer = findViewById(R.id.btnTimer)
        tvRecBadge = findViewById(R.id.tvRecBadge)
        tvZoomLabel = findViewById(R.id.tvZoomLabel)
        btnRecordVideo = findViewById(R.id.btnRecordVideo)

        findViewById<View>(R.id.btnShutter).setOnClickListener { triggerPhotoWithTimer(timerSeconds) }
        findViewById<View>(R.id.btnFlipCamera).setOnClickListener { toggleLens() }
        findViewById<View>(R.id.btnZoomIn).setOnClickListener { adjustZoom(+0.5f) }
        findViewById<View>(R.id.btnZoomOut).setOnClickListener { adjustZoom(-0.5f) }
        btnRecordVideo.setOnClickListener { toggleVideoRecording() }
        btnFlash.setOnClickListener { cycleFlashMode() }
        btnTimer.setOnClickListener {
            timerSeconds = when (timerSeconds) {
                0 -> 3
                3 -> 5
                else -> 0
            }
            btnTimer.text = "⏱${timerSeconds}s"
            btnTimer.setTextColor(if (timerSeconds > 0) Color.parseColor("#FF8A65") else Color.parseColor("#E2E8F0"))
        }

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

        val imgCap = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setFlashMode(flashMode)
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
                if (sendAmazfit || sendWear) {
                    val srcBmp = imageProxy.toBitmap()
                    val rot = imageProxy.imageInfo.rotationDegrees
                    val cropped = buildSquareWatchBitmap(srcBmp, rot, useFrontCamera, targetSize = 220)
                    if (cropped != srcBmp) srcBmp.recycle()
                    if (sendAmazfit) {
                        lastFrameSentMs.set(now)
                        val pngOut = ByteArrayOutputStream(24576)
                        cropped.compress(Bitmap.CompressFormat.PNG, 85, pngOut)
                        CameraLocalServer.updateFramePng(pngOut.toByteArray())
                    }
                    if (sendWear) {
                        lastWearFrameSentMs.set(now)
                        val jpgOut = ByteArrayOutputStream(12288)
                        cropped.compress(Bitmap.CompressFormat.JPEG, 65, jpgOut)
                        WearOsCameraBridge.sendFrameJpeg(this, jpgOut.toByteArray())
                    }
                    cropped.recycle()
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
            // Fallback on devices that allow max 3 concurrent streams
            videoCapture = null
            provider.bindToLifecycle(this, selector, preview, imgCap, analysis)
        }

        currentZoom = 1.0f
        CameraLocalServer.zoomRatio = 1.0f
        CameraLocalServer.lensName = if (useFrontCamera) "front" else "back"
        tvZoomLabel.text = "1.0x"
    }

    private fun buildSquareWatchBitmap(src: Bitmap, rotationDeg: Int, mirrorX: Boolean, targetSize: Int): Bitmap {
        val m = Matrix()
        if (rotationDeg != 0) m.postRotate(rotationDeg.toFloat())
        if (mirrorX) m.postScale(-1f, 1f)
        val oriented = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        val side = min(oriented.width, oriented.height)
        val left = (oriented.width - side) / 2
        val top = (oriented.height - side) / 2
        val square = Bitmap.createBitmap(oriented, left, top, side, side)
        if (oriented != src) oriented.recycle()
        val scaled = Bitmap.createScaledBitmap(square, targetSize, targetSize, true)
        if (scaled != square) square.recycle()
        return scaled
    }

    private fun handleRemoteWatchCommand(action: String) {
        when (action) {
            "shutter" -> triggerPhotoWithTimer(0)
            "timer3" -> triggerPhotoWithTimer(3)
            "timer5" -> triggerPhotoWithTimer(5)
            "flip" -> toggleLens()
            "flash" -> cycleFlashMode()
            "zoom_in" -> adjustZoom(+0.5f)
            "zoom_out" -> adjustZoom(-0.5f)
            "record" -> toggleVideoRecording()
        }
    }

    private fun triggerPhotoWithTimer(delaySec: Int) {
        if (isCountingDown) return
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

    private fun captureFullResPhoto() {
        val cap = imageCapture ?: return
        CameraLocalServer.statusText = "Memotret..."
        flashShutterEffect()

        val name = "AmazfitCam_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.jpg"
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AmazfitCamera")
            }
        }
        val outputOpts = ImageCapture.OutputFileOptions.Builder(
            contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            cv
        ).build()

        cap.takePicture(
            outputOpts,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    CameraLocalServer.statusText = "Foto tersimpan!"
                    CameraLocalServer.notifyPhotoCaptured()
                    Toast.makeText(this@MainActivity, "📸 Foto HD tersimpan di Galeri!", Toast.LENGTH_SHORT).show()
                }

                override fun onError(exc: ImageCaptureException) {
                    CameraLocalServer.statusText = "Gagal memotret"
                    Toast.makeText(this@MainActivity, "Gagal mengambil foto: ${exc.message}", Toast.LENGTH_SHORT).show()
                }
            }
        )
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

    private fun cycleFlashMode() {
        flashMode = when (flashMode) {
            ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_ON
            ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_AUTO
            else -> ImageCapture.FLASH_MODE_OFF
        }
        imageCapture?.flashMode = flashMode
        val (lbl, col, code) = when (flashMode) {
            ImageCapture.FLASH_MODE_ON -> Triple("⚡ON", "#FFD60A", "on")
            ImageCapture.FLASH_MODE_AUTO -> Triple("⚡A", "#00E5FF", "auto")
            else -> Triple("⚡", "#94A3B8", "off")
        }
        btnFlash.text = lbl
        btnFlash.setTextColor(Color.parseColor(col))
        CameraLocalServer.flashName = code
        CameraLocalServer.statusText = "Flash: ${code.uppercase()}"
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
        uiHandler.removeCallbacks(statusTicker)
        activeRecording?.stop()
        CameraLocalServer.onWatchCommand = null
        CameraLocalServer.stop()
        WearOsCameraBridge.stop(this)
        analysisExecutor.shutdown()
    }
}
