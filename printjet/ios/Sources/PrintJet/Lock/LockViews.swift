import SwiftUI

/// Lock or Unlock, in the menu of a document or folder.
struct LockButton: View {
    var doc: Doc

    var body: some View {
        if doc.lock == nil {
            Button { Locks.shared.setPin(doc) } label: { Label("Set PIN", systemImage: "lock") }
        } else {
            Button { Locks.shared.removePin(doc) } label: { Label("Remove PIN", systemImage: "lock.open") }
        }
    }
}

/// The Safe at the end of My files, unless it is hidden.
struct SafeRow: View {
    @EnvironmentObject private var nav: Navigator
    @ObservedObject private var locks = Locks.shared

    var body: some View {
        if locks.state.safeVisible {
            Button { locks.openSafe { nav.open(.folder($0)) } } label: {
                HStack(spacing: 14) {
                    IconBadge(symbol: "lock.shield", size: 36)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Safe")
                        // Not how many are in it.
                        Text("A folder with a PIN of its own").font(.footnote).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 0)
                    Image(systemName: "chevron.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .contextMenu { Button { locks.flipSafe() } label: { Label("Hide the Safe", systemImage: "eye.slash") } }
        }
    }
}

/// PINs in Settings.
struct LockSettings: View {
    @ObservedObject private var locks = Locks.shared
    @ObservedObject private var library = Library.shared
    /// A switch goes only once its PIN was given: until then a new one stands in its place, as it was.
    @State private var taps = 0

    private var hasSafe: Bool { locks.state.safe != nil }

    var body: some View {
        let any = hasSafe || library.tree.docs.contains { $0.lock != nil }
        Section {
            Toggle(isOn: Binding(get: { locks.state.app != nil }, set: { _ in
                taps += 1
                locks.flipAppPin()
            })) { title("App PIN", "Asked for when PrintJet starts") }.id("app \(taps)")
            Toggle(isOn: Binding(get: { locks.state.safeVisible }, set: { _ in
                taps += 1
                locks.flipSafe()
            })) { title("Show the Safe", "A folder with a PIN of its own, in My files") }.id("safe \(taps)")
            Button { locks.falsePin() } label: { title("False PIN", hasSafe ? "Opens another Safe to show" : "Make the Safe first") }.disabled(!hasSafe)
            Button { locks.changeSafePin() } label: { title("Change the Safe's PIN", hasSafe ? nil : "It has none yet") }.disabled(!hasSafe)
            Button(role: .destructive) { Task { await locks.removeAll() } } label: { title("Remove all PINs", any ? "For when you forgot one" : "Nothing has one") }.disabled(!any)
        } header: {
            Text("PINs")
        } footer: {
            Text("A PIN keeps people out of PrintJet's screens. It doesn't encrypt the files. What is in the Safe isn't in the iPhone's backup.")
        }
    }

    private func title(_ name: String, _ detail: String?) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(name)
            if let detail { Text(detail).font(.footnote).foregroundStyle(.secondary) }
        }
    }
}
