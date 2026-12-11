import FamilyControls
import Foundation

// The child profiles and their rules, ported from the Android app's Profiles.kt. Names and raw
// values follow it one for one; the server's tests (ios/server/appparity) compare them with the
// Kotlin source, so a change there fails until it is ported here.

/// Who may end a profile early, switch away from it, or loosen its timer.
enum EndRule: String, Codable, CaseIterable {
    case adminOnly = "AdminOnly"
    case profilePassword = "ProfilePassword"
    case anyone = "Anyone"
    /// Nobody, the admin included, until its time is up. Without a timer, the same as adminOnly.
    case nobodyUntilTimeEnds = "NobodyUntilTimeEnds"
}

/// What happens when a timed profile runs out.
enum EndAction: String, Codable, CaseIterable {
    /// The profile's restrictions come off
    case noProfile = "NoProfile"
    /// On Android the screen locks. An app on an iPhone cannot lock the screen, so instead every
    /// app is shielded until the admin password is entered: the device goes back to its owner.
    case lockScreen = "LockScreen"
}

enum ActivationSource: String, Codable, CaseIterable {
    case manual = "Manual"
    case shortcut = "Shortcut"
    case schedule = "Schedule"
}

enum ProfileTemplate: String, Codable, CaseIterable {
    case empty = "Empty"
    case youngChild = "YoungChild"
    case teen = "Teen"
    case guest = "Guest"

    /// The template's restrictions, by the Android restriction's value. The Android young child
    /// template also hides the Play Store; on an iPhone the install restriction covers the store.
    var restrictions: [String] {
        switch self {
        case .empty: return []
        case .youngChild: return ["no_install_apps", "no_uninstall_apps", "no_install_unknown_sources",
                                  "no_factory_reset", "no_add_user", "no_debugging_features", "no_safe_boot",
                                  "no_modify_accounts", "no_config_vpn", "no_config_credentials",
                                  "no_config_tethering", "no_usb_file_transfer"]
        case .teen: return ["no_install_unknown_sources", "no_factory_reset", "no_add_user",
                            "no_debugging_features", "no_safe_boot", "no_config_vpn"]
        case .guest: return ["no_install_apps", "no_uninstall_apps", "no_install_unknown_sources",
                             "no_factory_reset", "no_add_user", "no_debugging_features", "no_safe_boot",
                             "no_modify_accounts", "no_config_wifi", "no_config_bluetooth",
                             "no_config_tethering", "no_usb_file_transfer", "no_config_credentials",
                             "no_config_vpn"]
        }
    }
}

/// A weekly window in which a profile turns itself on. Days has bit n for the n-th day of the
/// week counting Sunday as 0; start and end are minutes after midnight, and a window whose end is
/// not after its start runs past midnight.
struct ScheduleWindow: Codable, Equatable, Hashable {
    static let allDays = 0b1111111
    var days: Int = ScheduleWindow.allDays
    var start: Int
    var end: Int
}

/// A daily time limit on apps chosen with Apple's picker.
struct AppLimit: Codable, Equatable, Identifiable {
    var id = UUID()
    var selection: FamilyActivitySelection
    var minutes: Int
}

struct Profile: Codable, Equatable, Identifiable {
    var id: Int
    var name: String
    var passwordHash: String?
    var endRule: EndRule = .adminOnly
    /// The profile's restrictions by key, and whether the profile may lift each itself
    var restrictions: [String: Bool] = [:]
    /// Apps, categories and sites the profile blocks
    var apps = FamilyActivitySelection()
    var appsLiftable = false
    var schedule: [ScheduleWindow] = []
    var limits: [AppLimit] = []
}

/// The admin's restrictions, which apply whatever profile is on.
struct General: Codable, Equatable {
    /// Each restriction by key, with the profiles allowed to lift it while they are active
    var restrictions: [String: Set<Int>] = [:]
    var apps = FamilyActivitySelection()
    var appsAllowed: Set<Int> = []
}

struct Active: Codable, Equatable {
    var id: Int
    var startedAt: Date
    var deadline: Date?
    var endAction: EndAction = .noProfile
    var source: ActivationSource = .manual
    /// General restrictions this profile lifted by permission; they come back when it stops
    var lifted: Set<String> = []
    var appsLifted = false
}

/// How Screen Time was authorized: for a child in Family Sharing, whose parent's approval keeps
/// the app from being deleted, or for oneself, where Apple lets the owner remove it.
enum AuthMode: String, Codable {
    case child
    case individual
}

struct AppState: Codable, Equatable {
    var mode: AuthMode?
    var adminHash: String?
    var profiles: [Profile] = []
    var general = General()
    var active: Active?
    /// Scheduled profiles ended early, by id, with when their window closes
    var skips: [Int: Date] = [:]
    /// Every app is shielded after a profile that ends by "locking" ran out
    var lockedOut = false
    /// The schedule last handed to Device Activity, so it is not restarted for nothing
    var scheduledFingerprint = ""

    func profile(_ id: Int) -> Profile? { profiles.first { $0.id == id } }
}

/// What a person proved before asking for a change to the active profile.
enum Proof: Equatable {
    case admin
    case password(Int)
    case none
    /// The app itself, ending a profile whose time is up
    case system
}

enum Rules {
    /// Whether proof may end the active profile, switch away from it or shorten its time.
    static func canEnd(_ state: AppState, _ proof: Proof, now: Date = Date()) -> Bool {
        guard let active = state.active else { return true }
        if proof == .system { return true }
        let rule = state.profile(active.id)?.endRule ?? .adminOnly
        switch rule {
        case .anyone:
            return true
        case .profilePassword:
            return proof == .admin || proof == .password(active.id)
        case .adminOnly:
            return proof == .admin
        case .nobodyUntilTimeEnds:
            if let deadline = active.deadline, deadline > now { return false }
            return proof == .admin
        }
    }

    /// Whether proof may add time. When the profile ends by lifting its restrictions, more time
    /// keeps them on longer, which anyone may ask for; when it ends by shielding everything, more
    /// time is more time with the device, so the end rule decides.
    static func canAddTime(_ state: AppState, _ proof: Proof, now: Date = Date()) -> Bool {
        guard let active = state.active, active.deadline != nil else { return false }
        return active.endAction == .noProfile || canEnd(state, proof, now: now)
    }

    /// When the profile's window containing now ends, or nil if none does.
    static func windowEnd(_ profile: Profile, now: Date, calendar: Calendar = .current) -> Date? {
        let minute = calendar.component(.hour, from: now) * 60 + calendar.component(.minute, from: now)
        let today = calendar.component(.weekday, from: now) - 1
        let yesterday = (today + 6) % 7
        let midnight = calendar.startOfDay(for: now)
        func at(_ day: Date, _ minutes: Int) -> Date { day.addingTimeInterval(TimeInterval(minutes * 60)) }
        func hasDay(_ days: Int, _ day: Int) -> Bool { (days >> day) & 1 == 1 }
        var best: Date?
        for w in profile.schedule {
            let overnight = w.end <= w.start
            var end: Date?
            if !overnight && hasDay(w.days, today) && minute >= w.start && minute < w.end {
                end = at(midnight, w.end)
            } else if overnight && hasDay(w.days, today) && minute >= w.start {
                if let tomorrow = calendar.date(byAdding: .day, value: 1, to: midnight) { end = at(tomorrow, w.end) }
            } else if overnight && hasDay(w.days, yesterday) && minute < w.end {
                end = at(midnight, w.end)
            }
            if let e = end, best == nil || e > best! { best = e }
        }
        return best
    }
}
