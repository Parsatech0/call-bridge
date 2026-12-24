import Foundation

/// JSON-over-WebSocket client built on `URLSessionWebSocketTask`.
///
/// Threading contract: every `Event` is delivered on the main queue, in order.
final class SignalingClient {
    enum Event {
        case opened
        case message([String: Any])
        case closed(String)
    }

    var onEvent: ((Event) -> Void)?

    private let url: URL
    private let session: URLSession
    private let queue = DispatchQueue(label: "ir.callbridge.signaling")
    private var task: URLSessionWebSocketTask?
    private var pingTimer: DispatchSourceTimer?
    private var handshakeDone = false
    private var closedByUser = false
    private var finished = false

    init?(urlString: String) {
        guard
            let url = URL(string: urlString),
            let scheme = url.scheme?.lowercased(),
            scheme == "ws" || scheme == "wss"
        else {
            return nil
        }
        self.url = url
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 15
        config.waitsForConnectivity = false
        config.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        session = URLSession(configuration: config)
    }

    func connect() {
        let socket = session.webSocketTask(with: url)
        task = socket
        socket.resume()
        // URLSessionWebSocketTask has no "didOpen" callback, so a first ping tells
        // us whether the handshake succeeded before we report the link as open.
        socket.sendPing { [weak self] error in
            guard let self else { return }
            self.queue.async {
                guard !self.closedByUser, !self.finished else { return }
                if let error {
                    self.finish("اتصال به سرور برقرار نشد: \(error.localizedDescription)")
                    return
                }
                self.handshakeDone = true
                self.startPingTimer()
                self.deliver(.opened)
                self.receiveLoop()
            }
        }
    }

    func send(_ text: String) {
        queue.async { [weak self] in
            guard
                let self,
                !self.closedByUser,
                !self.finished,
                self.handshakeDone,
                let task = self.task
            else {
                return
            }
            task.send(.string(text)) { [weak self] error in
                guard let error else { return }
                self?.queue.async {
                    self?.finish("ارسال پیام ممکن نشد: \(error.localizedDescription)")
                }
            }
        }
    }

    func close() {
        closedByUser = true
        pingTimer?.cancel()
        pingTimer = nil
        queue.async { [weak self] in
            self?.task?.cancel(with: .normalClosure, reason: nil)
            self?.task = nil
        }
        session.invalidateAndCancel()
    }

    // MARK: - Private (queue)

    private func receiveLoop() {
        guard let task, !closedByUser, !finished else { return }
        task.receive { [weak self] result in
            guard let self else { return }
            self.queue.async {
                guard !self.closedByUser, !self.finished else { return }
                switch result {
                case .failure(let error):
                    self.finish("اتصال به سرور قطع شد: \(error.localizedDescription)")
                case .success(let message):
                    let text: String?
                    switch message {
                    case .string(let value):
                        text = value
                    case .data(let data):
                        text = String(data: data, encoding: .utf8)
                    @unknown default:
                        text = nil
                    }
                    if
                        let text,
                        let data = text.data(using: .utf8),
                        let object = try? JSONSerialization.jsonObject(with: data),
                        let dict = object as? [String: Any]
                    {
                        self.deliver(.message(dict))
                    }
                    self.receiveLoop()
                }
            }
        }
    }

    private func startPingTimer() {
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + 20, repeating: 20)
        timer.setEventHandler { [weak self] in
            guard
                let self,
                !self.closedByUser,
                !self.finished,
                self.handshakeDone,
                let task = self.task
            else {
                return
            }
            task.sendPing { [weak self] error in
                guard let error else { return }
                self?.queue.async {
                    self?.finish("اتصال به سرور قطع شد: \(error.localizedDescription)")
                }
            }
        }
        timer.resume()
        pingTimer = timer
    }

    private func finish(_ reason: String) {
        guard !closedByUser, !finished else { return }
        finished = true
        pingTimer?.cancel()
        pingTimer = nil
        task?.cancel(with: .goingAway, reason: nil)
        task = nil
        DispatchQueue.main.async { [weak self] in
            guard let self, !self.closedByUser else { return }
            self.onEvent?(.closed(reason))
        }
    }

    private func deliver(_ event: Event) {
        DispatchQueue.main.async { [weak self] in
            guard let self, !self.closedByUser else { return }
            self.onEvent?(event)
        }
    }
}
