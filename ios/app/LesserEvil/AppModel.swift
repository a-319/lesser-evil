import FamilyControls
import Foundation
import SwiftUI
import UserNotifications

/// Who is using the app: nobody yet, the admin, or someone in a profile - the same sessions as
/// the Android app's lock screen.
enum Session: Equatable {
    case locked
    case admin
    /// verified: the profile's password was entered, which some end rules ask for
    case profile(Int, verified: Bool)
}

@MainActor
final class AppModel: ObservableObject {
    @Published private(set) var state = Storage.load()
    @Published var session: Session = .locked
    /// A message to show once, such as why a change was refused
    @Published var message: String?

    var proof: Proof {
        switch session {
        case .admin: return .admin
        case .profile(let id, let verified): return verified ? .password(id) : .none
        case .locked: return .none
        }
    }

    var isAdmin: Bool { session == .admin }

    var sessionProfile: Int? {
        if case .profile(let id, _) = session { return id }
        return nil
    }

    var needsSetup: Bool { state.mode == nil || state.adminHash == nil }

    /// Brings everything up to date when the app comes to the front: a timer that ran out while
    /// the extension was not woken, a schedule window that opened.
    func refresh() {
        var s = Storage.load()
        Engine.catchUp(&s)
        Engine.commit(&s)
        state = s
        // A profile session whose profile stopped has nothing left to act as
        if let id = sessionProfile, state.active?.id != id { session = .locked }
        if let problem = Engine.lastProblem { message = problem }
    }

    /// Runs an operation and says why if it was refused.
    @discardableResult
    func run(_ body: (inout AppState) -> Engine.Outcome) -> Bool {
        let outcome = Engine.change(body)
        state = Storage.load()
        if let problem = Engine.lastProblem { message = problem }
        switch outcome {
        case .done:
            if let id = sessionProfile, state.active?.id != id { session = .locked }
            return true
        case .noSuchProfile:
            message = Texts.t("failed")
        case .notAllowed(let rule):
            switch rule {
            case .adminOnly, .anyone: message = Texts.t("profile_end_needs_admin")
            case .profilePassword: message = Texts.t("profile_end_needs_password")
            case .nobodyUntilTimeEnds: message = Texts.t("profile_end_needs_time")
            }
        }
        return false
    }

    // Setup

    func authorize(_ mode: AuthMode) async -> Bool {
        do {
            try await AuthorizationCenter.shared.requestAuthorization(for: mode == .child ? .child : .individual)
        } catch {
            message = Texts.t("authorization_failed")
            return false
        }
        _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound])
        run { state in
            state.mode = mode
            return .done
        }
        return true
    }

    func setAdminPassword(_ password: String) {
        run { state in
            state.adminHash = passwordHash(password)
            return .done
        }
        session = .admin
    }

    // Signing in

    /// The admin password, or a profile's. A profile's password turns it on when nothing is;
    /// with another profile on, that one is ended only if its rule lets this password do so.
    func unlock(_ password: String) -> Bool {
        if passwordHash(password) == state.adminHash {
            session = .admin
            return true
        }
        guard let id = Engine.profileForPassword(state, password) else {
            message = Texts.t("wrong_password")
            return false
        }
        guard run({ Engine.activate(&$0, id: id, minutes: nil, action: .noProfile, source: .manual, proof: .password(id)) })
        else { return false }
        session = .profile(id, verified: true)
        return true
    }

    /// Entering without a password is entering as the active profile, which only a profile
    /// without a password of its own allows; with none active, it is choosing one to turn on,
    /// which only ever adds restrictions.
    var canEnterFree: Bool {
        guard let active = state.active else { return true }
        return state.profile(active.id)?.passwordHash == nil
    }

    func enterFree(choosing id: Int?) {
        if let active = state.active {
            guard state.profile(active.id)?.passwordHash == nil else { return }
            session = .profile(active.id, verified: false)
            return
        }
        guard let id, run({ Engine.activate(&$0, id: id, minutes: nil, action: .noProfile, source: .manual, proof: .none) })
        else { return }
        if state.profile(id)?.passwordHash == nil {
            session = .profile(id, verified: false)
        } else {
            message = Texts.t("profile_on_enter_its_password")
        }
    }

    /// Changes a profile directly, for what has no rule of its own (its name, restrictions...)
    func update(_ id: Int, _ body: @escaping (inout Profile) -> Void) {
        run { state in
            guard let i = state.profiles.firstIndex(where: { $0.id == id }) else { return .noSuchProfile }
            body(&state.profiles[i])
            return .done
        }
    }

    func updateGeneral(_ body: @escaping (inout General) -> Void) {
        run { state in
            body(&state.general)
            return .done
        }
    }

    /// Whether this session may change profile id at all: the admin, or the profile itself
    func mayEdit(_ id: Int) -> Bool { isAdmin || (sessionProfile == id && state.active?.id == id) }
}
