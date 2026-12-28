package id.amazfit.cameraviewfinder

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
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

/**
 * Wear OS 3.0+ Live Camera Viewfinder Activity
 * Supports Samsung Galaxy Watch 4/5/6/7, Xiaomi Watch 2 / 2 Pro, Pixel Watch, OnePlus Watch 2, TicWatch.
 */
class WearCameraActivity : AppCompatActivity(), MessageClient.OnMessageReceivedListener {

    companion object {
        private const val PATH_FRAME = "/cam/frame"
        private const val PATH_STATUS = "/cam/status"
        private const val PATH_CMD = "/cam/cmd"
    }

    private lateinit var ivViewfinder: ImageView
    private lateinit var tvStatus: TextView
    private lateinit var tvMeta: TextView
    private lateinit var tvCountdown: TextView
    private lateinit var btnFlash: TextView
    private lateinit var btnRec: TextView

    @Volatile private var phoneNodeId: String? = null
    private var currentBitmap: Bitmap? = null
    private var lastCaptureSeq = 0
    private var lastCountdown = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_wear_camera)

        ivViewfinder = findViewById(R.id.ivWearViewfinder)
        tvStatus = findViewById(R.id.tvWearStatus)
        tvMeta = findViewById(R.id.tvWearMeta)
        tvCountdown = findViewById(R.id.tvWearCountdown)
        btnFlash = findViewById(R.id.btnWearFlash)
        btnRec = findViewById(R.id.btnWearRec)

        findViewById<View>(R.id.btnWearShutter).setOnClickListener { sendCmdToPhone("shutter") }
        findViewById<View>(R.id.btnWearTimer).setOnClickListener { sendCmdToPhone("timer3") }
        btnFlash.setOnClickListener { sendCmdToPhone("flash") }
        findViewById<View>(R.id.btnWearZoomIn).setOnClickListener { sendCmdToPhone("zoom_in") }
        findViewById<View>(R.id.btnWearZoomOut).setOnClickListener { sendCmdToPhone("zoom_out") }
        btnRec.setOnClickListener { sendCmdToPhone("record") }
        findViewById<View>(R.id.btnWearFlip).setOnClickListener { sendCmdToPhone("flip") }

        discoverPhoneNode()
    }

    override fun onResume() {
        super.onResume()
        try {
            Wearable.getMessageClient(this).addListener(this)
        } catch (_: Exception) {
        }
        discoverPhoneNode()
    }

    override fun onPause() {
        super.onPause()
        try {
            Wearable.getMessageClient(this).removeListener(this)
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        super.onDestroy()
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
                    if (node != null) {
                        tvStatus.text = "Terhubung ke HP"
                    } else {
                        tvStatus.text = "HP belum terhubung"
                    }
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
            PATH_STATUS -> {
                val jsonStr = String(event.data, Charsets.UTF_8)
                runOnUiThread { applyStatusJson(jsonStr) }
            }
        }
    }

    private fun applyStatusJson(raw: String) {
        try {
            val d = JSONObject(raw)
            val lens = if (d.optString("lens") == "front") "Depan" else "Belakang"
            val zoom = String.format(Locale.US, "%.1fx", d.optDouble("zoom", 1.0))
            val flash = d.optString("flash", "off").uppercase(Locale.US)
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
            tvMeta.text = "$lens • $zoom • ⚡$flash"
            btnFlash.setTextColor(
                when (flash) {
                    "ON" -> Color.parseColor("#FFD60A")
                    "AUTO" -> Color.parseColor("#00E5FF")
                    else -> Color.parseColor("#94A3B8")
                }
            )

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
