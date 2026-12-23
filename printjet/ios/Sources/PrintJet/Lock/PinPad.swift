import SwiftUI
import UIKit

/// The whole screen that asks for a PIN: what for, how many digits are in, and the pad.
struct PinScreenView: View {
    var screen: PinScreen
    var onDone: (PinAnswer?) -> Void
    @ObservedObject private var locks = Locks.shared
    @ObservedObject private var desk = PinDesk.shared
    @Environment(\.verticalSizeClass) private var height
    @State private var typed = ""
    @State private var problem: String?
    @State private var isChecking = false
    /// Seconds to wait after wrong ones.
    @State private var left = 0
    /// Counts the wrong ones here: the waiting starts again with each.
    @State private var wrong = 0
    @State private var support = FaceCheck.Support.none
    /// The switch was turned on before the iPhone knew a face; it goes on once that is set up.
    @State private var wantsToSetUp = false

    private var flat: Bool { height == .compact }
    private var usesFace: Bool { screen.face && support == .ready }

    var body: some View {
        let layout = flat ? AnyLayout(HStackLayout(spacing: 40)) : AnyLayout(VStackLayout(spacing: 24))
        ScrollView {
            layout {
                VStack(spacing: 14) {
                    Image(systemName: "lock.fill").font(.system(size: 34)).foregroundStyle(Color.brand).accessibilityHidden(true)
                    Text(screen.title).font(.title2.weight(.bold)).lineLimit(3).accessibilityAddTraits(.isHeader)
                    if !screen.text.isEmpty { Text(screen.text).font(.subheadline).foregroundStyle(.secondary) }
                    dots
                    Text(message).font(.subheadline).foregroundStyle(.red).frame(minHeight: 40, alignment: .top)
                    if screen.offersFace, support != .none { faceSwitch }
                }
                .multilineTextAlignment(.center)
                .frame(maxWidth: 420)
                VStack(spacing: 20) {
                    PinPad(isOn: left == 0 && !isChecking, face: usesFace ? { Task { await askFace() } } : nil, canDelete: !typed.isEmpty, onDigit: type) { typed.removeLast() }
                    buttons
                }
            }
            .padding(.horizontal, 24)
            .padding(.vertical, flat ? 12 : 40)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        .background(Color.page.ignoresSafeArea())
        .task(id: wrong) { await wait() }
        .task(id: locks.returns) { await begin() }
        .onChange(of: locks.isActive) { _, now in if now { look() } }
        .accessibilityAction(.escape) { if screen.cancels { onDone(nil) } }
    }

    private var message: String {
        left > 0 ? "Too many wrong PINs. Try again in \(Duration.seconds(left).formatted(.units(allowed: [.minutes, .seconds], width: .wide)))." : problem ?? ""
    }

    private var dots: some View {
        HStack(spacing: 18) {
            ForEach(0..<Pins.length, id: \.self) { i in
                Circle().fill(i < typed.count ? Color.brand : Color.clear).overlay(Circle().strokeBorder(Color.brand, lineWidth: 1.5)).frame(width: 16, height: 16)
            }
        }
        .padding(.vertical, 8)
        .environment(\.layoutDirection, .leftToRight)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("PIN")
        .accessibilityValue(Self.count(typed.count))
    }

    private static func count(_ n: Int) -> String { "\(n) of \(Pins.length) digits" }

    private var faceSwitch: some View {
        VStack(alignment: .leading, spacing: 6) {
            Toggle("Open with \(FaceCheck.name) too", isOn: Binding(get: { desk.wantsFace }, set: { on in
                wantsToSetUp = on && support == .notSetUp
                desk.wantsFace = on && support == .ready
            }))
            if wantsToSetUp {
                Text("\(FaceCheck.name) isn't set up on this iPhone, or PrintJet may not use it.").font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.leading)
                Button("Open Settings") { if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) } }.font(.footnote.weight(.semibold))
            }
        }
        .padding(14)
        .background(Color(uiColor: .secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    @ViewBuilder
    private var buttons: some View {
        HStack(spacing: 24) {
            if screen.cancels { Button("Cancel") { onDone(nil) } }
            if screen.again { Button("Start again") { onDone(.again) } }
        }
        .disabled(isChecking)
        if let forgot = screen.forgot {
            Button(forgot == .all ? "Forgot it? Remove all PINs" : "Forgot it?") { onDone(.forgot) }.font(.subheadline).disabled(isChecking)
        }
    }

    // MARK: - What happens

    private func type(_ digit: Int) {
        guard typed.count < Pins.length, !isChecking, left == 0 else { return }
        problem = nil
        typed += "\(digit)"
        // How many, never which.
        UIAccessibility.post(notification: .announcement, argument: Self.count(typed.count))
        guard typed.count == Pins.length else { return }
        isChecking = true
        let pin = typed
        Task {
            let bad = await screen.check(pin)
            if let key = screen.key { locks.tried(key, right: bad == nil) }
            isChecking = false
            guard let bad else { return onDone(.pin(pin)) }
            typed = ""
            problem = bad
            wrong += 1
            UINotificationFeedbackGenerator().notificationOccurred(.error)
            try? await Task.sleep(for: .milliseconds(300))
            UIAccessibility.post(notification: .announcement, argument: message)
        }
    }

    /// Counts down until the next try.
    private func wait() async {
        guard let key = screen.key else { return }
        repeat {
            left = Int(locks.waits(key).rounded(.up))
            if left > 0 { try? await Task.sleep(for: .seconds(1)) }
        } while left > 0 && !Task.isCancelled
    }

    /// Asks for the face by itself, once each time PrintJet comes to the front with this open.
    private func begin() async {
        // A document's face isn't asked for over PrintJet's own lock.
        while !locks.isActive || !screen.isAppLock && locks.isAppLocked { do { try await Task.sleep(for: .milliseconds(100)) } catch { return } }
        look()
        if usesFace { await askFace() }
    }

    private func look() {
        guard !FaceCheck.isAsking else { return }
        support = FaceCheck.support
        if wantsToSetUp, support == .ready {
            wantsToSetUp = false
            desk.wantsFace = true
        }
    }

    private func askFace() async {
        guard !isChecking else { return }
        if await FaceCheck.ask("Open without the PIN") {
            if let key = screen.key { locks.tried(key, right: true) }
            onDone(.face)
        }
    }
}

/// Ten digits, from left to right in every language.
struct PinPad: View {
    var isOn = true
    /// The key for Face ID in the corner, if it can be used.
    var face: (() -> Void)?
    var canDelete: Bool
    var onDigit: (Int) -> Void
    var onDelete: () -> Void
    @ScaledMetric(relativeTo: .title) private var size: CGFloat = 72

    var body: some View {
        let side = min(size, 92)
        Grid(horizontalSpacing: 22, verticalSpacing: 14) {
            ForEach(0..<3, id: \.self) { row in
                GridRow { ForEach(1..<4, id: \.self) { column in digit(row * 3 + column, side) } }
            }
            GridRow {
                if let face { key(FaceCheck.symbol, FaceCheck.name, side, face) } else { Color.clear.frame(width: side, height: side) }
                digit(0, side)
                key("delete.left", "Delete the last digit", side, onDelete).disabled(!canDelete).opacity(canDelete ? 1 : 0.3)
            }
        }
        .environment(\.layoutDirection, .leftToRight)
        .disabled(!isOn)
        .opacity(isOn ? 1 : 0.4)
    }

    private func digit(_ n: Int, _ side: CGFloat) -> some View {
        Button { onDigit(n) } label: {
            Text(verbatim: "\(n)").font(.system(size: side * 0.46, weight: .regular, design: .rounded)).foregroundStyle(.primary)
                .frame(width: side, height: side)
                .background(Color(uiColor: .secondarySystemGroupedBackground), in: Circle())
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
    }

    private func key(_ symbol: String, _ label: String, _ side: CGFloat, _ action: @escaping () -> Void) -> some View {
        Button(action: action) { Image(systemName: symbol).font(.system(size: side * 0.36)).frame(width: side, height: side).contentShape(Circle()) }
            .buttonStyle(.plain)
            .foregroundStyle(Color.brand)
            .accessibilityLabel(label)
    }
}
