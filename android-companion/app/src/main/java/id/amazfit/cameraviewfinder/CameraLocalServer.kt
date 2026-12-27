package id.amazfit.cameraviewfinder

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Lightweight local HTTP bridge (127.0.0.1:18799) for Amazfit Zepp OS 3.0+ Watch App-Side.
 * Serves live 220x220 PNG viewfinder frames and receives 2-way remote camera commands.
 */
object CameraLocalServer {
    const val PORT = 18799

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null

    @Volatile private var latestFramePng: ByteArray = ByteArray(0)
    private val frameSeq = AtomicInteger(0)
    private val captureSeq = AtomicInteger(0)
    private val lastWatchPingMs = AtomicLong(0L)

    @Volatile var lensName: String = "back"
    @Volatile var flashName: String = "off"
    @Volatile var zoomRatio: Float = 1.0f
    @Volatile var isRecording: Boolean = false
    @Volatile var recSeconds: Int = 0
    @Volatile var countdownSec: Int = 0
    @Volatile var statusText: String = "Siap"

    @Volatile var onWatchCommand: ((String) -> Unit)? = null
    @Volatile var onWatchHeartbeat: (() -> Unit)? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        thread(isDaemon = true, name = "CameraLocalServer") {
            try {
                val sock = ServerSocket(PORT, 16, InetAddress.getByName("127.0.0.1"))
                serverSocket = sock
                while (running.get()) {
                    val client = try {
                        sock.accept()
                    } catch (_: Exception) {
                        break
                    }
                    thread(isDaemon = true) { handleClient(client) }
                }
            } catch (_: Exception) {
            } finally {
                running.set(false)
            }
        }
    }

    fun stop() {
        running.set(false)
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    fun updateFramePng(pngBytes: ByteArray) {
        if (pngBytes.isEmpty()) return
        latestFramePng = pngBytes
        frameSeq.incrementAndGet()
    }

    fun notifyPhotoCaptured() {
        captureSeq.incrementAndGet()
    }

    fun isWatchRecentlyConnected(): Boolean =
        (System.currentTimeMillis() - lastWatchPingMs.get()) < 8000L

    private fun buildStatusJson(): String {
        return JSONObject().apply {
            put("ok", true)
            put("frameSeq", frameSeq.get())
            put("captureSeq", captureSeq.get())
            put("lens", lensName)
            put("flash", flashName)
            put("zoom", String.format(java.util.Locale.US, "%.1f", zoomRatio).toDouble())
            put("recording", isRecording)
            put("recSec", recSeconds)
            put("countdown", countdownSec)
            put("status", statusText)
        }.toString()
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 4000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
            val reqLine = reader.readLine() ?: return
            val parts = reqLine.split(" ")
            val path = parts.getOrNull(1) ?: "/status"

            // Drain HTTP headers
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
            }

            lastWatchPingMs.set(System.currentTimeMillis())
            onWatchHeartbeat?.invoke()

            val out = socket.getOutputStream()
            when {
                path.startsWith("/frame.png") -> {
                    val bytes = latestFramePng
                    if (bytes.isEmpty()) {
                        val resp = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        out.write(resp.toByteArray())
                    } else {
                        val header = "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: image/png\r\n" +
                            "Cache-Control: no-store\r\n" +
                            "Content-Length: ${bytes.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        out.write(header.toByteArray())
                        out.write(bytes)
                    }
                }
                path.startsWith("/cmd") -> {
                    val action = Regex("[?&]action=([a-zA-Z0-9_]+)").find(path)?.groupValues?.get(1) ?: ""
                    if (action.isNotBlank()) {
                        onWatchCommand?.invoke(action)
                    }
                    val body = buildStatusJson().toByteArray(Charsets.UTF_8)
                    val header = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Cache-Control: no-store\r\n" +
                        "Content-Length: ${body.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    out.write(header.toByteArray())
                    out.write(body)
                }
                else -> {
                    val body = buildStatusJson().toByteArray(Charsets.UTF_8)
                    val header = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Cache-Control: no-store\r\n" +
                        "Content-Length: ${body.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    out.write(header.toByteArray())
                    out.write(body)
                }
            }
            out.flush()
        } catch (_: Exception) {
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }
}
