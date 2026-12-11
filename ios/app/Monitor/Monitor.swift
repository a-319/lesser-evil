import DeviceActivity
import Foundation

/// Woken by Device Activity at the moments the app set: a profile's timer ending, a schedule
/// window opening or closing, a daily limit running out, midnight. It runs even when the app
/// is closed, so these happen on time without the app.
class Monitor: DeviceActivityMonitor {
    override func intervalDidStart(for activity: DeviceActivityName) {
        super.intervalDidStart(for: activity)
        if Scheduler.windowProfile(activity) != nil {
            Engine.change { state in
                Engine.reconcileSchedule(&state)
                return .done
            }
        }
    }

    override func intervalDidEnd(for activity: DeviceActivityName) {
        super.intervalDidEnd(for: activity)
        if activity.rawValue == Scheduler.timer.rawValue {
            Engine.change { state in
                // Only if the time really is up: added time restarts the timer, and the old
                // interval's end can still arrive
                if let deadline = state.active?.deadline, deadline <= Date().addingTimeInterval(30) {
                    Engine.expire(&state)
                }
                return .done
            }
        } else if activity.rawValue == Scheduler.limits.rawValue {
            // A new day: what ran out yesterday comes back
            Enforcer.limits.clearAllSettings()
        } else if let id = Scheduler.windowProfile(activity) {
            Engine.change { state in
                if let active = state.active, active.id == id, active.source == .schedule {
                    Engine.expire(&state)
                }
                return .done
            }
        }
    }

    override func intervalWillEndWarning(for activity: DeviceActivityName) {
        super.intervalWillEndWarning(for: activity)
        guard activity.rawValue == Scheduler.timer.rawValue else { return }
        let state = Storage.load()
        guard let active = state.active, let profile = state.profile(active.id) else { return }
        Engine.notify(profile.name, Texts.plural(
            active.endAction == .lockScreen ? "profile_warning_lock" : "profile_warning_lift", 5))
    }

    override func eventDidReachThreshold(_ event: DeviceActivityEvent.Name, activity: DeviceActivityName) {
        super.eventDidReachThreshold(event, activity: activity)
        guard activity.rawValue == Scheduler.limits.rawValue else { return }
        let state = Storage.load()
        guard let active = state.active, let profile = state.profile(active.id),
              let limit = profile.limits.first(where: { $0.id.uuidString == event.rawValue }) else { return }
        Enforcer.shieldLimit(limit.selection)
    }
}
