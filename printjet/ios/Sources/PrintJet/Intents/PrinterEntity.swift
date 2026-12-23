import AppIntents
import Foundation

/**
 The printers PrintJet has seen, for intents that run without opening the app (Check my printer)
 and for the printer picker in Shortcuts. Bonjour printers are only known while the app scans, so
 the app keeps a copy of each one it sees, with the IP addresses it resolved. A printer asleep
 right now stays in the list. Printers added by IP come from the app's own "manual" list.
 */
enum IntentPrinterStore {
    private static let key = "intentPrinters"
    private static let limit = 12

    /// Called by the app whenever its printer list changes (IntentRouting.swift).
    static func remember(_ printers: [Printer]) {
        guard !DemoMode.isOn else { return }
        let manualIDs = Set(manual().map(\.id))
        var list = printers
        for old in stored() where !list.contains(where: { $0.id == old.id }) {
            // A printer added by IP and removed since is gone for good.
            if old.isManual && !manualIDs.contains(old.id) { continue }
            list.append(old)
        }
        list = Array(list.prefix(limit))
        if let data = try? JSONEncoder().encode(list), data != UserDefaults.standard.data(forKey: key) {
            UserDefaults.standard.set(data, forKey: key)
        }
    }

    /// Every known printer: the chosen one first.
    static func all() -> [Printer] {
        var list = stored()
        for p in manual() where !list.contains(where: { $0.id == p.id }) { list.append(p) }
        if let chosen = selectedID, let i = list.firstIndex(where: { $0.id == chosen }) {
            list.insert(list.remove(at: i), at: 0)
        }
        return list
    }

    /// The printer chosen in the app (AppState keeps its ID under "printer").
    static var selectedID: String? { UserDefaults.standard.string(forKey: "printer") }

    static func printer(id: String?) -> Printer? {
        let list = all()
        guard let id else { return list.first { $0.id == selectedID } ?? (list.count == 1 ? list[0] : nil) }
        return list.first { $0.id == id }
    }

    private static func stored() -> [Printer] { decode(key) }
    private static func manual() -> [Printer] { decode("manual") }

    private static func decode(_ key: String) -> [Printer] {
        guard let data = UserDefaults.standard.data(forKey: key) else { return [] }
        return (try? JSONDecoder().decode([Printer].self, from: data)) ?? []
    }
}

/// A printer PrintJet knows, for Shortcuts and Siri ("Check my printer" on a chosen printer).
struct PrinterEntity: AppEntity, Identifiable {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Printer"
    static let defaultQuery = PrinterQuery()

    var id: String
    var name: String
    var detail: String

    init(_ printer: Printer) {
        id = printer.id
        name = printer.displayName
        detail = [printer.nickname == nil ? nil : printer.name, printer.location, printer.capabilities.nilIfEmpty].compactMap { $0 }.joined(separator: " · ")
    }

    var displayRepresentation: DisplayRepresentation {
        detail.isEmpty
            ? DisplayRepresentation(title: "\(name)", image: .init(systemName: "printer"))
            : DisplayRepresentation(title: "\(name)", subtitle: "\(detail)", image: .init(systemName: "printer"))
    }
}

struct PrinterQuery: EnumerableEntityQuery {
    func entities(for identifiers: [PrinterEntity.ID]) async throws -> [PrinterEntity] {
        let list = IntentPrinterStore.all()
        return identifiers.compactMap { id in list.first { $0.id == id }.map(PrinterEntity.init) }
    }

    func allEntities() async throws -> [PrinterEntity] {
        IntentPrinterStore.all().map(PrinterEntity.init)
    }

    func suggestedEntities() async throws -> [PrinterEntity] {
        try await allEntities()
    }
}
