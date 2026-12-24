import Foundation
import WebRTC

/// Audio-only WebRTC peer for the iPhone (the answerer).
///
/// The Android line phone creates the offer after the user answers; this client
/// sets the remote offer, creates + sends the answer, and exchanges ICE
/// candidates. Every callback is delivered on the main queue.
final class WebRTCClient: NSObject, RTCPeerConnectionDelegate {
    var onLocalDescription: ((String, String) -> Void)?
    var onLocalCandidate: (([String: Any]) -> Void)?
    var onConnectionState: ((RTCIceConnectionState) -> Void)?
    var onError: ((String) -> Void)?

    private let factory: RTCPeerConnectionFactory
    private let iceServerConfig: [[String: Any]]
    private var pc: RTCPeerConnection?
    private var audioTrack: RTCAudioTrack?
    private var pendingRemoteCandidates: [RTCIceCandidate] = []
    private var remoteDescriptionSet = false
    private var answerStarted = false
    private var muted = false

    init(iceServers: [[String: Any]]) {
        iceServerConfig = iceServers
        factory = RTCPeerConnectionFactory(
            encoderFactory: RTCDefaultVideoEncoderFactory(),
            decoderFactory: RTCDefaultVideoDecoderFactory()
        )
        super.init()
    }

    /// Creates the peer connection and attaches the local microphone track.
    /// Safe to call more than once; later calls are ignored.
    func prepare() {
        guard pc == nil else { return }
        let configuration = RTCConfiguration()
        configuration.sdpSemantics = .unifiedPlan
        configuration.continualGatheringPolicy = .gatherContinually
        configuration.iceServers = makeIceServers()

        let constraints = RTCMediaConstraints(mandatoryConstraints: nil, optionalConstraints: nil)
        guard let connection = factory.peerConnection(with: configuration, constraints: constraints, delegate: self) else {
            onError?("ساخت اتصال WebRTC ممکن نشد")
            return
        }
        pc = connection

        let source = factory.audioSource(with: RTCMediaConstraints(mandatoryConstraints: nil, optionalConstraints: nil))
        let track = factory.audioTrack(withTrackId: "audio0")
        track.isEnabled = !muted
        audioTrack = track
        _ = connection.add(track, streamIds: ["stream0"])
    }

    func handleRemoteOffer(sdp: String) {
        guard !sdp.isEmpty else {
            onError?("offer خالی است")
            return
        }
        if pc == nil { prepare() }
        guard let connection = pc else { return }
        guard !answerStarted else { return }
        answerStarted = true

        let offer = RTCSessionDescription(type: .offer, sdp: sdp)
        connection.setRemoteDescription(offer) { [weak self] error in
            DispatchQueue.main.async {
                guard let self else { return }
                if let error {
                    self.report("setRemoteDescription(offer)", error)
                    return
                }
                self.createAnswer(for: connection)
            }
        }
    }

    private func createAnswer(for connection: RTCPeerConnection) {
        let constraints = RTCMediaConstraints(
            mandatoryConstraints: [
                "OfferToReceiveAudio": "true",
                "OfferToReceiveVideo": "false",
            ],
            optionalConstraints: nil
        )
        connection.answer(for: constraints) { [weak self] answer, error in
            DispatchQueue.main.async {
                guard let self else { return }
                if let error {
                    self.report("answer", error)
                    return
                }
                guard let answer else {
                    self.onError?("answer ساخته نشد")
                    return
                }
                connection.setLocalDescription(answer) { [weak self] error in
                    DispatchQueue.main.async {
                        guard let self else { return }
                        if let error {
                            self.report("setLocalDescription(answer)", error)
                            return
                        }
                        self.remoteDescriptionSet = true
                        self.flushPendingCandidates()
                        self.onLocalDescription?("answer", answer.sdp)
                    }
                }
            }
        }
    }

    func addRemoteCandidate(_ payload: [String: Any]) {
        let sdp = payload["candidate"] as? String ?? ""
        guard !sdp.isEmpty else { return }
        let mid = payload["sdpMid"] as? String
        let index = (payload["sdpMLineIndex"] as? NSNumber)?.int32Value ?? 0
        let candidate = RTCIceCandidate(sdp: sdp, sdpMLineIndex: index, sdpMid: mid)
        if remoteDescriptionSet, let connection = pc {
            connection.add(candidate) { [weak self] error in
                guard let error else { return }
                DispatchQueue.main.async { self?.report("addIceCandidate", error) }
            }
        } else {
            pendingRemoteCandidates.append(candidate)
        }
    }

    func setMuted(_ isMuted: Bool) {
        muted = isMuted
        audioTrack?.isEnabled = !isMuted
    }

    func close() {
        answerStarted = false
        remoteDescriptionSet = false
        pendingRemoteCandidates.removeAll()
        audioTrack?.isEnabled = false
        audioTrack = nil
        pc?.close()
        pc = nil
    }

    // MARK: - Helpers

    private func makeIceServers() -> [RTCIceServer] {
        var servers: [RTCIceServer] = []
        for item in iceServerConfig {
            var urls: [String] = []
            if let single = item["urls"] as? String, !single.isEmpty {
                urls = [single]
            } else if let list = item["urls"] as? [String] {
                urls = list.filter { !$0.isEmpty }
            }
            guard !urls.isEmpty else { continue }
            let username = (item["username"] as? String).flatMap { $0.isEmpty ? nil : $0 }
            let credential = (item["credential"] as? String).flatMap { $0.isEmpty ? nil : $0 }
                ?? (item["password"] as? String).flatMap { $0.isEmpty ? nil : $0 }
            if let username, let credential {
                servers.append(RTCIceServer(urlStrings: urls, username: username, credential: credential))
            } else {
                servers.append(RTCIceServer(urlStrings: urls))
            }
        }
        if servers.isEmpty {
            servers.append(RTCIceServer(urlStrings: ["stun:stun.l.google.com:19302"]))
        }
        return servers
    }

    private func flushPendingCandidates() {
        guard let connection = pc else { return }
        let queued = pendingRemoteCandidates
        pendingRemoteCandidates.removeAll()
        for candidate in queued {
            connection.add(candidate) { [weak self] error in
                guard let error else { return }
                DispatchQueue.main.async { self?.report("addIceCandidate", error) }
            }
        }
    }

    private func report(_ label: String, _ error: Error) {
        onError?("\(label): \(error.localizedDescription)")
    }

    // MARK: - RTCPeerConnectionDelegate

    func peerConnection(_ peerConnection: RTCPeerConnection, didChange stateChanged: RTCSignalingState) {}

    func peerConnection(_ peerConnection: RTCPeerConnection, didAdd stream: RTCMediaStream) {}

    func peerConnection(_ peerConnection: RTCPeerConnection, didRemove stream: RTCMediaStream) {}

    func peerConnectionShouldNegotiate(_ peerConnection: RTCPeerConnection) {}

    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceConnectionState) {
        DispatchQueue.main.async { [weak self] in
            self?.onConnectionState?(newState)
        }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceGatheringState) {}

    func peerConnection(_ peerConnection: RTCPeerConnection, didGenerate candidate: RTCIceCandidate) {
        let payload: [String: Any] = [
            "kind": "candidate",
            "candidate": candidate.sdp,
            "sdpMid": candidate.sdpMid ?? "",
            "sdpMLineIndex": Int(candidate.sdpMLineIndex),
        ]
        DispatchQueue.main.async { [weak self] in
            self?.onLocalCandidate?(payload)
        }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didRemove candidates: [RTCIceCandidate]) {}

    func peerConnection(_ peerConnection: RTCPeerConnection, didOpen dataChannel: RTCDataChannel) {}
}
