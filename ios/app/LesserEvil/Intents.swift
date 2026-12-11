import AppIntents
import Foundation

/// A profile, as the Shortcuts app offers it
struct ProfileEntity: AppEntity {
    static var typeDisplayRepresentation: TypeDisplayRepresentation = "Profile"
    static var defaultQuery = ProfileQuery()

    let id: Int
    let name: String

    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(name)") }
}

struct ProfileQuery: EntityQuery {
    func entities(for identifiers: [Int]) async throws -> [ProfileEntity] {
        Storage.load().profiles.filter { identifiers.contains($0.id) }.map { ProfileEntity(id: $0.id, name: $0.name) }
    }

    func suggestedEntities() async throws -> [ProfileEntity] {
        Storage.load().profiles.map { ProfileEntity(id: $0.id, name: $0.name) }
    }
}

/// The iPhone form of the Android app's profile shortcut: turns a profile on, for a set time or
/// until it is ended. Turning a profile on only adds restrictions, so it needs no password;
/// switching away from another profile is ending that one, which its own rule decides.
struct ActivateProfileIntent: AppIntent {
    static var title: LocalizedStringResource = "Turn on a profile"
    static var openAppWhenRun = false

    @Parameter(title: "Profile")
    var profile: ProfileEntity

    @Parameter(title: "Minutes (0: until ended)", default: 0)
    var minutes: Int

    @Parameter(title: "Block everything when the time is up", default: false)
    var lock: Bool

    func perform() async throws -> some IntentResult & ProvidesDialog {
        let outcome = Engine.change { state in
            Engine.activate(&state, id: profile.id, minutes: minutes > 0 ? minutes : nil,
                            action: lock ? .lockScreen : .noProfile, source: .shortcut, proof: .none)
        }
        let message: String
        switch outcome {
        case .done:
            message = minutes > 0 ? Texts.t("profile_turned_on_for", profile.name, minutes)
                                  : Texts.t("profile_turned_on", profile.name)
        case .notAllowed:
            message = Texts.t("profile_switch_not_allowed")
        case .noSuchProfile:
            message = Texts.t("failed")
        }
        return .result(dialog: "\(message)")
    }
}

struct LesserEvilShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: ActivateProfileIntent(), phrases: ["Turn on a profile in \(.applicationName)"])
    }
}
