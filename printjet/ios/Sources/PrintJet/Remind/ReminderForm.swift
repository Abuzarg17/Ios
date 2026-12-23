import Foundation

/// The second time a reminder comes, counted from the first. It comes once more, not again and again.
enum ReminderAgain: String, CaseIterable, Identifiable {
    case never, day, week, month, other

    var id: String { rawValue }

    var title: String {
        switch self {
        case .never: "Never"
        case .day: "A day later"
        case .week: "A week later"
        case .month: "A month later"
        case .other: "At another time"
        }
    }

    /// The same time of day, also over summer time; a month after 31 January is the last of February.
    /// Nil for `never`, and for `other`, which has a time of its own.
    func after(_ at: Date, _ calendar: Calendar = .current) -> Date? {
        switch self {
        case .day: calendar.date(byAdding: .day, value: 1, to: at)
        case .week: calendar.date(byAdding: .day, value: 7, to: at)
        case .month: calendar.date(byAdding: .month, value: 1, to: at)
        case .never, .other: nil
        }
    }
}

/// What the reminder screen shows (ReminderView.swift).
struct ReminderForm: Equatable {
    static let mostText = 60

    var at: Date?
    var text = ""
    var again = ReminderAgain.never
    /// The moment chosen for `other`.
    var other: Date?

    init(at: Date? = nil, text: String = "") {
        self.at = at
        self.text = text
    }

    init(_ reminder: DocReminder?, _ calendar: Calendar = .current) {
        guard let reminder else { return }
        at = reminder.at
        text = reminder.text
        guard let second = reminder.again else { return }
        again = ReminderAgain.allCases.first { $0.after(reminder.at, calendar) == second } ?? .other
        if again == .other { other = second }
    }

    func second(_ calendar: Calendar = .current) -> Date? { again == .other ? other : at.flatMap { again.after($0, calendar) } }

    /// The earlier of the two times is the first one, whichever was chosen first. Nil without a date.
    func reminder(_ calendar: Calendar = .current) -> DocReminder? {
        guard let at else { return nil }
        let times = [at, second(calendar)].compactMap { $0 }.sorted()
        return DocReminder(at: times[0], text: text.trimmingCharacters(in: .whitespacesAndNewlines), again: times.count > 1 ? times[1] : nil)
    }

    /// Why this can't be saved, for the user; nil if it can.
    func problem(now: Date = Date(), _ calendar: Calendar = .current) -> String? {
        let second = second(calendar)
        if let at, at <= now { return "The time has already passed. Choose a later one." }
        if let second, second <= now { return "The second time has already passed. Choose a later one." }
        if at != nil, second == at { return "Both times are the same. Choose another second time." }
        return nil
    }

    /// The time for a day without one: 9:00, or the next full hour if the day is today. At 23:10 that is midnight, and so the next day.
    static func usualTime(_ day: Date, now: Date = Date(), _ calendar: Calendar = .current) -> Date {
        if calendar.isDate(day, inSameDayAs: now) { return calendar.nextDate(after: now, matching: DateComponents(minute: 0, second: 0), matchingPolicy: .nextTime) ?? now.addingTimeInterval(3600) }
        return calendar.date(bySettingHour: 9, minute: 0, second: 0, of: day) ?? day
    }

    /// [new] typed over [old]: what goes beyond the 60 letters isn't taken.
    static func typed(_ old: String, _ new: String) -> String {
        let line = new.split(omittingEmptySubsequences: false, whereSeparator: \.isNewline).joined(separator: " ")
        return line.count <= mostText ? line : old.count < mostText ? String(line.prefix(mostText)) : old
    }
}

extension DocReminder {
    /// What is still to come of it at [now]; nil if both times have passed.
    func left(_ now: Date = Date()) -> DocReminder? {
        let times = [at, again].compactMap { $0 }.filter { $0 > now }.sorted()
        return times.isEmpty ? nil : DocReminder(at: times[0], text: text, again: times.count > 1 ? times[1] : nil)
    }
}
