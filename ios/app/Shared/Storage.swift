import CryptoKit
import Foundation

/// The state, kept in the App Group container so the app and its Device Activity extension
/// read and write the same file.
enum Storage {
    /// The App Group, set in Info.plist from the project's APP_GROUP setting
    static var groupID: String {
        Bundle.main.object(forInfoDictionaryKey: "AppGroup") as? String ?? ""
    }

    private static var url: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: groupID)?
            .appendingPathComponent("state.json")
    }

    static func load() -> AppState {
        guard let url, let data = try? Data(contentsOf: url),
              let state = try? JSONDecoder().decode(AppState.self, from: data) else { return AppState() }
        return state
    }

    static func save(_ state: AppState) {
        guard let url, let data = try? JSONEncoder().encode(state) else { return }
        try? data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}

/// SHA-256 of a password, the same as the Android app's
func passwordHash(_ password: String) -> String {
    SHA256.hash(data: Data(password.utf8)).map { String(format: "%02x", $0) }.joined()
}
