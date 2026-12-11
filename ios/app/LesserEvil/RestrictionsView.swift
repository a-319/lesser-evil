import FamilyControls
import SwiftUI

/// The restrictions, grouped as in the Android app, with what each does on an iPhone.
/// isOn(key) says whether a restriction is set; set(key, on) changes it; locked(key, on) greys
/// one out; extra(key) adds controls under a restriction that is set.
struct RestrictionSections: View {
    let isOn: (String) -> Bool
    let set: (String, Bool) -> Void
    let locked: (String, Bool) -> Bool
    let extra: ((String) -> AnyView)?

    var body: some View {
        Section(Texts.t("ios_only")) {
            ForEach(Catalog.iosOnly, id: \.self) { key in row(key, label: Texts.t(key)) }
        }
        Section(Texts.t("device_states")) {
            ForEach(Catalog.deviceStates, id: \.self) { key in row(key, label: Texts.label(key)) }
        }
        ForEach(Texts.categories, id: \.title) { category in
            Section(category.title) {
                ForEach(category.keys, id: \.self) { key in row(key, label: Texts.label(key)) }
            }
        }
    }

    @ViewBuilder
    private func row(_ key: String, label: String) -> some View {
        let support = Catalog.entries[key] ?? .unsupported("reason_no_setting")
        let on = isOn(key)
        switch support {
        case .mapped:
            VStack(alignment: .leading, spacing: 4) {
                Toggle(label, isOn: Binding(get: { on }, set: { set(key, $0) }))
                    .disabled(locked(key, on))
                if on, let extra { extra(key) }
            }
        case .inherent(let reason):
            VStack(alignment: .leading, spacing: 2) {
                Label(label, systemImage: "checkmark")
                Text(Texts.t("inherent") + " · " + Texts.t(reason)).font(.caption).foregroundStyle(.secondary)
            }
        case .unsupported(let reason):
            VStack(alignment: .leading, spacing: 2) {
                Text(label).foregroundStyle(.secondary)
                Text(Texts.t("unsupported") + " · " + Texts.t(reason)).font(.caption).foregroundStyle(.secondary)
            }
        }
    }
}

/// The admin's restrictions, which apply whatever profile is on, and which profiles may lift
/// each while they are active. A profile session sees only those it may lift, and lifts them.
struct GeneralView: View {
    @EnvironmentObject var model: AppModel
    @State private var pickingApps = false
    @State private var apps = FamilyActivitySelection()

    var body: some View {
        Form {
            if model.isAdmin { adminSections } else { childSections }
        }
        .navigationTitle(Texts.t(model.isAdmin ? "general_restrictions" : "allowed_to_lift"))
        .familyActivityPicker(isPresented: $pickingApps, selection: $apps)
        .onChange(of: apps) { selection in
            if selection != model.state.general.apps { model.updateGeneral { $0.apps = selection } }
        }
    }

    @ViewBuilder
    private var adminSections: some View {
        let general = model.state.general
        Section {
            Text(Texts.t("general_blocks_desc")).font(.footnote).foregroundStyle(.secondary)
            if model.state.profiles.contains(where: { $0.passwordHash == nil }) {
                Text(Texts.t("general_blocks_password_hint")).font(.footnote).foregroundStyle(.secondary)
            }
        }
        Section(Texts.t("blocked_apps")) {
            Text(Texts.t("apps_chosen", general.apps.applicationTokens.count, general.apps.categoryTokens.count,
                         general.apps.webDomainTokens.count)).font(.footnote)
            Button(Texts.t("choose_apps")) {
                apps = general.apps
                pickingApps = true
            }
            allowedProfiles(general.appsAllowed) { id, on in
                model.updateGeneral { if on { $0.appsAllowed.insert(id) } else { $0.appsAllowed.remove(id) } }
            }
        }
        RestrictionSections(
            isOn: { general.restrictions[$0] != nil },
            set: { key, on in model.updateGeneral { $0.restrictions[key] = on ? [] : nil } },
            locked: { _, _ in false },
            extra: { key in
                AnyView(allowedProfiles(general.restrictions[key] ?? []) { id, on in
                    model.updateGeneral { if on { $0.restrictions[key]?.insert(id) } else { $0.restrictions[key]?.remove(id) } }
                })
            })
    }

    /// The profiles allowed to lift something, as toggles
    private func allowedProfiles(_ allowed: Set<Int>, _ change: @escaping (Int, Bool) -> Void) -> some View {
        DisclosureGroup(Texts.t("may_lift")) {
            ForEach(model.state.profiles) { profile in
                Toggle(profile.name, isOn: Binding(get: { allowed.contains(profile.id) }, set: { change(profile.id, $0) }))
            }
        }
        .font(.caption)
    }

    @ViewBuilder
    private var childSections: some View {
        if let id = model.sessionProfile, let active = model.state.active, active.id == id {
            let general = model.state.general
            let mine = general.restrictions.filter { $0.value.contains(id) }.keys.sorted()
            if general.appsAllowed.contains(id) {
                Toggle(Texts.t("blocked_apps"), isOn: Binding(
                    get: { !active.appsLifted },
                    set: { on in model.run { Engine.liftApps(&$0, lifted: !on, session: id) } }))
            }
            ForEach(mine, id: \.self) { key in
                Toggle(Catalog.iosOnly.contains(key) ? Texts.t(key) : Texts.label(key), isOn: Binding(
                    get: { !active.lifted.contains(key) },
                    set: { on in model.run { Engine.lift(&$0, key: key, lifted: !on, session: id) } }))
            }
            if mine.isEmpty && !general.appsAllowed.contains(id) {
                Text(Texts.t("nobody_may_lift")).foregroundStyle(.secondary)
            }
        }
    }
}

struct SettingsView: View {
    @EnvironmentObject var model: AppModel
    @State private var password = ""
    @State private var again = ""

    var body: some View {
        Form {
            Section(Texts.t("change_admin_password")) {
                SecureField(Texts.t("password"), text: $password)
                SecureField(Texts.t("confirm_password"), text: $again)
                Button(Texts.t("change")) {
                    let hash = passwordHash(password)
                    if model.state.profiles.contains(where: { $0.passwordHash == hash }) {
                        model.message = Texts.t("password_in_use")
                        return
                    }
                    model.run { state in
                        state.adminHash = hash
                        return .done
                    }
                    password = ""
                    again = ""
                    model.message = Texts.t("saved")
                }
                .disabled(password.count < 4 || password != again)
            }
            Section {
                Text(Texts.t(model.state.mode == .child ? "setup_child_desc" : "setup_individual_desc"))
                    .font(.footnote).foregroundStyle(.secondary)
            } header: {
                Text(Texts.t(model.state.mode == .child ? "setup_child" : "setup_individual"))
            }
        }
        .navigationTitle(Texts.t("settings"))
    }
}
