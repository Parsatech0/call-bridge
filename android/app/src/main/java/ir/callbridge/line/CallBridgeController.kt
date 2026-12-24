package ir.callbridge.line

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID
import kotlin.math.min
import kotlin.math.pow

/**
 * Application-scoped state holder for the Android "line" phone.
 *
 * Runs entirely on the main thread (network/WebRTC callbacks are posted to it),
 * so UI state updates are race-free without extra locks.
 */
class CallBridgeController(context: Context) {
    private val app = context.applicationContext
    private val prefs = Prefs(app)
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _ui = MutableStateFlow(
        UiState(
            serverUrl = prefs.serverUrl,
            phase = if (prefs.token != null && prefs.code != null) PairPhase.WAITING_FOR_PEER else PairPhase.IDLE,
            code = prefs.code,
            autoReject = prefs.autoReject,
            forwardingNumber = prefs.forwardingNumber,
        )
    )
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private var signaling: SignalingClient? = null
    private var rtc: WebRtcClient? = null
    private var iceServers: List<IceServer> = emptyList()
    private var reconnectJob: Job? = null
    private var reconnectAttempt = 0
    private var wantConnection = false
    private var currentUrl: String? = null

    init {
        if (prefs.token != null) connectInternal()
    }

    // ------------------------------------------------------------------ UI API

    fun setServerUrlInput(value: String) {
        _ui.update { it.copy(serverUrl = value) }
    }

    fun clearMessages() {
        _ui.update { it.copy(error = null, notice = null) }
    }

    /** Save the URL typed in the UI and (re)connect. A different server drops the old pairing. */
    fun connectToServer() {
        val normalized = normalizeServerUrl(_ui.value.serverUrl)
        if (normalized == null) {
            _ui.update { it.copy(error = "آدرس سرور معتبر نیست؛ نمونه: ws://192.168.1.10:8787/ws") }
            return
        }
        prefs.serverUrl = normalized
        _ui.update { it.copy(serverUrl = normalized, error = null, notice = null) }
        if (currentUrl != null && normalized != currentUrl && prefs.token != null) {
            clearPairingStorage()
            dropRtc()
            _ui.update { it.copy(phase = PairPhase.IDLE, code = null, peerName = null, peerOnline = false, call = null) }
        }
        connectInternal()
    }

    /** Forget the current room/token and request a fresh pairing code. */
    fun resetPairing() {
        clearPairingStorage()
        dropRtc()
        _ui.update {
            it.copy(
                phase = PairPhase.IDLE,
                code = null,
                peerName = null,
                peerOnline = false,
                call = null,
                error = null,
                notice = null,
            )
        }
        // The server only accepts pair.create from a socket that is not attached
        // to a room yet, so a fresh room always needs a fresh WebSocket.
        connectInternal()
    }

    /** Demo mode: pretend the SIM line is ringing, so the paired iPhone rings over the internet. */
    fun startDemoCall(caller: String) {
        val state = _ui.value
        if (state.connection != ConnectionState.CONNECTED) {
            _ui.update { it.copy(error = "اتصال به سرور برقرار نیست") }
            return
        }
        if (state.phase != PairPhase.PAIRED || !state.peerOnline) {
            _ui.update { it.copy(error = "آیفون هنوز به این اتاق وصل نشده است") }
            return
        }
        if (state.call != null) return
        val callId = "c_${UUID.randomUUID()}"
        val callerNumber = caller.trim().ifEmpty { "09120000000" }
        _ui.update {
            it.copy(
                call = ActiveCall(callId = callId, caller = callerNumber, phase = CallPhase.RINGING),
                error = null,
                notice = null,
            )
        }
        if (!send(jsonOf("type" to "call.start", "callId" to callId, "caller" to callerNumber))) {
            _ui.update { it.copy(call = null, error = "ارسال درخواست تماس ممکن نشد") }
        }
    }

    fun endCall() {
        val call = _ui.value.call ?: return
        send(jsonOf("type" to "call.end", "callId" to call.callId))
        dropRtc()
        _ui.update { it.copy(call = null, notice = "تماس پایان یافت") }
    }

    fun toggleMute() {
        val call = _ui.value.call ?: return
        val muted = !call.muted
        rtc?.setMuted(muted)
        _ui.update { it.copy(call = it.call?.copy(muted = muted)) }
    }

    fun setAutoReject(enabled: Boolean) {
        prefs.autoReject = enabled
        _ui.update { it.copy(autoReject = enabled) }
    }

    fun setForwardingNumber(value: String) {
        prefs.forwardingNumber = value
        _ui.update { it.copy(forwardingNumber = value) }
    }

    /** Called by [LineCallScreeningService] when a real cellular call rings on this phone. */
    fun onLineCallScreened(number: String, rejected: Boolean) {
        main.post {
            val suffix = if (rejected) " — رد شد تا فورواردینگ فعال شود" else ""
            _ui.update { it.copy(lastScreened = number + suffix) }
        }
    }

    // ------------------------------------------------------------- connection

    private fun connectInternal() {
        val url = normalizeServerUrl(_ui.value.serverUrl) ?: return
        wantConnection = true
        reconnectJob?.cancel()
        signaling?.close()
        currentUrl = url
        _ui.update { it.copy(connection = ConnectionState.CONNECTING) }

        var created: SignalingClient? = null
        val client = SignalingClient(url, object : SignalingClient.Listener {
            override fun onOpen() {
                main.post { if (signaling === created) handleOpen() }
            }

            override fun onMessage(msg: JSONObject) {
                main.post { if (signaling === created) handleMessage(msg) }
            }

            override fun onClosed(code: Int, reason: String) {
                main.post { if (signaling === created) handleDisconnected("اتصال به سرور قطع شد") }
            }

            override fun onFailure(t: Throwable) {
                main.post { if (signaling === created) handleDisconnected(t.message ?: "خطای شبکه") }
            }
        })
        created = client
        signaling = client
        client.connect()
    }

    private fun handleOpen() {
        reconnectAttempt = 0
        _ui.update { it.copy(connection = ConnectionState.CONNECTED, error = null) }
        val token = prefs.token
        if (token != null) {
            send(jsonOf("type" to "resume", "token" to token))
        } else {
            requestNewRoom()
        }
    }

    private fun handleDisconnected(reason: String) {
        if (!wantConnection) return
        Log.i(TAG, "disconnected: $reason")
        dropRtc()
        _ui.update {
            it.copy(
                connection = ConnectionState.CONNECTING,
                call = null,
                peerOnline = false,
            )
        }
        if (reconnectJob?.isActive == true) return
        val delayMs = min(10_000L, (1_000.0 * 2.0.pow(reconnectAttempt)).toLong())
        reconnectAttempt = (reconnectAttempt + 1).coerceAtMost(6)
        reconnectJob = scope.launch {
            delay(delayMs)
            if (wantConnection) connectInternal()
        }
    }

    private fun requestNewRoom() {
        if (!send(jsonOf("type" to "pair.create", "deviceName" to deviceName()))) {
            _ui.update { it.copy(error = "ارسال درخواست به سرور ممکن نشد") }
        }
    }

    private fun send(obj: JSONObject): Boolean = signaling?.send(obj) ?: false

    private fun clearPairingStorage() {
        prefs.token = null
        prefs.code = null
    }

    private fun deviceName(): String {
        val name = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        return name.ifEmpty { "Android" }
    }

    // --------------------------------------------------------- protocol events

    private fun handleMessage(msg: JSONObject) {
        when (msg.optString("type")) {
            "pair.created" -> onPairCreated(msg)
            "paired" -> onPaired(msg)
            "resumed" -> onResumed(msg)
            "peer.joined" -> {
                val peer = msg.optJSONObject("peer")
                _ui.update {
                    it.copy(
                        phase = PairPhase.PAIRED,
                        peerName = peer?.optString("deviceName")?.ifBlank { it.peerName } ?: it.peerName,
                        peerOnline = true,
                    )
                }
            }
            "peer.left" -> _ui.update { it.copy(peerOnline = false) }
            "call.ringing" -> {
                val callId = msg.optString("callId")
                _ui.update { state ->
                    if (state.call?.callId == callId) state else state.copy(
                        call = ActiveCall(callId, state.call?.caller ?: "", CallPhase.RINGING),
                        error = null,
                    )
                }
            }
            "call.failed" -> {
                val reason = msg.optString("reason")
                dropRtc()
                _ui.update {
                    it.copy(
                        call = null,
                        error = when (reason) {
                            "receiver_offline" -> "آیفون به سرور وصل نیست"
                            "call_in_progress" -> "یک تماس دیگر در جریان است"
                            else -> "تماس برقرار نشد ($reason)"
                        },
                    )
                }
            }
            "call.accepted" -> {
                val callId = msg.optString("callId")
                if (_ui.value.call?.callId == callId) startMedia(callId)
            }
            "call.rejected" -> {
                dropRtc()
                _ui.update { it.copy(call = null, error = "تماس توسط آیفون رد شد") }
            }
            "call.ended" -> {
                val reason = msg.optString("reason")
                dropRtc()
                _ui.update {
                    it.copy(
                        call = null,
                        notice = when (reason) {
                            "peer_disconnected" -> "ارتباط آیفون قطع شد"
                            "hangup" -> "تماس پایان یافت"
                            "canceled" -> "تماس لغو شد"
                            else -> "تماس پایان یافت"
                        },
                    )
                }
            }
            "webrtc.signal" -> handleSignal(msg)
            "error" -> handleServerError(msg)
            "pong" -> Unit
            "room.closed" -> {
                val reason = msg.optString("reason")
                clearPairingStorage()
                dropRtc()
                _ui.update {
                    it.copy(
                        phase = PairPhase.IDLE,
                        code = null,
                        peerName = null,
                        peerOnline = false,
                        call = null,
                        notice = if (reason == "room_expired") "اتاق منقضی شد؛ کد جدید ساخته می‌شود" else "اتاق بسته شد؛ کد جدید ساخته می‌شود",
                    )
                }
                // The server closes this socket right after; the reconnect handler
                // then opens a new room because the stored token was cleared.
            }
            else -> Log.d(TAG, "ignored message: ${msg.optString("type")}")
        }
    }

    private fun onPairCreated(msg: JSONObject) {
        val code = msg.optString("code")
        val token = msg.optString("token")
        prefs.token = token
        prefs.code = code
        parseAndStoreIceServers(msg)
        _ui.update {
            it.copy(
                phase = PairPhase.WAITING_FOR_PEER,
                code = code,
                peerName = null,
                peerOnline = false,
                error = null,
            )
        }
    }

    private fun onPaired(msg: JSONObject) {
        val token = msg.optString("token")
        prefs.token = token
        parseAndStoreIceServers(msg)
        val peer = msg.optJSONObject("peer")
        _ui.update {
            it.copy(
                phase = PairPhase.PAIRED,
                code = msg.optString("code").ifBlank { it.code },
                peerName = peer?.optString("deviceName")?.ifBlank { "iPhone" } ?: "iPhone",
                peerOnline = peer?.optBoolean("online", false) ?: false,
                error = null,
            )
        }
    }

    private fun onResumed(msg: JSONObject) {
        val role = msg.optString("role")
        if (role != "line") {
            clearPairingStorage()
            _ui.update { it.copy(phase = PairPhase.IDLE, code = null, peerName = null, peerOnline = false) }
            // resume() already attached this socket with the wrong role; start over.
            connectInternal()
            return
        }
        parseAndStoreIceServers(msg)
        val peer = msg.optJSONObject("peer")
        _ui.update {
            it.copy(
                phase = if (peer != null) PairPhase.PAIRED else PairPhase.WAITING_FOR_PEER,
                code = msg.optString("code").ifBlank { it.code },
                peerName = peer?.optString("deviceName")?.ifBlank { "iPhone" },
                peerOnline = peer?.optBoolean("online", false) ?: false,
                error = null,
            )
        }
        // Audio cannot survive a reconnect; politely end any call the server still tracks.
        val staleCall = msg.optJSONObject("call")
        if (staleCall != null) {
            send(jsonOf("type" to "call.end", "callId" to staleCall.optString("callId")))
        }
    }

    private fun handleServerError(msg: JSONObject) {
        val code = msg.optString("code")
        val message = msg.optString("message")
        when (code) {
            "invalid_token" -> {
                clearPairingStorage()
                dropRtc()
                _ui.update {
                    it.copy(
                        phase = PairPhase.IDLE,
                        code = null,
                        peerName = null,
                        peerOnline = false,
                        call = null,
                        error = null,
                        notice = "جفت‌سازی قبلی معتبر نبود؛ کد جدید ساخته می‌شود",
                    )
                }
                if (_ui.value.connection == ConnectionState.CONNECTED) requestNewRoom() else connectInternal()
            }
            "no_call" -> Unit // race between call end and a late click: harmless
            else -> _ui.update { it.copy(error = message.ifBlank { "خطای سرور: $code" }) }
        }
    }

    private fun parseAndStoreIceServers(msg: JSONObject) {
        val parsed = parseIceServers(msg.optJSONArray("iceServers"))
        if (parsed.isNotEmpty()) iceServers = parsed
    }

    // ------------------------------------------------------------------ media

    private fun startMedia(callId: String) {
        dropRtc()
        val client = WebRtcClient(app, iceServers, object : WebRtcClient.Listener {
            override fun onLocalDescription(type: String, sdp: String) {
                send(
                    jsonOf(
                        "type" to "webrtc.signal",
                        "callId" to callId,
                        "signal" to jsonOf("kind" to type, "sdp" to sdp),
                    )
                )
            }

            override fun onLocalCandidate(candidate: JSONObject) {
                send(jsonOf("type" to "webrtc.signal", "callId" to callId, "signal" to candidate))
            }

            override fun onConnectionState(state: String) {
                if (_ui.value.call?.callId != callId) return
                when (state) {
                    "CONNECTED", "COMPLETED" -> _ui.update { s ->
                        s.copy(
                            call = s.call?.copy(
                                phase = CallPhase.CONNECTED,
                                connectedAtMs = s.call.connectedAtMs ?: System.currentTimeMillis(),
                            )
                        )
                    }
                    "FAILED" -> {
                        send(jsonOf("type" to "call.end", "callId" to callId))
                        dropRtc()
                        _ui.update { s ->
                            if (s.call?.callId == callId) s.copy(call = null, error = "برقراری صدا ناموفق بود") else s
                        }
                    }
                    else -> Unit
                }
            }

            override fun onError(message: String) {
                Log.w(TAG, "WebRTC: $message")
            }
        })
        rtc = client
        client.startAsOfferer()
    }

    private fun handleSignal(msg: JSONObject) {
        val callId = msg.optString("callId")
        val signal = msg.optJSONObject("signal") ?: return
        if (callId != _ui.value.call?.callId) return
        when (signal.optString("kind")) {
            "answer" -> rtc?.handleRemoteAnswer(signal.optString("sdp"))
            "candidate" -> rtc?.addRemoteCandidate(signal)
            // "offer" is never sent to the line phone: the line phone is always the offerer.
        }
    }

    private fun dropRtc() {
        rtc?.close()
        rtc = null
    }

    companion object {
        private const val TAG = "CallBridge"
    }
}
