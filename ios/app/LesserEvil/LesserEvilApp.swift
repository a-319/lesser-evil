import SwiftUI

@main
struct LesserEvilApp: App {
    @StateObject private var model = AppModel()
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(model)
                .environment(\.layoutDirection, Texts.isRTL ? .rightToLeft : .leftToRight)
                .alert(model.message ?? "", isPresented: Binding(
                    get: { model.message != nil }, set: { if !$0 { model.message = nil } })) {
                    Button(Texts.t("close"), role: .cancel) {}
                }
        }
        .onChange(of: scenePhase) { phase in
            switch phase {
            case .active: model.refresh()
            // Leaving the app locks it, so a phone handed over does not stay in the admin's hands
            case .background: if !model.needsSetup { model.session = .locked }
            default: break
            }
        }
    }
}

struct RootView: View {
    @EnvironmentObject var model: AppModel

    var body: some View {
        if model.needsSetup {
            SetupView()
        } else if model.session == .locked {
            LockView()
        } else {
            HomeView()
        }
    }
}

struct SetupView: View {
    @EnvironmentObject var model: AppModel
    @State private var authorized = false
    @State private var password = ""
    @State private var again = ""

    var body: some View {
        NavigationStack {
            Form {
                if model.state.mode == nil && !authorized {
                    Section {
                        ModeButton(title: Texts.t("setup_child"), detail: Texts.t("setup_child_desc")) {
                            Task { authorized = await model.authorize(.child) }
                        }
                        ModeButton(title: Texts.t("setup_individual"), detail: Texts.t("setup_individual_desc")) {
                            Task { authorized = await model.authorize(.individual) }
                        }
                    }
                } else {
                    Section(Texts.t("setup_password")) {
                        SecureField(Texts.t("password"), text: $password)
                        SecureField(Texts.t("confirm_password"), text: $again)
                        Text(Texts.t("minimum_length_4")).font(.footnote).foregroundStyle(.secondary)
                        Button(Texts.t("set")) { model.setAdminPassword(password) }
                            .disabled(password.count < 4 || password != again)
                    }
                }
            }
            .navigationTitle(Texts.t("setup_title"))
        }
    }
}

private struct ModeButton: View {
    let title: String
    let detail: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 4) {
                Text(title).font(.headline)
                Text(detail).font(.subheadline).foregroundStyle(.secondary)
            }
            .padding(.vertical, 6)
        }
    }
}

struct LockView: View {
    @EnvironmentObject var model: AppModel
    @State private var password = ""
    @State private var choosing = false

    var body: some View {
        NavigationStack {
            Form {
                if let active = model.state.active, let profile = model.state.profile(active.id) {
                    Section(Texts.t("active_profile")) {
                        Text(profile.name).font(.title2)
                    }
                }
                if model.state.lockedOut {
                    Section {
                        Text(Texts.t("lockout_desc")).foregroundStyle(.secondary)
                    } header: { Text(Texts.t("lockout_title")) }
                }
                Section {
                    SecureField(Texts.t("password"), text: $password)
                        .onSubmit(submit)
                    Button(Texts.t("unlock"), action: submit)
                    if model.canEnterFree && !model.state.profiles.isEmpty {
                        Button(Texts.t("enter_as_user")) {
                            if model.state.active != nil { model.enterFree(choosing: nil) } else { choosing = true }
                        }
                    }
                }
            }
            .navigationTitle(Texts.t("app_name"))
            .confirmationDialog(Texts.t("choose_profile"), isPresented: $choosing, titleVisibility: .visible) {
                ForEach(model.state.profiles) { profile in
                    Button(profile.name + (profile.passwordHash != nil ? " 🔒" : "")) {
                        model.enterFree(choosing: profile.id)
                    }
                }
            } message: {
                Text(Texts.t("choose_profile_desc"))
            }
        }
    }

    private func submit() {
        if model.unlock(password) { password = "" }
    }
}
