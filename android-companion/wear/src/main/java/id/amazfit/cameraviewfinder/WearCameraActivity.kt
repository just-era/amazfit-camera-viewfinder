package id.amazfit.cameraviewfinder

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import id.amazfit.cameraviewfinder.wear.R
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Wear OS 3.0+ Live Camera Viewfinder Activity
 * Supports Samsung Galaxy Watch 4/5/6/7, Xiaomi Watch 2 / 2 Pro, Pixel Watch, OnePlus Watch 2, TicWatch.
 */
class WearCameraActivity : AppCompatActivity(), MessageClient.OnMessageReceivedListener, SensorEventListener {

    companion object {
        private const val PATH_FRAME = "/cam/frame"
        private const val PATH_REVIEW = "/cam/review"
        private const val PATH_STATUS = "/cam/status"
        private const val PATH_CMD = "/cam/cmd"
    }

    private lateinit var ivViewfinder: ImageView
    private lateinit var gridOverlay: View
    private lateinit var viewHorizon: View
    private lateinit var viewFocusBox: View
    private lateinit var tvReviewBadge: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvMeta: TextView
    private lateinit var tvCountdown: TextView
    private lateinit var btnTimer: TextView
    private lateinit var btnFlash: TextView
    private lateinit var btnRec: TextView
    private lateinit var btnMenu: TextView
    private lateinit var proDrawer: View
    private lateinit var btnFilter: TextView
    private lateinit var btnRatio: TextView
    private lateinit var btnInterval: TextView
    private lateinit var btnGrain: TextView
    private lateinit var btnFrame: TextView
    private lateinit var btnGrid: TextView
    private lateinit var btnShake: TextView
    private lateinit var btnDim: TextView

    @Volatile private var phoneNodeId: String? = null
    private var currentBitmap: Bitmap? = null
    private var lastCaptureSeq = 0
    private var lastCountdown = 0
    private var showingReview = false
    private var gridEnabled = false
    private var shakeEnabled = false
    private var lastShakeMs = 0L

    private var sensorManager: SensorManager? = null
    private var accelSensor: Sensor? = null
    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideReviewRunnable = Runnable {
        showingReview = false
        tvReviewBadge.visibility = View.GONE
    }
    private val hideFocusRunnable = Runnable {
        viewFocusBox.visibility = View.GONE
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_wear_camera)

        ivViewfinder = findViewById(R.id.ivWearViewfinder)
        gridOverlay = findViewById(R.id.wearGridOverlay)
        viewHorizon = findViewById(R.id.viewWearHorizon)
        viewFocusBox = findViewById(R.id.viewWearFocusBox)
        tvReviewBadge = findViewById(R.id.tvWearReviewBadge)
        tvStatus = findViewById(R.id.tvWearStatus)
        tvMeta = findViewById(R.id.tvWearMeta)
        tvCountdown = findViewById(R.id.tvWearCountdown)
        btnTimer = findViewById(R.id.btnWearTimer)
        btnFlash = findViewById(R.id.btnWearFlash)
        btnRec = findViewById(R.id.btnWearRec)
        btnMenu = findViewById(R.id.btnWearMenu)
        proDrawer = findViewById(R.id.wearProDrawer)
        btnFilter = findViewById(R.id.btnWearFilter)
        btnRatio = findViewById(R.id.btnWearRatio)
        btnInterval = findViewById(R.id.btnWearInterval)
        btnGrain = findViewById(R.id.btnWearGrain)
        btnFrame = findViewById(R.id.btnWearFrame)
        btnGrid = findViewById(R.id.btnWearGrid)
        btnShake = findViewById(R.id.btnWearShake)
        btnDim = findViewById(R.id.btnWearDim)

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        val btnShutter = findViewById<View>(R.id.btnWearShutter)
        btnShutter.setOnClickListener { sendCmdToPhone("shutter") }
        btnShutter.setOnLongClickListener {
            sendCmdToPhone("burst")
            true
        }

        btnTimer.setOnClickListener { sendCmdToPhone("timer") }
        btnFlash.setOnClickListener { sendCmdToPhone("flash") }
        val btnZoomIn = findViewById<View>(R.id.btnWearZoomIn)
        btnZoomIn.setOnClickListener { sendCmdToPhone("zoom_in") }
        btnZoomIn.setOnLongClickListener {
            sendCmdToPhone("lens_zoom")
            true
        }
        findViewById<View>(R.id.btnWearZoomOut).setOnClickListener { sendCmdToPhone("zoom_out") }
        btnRec.setOnClickListener { sendCmdToPhone("record") }
        btnMenu.setOnClickListener { toggleDrawer() }

        btnFilter.setOnClickListener { sendCmdToPhone("filter") }
        findViewById<View>(R.id.btnWearFlip).setOnClickListener { sendCmdToPhone("flip") }
        btnRatio.setOnClickListener { sendCmdToPhone("ratio") }
        findViewById<View>(R.id.btnWearEvDown).setOnClickListener { sendCmdToPhone("ev_down") }
        findViewById<View>(R.id.btnWearEvUp).setOnClickListener { sendCmdToPhone("ev_up") }
        findViewById<View>(R.id.btnWearBurst).setOnClickListener {
            toggleDrawer()
            sendCmdToPhone("burst")
        }
        btnInterval.setOnClickListener { sendCmdToPhone("interval") }
        btnGrain.setOnClickListener { sendCmdToPhone("grain") }
        btnFrame.setOnClickListener { sendCmdToPhone("watermark") }
        btnGrid.setOnClickListener { toggleGrid() }
        btnShake.setOnClickListener { toggleShake() }
        btnDim.setOnClickListener { sendCmdToPhone("dim") }

        ivViewfinder.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_UP && v.width > 0 && v.height > 0) {
                if (proDrawer.visibility == View.VISIBLE) {
                    toggleDrawer()
                } else {
                    val nx = (event.x / v.width.toFloat()).coerceIn(0f, 1f)
                    val ny = (event.y / v.height.toFloat()).coerceIn(0f, 1f)
                    showFocusBox(event.x, event.y)
                    sendCmdToPhone(String.format(Locale.US, "tap:%.3f,%.3f", nx, ny))
                }
            }
            true
        }

        discoverPhoneNode()
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_SCROLL && event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            val delta = -event.getAxisValue(MotionEvent.AXIS_SCROLL)
            if (delta > 0f) sendCmdToPhone("zoom_in") else if (delta < 0f) sendCmdToPhone("zoom_out")
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    private fun toggleDrawer() {
        val show = proDrawer.visibility != View.VISIBLE
        proDrawer.visibility = if (show) View.VISIBLE else View.GONE
        btnMenu.setTextColor(if (show) Color.parseColor("#FFD60A") else Color.WHITE)
    }

    private fun toggleGrid() {
        gridEnabled = !gridEnabled
        gridOverlay.visibility = if (gridEnabled) View.VISIBLE else View.GONE
        btnGrid.setTextColor(if (gridEnabled) Color.parseColor("#00FF88") else Color.parseColor("#94A3B8"))
    }

    private fun toggleShake() {
        vibrateShort(40L)
        shakeEnabled = !shakeEnabled
        btnShake.setTextColor(if (shakeEnabled) Color.parseColor("#00FF88") else Color.parseColor("#94A3B8"))
        if (shakeEnabled) {
            lastShakeMs = System.currentTimeMillis() - 1400L
            accelSensor?.let { sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        } else {
            sensorManager?.unregisterListener(this)
        }
    }

    private fun showFocusBox(x: Float, y: Float) {
        viewFocusBox.x = (x - viewFocusBox.width / 2f).coerceIn(0f, (ivViewfinder.width - viewFocusBox.width).toFloat().coerceAtLeast(0f))
        viewFocusBox.y = (y - viewFocusBox.height / 2f).coerceIn(0f, (ivViewfinder.height - viewFocusBox.height).toFloat().coerceAtLeast(0f))
        viewFocusBox.visibility = View.VISIBLE
        uiHandler.removeCallbacks(hideFocusRunnable)
        uiHandler.postDelayed(hideFocusRunnable, 1400L)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (!shakeEnabled || event?.sensor?.type != Sensor.TYPE_ACCELEROMETER) return
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val mag = sqrt(x * x + y * y + z * z)
        val now = System.currentTimeMillis()
        if (mag > 16.5f && now - lastShakeMs > 2000L) {
            lastShakeMs = now
            if (proDrawer.visibility == View.VISIBLE) toggleDrawer()
            sendCmdToPhone("shutter")
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onResume() {
        super.onResume()
        try {
            Wearable.getMessageClient(this).addListener(this)
        } catch (_: Exception) {
        }
        if (shakeEnabled) {
            accelSensor?.let { sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        }
        discoverPhoneNode()
    }

    override fun onPause() {
        super.onPause()
        sensorManager?.unregisterListener(this)
        try {
            Wearable.getMessageClient(this).removeListener(this)
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        uiHandler.removeCallbacksAndMessages(null)
        ivViewfinder.setImageBitmap(null)
        currentBitmap?.let { if (!it.isRecycled) it.recycle() }
        currentBitmap = null
    }

    private fun discoverPhoneNode() {
        try {
            Wearable.getNodeClient(this).connectedNodes
                .addOnSuccessListener { nodes ->
                    val node = nodes.firstOrNull()
                    phoneNodeId = node?.id
                    tvStatus.text = if (node != null) "Terhubung ke HP" else "HP belum terhubung"
                }
        } catch (_: Exception) {
        }
    }

    private fun sendCmdToPhone(action: String) {
        vibrateShort(45L)
        val node = phoneNodeId
        if (node == null) {
            discoverPhoneNode()
            return
        }
        try {
            Wearable.getMessageClient(this)
                .sendMessage(node, PATH_CMD, action.toByteArray(Charsets.UTF_8))
        } catch (_: Exception) {
        }
    }

    override fun onMessageReceived(event: MessageEvent) {
        phoneNodeId = event.sourceNodeId
        when (event.path) {
            PATH_FRAME -> {
                if (showingReview) return
                val bmp = try {
                    BitmapFactory.decodeByteArray(event.data, 0, event.data.size)
                } catch (_: Exception) {
                    null
                } ?: return
                runOnUiThread {
                    if (isFinishing || isDestroyed) {
                        bmp.recycle()
                        return@runOnUiThread
                    }
                    val old = currentBitmap
                    currentBitmap = bmp
                    ivViewfinder.setImageBitmap(bmp)
                    if (old != null && old != bmp && !old.isRecycled) {
                        old.recycle()
                    }
                }
            }
            PATH_REVIEW -> {
                val bmp = try {
                    BitmapFactory.decodeByteArray(event.data, 0, event.data.size)
                } catch (_: Exception) {
                    null
                } ?: return
                runOnUiThread {
                    if (isFinishing || isDestroyed) {
                        bmp.recycle()
                        return@runOnUiThread
                    }
                    showingReview = true
                    val old = currentBitmap
                    currentBitmap = bmp
                    ivViewfinder.setImageBitmap(bmp)
                    if (old != null && old != bmp && !old.isRecycled) {
                        old.recycle()
                    }
                    tvReviewBadge.visibility = View.VISIBLE
                    uiHandler.removeCallbacks(hideReviewRunnable)
                    uiHandler.postDelayed(hideReviewRunnable, 2400L)
                }
            }
            PATH_STATUS -> {
                val jsonStr = String(event.data, Charsets.UTF_8)
                runOnUiThread { applyStatusJson(jsonStr) }
            }
        }
    }

    private fun applyStatusJson(raw: String) {
        try {
            val d = JSONObject(raw)
            val lens = if (d.optString("lens") == "front") "Depan" else "Blk"
            val zoom = String.format(Locale.US, "%.1fx", d.optDouble("zoom", 1.0))
            val flash = d.optString("flash", "off").uppercase(Locale.US)
            val fCode = d.optString("filterCode", "NORM")
            val evVal = d.optDouble("ev", 0.0)
            val evStr = String.format(Locale.US, "%s%.1f", if (evVal > 0.05) "+" else "", evVal)
            val recording = d.optBoolean("recording", false)

            if (recording) {
                val sec = d.optInt("recSec", 0)
                tvStatus.setTextColor(Color.parseColor("#FF5252"))
                tvStatus.text = String.format(Locale.US, "● REC %02d:%02d", sec / 60, sec % 60)
                btnRec.text = "STOP"
            } else {
                tvStatus.setTextColor(Color.WHITE)
                tvStatus.text = d.optString("status", "Siap")
                btnRec.text = "REC"
            }
            tvMeta.text = "$lens•$zoom•$fCode•EV$evStr"

            val tSec = d.optInt("timerSec", 0)
            btnTimer.text = "${tSec}s"
            btnTimer.setTextColor(if (tSec > 0) Color.parseColor("#FF8A65") else Color.parseColor("#E2E8F0"))

            btnFlash.text = if (flash == "TORCH") "🔦" else "⚡"
            btnFlash.setTextColor(
                when (flash) {
                    "ON" -> Color.parseColor("#FFD60A")
                    "AUTO" -> Color.parseColor("#00E5FF")
                    "TORCH" -> Color.parseColor("#FF8A65")
                    else -> Color.parseColor("#94A3B8")
                }
            )

            val tilt = d.optInt("tilt", 0)
            viewHorizon.setBackgroundColor(
                if (abs(tilt) <= 2) Color.parseColor("#00FF88") else Color.parseColor("#FFD60A")
            )

            btnFilter.text = "🎨 $fCode"
            btnRatio.text = d.optString("ratio", "4:3")
            val iSec = d.optInt("intervalSec", 0)
            btnInterval.text = if (iSec > 0) "Int:${iSec}s" else "Int:OFF"
            btnInterval.setTextColor(if (iSec > 0) Color.parseColor("#00FF88") else Color.parseColor("#94A3B8"))
            btnGrain.setTextColor(if (d.optBoolean("grain", false)) Color.parseColor("#FFD60A") else Color.parseColor("#94A3B8"))
            btnFrame.setTextColor(if (d.optBoolean("watermark", false)) Color.parseColor("#FFD60A") else Color.parseColor("#94A3B8"))
            btnDim.setTextColor(if (d.optBoolean("dim", false)) Color.parseColor("#00E5FF") else Color.parseColor("#94A3B8"))

            val cd = d.optInt("countdown", 0)
            if (cd > 0) {
                tvCountdown.visibility = View.VISIBLE
                tvCountdown.text = cd.toString()
                if (cd != lastCountdown) {
                    lastCountdown = cd
                    vibrateShort(50L)
                }
            } else {
                lastCountdown = 0
                tvCountdown.visibility = View.GONE
            }

            val capSeq = d.optInt("captureSeq", 0)
            if (capSeq > lastCaptureSeq) {
                lastCaptureSeq = capSeq
                vibrateShort(90L)
            }
        } catch (_: Exception) {
        }
    }

    private fun vibrateShort(ms: Long) {
        try {
            val vib = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            vib.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {
        }
    }
}
