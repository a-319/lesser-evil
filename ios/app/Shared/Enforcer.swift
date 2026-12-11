import FamilyControls
import ManagedSettings

/// Turns the state into Screen Time settings. Each source of restrictions has its own named
/// store, and the system applies the strictest of them, so the general restrictions and the
/// active profile's never have to be merged by hand - the same as the two configuration profiles
/// on the MDM side.
enum Enforcer {
    static let general = ManagedSettingsStore(named: .init("general"))
    static let profile = ManagedSettingsStore(named: .init("profile"))
    /// Apps whose daily limit ran out; cleared at midnight by the monitor extension
    static let limits = ManagedSettingsStore(named: .init("limits"))
    /// Every app, after a profile that ends by "locking" ran out
    static let lockout = ManagedSettingsStore(named: .init("lockout"))

    static func apply(_ state: AppState) {
        let active = state.active
        let activeProfile = active.flatMap { state.profile($0.id) }

        general.clearAllSettings()
        let lifted = active?.lifted ?? []
        Catalog.apply(state.general.restrictions.keys.filter { !lifted.contains($0) }, to: general)
        if !(active?.appsLifted ?? false) { shield(state.general.apps, in: general) }

        profile.clearAllSettings()
        if let activeProfile {
            Catalog.apply(activeProfile.restrictions.keys, to: profile)
            shield(activeProfile.apps, in: profile)
            // A timer, a schedule and a daily limit all read the clock; while a profile with a
            // rule is on, the clock cannot be set by hand
            if activeProfile.endRule != .anyone {
                profile.dateAndTime.requireAutomaticDateAndTime = true
            }
        } else {
            limits.clearAllSettings()
        }

        lockout.clearAllSettings()
        if state.lockedOut {
            lockout.shield.applicationCategories = .all(except: [])
            lockout.shield.webDomainCategories = .all(except: [])
        }
    }

    static func shield(_ selection: FamilyActivitySelection, in store: ManagedSettingsStore) {
        if !selection.applicationTokens.isEmpty {
            store.shield.applications = selection.applicationTokens
        }
        if !selection.categoryTokens.isEmpty {
            store.shield.applicationCategories = .specific(selection.categoryTokens, except: [])
            store.shield.webDomainCategories = .specific(selection.categoryTokens, except: [])
        }
        if !selection.webDomainTokens.isEmpty {
            store.shield.webDomains = selection.webDomainTokens
        }
    }

    /// Adds a limit's apps to what is shielded for running out today
    static func shieldLimit(_ selection: FamilyActivitySelection) {
        limits.shield.applications = (limits.shield.applications ?? []).union(selection.applicationTokens)
        if !selection.webDomainTokens.isEmpty {
            limits.shield.webDomains = (limits.shield.webDomains ?? []).union(selection.webDomainTokens)
        }
        if !selection.categoryTokens.isEmpty {
            var categories = selection.categoryTokens
            if case .specific(let existing, _)? = limits.shield.applicationCategories {
                categories.formUnion(existing)
            }
            limits.shield.applicationCategories = .specific(categories, except: [])
        }
    }
}
