// Package restrictions translates the Android app's restrictions into Apple's.
//
// Every restriction the Android app offers has an entry here, and the tests fail for one that
// does not: a restriction added on Android has to be decided for iPhone before the build passes.
// An entry is one of three things:
//
//   - Mapped: the iPhone settings that do the same thing, as keys of Apple's Restrictions
//     payload (com.apple.applicationaccess). Whether a key needs a supervised device and from
//     which iOS version it works is not written here; it is read from Apple's own schema in
//     data/, so it cannot be wrong by hand.
//   - Inherent: an iPhone already behaves this way, so there is nothing to send.
//   - Unsupported: an iPhone cannot be made to, and the reason why.
package restrictions

// Setting is one key of the Restrictions payload and the value that blocks.
type Setting struct {
	Key   string
	Value bool
}

// Rule is what one Android restriction becomes on an iPhone.
type Rule struct {
	Settings []Setting
	// AppList: the key is an app, which goes into the payload's blocked app lists
	AppList bool
	// Inherent: why there is nothing to send
	Inherent string
	// Unsupported: why it cannot be done
	Unsupported string
	// Note: how a mapped rule differs from Android, shown beside it
	Note string
}

// Supported reports whether the rule does anything on an iPhone, by settings or because the
// iPhone already behaves that way.
func (r Rule) Supported() bool { return r.Unsupported == "" }

func off(keys ...string) []Setting {
	settings := make([]Setting, len(keys))
	for i, k := range keys {
		settings[i] = Setting{k, false}
	}
	return settings
}

func on(key string) Setting { return Setting{key, true} }

const (
	oneUser   = "An iPhone has a single user and no work profile"
	wifiList  = "iOS cannot stop Wi-Fi changes without a fixed list of allowed networks, which is a separate Wi-Fi payload"
	noSetting = "iOS has no setting for this that a management server can lock"
)

// UserRestrictions is keyed by the Android restriction's value, as the profiles store it.
var UserRestrictions = map[string]Rule{
	// Network
	"no_config_mobile_networks": {Settings: off("allowCellularPlanModification", "allowAppCellularDataModification")},
	"no_config_wifi":            {Unsupported: wifiList},
	"no_data_roaming":           {Unsupported: "Roaming is a setting a management server can switch, not lock"},
	"no_cellular_2g":            {Unsupported: noSetting},
	"no_ultra_wideband_radio":   {Unsupported: noSetting},
	"no_add_wifi_config":        {Unsupported: wifiList},
	"no_change_wifi_state":      {Settings: []Setting{on("forceWiFiPowerOn")}, Note: "Wi-Fi is kept on"},
	"no_wifi_direct":            {Settings: off("allowAirDrop"), Note: "AirDrop is the iPhone's direct Wi-Fi sharing"},
	"no_wifi_tethering": {Settings: off("allowPersonalHotspotModification"),
		Note: "The hotspot stays as it is now; if it is off, it cannot be turned on"},
	"no_sharing_admin_configured_wifi": {Inherent: "The password of a network installed by a profile is never shown or shared"},
	"no_network_reset":                 {Unsupported: noSetting},
	"no_config_tethering":              {Settings: off("allowPersonalHotspotModification")},
	// Not in the app's list, but in its guest template
	"no_config_bluetooth":         {Settings: off("allowBluetoothModification")},
	"no_config_vpn":               {Settings: off("allowVPNCreation")},
	"disallow_config_private_dns": {Unsupported: "Private DNS is set by a DNS settings payload, not locked by a restriction"},
	"no_airplane_mode":            {Unsupported: noSetting},
	"no_config_cell_broadcasts":   {Unsupported: noSetting},
	"no_sms":                      {Settings: off("allowChat"), Note: "Only iMessage; plain text messages still work"},
	"no_outgoing_calls":           {Unsupported: noSetting},
	"no_sim_globally":             {Settings: off("allowESIMModification")},
	"no_thread_network":           {Unsupported: noSetting},

	// Connectivity
	"no_bluetooth": {Unsupported: "Bluetooth cannot be turned off by a management server, only kept as it is (see Bluetooth settings)"},
	"no_bluetooth_sharing": {Settings: off("allowAirDrop"),
		Note: "AirDrop is how an iPhone shares over Bluetooth"},
	"no_share_location":                 {Settings: off("allowFindMyFriends", "allowFindMyFriendsModification")},
	"no_config_location":                {Unsupported: noSetting},
	"no_near_field_communication_radio": {Settings: off("allowNFC")},
	"no_outgoing_beam":                  {Inherent: "An iPhone has no Android Beam"},
	"no_usb_file_transfer":              {Settings: off("allowHostPairing", "allowFilesUSBDriveAccess")},
	"no_physical_media":                 {Settings: off("allowFilesUSBDriveAccess")},
	"no_printing":                       {Settings: off("allowAirPrint")},

	// Applications
	"no_install_apps": {Settings: off("allowAppInstallation", "allowMarketplaceAppInstallation",
		"allowWebDistributionAppInstallation")},
	"no_install_unknown_sources_globally": {Settings: off("allowEnterpriseAppTrust",
		"allowMarketplaceAppInstallation", "allowWebDistributionAppInstallation")},
	"no_install_unknown_sources": {Settings: off("allowEnterpriseAppTrust",
		"allowMarketplaceAppInstallation", "allowWebDistributionAppInstallation")},
	"no_uninstall_apps": {Settings: off("allowAppRemoval")},
	"no_control_apps":   {Unsupported: noSetting},
	"disallow_config_default_apps": {Settings: off("allowDefaultBrowserModification",
		"allowDefaultCallingAppModification", "allowDefaultMessagingAppModification")},

	// Media
	"no_config_brightness":       {Unsupported: noSetting},
	"no_config_screen_timeout":   {Unsupported: "Auto-Lock can be given a maximum by a passcode payload, not locked"},
	"no_ambient_display":         {Unsupported: noSetting},
	"no_adjust_volume":           {Unsupported: noSetting},
	"no_unmute_microphone":       {Unsupported: noSetting},
	"disallow_camera_toggle":     {Inherent: "An iPhone has no quick switch for the camera"},
	"disallow_microphone_toggle": {Inherent: "An iPhone has no quick switch for the microphone"},

	// Users
	"no_add_user":                 {Inherent: oneUser},
	"no_remove_user":              {Inherent: oneUser},
	"no_user_switch":              {Inherent: oneUser},
	"no_add_managed_profile":      {Inherent: oneUser},
	"no_remove_managed_profile":   {Inherent: oneUser},
	"no_add_private_profile":      {Inherent: oneUser},
	"no_set_user_icon":            {Inherent: oneUser},
	"no_cross_profile_copy_paste": {Settings: []Setting{on("requireManagedPasteboard")}},
	"no_sharing_into_profile":     {Settings: off("allowOpenFromUnmanagedToManaged")},
	"no_unified_password":         {Inherent: oneUser},

	// Other
	"no_autofill":             {Settings: off("allowPasswordAutoFill")},
	"no_config_credentials":   {Settings: off("allowUIConfigurationProfileInstallation")},
	"no_content_capture":      {Unsupported: noSetting},
	"no_content_suggestions":  {Unsupported: noSetting},
	"no_assist_content":       {Unsupported: noSetting},
	"no_create_windows":       {Inherent: "iPhone apps cannot draw over other apps"},
	"no_set_wallpaper":        {Settings: off("allowWallpaperModification")},
	"no_grant_admin":          {Settings: off("allowUIConfigurationProfileInstallation"), Note: "No new configuration profiles can be installed"},
	"no_fun":                  {Inherent: "An iPhone has no hidden games in its settings"},
	"no_modify_accounts":      {Settings: off("allowAccountModification")},
	"no_config_locale":        {Unsupported: noSetting},
	"no_config_date_time":     {Settings: []Setting{on("forceAutomaticDateAndTime")}},
	"no_system_error_dialogs": {Inherent: "iOS shows no app error dialogs"},
	"no_factory_reset":        {Settings: off("allowEraseContentAndSettings")},
	"no_safe_boot":            {Inherent: "An iPhone has no safe mode"},
	"no_debugging_features":   {Settings: off("allowHostPairing"), Note: "No computer can pair with the device"},
}

// DeviceStates is keyed by the Android app's DeviceState keys.
var DeviceStates = map[string]Rule{
	"camera":         {Settings: off("allowCamera")},
	"screen_capture": {Settings: off("allowScreenShot", "allowRemoteScreenObservation")},
	"status_bar":     {Unsupported: "No app or server can hide the iPhone's status bar"},
	"master_volume":  {Unsupported: noSetting},
}

// BlockKinds is keyed by the Android app's BlockKind names. The two keyed kinds look their keys
// up in the tables above.
var BlockKinds = map[string]Rule{
	"Hidden": {AppList: true},
	"Suspended": {AppList: true,
		Note: "An iPhone cannot pause an app; it is hidden and cannot be opened, the same as hiding"},
	"UninstallBlocked": {Unsupported: "Removing apps can only be blocked for all apps at once (the uninstall restriction)"},
	"Ucd":              {Unsupported: "An iPhone has no per-app setting like this"},
	"Mdd":              {Unsupported: "Cellular data per app can only be kept as the user set it, not switched off"},
	"UserRestriction":  {},
	"DeviceState":      {},
}

// Lookup finds the rule for one Android block.
func Lookup(kind, key string) (Rule, bool) {
	switch kind {
	case "UserRestriction":
		r, ok := UserRestrictions[key]
		return r, ok
	case "DeviceState":
		r, ok := DeviceStates[key]
		return r, ok
	}
	r, ok := BlockKinds[kind]
	return r, ok
}

// App list keys, the current name and the one iOS 9.3 to 14 read.
var appListKeys = []string{"blockedAppBundleIDs", "blacklistedAppBundleIDs"}

// Block is one restriction as the profiles store it.
type Block struct {
	Kind string
	Key  string
}

// Payload builds the contents of a Restrictions payload for blocks. Restrictions merge towards
// the stricter value when several profiles are installed, so the general restrictions and the
// active profile's are sent as two payloads rather than combined here.
//
// It returns the payload keys and the blocks that have no iPhone equivalent.
func Payload(blocks []Block) (map[string]any, []Block) {
	payload := map[string]any{}
	var apps []string
	var skipped []Block
	for _, b := range blocks {
		rule, ok := Lookup(b.Kind, b.Key)
		if !ok || !rule.Supported() {
			skipped = append(skipped, b)
			continue
		}
		if rule.AppList {
			apps = append(apps, b.Key)
		}
		for _, s := range rule.Settings {
			payload[s.Key] = s.Value
		}
	}
	if len(apps) > 0 {
		for _, k := range appListKeys {
			payload[k] = apps
		}
	}
	return payload, skipped
}
