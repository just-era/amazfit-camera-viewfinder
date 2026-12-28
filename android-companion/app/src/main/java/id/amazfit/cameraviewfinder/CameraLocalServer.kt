package id.amazfit.cameraviewfinder

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Lightweight local HTTP bridge (127.0.0.1:18799) for Amazfit Zepp OS 3.0+ Watch App-Side.
 * Serves live 220x220 PNG viewfinder frames, post-capture review thumbnails, and 2-way remote commands.
 */
object CameraLocalServer {
    const val PORT = 18799

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var clientPool: ExecutorService? = null

    @Volatile private var latestFramePng: ByteArray = ByteArray(0)
    @Volatile private var latestReviewPng: ByteArray = ByteArray(0)
    private val frameSeq = AtomicInteger(0)
    private val reviewSeq = AtomicInteger(0)
    private val captureSeq = AtomicInteger(0)
    private val lastWatchPingMs = AtomicLong(0L)

    @Volatile var lensName: String = "back"
    @Volatile var flashName: String = "off"
    @Volatile var zoomRatio: Float = 1.0f
    @Volatile var minZoom: Float = 1.0f
    @Volatile var maxZoom: Float = 4.0f
    @Volatile var isRecording: Boolean = false
    @Volatile var recSeconds: Int = 0
    @Volatile var countdownSec: Int = 0
    @Volatile var timerSec: Int = 0
    @Volatile var filterCode: String = "NORM"
    @Volatile var filterName: String = "Normal"
    @Volatile var evValue: Float = 0.0f
    @Volatile var aspectRatio: String = "4:3"
    @Volatile var grainEnabled: Boolean = false
    @Volatile var watermarkEnabled: Boolean = false
    @Volatile var mirrorFront: Boolean = true
    @Volatile var intervalSec: Int = 0
    @Volatile var intervalCount: Int = 0
    @Volatile var dimScreen: Boolean = false
    @Volatile var tiltDeg: Int = 0
    @Volatile var statusText: String = "Siap"

    @Volatile var onWatchCommand: ((String) -> Unit)? = null
    @Volatile var onWatchHeartbeat: (() -> Unit)? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        clientPool = Executors.newFixedThreadPool(6)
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
                    clientPool?.execute { handleClient(client) }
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
        clientPool?.shutdownNow()
        clientPool = null
    }

    fun updateFramePng(pngBytes: ByteArray) {
        if (pngBytes.isEmpty()) return
        latestFramePng = pngBytes
        frameSeq.incrementAndGet()
    }

    fun updateReviewPng(pngBytes: ByteArray) {
        if (pngBytes.isEmpty()) return
        latestReviewPng = pngBytes
        reviewSeq.incrementAndGet()
    }

    fun notifyPhotoCaptured() {
        captureSeq.incrementAndGet()
    }

    fun isWatchRecentlyConnected(): Boolean =
        (System.currentTimeMillis() - lastWatchPingMs.get()) < 8000L

    fun buildStatusJson(): String {
        return JSONObject().apply {
            put("ok", true)
            put("frameSeq", frameSeq.get())
            put("reviewSeq", reviewSeq.get())
            put("captureSeq", captureSeq.get())
            put("lens", lensName)
            put("flash", flashName)
            put("zoom", String.format(Locale.US, "%.1f", zoomRatio).toDouble())
            put("minZoom", String.format(Locale.US, "%.1f", minZoom).toDouble())
            put("maxZoom", String.format(Locale.US, "%.1f", maxZoom).toDouble())
            put("recording", isRecording)
            put("recSec", recSeconds)
            put("countdown", countdownSec)
            put("timerSec", timerSec)
            put("filterCode", filterCode)
            put("filterName", filterName)
            put("ev", String.format(Locale.US, "%.1f", evValue).toDouble())
            put("ratio", aspectRatio)
            put("grain", grainEnabled)
            put("watermark", watermarkEnabled)
            put("mirror", mirrorFront)
            put("intervalSec", intervalSec)
            put("intervalCount", intervalCount)
            put("dim", dimScreen)
            put("tilt", tiltDeg)
            put("status", statusText)
        }.toString()
    }

    private fun parseQueryParams(path: String): Map<String, String> {
        val qIdx = path.indexOf('?')
        if (qIdx < 0 || qIdx + 1 >= path.length) return emptyMap()
        val query = path.substring(qIdx + 1)
        val map = HashMap<String, String>()
        for (pair in query.split('&')) {
            val eqIdx = pair.indexOf('=')
            if (eqIdx > 0) {
                val key = URLDecoder.decode(pair.substring(0, eqIdx), "UTF-8")
                val value = URLDecoder.decode(pair.substring(eqIdx + 1), "UTF-8")
                map[key] = value
            }
        }
        return map
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 4000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
            val reqLine = reader.readLine() ?: return
            val parts = reqLine.split(" ")
            val path = parts.getOrNull(1) ?: "/status"

            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
            }

            lastWatchPingMs.set(System.currentTimeMillis())
            onWatchHeartbeat?.invoke()

            val out = socket.getOutputStream()
            when {
                path.startsWith("/frame.png") -> {
                    writePngResponse(out, latestFramePng)
                }
                path.startsWith("/review.png") -> {
                    writePngResponse(out, latestReviewPng)
                }
                path.startsWith("/cmd") -> {
                    val params = parseQueryParams(path)
                    val action = params["action"]?.trim().orEmpty()
                    if (action == "tap") {
                        val x = params["x"] ?: "0.5"
                        val y = params["y"] ?: "0.5"
                        onWatchCommand?.invoke("tap:$x,$y")
                    } else if (action.isNotBlank()) {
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

    private fun writePngResponse(out: java.io.OutputStream, bytes: ByteArray) {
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
}
