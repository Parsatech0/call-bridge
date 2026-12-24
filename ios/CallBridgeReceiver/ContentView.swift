import Foundation
import SwiftUI

private let cbBg = Color(red: 0.043, green: 0.071, blue: 0.125)
private let cbCard = Color(red: 0.071, green: 0.110, blue: 0.180)
private let cbInk = Color(red: 0.910, green: 0.933, blue: 0.976)
private let cbSoft = Color(red: 0.722, green: 0.769, blue: 0.851)
private let cbPrimary = Color(red: 0.310, green: 0.820, blue: 0.773)
private let cbOnPrimary = Color(red: 0.016, green: 0.129, blue: 0.118)
private let cbGood = Color(red: 0.431, green: 0.906, blue: 0.718)
private let cbBad = Color(red: 1.0, green: 0.541, blue: 0.502)
private let cbAmber = Color(red: 0.984, green: 0.749, blue: 0.141)

struct ContentView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.scenePhase) private var scenePhase
    @State private var codeInput = ""

    var body: some View {
        ZStack {
            cbBg.ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    header
                    serverCard
                    pairingSection
                    if let active = model.call {
                        ActiveCallCard(
                            call: active,
                            onHangUp: { model.hangUp() },
                            onToggleMute: { model.toggleMute() }
                        )
                    }
                    if model.call == nil {
                        infoCard
                    }
                    messages
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 20)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .environment(\.layoutDirection, .rightToLeft)
        .preferredColorScheme(.dark)
        .onChange(of: scenePhase) { phase in
            if phase == .active {
                model.handleSceneActive()
            }
        }
    }

    // MARK: - Header

    private var header: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text("CallBridge")
                .font(.system(size: 28, weight: .bold, design: .rounded))
                .foregroundColor(cbPrimary)
            Text("گوشی گیرنده (آیفون) — بدون سیم‌کارت، فقط اینترنت")
                .font(.subheadline)
                .foregroundColor(cbSoft)
        }
    }

    // MARK: - Server

    private var connectionText: String {
        switch model.connection {
        case .connected: return "متصل"
        case .connecting: return "در حال اتصال…"
        case .disconnected: return "قطع"
        }
    }

    private var connectionColor: Color {
        switch model.connection {
        case .connected: return cbGood
        case .connecting: return cbAmber
        case .disconnected: return cbBad
        }
    }

    private var serverCard: some View {
        Card("سرور") {
            StatusRow(label: "وضعیت اتصال", value: connectionText, color: connectionColor)
            TextField(
                "",
                text: Binding(
                    get: { model.serverUrl },
                    set: { model.setServerUrlInput($0) }
                )
            )
            .textInputAutocapitalization(.never)
            .disableAutocorrection(true)
            .keyboardType(.URL)
            .foregroundColor(cbInk)
            .environment(\.layoutDirection, .leftToRight)
            .modifier(FieldBox())
            Text("شبیه‌ساز iOS: ws://127.0.0.1:8787/ws — روی آیفون واقعی: آدرس IP کامپیوترِ سرور، مثلاً ws://192.168.1.10:8787/ws")
                .font(.caption)
                .foregroundColor(cbSoft)
                .fixedSize(horizontal: false, vertical: true)
            PrimaryButton(title: "ذخیره و اتصال", enabled: model.connection != .connecting) {
                model.connectToServer()
            }
        }
    }

    // MARK: - Pairing

    @ViewBuilder
    private var pairingSection: some View {
        switch model.phase {
        case .idle:
            Card("ورود کد جفت‌سازی") {
                Text("کد ۶ رقمی‌ای که اپ اندروید (گوشی خط‌دار) نشان می‌دهد را اینجا وارد کنید تا دو گوشی به هم وصل شوند.")
                    .font(.subheadline)
                    .foregroundColor(cbSoft)
                    .fixedSize(horizontal: false, vertical: true)
                TextField("123456", text: $codeInput)
                    .keyboardType(.numberPad)
                    .textContentType(.oneTimeCode)
                    .multilineTextAlignment(.center)
                    .font(.system(size: 30, weight: .bold, design: .monospaced))
                    .tracking(8)
                    .foregroundColor(cbPrimary)
                    .environment(\.layoutDirection, .leftToRight)
                    .modifier(FieldBox())
                PrimaryButton(
                    title: model.connection == .connected ? "اتصال به گوشی خط‌دار" : "ابتدا به سرور وصل شوید",
                    enabled: model.connection == .connected && !codeInput.isEmpty
                ) {
                    model.joinWithCode(codeInput)
                }
            }

        case .waiting:
            Card("در انتظار گوشی خط‌دار") {
                Text("این آیفون به اتاق وصل است ولی گوشی اندروید هنوز آنلاین نیست. اپ اندروید را باز کنید تا دوباره وصل شود.")
                    .font(.subheadline)
                    .foregroundColor(cbSoft)
                    .fixedSize(horizontal: false, vertical: true)
                if let roomCode = model.code {
                    Text("کد اتاق: \(roomCode)")
                        .font(.subheadline.weight(.semibold))
                        .foregroundColor(cbInk)
                }
                SecondaryButton(title: "قطع جفت‌سازی و ورود کد جدید") {
                    model.resetPairing()
                }
            }

        case .paired:
            Card("جفت‌سازی فعال") {
                StatusRow(
                    label: "گوشی خط‌دار",
                    value: (model.peerName ?? "—") + (model.peerOnline ? " (آنلاین)" : " (آفلاین)"),
                    color: model.peerOnline ? cbGood : cbAmber
                )
                if let roomCode = model.code {
                    Text("کد اتاق: \(roomCode)")
                        .font(.caption)
                        .foregroundColor(cbSoft)
                }
                SecondaryButton(title: "قطع جفت‌سازی و ورود کد جدید") {
                    model.resetPairing()
                }
            }
        }
    }

    // MARK: - Info

    private var infoCard: some View {
        Card("چطور آزمایش کنم؟") {
            Text("۱. در اپ اندروید دکمه «شبیه‌سازی زنگ خط» را بزنید.")
                .font(.subheadline)
                .foregroundColor(cbSoft)
            Text("۲. این آیفون زنگ می‌خورد (صفحه تماس ورودی iOS). پاسخ دهید تا صدای دوطرفه WebRTC برقرار شود.")
                .font(.subheadline)
                .foregroundColor(cbSoft)
                .fixedSize(horizontal: false, vertical: true)
            Text("۳. حالت واقعی با SIP: تماس سیم‌کارت با فورواردینگ اپراتور به شماره SIP می‌رود و سرور SIP با هوک HTTP همان زنگ را روی این آیفون ایجاد می‌کند. جزئیات در README.")
                .font(.subheadline)
                .foregroundColor(cbSoft)
                .fixedSize(horizontal: false, vertical: true)
            Text("در حالت دمو، زنگ خوردن آیفون فقط وقتی کار می‌کند که اپ باز باشد (یا تماس در جریان باشد). زنگ در پس‌زمینه در نسخه تولیدی به PushKit/APNs نیاز دارد.")
                .font(.caption)
                .foregroundColor(cbAmber)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    // MARK: - Messages

    @ViewBuilder
    private var messages: some View {
        if let error = model.error {
            Banner(text: error, background: Color(red: 0.29, green: 0.082, blue: 0.071), foreground: Color(red: 1.0, green: 0.855, blue: 0.84)) {
                model.dismissMessages()
            }
        }
        if let notice = model.notice {
            Banner(text: notice, background: Color(red: 0.071, green: 0.227, blue: 0.216), foreground: Color(red: 0.788, green: 0.969, blue: 0.945)) {
                model.dismissMessages()
            }
        }
    }
}

// MARK: - Components

private struct Card<Content: View>: View {
    private let title: String
    private let content: () -> Content

    init(_ title: String, @ViewBuilder content: @escaping () -> Content) {
        self.title = title
        self.content = content
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title)
                .font(.headline)
                .foregroundColor(cbInk)
            content()
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 18, style: .continuous).fill(cbCard))
    }
}

private struct StatusRow: View {
    let label: String
    let value: String
    let color: Color

    var body: some View {
        HStack(spacing: 8) {
            Circle()
                .fill(color)
                .frame(width: 10, height: 10)
            Text("\(label): \(value)")
                .font(.subheadline)
                .foregroundColor(cbSoft)
        }
    }
}

private struct FieldBox: ViewModifier {
    func body(content: Content) -> some View {
        content
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(cbBg))
            .overlay(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .stroke(Color.white.opacity(0.14), lineWidth: 1)
            )
    }
}

private struct PrimaryButton: View {
    let title: String
    var enabled: Bool = true
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(title)
                .font(.headline)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 12)
                .background(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .fill(cbPrimary.opacity(enabled ? 1.0 : 0.35))
                )
                .foregroundColor(cbOnPrimary)
        }
        .disabled(!enabled)
    }
}

private struct SecondaryButton: View {
    let title: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(title)
                .font(.subheadline.weight(.semibold))
                .frame(maxWidth: .infinity)
                .padding(.vertical, 10)
                .overlay(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .stroke(cbPrimary.opacity(0.6), lineWidth: 1)
                )
                .foregroundColor(cbPrimary)
        }
    }
}

private struct Banner: View {
    let text: String
    let background: Color
    let foreground: Color
    let onDismiss: () -> Void

    var body: some View {
        HStack(alignment: .center, spacing: 8) {
            Text(text)
                .font(.subheadline)
                .foregroundColor(foreground)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
            Button("بستن", action: onDismiss)
                .font(.caption.weight(.bold))
                .foregroundColor(foreground)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(background))
    }
}

private struct ActiveCallCard: View {
    let call: ActiveCall
    let onHangUp: () -> Void
    let onToggleMute: () -> Void

    var body: some View {
        Card(call.phase == .ringing ? "در حال زنگ زدن…" : "در حال مکالمه") {
            Text("شماره تماس‌گیرنده: \(call.caller)")
                .font(.title3.weight(.semibold))
                .foregroundColor(cbInk)
                .environment(\.layoutDirection, .leftToRight)
                .frame(maxWidth: .infinity, alignment: .trailing)
            if call.phase == .connected, let startedAt = call.connectedAt {
                TimelineView(.periodic(from: startedAt, by: 1.0)) { context in
                    let elapsed = max(0, Int(context.date.timeIntervalSince(startedAt)))
                    Text(String(format: "%02d:%02d", elapsed / 60, elapsed % 60))
                        .font(.system(size: 26, weight: .bold, design: .monospaced))
                        .foregroundColor(cbGood)
                        .environment(\.layoutDirection, .leftToRight)
                        .frame(maxWidth: .infinity, alignment: .trailing)
                }
            } else {
                Text("پاسخ دادن از صفحه تماس ورودی iOS (CallKit) انجام می‌شود.")
                    .font(.caption)
                    .foregroundColor(cbSoft)
                    .fixedSize(horizontal: false, vertical: true)
            }
            HStack(spacing: 10) {
                Button(action: onHangUp) {
                    Text(call.phase == .ringing ? "رد تماس" : "قطع تماس")
                        .font(.subheadline.weight(.bold))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                        .background(
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .fill(Color(red: 0.702, green: 0.149, blue: 0.118))
                        )
                        .foregroundColor(.white)
                }
                if call.phase == .connected {
                    Button(action: onToggleMute) {
                        Text(call.muted ? "لغو بی‌صدا" : "بی‌صدا")
                            .font(.subheadline.weight(.semibold))
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 10)
                            .overlay(
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .stroke(cbPrimary.opacity(0.6), lineWidth: 1)
                            )
                            .foregroundColor(cbPrimary)
                    }
                }
            }
        }
    }
}
