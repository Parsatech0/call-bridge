package ir.callbridge.line

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

enum class ConnectionState { DISCONNECTED, CONNECTING, CONNECTED }

enum class PairPhase { IDLE, WAITING_FOR_PEER, PAIRED }

enum class CallPhase { RINGING, CONNECTED }

data class IceServer(
    val urls: List<String>,
    val username: String? = null,
    val credential: String? = null,
)

data class ActiveCall(
    val callId: String,
    val caller: String,
    val phase: CallPhase,
    val muted: Boolean = false,
    val connectedAtMs: Long? = null,
)

data class UiState(
    val serverUrl: String = "",
    val connection: ConnectionState = ConnectionState.DISCONNECTED,
    val phase: PairPhase = PairPhase.IDLE,
    val code: String? = null,
    val peerName: String? = null,
    val peerOnline: Boolean = false,
    val call: ActiveCall? = null,
    val error: String? = null,
    val notice: String? = null,
    val autoReject: Boolean = false,
    val forwardingNumber: String = "",
    val lastScreened: String? = null,
)

/** Build a JSONObject from pairs, keeping JSON nulls explicit. */
fun jsonOf(vararg pairs: Pair<String, Any?>): JSONObject {
    val obj = JSONObject()
    for ((key, value) in pairs) {
        if (value == null) obj.put(key, JSONObject.NULL) else obj.put(key, value)
    }
    return obj
}

fun parseIceServers(array: JSONArray?): List<IceServer> {
    if (array == null) return emptyList()
    val result = mutableListOf<IceServer>()
    for (i in 0 until array.length()) {
        val item = array.optJSONObject(i) ?: continue
        val urls = mutableListOf<String>()
        when (val value = item.opt("urls")) {
            is String -> if (value.isNotBlank()) urls.add(value)
            is JSONArray -> for (j in 0 until value.length()) {
                val url = value.optString(j)
                if (url.isNotBlank()) urls.add(url)
            }
        }
        if (urls.isEmpty()) continue
        val username = item.optString("username").takeIf { it.isNotBlank() }
        val credential = (item.optString("credential").takeIf { it.isNotBlank() } ?: item.optString("password").takeIf { it.isNotBlank() })
        result.add(IceServer(urls, username, credential))
    }
    return result
}

/**
 * Normalizes user input into a WebSocket URL.
 * Accepts "192.168.1.10:8787", "http://host:8787", "ws://host:8787/ws", "wss://host/ws", ...
 */
fun normalizeServerUrl(input: String): String? {
    var raw = input.trim()
    if (raw.isEmpty()) return null
    if (!raw.contains("://")) raw = "ws://$raw"
    return try {
        val uri = URI(raw)
        val scheme = uri.scheme?.lowercase() ?: return null
        val wsScheme = when (scheme) {
            "ws", "http" -> "ws"
            "wss", "https" -> "wss"
            else -> return null
        }
        val host = uri.host ?: return null
        val port = if (uri.port > 0) ":${uri.port}" else ""
        val path = if (uri.path.isNullOrEmpty() || uri.path == "/") "/ws" else uri.path
        "$wsScheme://$host$port$path"
    } catch (_: Exception) {
        null
    }
}
