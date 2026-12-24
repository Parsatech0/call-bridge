package ir.callbridge.line

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Thin OkHttp WebSocket wrapper that speaks JSON. Callbacks arrive on OkHttp threads. */
class SignalingClient(
    private val url: String,
    private val listener: Listener,
) {
    interface Listener {
        fun onOpen()
        fun onMessage(msg: JSONObject)
        fun onClosed(code: Int, reason: String)
        fun onFailure(t: Throwable)
    }

    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null

    @Volatile
    private var closedByUser = false

    fun connect() {
        val request = Request.Builder().url(url).build()
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!closedByUser) listener.onOpen()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (closedByUser) return
                val obj = try {
                    JSONObject(text)
                } catch (_: Exception) {
                    return
                }
                listener.onMessage(obj)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!closedByUser) listener.onClosed(code, reason)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!closedByUser) listener.onFailure(t)
            }
        })
    }

    fun send(obj: JSONObject): Boolean {
        val ws = webSocket ?: return false
        return ws.send(obj.toString())
    }

    fun close() {
        closedByUser = true
        try {
            webSocket?.close(1000, "bye")
        } catch (_: Exception) {
            // ignore
        }
        webSocket = null
        client.dispatcher.executorService.shutdown()
    }
}
