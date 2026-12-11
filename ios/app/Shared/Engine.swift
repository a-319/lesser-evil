import FamilyControls
import Foundation
import UserNotifications

/// The operations on profiles, under the same rules as the Android app's ProfileManager. Each
/// loads the state, changes it, saves it, applies it to Screen Time and updates Device Activity,
/// so the app, its shortcuts and the monitor extension can never leave each other's work half
/// done.
enum Engine {
    enum Outcome: Equatable {
        case done
        /// The active profile's rule does not let this proof end it
        case notAllowed(EndRule)
        case noSuchProfile
    }

    /// Why Device Activity refused the last change, if it did
    private(set) static var lastProblem: String?

    /// Changes the state and makes the device match it.
    @discardableResult
    static func change(_ body: (inout AppState) -> Outcome) -> Outcome {
        var state = Storage.load()
        let outcome = body(&state)
        commit(&state)
        return outcome
    }

    static func commit(_ state: inout AppState) {
        lastProblem = Scheduler.sync(&state)
        Storage.save(state)
        Enforcer.apply(state)
    }

    // Activation

    /// Turns profile id on. Turning one on only adds restrictions, so it needs no proof;
    /// switching away from another is ending that one, which does. A profile already on keeps
    /// its timer: a new one could end it sooner.
    static func activate(_ state: inout AppState, id: Int, minutes: Int?, action: EndAction,
                         source: ActivationSource, proof: Proof, now: Date = Date()) -> Outcome {
        guard state.profile(id) != nil else { return .noSuchProfile }
        if let current = state.active {
            if current.id == id { return .done }
            guard Rules.canEnd(state, proof, now: now) else {
                return .notAllowed(state.profile(current.id)?.endRule ?? .adminOnly)
            }
            stop(&state, expired: false, now: now)
        }
        var active = Active(id: id, startedAt: now, endAction: action, source: source)
        if let minutes, minutes > 0 { active.deadline = now.addingTimeInterval(TimeInterval(minutes * 60)) }
        state.active = active
        return .done
    }

    static func end(_ state: inout AppState, proof: Proof, now: Date = Date()) -> Outcome {
        guard let current = state.active else { return .done }
        guard Rules.canEnd(state, proof, now: now) else {
            return .notAllowed(state.profile(current.id)?.endRule ?? .adminOnly)
        }
        stop(&state, expired: false, now: now)
        return .done
    }

    /// Ends the active profile because its time is up, as the monitor extension does.
    static func expire(_ state: inout AppState, now: Date = Date()) {
        guard let current = state.active else { return }
        stop(&state, expired: true, now: now)
        if current.endAction == .lockScreen { state.lockedOut = true }
    }

    private static func stop(_ state: inout AppState, expired: Bool, now: Date) {
        guard let current = state.active else { return }
        state.active = nil
        // A scheduled profile someone ended early stays off until its window is over, or it
        // would come straight back on
        if current.source == .schedule && !expired,
           let profile = state.profile(current.id), let until = Rules.windowEnd(profile, now: now) {
            state.skips[current.id] = until
        }
    }

    static func addTime(_ state: inout AppState, minutes: Int, proof: Proof, now: Date = Date()) -> Outcome {
        guard var active = state.active, let deadline = active.deadline else { return .done }
        guard Rules.canAddTime(state, proof, now: now) else {
            return .notAllowed(state.profile(active.id)?.endRule ?? .adminOnly)
        }
        active.deadline = max(deadline, now).addingTimeInterval(TimeInterval(minutes * 60))
        state.active = active
        return .done
    }

    /// Unshields every app after a profile that ended by "locking". Admin only.
    static func unlock(_ state: inout AppState) -> Outcome {
        state.lockedOut = false
        return .done
    }

    // Lifting general restrictions by permission

    /// Lifts a general restriction for the active profile, or puts it back; it comes back by
    /// itself when the profile stops.
    static func lift(_ state: inout AppState, key: String, lifted: Bool, session profile: Int) -> Outcome {
        guard var active = state.active, active.id == profile,
              state.general.restrictions[key]?.contains(profile) == true else { return .notAllowed(.adminOnly) }
        if lifted { active.lifted.insert(key) } else { active.lifted.remove(key) }
        state.active = active
        return .done
    }

    static func liftApps(_ state: inout AppState, lifted: Bool, session profile: Int) -> Outcome {
        guard var active = state.active, active.id == profile,
              state.general.appsAllowed.contains(profile) else { return .notAllowed(.adminOnly) }
        active.appsLifted = lifted
        state.active = active
        return .done
    }

    // Schedules

    /// Starts the profile whose window is open, unless something else is active: a profile a
    /// person turned on is not overruled by a schedule. Called when the app opens, and by the
    /// monitor extension when a window starts.
    static func reconcileSchedule(_ state: inout AppState, now: Date = Date()) {
        state.skips = state.skips.filter { $0.value > now }
        guard state.active == nil else { return }
        for profile in state.profiles where state.skips[profile.id] == nil {
            if let end = Rules.windowEnd(profile, now: now) {
                state.active = Active(id: profile.id, startedAt: now, deadline: end,
                                      endAction: .noProfile, source: .schedule)
                return
            }
        }
    }

    /// Ends a profile whose time ran out while nothing noticed - the extension is not always
    /// woken exactly on time - and starts one whose window is open.
    static func catchUp(_ state: inout AppState, now: Date = Date()) {
        if let deadline = state.active?.deadline, deadline <= now { expire(&state, now: now) }
        reconcileSchedule(&state, now: now)
    }

    // Profiles

    static func create(_ state: inout AppState, name: String, template: ProfileTemplate, copyOf: Int?) -> Int {
        let id = (state.profiles.map(\.id).max() ?? -1) + 1
        var profile = Profile(id: id, name: name)
        if let source = copyOf.flatMap({ state.profile($0) }) {
            profile = source
            profile.id = id
            profile.name = name
            profile.passwordHash = nil
            // A copy's limits are new limits, with ids of their own
            profile.limits = source.limits.map { AppLimit(selection: $0.selection, minutes: $0.minutes) }
        } else {
            for key in template.restrictions { profile.restrictions[key] = false }
        }
        state.profiles.append(profile)
        return id
    }

    static func delete(_ state: inout AppState, id: Int) {
        if state.active?.id == id { state.active = nil }
        state.profiles.removeAll { $0.id == id }
        for key in state.general.restrictions.keys { state.general.restrictions[key]?.remove(id) }
        state.general.appsAllowed.remove(id)
        state.skips[id] = nil
    }

    /// The profile whose password this is, if any
    static func profileForPassword(_ state: AppState, _ password: String) -> Int? {
        let hash = passwordHash(password)
        return state.profiles.first { $0.passwordHash == hash }?.id
    }

    // Notifications

    static func notify(_ title: String, _ body: String) {
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        content.sound = .default
        UNUserNotificationCenter.current().add(
            UNNotificationRequest(identifier: UUID().uuidString, content: content, trigger: nil))
    }
}
