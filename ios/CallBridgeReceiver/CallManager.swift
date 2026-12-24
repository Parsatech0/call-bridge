import AVFoundation
import CallKit
import Foundation
import WebRTC

/// Wraps `CXProvider` so an incoming CallBridge call shows the native iOS
/// incoming-call screen (with Decline / Accept) and wires CallKit's audio
/// session activation into WebRTC's manual audio mode.
///
/// All callbacks are delivered on the main queue.
final class CallManager: NSObject, CXProviderDelegate {
    var onAnswer: (() -> Void)?
    /// The user ended (or declined) the call from CallKit, or CallKit reset.
    var onEnd: (() -> Void)?
    /// CallKit refused to show the incoming-call UI (e.g. another call is active).
    var onReportFailed: ((String) -> Void)?

    private let provider: CXProvider
    private var activeCallUUID: UUID?

    override init() {
        let configuration = CXProviderConfiguration(localizedName: "CallBridge")
        configuration.supportsVideo = false
        configuration.maximumCallGroups = 1
        configuration.maximumCallsPerCallGroup = 1
        configuration.supportedHandleTypes = [.generic, .phoneNumber]
        configuration.includesCallsInRecents = false
        provider = CXProvider(configuration: configuration)
        super.init()
        // Delegate queue `nil` means the main queue.
        provider.setDelegate(self, queue: nil)

        let audio = RTCAudioSession.sharedInstance()
        audio.useManualAudio = true
        audio.isAudioEnabled = false
    }

    /// Shows the native incoming-call UI. Returns `nil` if a call is already shown.
    @discardableResult
    func reportIncoming(callId: String, caller: String) -> UUID? {
        if activeCallUUID != nil { return nil }
        let uuid = UUID()
        activeCallUUID = uuid

        let name = caller.isEmpty ? "نامشخص" : caller
        let update = CXCallUpdate()
        update.remoteHandle = CXHandle(type: .generic, value: name)
        update.localizedCallerName = name
        update.hasVideo = false
        update.supportsHolding = false
        update.supportsGrouping = false
        update.supportsUngrouping = false
        update.supportsDTMF = false

        provider.reportNewIncomingCall(with: uuid, update: update) { [weak self] error in
            guard let error else { return }
            DispatchQueue.main.async {
                guard let self, self.activeCallUUID == uuid else { return }
                self.activeCallUUID = nil
                self.onReportFailed?(error.localizedDescription)
            }
        }
        return uuid
    }

    /// Removes the call from CallKit (used when the server ends the call or the app hangs up).
    func endCall(reason: CXCallEndedReason) {
        guard let uuid = activeCallUUID else { return }
        activeCallUUID = nil
        provider.reportCall(with: uuid, endedAt: Date(), reason: reason)
    }

    // MARK: - CXProviderDelegate

    func providerDidReset(_ provider: CXProvider) {
        let hadCall = activeCallUUID != nil
        activeCallUUID = nil
        if hadCall { onEnd?() }
    }

    func provider(_ provider: CXProvider, perform action: CXAnswerCallAction) {
        action.fulfill()
        onAnswer?()
    }

    func provider(_ provider: CXProvider, perform action: CXEndCallAction) {
        action.fulfill()
        if activeCallUUID == action.callUUID {
            activeCallUUID = nil
            onEnd?()
        }
    }

    func provider(_ provider: CXProvider, perform action: CXSetMutedCallAction) {
        action.fulfill()
    }

    func provider(_ provider: CXProvider, didActivate audioSession: AVAudioSession) {
        let audio = RTCAudioSession.sharedInstance()
        audio.audioSessionDidActivate(audioSession)
        audio.isAudioEnabled = true
    }

    func provider(_ provider: CXProvider, didDeactivate audioSession: AVAudioSession) {
        let audio = RTCAudioSession.sharedInstance()
        audio.isAudioEnabled = false
        audio.audioSessionDidDeactivate(audioSession)
    }
}
