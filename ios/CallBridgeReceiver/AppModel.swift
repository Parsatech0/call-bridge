import Combine
import Foundation
import UIKit
import WebRTC

enum ConnectionState {
    case disconnected
    case connecting
    case connected
}

enum PairPhase {
    case idle
    case waiting
    case paired
}

enum CallPhase {
    case ringing
    case connected
}

struct ActiveCall: Equatable {
    let callId: String
    let caller: String
    var phase: CallPhase
    var connectedAt: Date?
    var muted: Bool = false
}

/// State holder for the iPhone "receiver": pairing, call lifecycle, CallKit and WebRTC.
///
/// Every mutation happens on the main queue: SignalingClient delivers on main,
/// WebRTCClient and CallManager dispatch their callbacks to main, and CallKit's
/// delegate queue is the main queue.
final class AppModel: ObservableObject {
    @Published var serverUrl: String
    @Published var connection: ConnectionState = .disconnected
    @Published var phase: PairPhase = .idle
    @Published var code: String?
    @Published var peerName: String?
    @Published var peerOnline: Bool = false
    @Published var call: ActiveCall?
    @Published var error: String?
    @Published var notice: String?

    private let defaults = UserDefaults.standard
    private let callManager: CallManager
    private var signaling: SignalingClient?
    private var rtc: WebRTCClient?
    private var iceServers: [[String: Any]] = []
    private var currentUrl: String?
    private var wantConnection = false
    private var reconnectAttempt = 0
    private var reconnectWork: DispatchWorkItem?

    private static let defaultServerUrl = "ws://127.0.0.1:8787/ws"
    private static let tokenKey = "callbridge.token"
    private static let codeKey = "callbridge.code"
    private static let urlKey = "callbridge.server_url"

    init() {
        let savedUrl = UserDefaults.standard.string(forKey: AppModel.urlKey) ?? AppModel.defaultServerUrl
        serverUrl = savedUrl
        code = UserDefaults.standard.string(forKey: AppModel.codeKey)
        if UserDefaults.standard.string(forKey: AppModel.tokenKey) != nil {
            phase = .waiting
        }

        callManager = CallManager()

        callManager.onAnswer = { [weak self] in self?.handleCallKitAnswer() }
        callManager.onEnd = { [weak self] in self?.handleCallKitEnd() }
        callManager.onReportFailed = { [weak self] message in self?.handleReportFailed(message) }

        if token != nil {
            connect()
        }
    }

    // MARK: - Persistence

    private var token: String? {
        defaults.string(forKey: AppModel.tokenKey)
    }

    private func setToken(_ value: String?) {
        if let value {
            defaults.set(value, forKey: AppModel.tokenKey)
        } else {
            defaults.removeObject(forKey: AppModel.tokenKey)
        }
    }

    private func setPairingCode(_ value: String?) {
        if let value, !value.isEmpty {
            defaults.set(value, forKey: AppModel.codeKey)
        } else {
            defaults.removeObject(forKey: AppModel.codeKey)
        }
    }

    private func clearPairing() {
        setToken(nil)
        setPairingCode(nil)
    }

    // MARK: - UI API

    func setServerUrlInput(_ value: String) {
        serverUrl = value
    }

    func dismissMessages() {
        error = nil
        notice = nil
    }

    static func normalizeServerUrl(_ input: String) -> String? {
        var raw = input.trimmingCharacters(in: .whitespacesAndNewlines)
        if raw.isEmpty { return nil }
        if !raw.contains("://") { raw = "ws://" + raw }
        guard
            var components = URLComponents(string: raw),
            let scheme = components.scheme?.lowercased(),
            let host = components.host,
            !host.isEmpty
        else {
            return nil
        }
        switch scheme {
        case "ws", "http":
            components.scheme = "ws"
        case "wss", "https":
            components.scheme = "wss"
        default:
            return nil
        }
        if components.path.isEmpty || components.path == "/" {
            components.path = "/ws"
        }
        return components.string
    }

    /// Saves the URL currently in the text field and (re)connects.
    func connectToServer() {
        guard let normalized = AppModel.normalizeServerUrl(serverUrl) else {
            error = "آدرس سرور معتبر نیست؛ نمونه: ws://192.168.1.10:8787/ws"
            return
        }
        defaults.set(normalized, forKey: AppModel.urlKey)
        serverUrl = normalized
        error = nil
        notice = nil
        if let current = currentUrl, current != normalized, token != nil {
            // A different server knows nothing about our old pairing.
            clearPairing()
            dropRtc()
            phase = .idle
            code = nil
            peerName = nil
            peerOnline = false
        }
        connect()
    }

    /// Receiver-only: joins the room whose 6-digit code the Android line phone shows.
    func joinWithCode(_ raw: String) {
        let cleaned = raw.filter { $0.isNumber }
        guard cleaned.count == 6 else {
            error = "کد جفت‌سازی باید ۶ رقم باشد"
            return
        }
        error = nil
        notice = nil
        send(["type": "pair.join", "code": cleaned, "deviceName": deviceName()])
    }

    /// Forgets the current room/token so another pairing code can be entered.
    func resetPairing() {
        clearPairing()
        dropRtc()
        phase = .idle
        code = nil
        peerName = nil
        peerOnline = false
        error = nil
        notice = nil
        // leave the room: the only way out of an attached room is a new socket.
        connect()
    }

    /// Hangs up or declines the current call from inside the app.
    func hangUp() {
        guard let active = call else { return }
        call = nil
        dropRtc()
        if active.phase == .ringing {
            send(["type": "call.reject", "callId": active.callId, "reason": "declined"])
            notice = "تماس رد شد"
        } else {
            send(["type": "call.end", "callId": active.callId])
            notice = "تماس پایان یافت"
        }
        callManager.endCall(reason: .remoteEnded)
    }

    func toggleMute() {
        guard var active = call else { return }
        active.muted.toggle()
        rtc?.setMuted(active.muted)
        call = active
    }

    /// Called when the app returns to the foreground.
    func handleSceneActive() {
        guard wantConnection, connection != .connected else { return }
        // Retry immediately instead of waiting for the backoff timer.
        guard let pending = reconnectWork else { return }
        pending.cancel()
        reconnectWork = nil
        reconnectAttempt = 0
        connect()
    }

    // MARK: - Connection

    private func connect() {
        guard let normalized = AppModel.normalizeServerUrl(serverUrl) else { return }
        wantConnection = true
        reconnectWork?.cancel()
        reconnectWork = nil
        signaling?.close()
        signaling = nil
        currentUrl = normalized
        connection = .connecting
        error = nil

        guard let client = SignalingClient(urlString: normalized) else {
            handleDisconnected("آدرس سرور معتبر نیست")
            return
        }
        client.onEvent = { [weak self, weak client] event in
            guard let self, let client, self.signaling === client else { return }
            self.handleSignaling(event)
        }
        signaling = client
        client.connect()
    }

    private func handleSignaling(_ event: SignalingClient.Event) {
        switch event {
        case .opened:
            reconnectAttempt = 0
            connection = .connected
            error = nil
            if let token {
                send(["type": "resume", "token": token])
            } else if phase == .idle {
                // Unlike the Android line phone, the receiver never creates rooms:
                // it waits for the user to type the 6-digit code from the line phone.
                notice = "به سرور وصل شد؛ کد ۶ رقمی اپ اندروید را وارد کنید"
            }
        case .message(let msg):
            handleMessage(msg)
        case .closed(let reason):
            handleDisconnected(reason)
        }
    }

    private func handleDisconnected(_ reason: String) {
        guard wantConnection else { return }
        NSLog("CallBridge: signaling disconnected: %@", reason)
        let hadCall = call
        call = nil
        dropRtc()
        if hadCall != nil {
            callManager.endCall(reason: .remoteEnded)
        }
        connection = .connecting
        peerOnline = false
        scheduleReconnect()
    }

    private func scheduleReconnect() {
        guard wantConnection, reconnectWork == nil else { return }
        let delay = min(10.0, pow(2.0, Double(reconnectAttempt)))
        reconnectAttempt = min(reconnectAttempt + 1, 6)
        let work = DispatchWorkItem { [weak self] in
            guard let self else { return }
            self.reconnectWork = nil
            if self.wantConnection {
                self.connect()
            }
        }
        reconnectWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + delay, execute: work)
    }

    private func send(_ dict: [String: Any]) {
        guard
            JSONSerialization.isValidJSONObject(dict),
            let data = try? JSONSerialization.data(withJSONObject: dict),
            let text = String(data: data, encoding: .utf8)
        else {
            return
        }
        signaling?.send(text)
    }

    private func deviceName() -> String {
        let name = UIDevice.current.name.trimmingCharacters(in: .whitespacesAndNewlines)
        return name.isEmpty ? "iPhone" : name
    }

    // MARK: - Protocol events

    private func handleMessage(_ msg: [String: Any]) {
        switch msg["type"] as? String ?? "" {
        case "pair.created":
            let newCode = msg["code"] as? String ?? ""
            if let newToken = msg["token"] as? String { setToken(newToken) }
            setPairingCode(newCode)
            storeIceServers(msg["iceServers"])
            phase = .waiting
            code = newCode
            peerName = nil
            peerOnline = false
            error = nil
            notice = nil

        case "paired":
            if let newToken = msg["token"] as? String { setToken(newToken) }
            storeIceServers(msg["iceServers"])
            if let newCode = msg["code"] as? String, !newCode.isEmpty {
                code = newCode
                setPairingCode(newCode)
            }
            let peer = msg["peer"] as? [String: Any]
            phase = .paired
            peerName = peerDisplayName(peer) ?? "Android"
            peerOnline = peer?["online"] as? Bool ?? false
            error = nil
            notice = nil

        case "resumed":
            let role = msg["role"] as? String ?? ""
            guard role == "receiver" else {
                // The stored token belongs to another role; resume() already attached
                // this socket, so start over on a fresh connection.
                clearPairing()
                phase = .idle
                code = nil
                peerName = nil
                peerOnline = false
                connect()
                return
            }
            storeIceServers(msg["iceServers"])
            if let newCode = msg["code"] as? String, !newCode.isEmpty {
                code = newCode
                setPairingCode(newCode)
            }
            let peer = msg["peer"] as? [String: Any]
            phase = peer != nil ? .paired : .waiting
            peerName = peerDisplayName(peer)
            peerOnline = peer?["online"] as? Bool ?? false
            error = nil

        case "peer.joined":
            let peer = msg["peer"] as? [String: Any]
            phase = .paired
            if let name = peerDisplayName(peer) { peerName = name }
            peerOnline = peer?["online"] as? Bool ?? true
            notice = "گوشی خط‌دار به اتاق وصل شد"

        case "peer.left":
            peerOnline = false

        case "call.incoming":
            handleIncomingCall(msg)

        case "call.ended":
            let reason = msg["reason"] as? String ?? "hangup"
            let active = call
            call = nil
            dropRtc()
            if let active {
                callManager.endCall(reason: active.phase == .ringing ? .unanswered : .remoteEnded)
            }
            switch reason {
            case "peer_disconnected":
                notice = "ارتباط گوشی خط‌دار قطع شد"
            case "canceled":
                notice = "تماس توسط تماس‌گیرنده لغو شد"
            default:
                notice = active != nil ? "تماس پایان یافت" : nil
            }

        case "webrtc.signal":
            handleSignal(msg)

        case "room.closed":
            let reason = msg["reason"] as? String ?? ""
            let active = call
            call = nil
            dropRtc()
            if active != nil {
                callManager.endCall(reason: active?.phase == .ringing ? .unanswered : .remoteEnded)
            }
            clearPairing()
            phase = .idle
            code = nil
            peerName = nil
            peerOnline = false
            // The server closes this socket right after room.closed; the reconnect
            // handler then comes back idle (the token was cleared) so a new code can be entered.
            notice = reason == "room_expired"
                ? "اتاق منقضی شد؛ کد جدید اپ اندروید را وارد کنید"
                : "اتاق بسته شد؛ کد جدید اپ اندروید را وارد کنید"

        case "error":
            handleServerError(msg)

        case "pong":
            break

        default:
            break
        }
    }

    private func handleServerError(_ msg: [String: Any]) {
        let errorCode = msg["code"] as? String ?? ""
        let message = msg["message"] as? String ?? ""
        switch errorCode {
        case "invalid_token":
            clearPairing()
            dropRtc()
            let active = call
            call = nil
            if active != nil {
                callManager.endCall(reason: .remoteEnded)
            }
            phase = .idle
            code = nil
            peerName = nil
            peerOnline = false
            notice = "جفت‌سازی قبلی معتبر نبود؛ کد جدید اپ اندروید را وارد کنید"
            // A failed resume() never attaches the socket; stay connected and idle
            // so the user can type a fresh code from the Android app.
        case "no_call":
            break // race between a call ending and a late action: harmless
        default:
            error = message.isEmpty ? "خطای سرور: \(errorCode)" : message
        }
    }

    private func peerDisplayName(_ peer: [String: Any]?) -> String? {
        guard let name = peer?["deviceName"] as? String, !name.isEmpty else { return nil }
        return name
    }

    private func storeIceServers(_ value: Any?) {
        guard let array = value as? [[String: Any]], !array.isEmpty else { return }
        iceServers = array
    }

    // MARK: - Calls

    private func handleIncomingCall(_ msg: [String: Any]) {
        let callId = msg["callId"] as? String ?? ""
        guard !callId.isEmpty, call == nil else { return }
        let rawCaller = msg["caller"] as? String ?? ""
        let caller = rawCaller.isEmpty ? "نامشخص" : rawCaller

        call = ActiveCall(callId: callId, caller: caller, phase: .ringing)
        error = nil
        notice = nil

        let client = makeRtcClient(callId: callId)
        rtc = client
        client.prepare()
        callManager.reportIncoming(callId: callId, caller: caller)
    }

    private func makeRtcClient(callId: String) -> WebRTCClient {
        let client = WebRTCClient(iceServers: iceServers)
        client.onLocalDescription = { [weak self] kind, sdp in
            guard let self, self.call?.callId == callId else { return }
            self.send([
                "type": "webrtc.signal",
                "callId": callId,
                "signal": ["kind": kind, "sdp": sdp],
            ])
        }
        client.onLocalCandidate = { [weak self] candidate in
            guard let self, self.call?.callId == callId else { return }
            self.send(["type": "webrtc.signal", "callId": callId, "signal": candidate])
        }
        client.onConnectionState = { [weak self] state in
            guard let self, self.call?.callId == callId else { return }
            switch state {
            case .connected, .completed:
                if self.call?.phase != .connected {
                    self.call?.phase = .connected
                    self.call?.connectedAt = Date()
                }
            case .failed:
                self.error = "برقراری صدا ناموفق بود"
                self.endBecauseOfFailure(callId: callId)
            default:
                break
            }
        }
        client.onError = { message in
            NSLog("CallBridge WebRTC: %@", message)
        }
        return client
    }

    private func handleSignal(_ msg: [String: Any]) {
        guard
            let callId = msg["callId"] as? String,
            call?.callId == callId,
            let signal = msg["signal"] as? [String: Any]
        else {
            return
        }
        switch signal["kind"] as? String ?? "" {
        case "offer":
            if let sdp = signal["sdp"] as? String, !sdp.isEmpty {
                rtc?.handleRemoteOffer(sdp: sdp)
            }
        case "candidate":
            rtc?.addRemoteCandidate(signal)
        default:
            break // the iPhone is always the answerer; ignore anything else
        }
    }

    private func endBecauseOfFailure(callId: String) {
        guard call?.callId == callId else { return }
        call = nil
        dropRtc()
        send(["type": "call.end", "callId": callId])
        callManager.endCall(reason: .failed)
    }

    private func dropRtc() {
        rtc?.close()
        rtc = nil
    }

    // MARK: - CallKit callbacks (main queue)

    private func handleCallKitAnswer() {
        guard let active = call, active.phase == .ringing else { return }
        // The line phone creates the offer once the server relays call.accepted.
        send(["type": "call.accept", "callId": active.callId])
    }

    private func handleCallKitEnd() {
        guard let active = call else {
            dropRtc()
            return
        }
        call = nil
        dropRtc()
        if active.phase == .ringing {
            send(["type": "call.reject", "callId": active.callId, "reason": "declined"])
            notice = "تماس رد شد"
        } else {
            send(["type": "call.end", "callId": active.callId])
            notice = "تماس پایان یافت"
        }
    }

    private func handleReportFailed(_ message: String) {
        guard let active = call, active.phase == .ringing else { return }
        call = nil
        dropRtc()
        send(["type": "call.reject", "callId": active.callId, "reason": "declined"])
        error = "نمایش تماس ورودی ممکن نشد: \(message)"
    }
}
