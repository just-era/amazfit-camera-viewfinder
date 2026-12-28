package id.amazfit.cameraviewfinder

import android.content.Context
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * High-speed Wear OS bridge (Galaxy Watch 4/5/6/7, Xiaomi Watch 2, Pixel Watch, TicWatch, OnePlus Watch).
 * Streams 240x240 JPEG viewfinder frames, post-capture review thumbnails, and full camera status/commands.
 */
object WearOsCameraBridge {
    const val PATH_FRAME = "/cam/frame"
    const val PATH_REVIEW = "/cam/review"
    const val PATH_STATUS = "/cam/status"
    const val PATH_CMD = "/cam/cmd"

    @Volatile private var connectedNodeId: String? = null
    @Volatile private var commandCallback: ((String) -> Unit)? = null
    private val lastNodeCheckMs = AtomicLong(0L)
    private val sendingFrame = AtomicBoolean(false)
    private var messageListener: MessageClient.OnMessageReceivedListener? = null

    fun start(context: Context, onCommand: (String) -> Unit) {
        commandCallback = onCommand
        val appCtx = context.applicationContext
        val listener = MessageClient.OnMessageReceivedListener { event: MessageEvent ->
            if (event.path == PATH_CMD) {
                connectedNodeId = event.sourceNodeId
                val action = String(event.data, Charsets.UTF_8).trim()
                if (action.isNotBlank()) {
                    commandCallback?.invoke(action)
                }
            }
        }
        messageListener = listener
        try {
            Wearable.getMessageClient(appCtx).addListener(listener)
            refreshConnectedNode(appCtx)
        } catch (_: Exception) {
        }
    }

    fun stop(context: Context) {
        commandCallback = null
        val listener = messageListener
        messageListener = null
        if (listener != null) {
            try {
                Wearable.getMessageClient(context.applicationContext).removeListener(listener)
            } catch (_: Exception) {
            }
        }
    }

    fun isWearOsConnected(): Boolean = connectedNodeId != null

    private fun refreshConnectedNode(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastNodeCheckMs.get() < 5000L) return
        lastNodeCheckMs.set(now)
        try {
            Wearable.getNodeClient(context).connectedNodes
                .addOnSuccessListener { nodes ->
                    connectedNodeId = nodes.firstOrNull()?.id
                }
                .addOnFailureListener {
                    connectedNodeId = null
                }
        } catch (_: Exception) {
        }
    }

    fun sendFrameJpeg(context: Context, jpegBytes: ByteArray) {
        if (jpegBytes.isEmpty() || jpegBytes.size > 90_000) return
        val appCtx = context.applicationContext
        val node = connectedNodeId
        if (node == null) {
            refreshConnectedNode(appCtx)
            return
        }
        if (!sendingFrame.compareAndSet(false, true)) return
        try {
            Wearable.getMessageClient(appCtx)
                .sendMessage(node, PATH_FRAME, jpegBytes)
                .addOnCompleteListener { sendingFrame.set(false) }
                .addOnFailureListener { connectedNodeId = null }
        } catch (_: Exception) {
            sendingFrame.set(false)
        }
    }

    fun sendReviewJpeg(context: Context, jpegBytes: ByteArray) {
        if (jpegBytes.isEmpty() || jpegBytes.size > 90_000) return
        val node = connectedNodeId ?: return
        try {
            Wearable.getMessageClient(context.applicationContext)
                .sendMessage(node, PATH_REVIEW, jpegBytes)
        } catch (_: Exception) {
        }
    }

    fun sendStatusJson(context: Context, jsonStr: String) {
        val node = connectedNodeId ?: return
        try {
            Wearable.getMessageClient(context.applicationContext)
                .sendMessage(node, PATH_STATUS, jsonStr.toByteArray(Charsets.UTF_8))
        } catch (_: Exception) {
        }
    }
}
