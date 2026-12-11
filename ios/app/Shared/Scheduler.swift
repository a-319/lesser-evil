import DeviceActivity
import Foundation

/// Hands the time-driven parts to Device Activity, which wakes the monitor extension at the
/// right moments even when the app is not running: the active profile's timer, each profile's
/// schedule windows, and the active profile's daily limits.
enum Scheduler {
    static let center = DeviceActivityCenter()
    static let timer = DeviceActivityName("timer")
    static let limits = DeviceActivityName("limits")
    static let windowPrefix = "window."

    private static let dateParts: Set<Calendar.Component> = [.year, .month, .day, .hour, .minute, .second]

    /// Makes what Device Activity monitors match the state. Returns why Apple refused, if it did.
    @discardableResult
    static func sync(_ state: inout AppState) -> String? {
        var problem: String?
        let calendar = Calendar.current

        // The timer runs from when the profile went on, so time added near the end still makes
        // an interval Apple accepts, and warns five minutes before the end
        center.stopMonitoring([timer])
        if let active = state.active, let deadline = active.deadline, active.source != .schedule {
            let schedule = DeviceActivitySchedule(
                intervalStart: calendar.dateComponents(dateParts, from: active.startedAt),
                intervalEnd: calendar.dateComponents(dateParts, from: deadline),
                repeats: false,
                warningTime: DateComponents(minute: 5))
            do {
                try center.startMonitoring(timer, during: schedule, events: [:])
            } catch {
                problem = Texts.t("timer_error", error.localizedDescription)
            }
        }

        // Daily limits count over the whole day, and start again at midnight
        center.stopMonitoring([limits])
        if let active = state.active, let profile = state.profile(active.id) {
            var events: [DeviceActivityEvent.Name: DeviceActivityEvent] = [:]
            for limit in profile.limits where limit.minutes > 0 {
                let s = limit.selection
                // An event naming nothing counts everything, so an empty choice is skipped
                if s.applicationTokens.isEmpty && s.categoryTokens.isEmpty && s.webDomainTokens.isEmpty { continue }
                let threshold = DateComponents(minute: limit.minutes)
                let event: DeviceActivityEvent
                if #available(iOS 17.4, *) {
                    // Usage earlier today counts, as on Android
                    event = DeviceActivityEvent(applications: s.applicationTokens, categories: s.categoryTokens,
                                                webDomains: s.webDomainTokens, threshold: threshold,
                                                includesPastActivity: true)
                } else {
                    event = DeviceActivityEvent(applications: s.applicationTokens, categories: s.categoryTokens,
                                                webDomains: s.webDomainTokens, threshold: threshold)
                }
                events[DeviceActivityEvent.Name(limit.id.uuidString)] = event
            }
            if !events.isEmpty {
                let day = DeviceActivitySchedule(
                    intervalStart: DateComponents(hour: 0, minute: 0),
                    intervalEnd: DateComponents(hour: 23, minute: 59),
                    repeats: true, warningTime: nil)
                do {
                    try center.startMonitoring(limits, during: day, events: events)
                } catch {
                    problem = Texts.t("schedule_error", error.localizedDescription)
                }
            }
        }

        // Windows change only when the profiles' schedules do; restarting them for nothing could
        // fire their start again
        let fingerprint = windowsFingerprint(state.profiles)
        if fingerprint != state.scheduledFingerprint {
            center.stopMonitoring(center.activities.filter { $0.rawValue.hasPrefix(windowPrefix) })
            for profile in state.profiles {
                for (index, window) in profile.schedule.enumerated() {
                    for (day, schedule) in schedules(for: window) {
                        let name = DeviceActivityName("\(windowPrefix)\(profile.id).\(index).\(day)")
                        do {
                            try center.startMonitoring(name, during: schedule, events: [:])
                        } catch {
                            problem = Texts.t("schedule_error", error.localizedDescription)
                        }
                    }
                }
            }
            state.scheduledFingerprint = fingerprint
        }
        return problem
    }

    /// One repeating schedule per day of the window, or one for every day
    private static func schedules(for w: ScheduleWindow) -> [(String, DeviceActivitySchedule)] {
        func parts(_ minutes: Int, weekday: Int?) -> DateComponents {
            var c = DateComponents(hour: minutes / 60, minute: minutes % 60)
            c.weekday = weekday
            return c
        }
        if w.days == ScheduleWindow.allDays {
            return [("all", DeviceActivitySchedule(intervalStart: parts(w.start, weekday: nil),
                                                   intervalEnd: parts(w.end, weekday: nil),
                                                   repeats: true, warningTime: nil))]
        }
        let overnight = w.end <= w.start
        return (0..<7).filter { (w.days >> $0) & 1 == 1 }.map { day in
            // Calendar weekdays count from 1 for Sunday; an overnight window ends the next day
            let startDay = day + 1
            let endDay = overnight ? (day + 1) % 7 + 1 : startDay
            return ("\(day)", DeviceActivitySchedule(intervalStart: parts(w.start, weekday: startDay),
                                                     intervalEnd: parts(w.end, weekday: endDay),
                                                     repeats: true, warningTime: nil))
        }
    }

    private static func windowsFingerprint(_ profiles: [Profile]) -> String {
        profiles.map { p in "\(p.id):" + p.schedule.map { "\($0.days)-\($0.start)-\($0.end)" }.joined(separator: ",") }
            .joined(separator: ";")
    }

    /// The profile a window activity belongs to
    static func windowProfile(_ activity: DeviceActivityName) -> Int? {
        guard activity.rawValue.hasPrefix(windowPrefix) else { return nil }
        return Int(activity.rawValue.dropFirst(windowPrefix.count).split(separator: ".").first ?? "")
    }
}
