import FamilyControls
import SwiftUI

struct ProfilesView: View {
    @EnvironmentObject var model: AppModel
    @State private var creating = false

    var body: some View {
        List {
            Section {
                ForEach(model.state.profiles) { profile in
                    NavigationLink {
                        ProfileDetailView(id: profile.id)
                    } label: {
                        VStack(alignment: .leading) {
                            Text(profile.name).font(.headline)
                            Text(details(profile)).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
            } footer: {
                Text(Texts.t("profiles_intro"))
            }
            Button { creating = true } label: { Label(Texts.t("new_profile"), systemImage: "plus") }
        }
        .navigationTitle(Texts.t("profiles"))
        .sheet(isPresented: $creating) { CreateProfileSheet() }
    }

    private func details(_ p: Profile) -> String {
        [
            model.state.active?.id == p.id ? Texts.t("active_now") : nil,
            p.passwordHash != nil ? Texts.t("has_password") : nil,
            p.schedule.isEmpty ? nil : Texts.t("has_schedule"),
            p.limits.isEmpty ? nil : Texts.t("has_app_limits"),
        ].compactMap { $0 }.joined(separator: " · ")
    }
}

struct CreateProfileSheet: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    /// A template's raw value, or "copy:<id>"
    @State private var start = ProfileTemplate.empty.rawValue

    var body: some View {
        NavigationStack {
            Form {
                TextField(Texts.t("profile_name"), text: $name)
                Section(Texts.t("start_from")) {
                    Picker(Texts.t("start_from"), selection: $start) {
                        ForEach(ProfileTemplate.allCases, id: \.self) { t in
                            VStack(alignment: .leading) {
                                Text(Texts.t(templateKey(t)))
                                Text(Texts.t(templateKey(t) + "_desc")).font(.caption).foregroundStyle(.secondary)
                            }
                            .tag(t.rawValue)
                        }
                        ForEach(model.state.profiles) { p in
                            Text(Texts.t("copy_of_profile", p.name)).tag("copy:\(p.id)")
                        }
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                }
            }
            .navigationTitle(Texts.t("new_profile"))
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(Texts.t("cancel")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(Texts.t("create")) {
                        let trimmed = name.trimmingCharacters(in: .whitespaces)
                        let copyOf = start.hasPrefix("copy:") ? Int(start.dropFirst(5)) : nil
                        let template = ProfileTemplate(rawValue: start) ?? .empty
                        model.run { state in
                            _ = Engine.create(&state, name: trimmed, template: template, copyOf: copyOf)
                            return .done
                        }
                        dismiss()
                    }
                    .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
    }

    /// YoungChild → template_young_child, as the Android strings name them
    private func templateKey(_ t: ProfileTemplate) -> String {
        "template_" + t.rawValue.enumerated().map { i, c in
            c.isUppercase ? (i == 0 ? "" : "_") + c.lowercased() : String(c)
        }.joined()
    }
}

struct ProfileDetailView: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) private var dismiss
    let id: Int
    @State private var activating = false
    @State private var renaming = false
    @State private var newName = ""
    @State private var settingPassword = false
    @State private var addingWindow = false
    @State private var addingLimit = false
    @State private var pickingApps = false
    @State private var apps = FamilyActivitySelection()
    @State private var deleting = false

    var body: some View {
        if let profile = model.state.profile(id) {
            form(profile)
        } else {
            Text(Texts.t("profile_session_ended")).onAppear { dismiss() }
        }
    }

    private func form(_ p: Profile) -> some View {
        let admin = model.isAdmin
        let isActive = model.state.active?.id == p.id
        // Removing a window or a limit loosens the profile, which only the admin may do
        let deleteWindows: ((IndexSet) -> Void)? = admin
            ? { offsets in model.update(p.id) { $0.schedule.remove(atOffsets: offsets) } } : nil
        let deleteLimits: ((IndexSet) -> Void)? = admin
            ? { offsets in model.update(p.id) { $0.limits.remove(atOffsets: offsets) } } : nil
        let liftableToggle: ((String) -> AnyView)? = admin ? { key in
            AnyView(Toggle(Texts.t("may_lift"), isOn: Binding(
                get: { p.restrictions[key] == true },
                set: { v in model.update(p.id) { $0.restrictions[key] = v } }))
                .font(.caption))
        } : nil
        return Form {
            Section {
                Text(Texts.t(isActive ? "profile_is_active" : "profile_is_not_active")).foregroundStyle(.secondary)
                if admin && !isActive {
                    Button(Texts.t("activate_now")) { activating = true }
                }
            }

            Section(Texts.t("password")) {
                Text(Texts.t(p.passwordHash != nil ? "profile_has_password" : "profile_no_password"))
                    .font(.footnote).foregroundStyle(.secondary)
                Button(Texts.t(p.passwordHash != nil ? "change" : "set")) { settingPassword = true }
                if p.passwordHash != nil {
                    Button(Texts.t("remove"), role: .destructive) { model.update(p.id) { $0.passwordHash = nil } }
                }
            }

            Section(Texts.t("who_can_end")) {
                Picker(Texts.t("who_can_end"), selection: Binding(
                    get: { p.endRule }, set: { rule in model.update(p.id) { $0.endRule = rule } })) {
                    ForEach(EndRule.allCases, id: \.self) { rule in
                        VStack(alignment: .leading) {
                            Text(Texts.t("end_rule_" + ruleKey(rule)))
                            Text(Texts.t("end_rule_" + ruleKey(rule) + "_desc")).font(.caption).foregroundStyle(.secondary)
                        }
                        .tag(rule)
                    }
                }
                .pickerStyle(.inline)
                .labelsHidden()
                .disabled(!admin)
            }

            Section {
                Text(Texts.t("apps_chosen", p.apps.applicationTokens.count, p.apps.categoryTokens.count,
                             p.apps.webDomainTokens.count))
                    .font(.footnote)
                Button(Texts.t("choose_apps")) {
                    apps = p.apps
                    pickingApps = true
                }
                .disabled(!model.mayEdit(p.id) || (!admin && !p.appsLiftable))
                if admin {
                    Toggle(Texts.t("may_lift"), isOn: Binding(
                        get: { p.appsLiftable }, set: { v in model.update(p.id) { $0.appsLiftable = v } }))
                }
            } header: {
                Text(Texts.t("blocked_apps"))
            }

            RestrictionSections(
                isOn: { p.restrictions[$0] != nil },
                set: { key, on in
                    model.update(p.id) { profile in
                        // What a profile adds to itself is its own to lift; what the admin adds is not
                        if on { profile.restrictions[key] = !admin } else { profile.restrictions[key] = nil }
                    }
                },
                locked: { key, on in
                    if admin { return false }
                    if !model.mayEdit(p.id) { return true }
                    return on && p.restrictions[key] != true
                },
                extra: liftableToggle)

            Section {
                ForEach(Array(p.schedule.enumerated()), id: \.offset) { _, w in
                    VStack(alignment: .leading) {
                        Text("\(minuteText(w.start)) – \(minuteText(w.end))").monospacedDigit()
                        Text(daysText(w.days)).font(.caption).foregroundStyle(.secondary)
                    }
                }
                .onDelete(perform: deleteWindows)
                if model.mayEdit(p.id) {
                    Button(Texts.t("add_time_window")) { addingWindow = true }
                }
            } header: {
                Text(Texts.t("schedule"))
            } footer: {
                Text(Texts.t("schedule_desc"))
            }

            Section {
                ForEach(p.limits) { limit in
                    VStack(alignment: .leading) {
                        Text(Texts.plural("minutes_a_day", limit.minutes))
                        Text(Texts.t("apps_chosen", limit.selection.applicationTokens.count,
                                     limit.selection.categoryTokens.count, limit.selection.webDomainTokens.count))
                            .font(.caption).foregroundStyle(.secondary)
                    }
                }
                .onDelete(perform: deleteLimits)
                if model.mayEdit(p.id) {
                    Button(Texts.t("daily_limit_add")) { addingLimit = true }
                }
            } header: {
                Text(Texts.t("daily_app_limits"))
            } footer: {
                Text(Texts.t("daily_app_limits_desc"))
            }

            if admin {
                Section(Texts.t("shortcut")) {
                    Text(Texts.t("shortcut_ios_desc")).font(.footnote).foregroundStyle(.secondary)
                }
                Section {
                    Button(Texts.t("duplicate")) {
                        model.run { state in
                            _ = Engine.create(&state, name: Texts.t("copy_of_profile", p.name), template: .empty, copyOf: p.id)
                            return .done
                        }
                    }
                    Button(Texts.t("delete"), role: .destructive) { deleting = true }
                }
            }
        }
        .navigationTitle(p.name)
        .toolbar {
            if admin {
                ToolbarItem(placement: .primaryAction) {
                    Button { newName = p.name; renaming = true } label: { Image(systemName: "pencil") }
                }
            }
        }
        .familyActivityPicker(isPresented: $pickingApps, selection: $apps)
        .onChange(of: apps) { selection in
            if selection != p.apps { model.update(p.id) { $0.apps = selection } }
        }
        .sheet(isPresented: $activating) {
            ActivationSheet(title: p.name, confirm: Texts.t("activate")) { minutes, action in
                model.run { Engine.activate(&$0, id: p.id, minutes: minutes, action: action, source: .manual, proof: model.proof) }
            }
        }
        .sheet(isPresented: $settingPassword) { PasswordSheet(profile: p.id) }
        .sheet(isPresented: $addingWindow) { WindowSheet(profile: p.id) }
        .sheet(isPresented: $addingLimit) { LimitSheet(profile: p.id) }
        .alert(Texts.t("profile_name"), isPresented: $renaming) {
            TextField(Texts.t("profile_name"), text: $newName)
            Button(Texts.t("confirm")) {
                let name = newName.trimmingCharacters(in: .whitespaces)
                if !name.isEmpty { model.update(p.id) { $0.name = name } }
            }
            Button(Texts.t("cancel"), role: .cancel) {}
        }
        .confirmationDialog(Texts.t("delete_profile_confirm"), isPresented: $deleting, titleVisibility: .visible) {
            Button(Texts.t("delete"), role: .destructive) {
                model.run { state in
                    Engine.delete(&state, id: p.id)
                    return .done
                }
                dismiss()
            }
        }
    }

    private func ruleKey(_ rule: EndRule) -> String {
        switch rule {
        case .adminOnly: return "admin"
        case .profilePassword: return "password"
        case .anyone: return "anyone"
        case .nobodyUntilTimeEnds: return "strict"
        }
    }
}

func minuteText(_ m: Int) -> String { String(format: "%02d:%02d", m / 60, m % 60) }

func daysText(_ days: Int) -> String {
    if days == ScheduleWindow.allDays { return Texts.t("every_day") }
    var calendar = Calendar.current
    calendar.locale = Locale(identifier: Texts.language == "iw" ? "he" : "en")
    let names = calendar.shortWeekdaySymbols
    return (0..<7).filter { (days >> $0) & 1 == 1 }.map { names[$0] }.joined(separator: ", ")
}

struct PasswordSheet: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) private var dismiss
    let profile: Int
    @State private var password = ""
    @State private var again = ""

    var body: some View {
        NavigationStack {
            Form {
                SecureField(Texts.t("password"), text: $password)
                SecureField(Texts.t("confirm_password"), text: $again)
                Text(Texts.t("minimum_length_4")).font(.footnote).foregroundStyle(.secondary)
            }
            .navigationTitle(Texts.t("profile_password"))
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(Texts.t("cancel")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(Texts.t("set")) {
                        let hash = passwordHash(password)
                        // Two profiles - or a profile and the admin - with one password could not
                        // be told apart at the lock screen
                        let taken = hash == model.state.adminHash ||
                            model.state.profiles.contains { $0.id != profile && $0.passwordHash == hash }
                        if taken {
                            model.message = Texts.t("password_in_use")
                        } else {
                            model.update(profile) { $0.passwordHash = hash }
                            if case .profile(profile, _) = model.session { model.session = .profile(profile, verified: true) }
                            dismiss()
                        }
                    }
                    .disabled(password.count < 4 || password != again)
                }
            }
        }
    }
}

struct WindowSheet: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) private var dismiss
    let profile: Int
    @State private var days = ScheduleWindow.allDays
    @State private var start = Calendar.current.date(bySettingHour: 8, minute: 0, second: 0, of: Date()) ?? Date()
    @State private var end = Calendar.current.date(bySettingHour: 13, minute: 0, second: 0, of: Date()) ?? Date()

    var body: some View {
        NavigationStack {
            Form {
                Section(Texts.t("on_which_days")) {
                    HStack {
                        ForEach(0..<7, id: \.self) { day in
                            let on = (days >> day) & 1 == 1
                            Button(String(shortDay(day).prefix(2))) { days ^= 1 << day }
                                .buttonStyle(.bordered)
                                .tint(on ? .accentColor : .secondary)
                        }
                    }
                }
                DatePicker(Texts.t("from_time"), selection: $start, displayedComponents: .hourAndMinute)
                DatePicker(Texts.t("until_time"), selection: $end, displayedComponents: .hourAndMinute)
            }
            .navigationTitle(Texts.t("add_time_window"))
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(Texts.t("cancel")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(Texts.t("confirm")) {
                        let window = ScheduleWindow(days: days, start: minutes(start), end: minutes(end))
                        // Adding a window only ever turns the profile on, so a profile may add its own
                        model.update(profile) { $0.schedule.append(window) }
                        dismiss()
                    }
                    .disabled(days == 0)
                }
            }
        }
    }

    private func minutes(_ date: Date) -> Int {
        Calendar.current.component(.hour, from: date) * 60 + Calendar.current.component(.minute, from: date)
    }

    private func shortDay(_ day: Int) -> String {
        var calendar = Calendar.current
        calendar.locale = Locale(identifier: Texts.language == "iw" ? "he" : "en")
        return calendar.shortWeekdaySymbols[day]
    }
}

struct LimitSheet: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) private var dismiss
    let profile: Int
    @State private var selection = FamilyActivitySelection()
    @State private var picking = false
    @State private var minutes = 60

    var body: some View {
        NavigationStack {
            Form {
                Button(Texts.t("choose_apps")) { picking = true }
                Text(Texts.t("apps_chosen", selection.applicationTokens.count, selection.categoryTokens.count,
                             selection.webDomainTokens.count)).font(.footnote)
                Stepper(Texts.plural("minutes_a_day", minutes), value: $minutes, in: 5...600, step: 5)
            }
            .navigationTitle(Texts.t("daily_limit_add"))
            .familyActivityPicker(isPresented: $picking, selection: $selection)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(Texts.t("cancel")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(Texts.t("confirm")) {
                        let limit = AppLimit(selection: selection, minutes: minutes)
                        model.update(profile) { $0.limits.append(limit) }
                        dismiss()
                    }
                    .disabled(selection.applicationTokens.isEmpty && selection.categoryTokens.isEmpty
                              && selection.webDomainTokens.isEmpty)
                }
            }
        }
    }
}
