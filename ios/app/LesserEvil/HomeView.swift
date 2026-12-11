import SwiftUI

struct HomeView: View {
    @EnvironmentObject var model: AppModel

    var body: some View {
        NavigationStack {
            List {
                ActiveProfileSection()
                Section {
                    if model.isAdmin {
                        NavigationLink(Texts.t("profiles")) { ProfilesView() }
                        NavigationLink(Texts.t("general_restrictions")) { GeneralView() }
                        NavigationLink(Texts.t("settings")) { SettingsView() }
                    } else if let id = model.sessionProfile {
                        NavigationLink(Texts.t("my_profile")) { ProfileDetailView(id: id) }
                        NavigationLink(Texts.t("allowed_to_lift")) { GeneralView() }
                    }
                }
            }
            .navigationTitle(Texts.t("app_name"))
            .toolbar {
                ToolbarItem(placement: .primaryAction) {
                    Button { model.session = .locked } label: { Image(systemName: "lock") }
                }
            }
        }
    }
}

/// The card at the top, as on the Android home screen: which profile is on, how long it has
/// left, and for the admin a list to switch to another
struct ActiveProfileSection: View {
    @EnvironmentObject var model: AppModel
    @State private var activating: Profile?
    @State private var addingTime = false

    var body: some View {
        let active = model.state.active
        let current = active.flatMap { model.state.profile($0.id) }
        Section {
            if model.isAdmin {
                Menu {
                    Button(Texts.t("no_profile_general")) { model.run { Engine.end(&$0, proof: model.proof) } }
                    ForEach(model.state.profiles) { profile in
                        Button(profile.name) { activating = profile }
                    }
                } label: {
                    HStack {
                        Text(current?.name ?? Texts.t("no_profile")).font(.title2)
                        Spacer()
                        Image(systemName: "chevron.up.chevron.down")
                    }
                }
            } else {
                Text(current?.name ?? Texts.t("no_profile")).font(.title2)
            }
            if let deadline = active?.deadline {
                TimelineView(.periodic(from: .now, by: 1)) { context in
                    Text(Texts.t("time_left", formatLeft(deadline.timeIntervalSince(context.date))))
                        .font(.headline).monospacedDigit()
                }
            }
            if current != nil {
                HStack {
                    if active?.deadline != nil {
                        Button(Texts.t("add_time")) { addingTime = true }
                            .buttonStyle(.bordered)
                    }
                    Spacer()
                    Button(Texts.t("end_profile"), role: .destructive) {
                        model.run { Engine.end(&$0, proof: model.proof) }
                    }
                    .buttonStyle(.bordered)
                }
            }
            if model.state.lockedOut && model.isAdmin {
                Button(Texts.t("unlock")) { model.run { Engine.unlock(&$0) } }
            }
        } header: {
            Text(Texts.t("active_profile"))
        } footer: {
            if !model.isAdmin { Text(Texts.t("profile_card_child_hint")) }
        }
        .sheet(item: $activating) { profile in
            ActivationSheet(title: profile.name, confirm: Texts.t("activate")) { minutes, action in
                model.run { Engine.activate(&$0, id: profile.id, minutes: minutes, action: action,
                                            source: .manual, proof: model.proof) }
            }
        }
        .sheet(isPresented: $addingTime) {
            AddTimeSheet()
        }
    }
}

func formatLeft(_ seconds: TimeInterval) -> String {
    let total = max(0, Int(seconds.rounded(.up)))
    let h = total / 3600, m = (total % 3600) / 60, s = total % 60
    return h > 0 ? String(format: "%d:%02d:%02d", h, m, s) : String(format: "%d:%02d", m, s)
}

/// How long, and what happens after - for turning a profile on
struct ActivationSheet: View {
    let title: String
    let confirm: String
    let onConfirm: (Int?, EndAction) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var minutes = 0
    @State private var custom = ""
    @State private var action = EndAction.noProfile
    private let choices = [0, 15, 30, 45, 60, 90, 120, 180]

    private var chosen: Int { Int(custom) ?? minutes }

    var body: some View {
        NavigationStack {
            Form {
                Section(Texts.t("for_how_long")) {
                    Picker(Texts.t("for_how_long"), selection: $minutes) {
                        ForEach(choices, id: \.self) { m in
                            Text(m == 0 ? Texts.t("until_ended") : Texts.plural("minutes_n", m)).tag(m)
                        }
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                    TextField(Texts.t("minutes"), text: $custom).keyboardType(.numberPad)
                }
                if chosen > 0 {
                    Section(Texts.t("when_time_ends")) {
                        Picker(Texts.t("when_time_ends"), selection: $action) {
                            Text(Texts.t("end_action_lift")).tag(EndAction.noProfile)
                            Text(Texts.t("end_action_lock_ios")).tag(EndAction.lockScreen)
                        }
                        .pickerStyle(.inline)
                        .labelsHidden()
                    }
                }
            }
            .navigationTitle(title)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(Texts.t("cancel")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(confirm) {
                        onConfirm(chosen > 0 ? chosen : nil, action)
                        dismiss()
                    }
                }
            }
        }
    }
}

struct AddTimeSheet: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                if !Rules.canAddTime(model.state, model.proof) {
                    Text(Texts.t("add_time_not_allowed")).foregroundStyle(.red)
                }
                HStack {
                    ForEach([5, 15, 30, 60], id: \.self) { m in
                        Button("+\(m)") {
                            if model.run({ Engine.addTime(&$0, minutes: m, proof: model.proof) }) { dismiss() }
                        }
                        .buttonStyle(.borderedProminent)
                        .disabled(!Rules.canAddTime(model.state, model.proof))
                        .frame(maxWidth: .infinity)
                    }
                }
            }
            .navigationTitle(Texts.t("add_time"))
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button(Texts.t("close")) { dismiss() } } }
        }
        .presentationDetents([.medium])
    }
}
