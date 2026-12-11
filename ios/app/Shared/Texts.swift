import Foundation

/// The Android app's own words, from the texts.json the server generates from its strings.xml
/// (ios/server/texts), plus the few the iPhone app alone needs. A profile screen reads the same
/// on Android, on the server's pages and here.
enum Texts {
    private struct File: Decodable {
        struct Category: Decodable {
            let id: String
            let title: String
            let restrictions: [String]
        }
        let categories: [Category]
        let labels: [String: String]
        let strings: [String: [String: String]]
    }

    private static let file: File? = {
        guard let url = Bundle.main.url(forResource: "texts", withExtension: "json"),
              let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(File.self, from: data)
    }()

    static let language: String = {
        let preferred = Locale.preferredLanguages.first?.lowercased() ?? "he"
        return preferred.hasPrefix("he") || preferred.hasPrefix("iw") ? "iw" : "en"
    }()

    static var isRTL: Bool { language == "iw" }

    struct Category: Hashable {
        let title: String
        let keys: [String]
    }

    /// The groups of restrictions, as in the Android app
    static var categories: [Category] {
        (file?.categories ?? []).map { Category(title: t($0.title), keys: $0.restrictions) }
    }

    /// The label of a restriction or device state, by its key
    static func label(_ key: String) -> String {
        if let name = file?.labels[key] { return t(name) }
        if let name = deviceStateLabels[key] { return t(name) }
        return t(key)
    }

    private static let deviceStateLabels = [
        "camera": "disable_cam", "screen_capture": "disable_screen_capture",
        "status_bar": "disable_status_bar", "master_volume": "master_mute",
    ]

    /// A string by name, with {1}, {2} filled in
    static func t(_ name: String, _ args: Any...) -> String {
        var s = file?.strings[language]?[name] ?? file?.strings["en"]?[name]
            ?? own[language]?[name] ?? own["en"]?[name] ?? name
        for (i, arg) in args.enumerated() {
            s = s.replacingOccurrences(of: "{\(i + 1)}", with: "\(arg)")
        }
        return s
    }

    /// A plural string by name, in Hebrew's and English's forms
    static func plural(_ name: String, _ n: Int) -> String {
        let form = language == "iw" ? (n == 1 ? "one" : n == 2 ? "two" : "other") : (n == 1 ? "one" : "other")
        let picked = t("\(name)#\(form)", n)
        return picked == "\(name)#\(form)" ? t("\(name)#other", n) : picked
    }

    /// Words only the iPhone app needs
    private static let own: [String: [String: String]] = [
        "iw": [
            "setup_title": "הגדרה ראשונה",
            "setup_child": "מכשיר של ילד",
            "setup_child_desc": "הילד מחובר ל-Family Sharing שלך. ההורה מאשר, ואז הילד לא יכול למחוק את האפליקציה או להתנתק מ-iCloud.",
            "setup_individual": "הגבלה עצמית",
            "setup_individual_desc": "על המכשיר שלך. Apple מאפשרת לבעל המכשיר להסיר את האפליקציה בכל רגע, כך שזו הגבלה שאתה מקבל על עצמך ולא נעילה.",
            "setup_password": "בחר סיסמת מנהל",
            "authorization_failed": "האישור לא הצליח. ודא שהמכשיר מחובר ל-iCloud, ולמכשיר של ילד — שהוא חבר ב-Family Sharing.",
            "general_restrictions": "הגבלות כלליות",
            "general_restrictions_desc": "חלות בכל פרופיל.",
            "blocked_apps": "אפליקציות ואתרים חסומים",
            "choose_apps": "בחר אפליקציות ואתרים",
            "apps_chosen": "נבחרו: {1} אפליקציות, {2} קטגוריות, {3} אתרים",
            "lockout_title": "המכשיר נעול",
            "lockout_desc": "הזמן של הפרופיל נגמר. כל האפליקציות חסומות עד שהמנהל מזין סיסמה.",
            "end_action_lock_ios": "ההגבלות מוסרות וכל האפליקציות נחסמות עד סיסמת המנהל",
            "inherent": "כבר כך באייפון",
            "unsupported": "לא אפשרי באייפון",
            "reason_no_setting": "ל-Screen Time אין הגדרה כזו",
            "reason_block_the_app": "חסום את אפליקציית ההודעות ברשימת האפליקציות החסומות",
            "reason_profile_wifi": "באייפון סיסמת רשת שהותקנה בפרופיל לא מוצגת",
            "reason_no_beam": "באייפון אין Android Beam",
            "reason_app_store_only": "אייפון מתקין אפליקציות רק מ-App Store (מחוץ לאיחוד האירופי)",
            "reason_no_quick_switch": "באייפון אין מתג מהיר כזה",
            "reason_one_user": "באייפון יש משתמש אחד ואין פרופיל עבודה",
            "reason_no_overlays": "אפליקציות באייפון לא יכולות להופיע מעל אחרות",
            "reason_no_easter_eggs": "באייפון אין משחקים נסתרים בהגדרות",
            "reason_no_error_dialogs": "iOS לא מציג חלונות שגיאה של אפליקציות",
            "reason_no_safe_mode": "באייפון אין מצב בטוח",
            "ios_web_filter": "סינון אתרים למבוגרים",
            "ios_deny_in_app_purchases": "חסימת רכישות בתוך אפליקציות",
            "ios_deny_explicit_content": "חסימת תוכן בוטה (מוזיקה, ספרים, פודקאסטים)",
            "ios_only": "רק באייפון",
            "device_states": "מכשיר",
            "daily_limit_add": "הוסף מגבלה",
            "warning_title": "{1}",
            "settings": "הגדרות",
            "change_admin_password": "שינוי סיסמת מנהל",
            "saved": "נשמר",
            "timer_error": "Apple לא קיבלה את הטיימר: {1}",
            "schedule_error": "Apple לא קיבלה את לוח הזמנים: {1}",
            "minutes_label": "דקות",
            "wrong_password": "סיסמה שגויה",
            "intent_activate": "הפעלת פרופיל",
            "intent_profile": "פרופיל",
            "intent_minutes": "דקות (0 — עד שמסיימים)",
            "intent_lock": "לחסום הכול בסוף הזמן",
            "lifted_now": "מבוטל כרגע",
            "allowed_to_lift": "הגבלות כלליות שמותר לך לבטל",
            "shortcut_ios_desc": "באפליקציית קיצורים (Shortcuts) מופיעה הפעולה \"הפעלת פרופיל\". אפשר לבחור בה פרופיל ומשך, ולהוסיף אותה למסך הבית.",
            "lift": "בטל",
        ],
        "en": [
            "setup_title": "First-time setup",
            "setup_child": "A child's device",
            "setup_child_desc": "The child is in your Family Sharing. A parent approves, and the child then cannot delete the app or sign out of iCloud.",
            "setup_individual": "Limiting myself",
            "setup_individual_desc": "On your own device. Apple lets the owner remove the app at any time, so this is a limit you take on, not a lock.",
            "setup_password": "Choose an admin password",
            "authorization_failed": "Authorization failed. Make sure the device is signed in to iCloud and, for a child's device, is in Family Sharing.",
            "general_restrictions": "General restrictions",
            "general_restrictions_desc": "Apply whatever profile is on.",
            "blocked_apps": "Blocked apps and sites",
            "choose_apps": "Choose apps and sites",
            "apps_chosen": "Chosen: {1} apps, {2} categories, {3} sites",
            "lockout_title": "The device is locked",
            "lockout_desc": "The profile's time is up. Every app is blocked until the admin enters the password.",
            "end_action_lock_ios": "The restrictions come off and every app is blocked until the admin password",
            "inherent": "Already so on iPhone",
            "unsupported": "Not possible on iPhone",
            "reason_no_setting": "Screen Time has no such setting",
            "reason_block_the_app": "Block the Messages app in the blocked apps instead",
            "reason_profile_wifi": "An iPhone never shows the password of a network a profile installed",
            "reason_no_beam": "An iPhone has no Android Beam",
            "reason_app_store_only": "An iPhone installs apps only from the App Store (outside the EU)",
            "reason_no_quick_switch": "An iPhone has no such quick switch",
            "reason_one_user": "An iPhone has a single user and no work profile",
            "reason_no_overlays": "iPhone apps cannot draw over other apps",
            "reason_no_easter_eggs": "An iPhone has no hidden games in its settings",
            "reason_no_error_dialogs": "iOS shows no app error dialogs",
            "reason_no_safe_mode": "An iPhone has no safe mode",
            "ios_web_filter": "Filter adult websites",
            "ios_deny_in_app_purchases": "Block in-app purchases",
            "ios_deny_explicit_content": "Block explicit content (music, books, podcasts)",
            "ios_only": "iPhone only",
            "device_states": "Device",
            "daily_limit_add": "Add a limit",
            "warning_title": "{1}",
            "settings": "Settings",
            "change_admin_password": "Change admin password",
            "saved": "Saved",
            "timer_error": "Apple did not accept the timer: {1}",
            "schedule_error": "Apple did not accept the schedule: {1}",
            "minutes_label": "Minutes",
            "wrong_password": "Wrong password",
            "intent_activate": "Turn on a profile",
            "intent_profile": "Profile",
            "intent_minutes": "Minutes (0 — until ended)",
            "intent_lock": "Block everything when the time is up",
            "lifted_now": "Lifted now",
            "allowed_to_lift": "General restrictions you may lift",
            "shortcut_ios_desc": "The Shortcuts app offers the action \"Turn on a profile\". Choose a profile and how long, and add it to the home screen.",
            "lift": "Lift",
        ],
    ]
}
