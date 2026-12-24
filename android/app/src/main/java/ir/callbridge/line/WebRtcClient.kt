package ir.callbridge.line

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule

/**
 * Audio-only WebRTC peer for the line phone (the offerer).
 *
 * Flow: receiver accepts the call -> [startAsOfferer] -> local offer is sent to
 * the iPhone through the signaling server -> remote answer + ICE candidates
 * arrive via [handleRemoteAnswer] / [addRemoteCandidate].
 */
class WebRtcClient(
    private val context: Context,
    private val iceServers: List<IceServer>,
    private val listener: Listener,
) {
    interface Listener {
        fun onLocalDescription(type: String, sdp: String)
        fun onLocalCandidate(candidate: JSONObject)
        fun onConnectionState(state: String)
        fun onError(message: String)
    }

    private val main = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var factory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var audioTrack: AudioTrack? = null
    private val pendingRemoteCandidates = mutableListOf<IceCandidate>()
    private var remoteDescriptionSet = false
    private var closed = false

    fun startAsOfferer() {
        runOnMain {
            if (closed || pc != null) return@runOnMain
            try {
                ensurePeerConnection()
                startAudioRouting()
                val connection = pc ?: return@runOnMain
                connection.createOffer(object : SdpObserver {
                    override fun onCreateSuccess(description: SessionDescription) {
                        main.post {
                            if (closed) return@post
                            pc?.setLocalDescription(SimpleSdpObserver("setLocal(offer)"), description)
                            listener.onLocalDescription("offer", description.description)
                        }
                    }

                    override fun onCreateFailure(error: String?) = fail("createOffer", error)
                    override fun onSetSuccess() {}
                    override fun onSetFailure(error: String?) {}
                }, mediaConstraints())
            } catch (t: Throwable) {
                fail("startAsOfferer", t.message)
            }
        }
    }

    fun handleRemoteAnswer(sdp: String) {
        runOnMain {
            if (closed) return@runOnMain
            if (sdp.isBlank()) {
                fail("handleRemoteAnswer", "empty SDP answer")
                return@runOnMain
            }
            val description = SessionDescription(SessionDescription.Type.ANSWER, sdp)
            pc?.setRemoteDescription(SimpleSdpObserver("setRemote(answer)") {
                remoteDescriptionSet = true
                flushPendingCandidates()
            }, description)
        }
    }

    fun addRemoteCandidate(candidate: JSONObject) {
        runOnMain {
            if (closed) return@runOnMain
            val sdp = candidate.optString("candidate")
            if (sdp.isBlank()) return@runOnMain
            val ice = IceCandidate(candidate.optString("sdpMid"), candidate.optInt("sdpMLineIndex", 0), sdp)
            if (remoteDescriptionSet) {
                pc?.addIceCandidate(ice)
            } else {
                pendingRemoteCandidates.add(ice)
            }
        }
    }

    fun setMuted(muted: Boolean) {
        runOnMain { audioTrack?.setEnabled(!muted) }
    }

    fun close() {
        runOnMain {
            if (closed) return@runOnMain
            closed = true
            try {
                pc?.close()
            } catch (_: Throwable) {
            }
            try {
                pc?.dispose()
            } catch (_: Throwable) {
            }
            pc = null
            try {
                audioTrack?.dispose()
            } catch (_: Throwable) {
            }
            audioTrack = null
            try {
                factory?.dispose()
            } catch (_: Throwable) {
            }
            factory = null
            pendingRemoteCandidates.clear()
            remoteDescriptionSet = false
            try {
                audioManager.isSpeakerphoneOn = false
                audioManager.mode = AudioManager.MODE_NORMAL
            } catch (_: Throwable) {
            }
        }
    }

    private fun ensurePeerConnection() {
        if (pc != null) return
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                .createInitializationOptions()
        )
        val adm = JavaAudioDeviceModule.builder(context.applicationContext)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .createAudioDeviceModule()
        val f = PeerConnectionFactory.builder()
            .setAudioDeviceModule(adm)
            .createPeerConnectionFactory()
        factory = f

        val rtcIceServers = iceServers.mapNotNull { server ->
            if (server.urls.isEmpty()) return@mapNotNull null
            val builder = PeerConnection.IceServer.builder(server.urls)
            if (!server.username.isNullOrEmpty()) builder.setUsername(server.username)
            if (!server.credential.isNullOrEmpty()) builder.setPassword(server.credential)
            builder.createIceServer()
        }.ifEmpty {
            listOf(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer())
        }

        val config = PeerConnection.RTCConfiguration(rtcIceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }

        val connection = f.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(newState: PeerConnection.SignalingState) {}

            override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState) {
                main.post { if (!closed) listener.onConnectionState(newState.name) }
            }

            override fun onIceConnectionReceivingChange(receiving: Boolean) {}

            override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState) {}

            override fun onIceCandidate(candidate: IceCandidate) {
                val payload = jsonOf(
                    "kind" to "candidate",
                    "candidate" to candidate.sdp,
                    "sdpMid" to (candidate.sdpMid ?: ""),
                    "sdpMLineIndex" to candidate.sdpMLineIndex,
                )
                main.post { if (!closed) listener.onLocalCandidate(payload) }
            }

            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}

            override fun onAddStream(stream: MediaStream) {}

            override fun onRemoveStream(stream: MediaStream) {}

            override fun onDataChannel(dataChannel: DataChannel) {}

            override fun onRenegotiationNeeded() {}
        })
        if (connection == null) {
            fail("createPeerConnection", "WebRTC peer connection could not be created")
            return
        }
        pc = connection

        val source = f.createAudioSource(MediaConstraints())
        val track = f.createAudioTrack("audio0", source)
        audioTrack = track
        connection.addTrack(track, listOf("stream0"))
    }

    private fun flushPendingCandidates() {
        if (pendingRemoteCandidates.isEmpty()) return
        val queued = pendingRemoteCandidates.toList()
        pendingRemoteCandidates.clear()
        queued.forEach { candidate -> pc?.addIceCandidate(candidate) }
    }

    private fun mediaConstraints() = MediaConstraints().apply {
        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
    }

    private fun startAudioRouting() {
        try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            audioManager.isSpeakerphoneOn = true
        } catch (_: Throwable) {
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private fun fail(label: String, message: String?) {
        Log.w(TAG, "$label failed: $message")
        main.post { if (!closed) listener.onError(message ?: label) }
    }

    private inner class SimpleSdpObserver(
        private val label: String,
        private val onSet: (() -> Unit)? = null,
    ) : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) {}
        override fun onSetSuccess() {
            onSet?.invoke()
        }

        override fun onCreateFailure(error: String?) = fail(label, error)
        override fun onSetFailure(error: String?) = fail(label, error)
    }

    companion object {
        private const val TAG = "CallBridgeRtc"
    }
}
