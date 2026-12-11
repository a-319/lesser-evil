import ManagedSettings

/// What one Android restriction does in the iPhone app, which enforces through Screen Time
/// (ManagedSettings) rather than MDM. Every restriction the Android app offers has an entry; the
/// server's tests (ios/server/appparity) read this file's keys and fail for a missing one.
///
/// Keep one entry per line, starting with its quoted key: the test reads them that way.
enum Support {
    /// Sets the Screen Time settings that do the same thing
    case mapped((ManagedSettingsStore) -> Void)
    /// An iPhone already behaves this way; the text key says why
    case inherent(String)
    /// Screen Time cannot do this; the text key says why
    case unsupported(String)

    var isMapped: Bool { if case .mapped = self { return true }; return false }
}

enum Catalog {
    static let entries: [String: Support] = [
        // Network
        "no_config_mobile_networks": .mapped { $0.cellular.lockCellularPlan = true; $0.cellular.lockAppCellularData = true },
        "no_config_wifi": .unsupported("reason_no_setting"),
        "no_data_roaming": .unsupported("reason_no_setting"),
        "no_cellular_2g": .unsupported("reason_no_setting"),
        "no_ultra_wideband_radio": .unsupported("reason_no_setting"),
        "no_add_wifi_config": .unsupported("reason_no_setting"),
        "no_change_wifi_state": .unsupported("reason_no_setting"),
        "no_wifi_direct": .unsupported("reason_no_setting"),
        "no_wifi_tethering": .unsupported("reason_no_setting"),
        "no_sharing_admin_configured_wifi": .inherent("reason_profile_wifi"),
        "no_network_reset": .unsupported("reason_no_setting"),
        "no_config_tethering": .unsupported("reason_no_setting"),
        "no_config_vpn": .unsupported("reason_no_setting"),
        "disallow_config_private_dns": .unsupported("reason_no_setting"),
        "no_airplane_mode": .unsupported("reason_no_setting"),
        "no_config_cell_broadcasts": .unsupported("reason_no_setting"),
        "no_sms": .unsupported("reason_block_the_app"),
        "no_outgoing_calls": .unsupported("reason_no_setting"),
        "no_sim_globally": .mapped { $0.cellular.lockESIM = true },
        "no_thread_network": .unsupported("reason_no_setting"),

        // Connectivity
        "no_bluetooth": .unsupported("reason_no_setting"),
        "no_bluetooth_sharing": .unsupported("reason_no_setting"),
        "no_share_location": .unsupported("reason_no_setting"),
        "no_config_location": .unsupported("reason_no_setting"),
        "no_near_field_communication_radio": .unsupported("reason_no_setting"),
        "no_outgoing_beam": .inherent("reason_no_beam"),
        "no_usb_file_transfer": .unsupported("reason_no_setting"),
        "no_physical_media": .unsupported("reason_no_setting"),
        "no_printing": .unsupported("reason_no_setting"),
        "no_config_bluetooth": .unsupported("reason_no_setting"),

        // Applications
        "no_install_apps": .mapped { $0.application.denyAppInstallation = true },
        "no_install_unknown_sources_globally": .inherent("reason_app_store_only"),
        "no_install_unknown_sources": .inherent("reason_app_store_only"),
        "no_uninstall_apps": .mapped { $0.application.denyAppRemoval = true },
        "no_control_apps": .unsupported("reason_no_setting"),
        "disallow_config_default_apps": .unsupported("reason_no_setting"),

        // Media
        "no_config_brightness": .unsupported("reason_no_setting"),
        "no_config_screen_timeout": .unsupported("reason_no_setting"),
        "no_ambient_display": .unsupported("reason_no_setting"),
        "no_adjust_volume": .unsupported("reason_no_setting"),
        "no_unmute_microphone": .unsupported("reason_no_setting"),
        "disallow_camera_toggle": .inherent("reason_no_quick_switch"),
        "disallow_microphone_toggle": .inherent("reason_no_quick_switch"),

        // Users
        "no_add_user": .inherent("reason_one_user"),
        "no_remove_user": .inherent("reason_one_user"),
        "no_user_switch": .inherent("reason_one_user"),
        "no_add_managed_profile": .inherent("reason_one_user"),
        "no_remove_managed_profile": .inherent("reason_one_user"),
        "no_add_private_profile": .inherent("reason_one_user"),
        "no_set_user_icon": .inherent("reason_one_user"),
        "no_cross_profile_copy_paste": .inherent("reason_one_user"),
        "no_sharing_into_profile": .inherent("reason_one_user"),
        "no_unified_password": .inherent("reason_one_user"),

        // Other
        "no_autofill": .mapped { $0.safari.denyAutoFill = true },
        "no_config_credentials": .unsupported("reason_no_setting"),
        "no_content_capture": .unsupported("reason_no_setting"),
        "no_content_suggestions": .unsupported("reason_no_setting"),
        "no_assist_content": .mapped { $0.siri.denySiri = true },
        "no_create_windows": .inherent("reason_no_overlays"),
        "no_set_wallpaper": .unsupported("reason_no_setting"),
        "no_grant_admin": .unsupported("reason_no_setting"),
        "no_fun": .inherent("reason_no_easter_eggs"),
        "no_modify_accounts": .mapped { $0.account.lockAccounts = true },
        "no_config_locale": .unsupported("reason_no_setting"),
        "no_config_date_time": .mapped { $0.dateAndTime.requireAutomaticDateAndTime = true },
        "no_system_error_dialogs": .inherent("reason_no_error_dialogs"),
        "no_factory_reset": .unsupported("reason_no_setting"),
        "no_safe_boot": .inherent("reason_no_safe_mode"),
        "no_debugging_features": .unsupported("reason_no_setting"),

        // Device states (the Android app's DeviceState keys)
        "camera": .unsupported("reason_no_setting"),
        "screen_capture": .unsupported("reason_no_setting"),
        "status_bar": .unsupported("reason_no_setting"),
        "master_volume": .unsupported("reason_no_setting"),

        // Only on iPhone: what Screen Time offers that Android's list has no entry for
        "ios_web_filter": .mapped { $0.webContent.blockedByFilter = .auto([], except: []) },
        "ios_deny_in_app_purchases": .mapped { $0.appStore.denyInAppPurchases = true },
        "ios_deny_explicit_content": .mapped { $0.media.denyExplicitContent = true },
    ]

    /// The device-state keys, shown in their own group
    static let deviceStates = ["camera", "screen_capture", "status_bar", "master_volume"]
    /// The restrictions only the iPhone app has
    static let iosOnly = ["ios_web_filter", "ios_deny_in_app_purchases", "ios_deny_explicit_content"]

    /// Sets every mapped restriction of keys on store
    static func apply(_ keys: some Sequence<String>, to store: ManagedSettingsStore) {
        for key in keys {
            if case .mapped(let set) = entries[key] { set(store) }
        }
    }
}
