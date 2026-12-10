package restrictions

import (
	"bufio"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"testing"
)

// The Android app's sources, relative to this package
const androidSrc = "../../../app/src/main/java/lesser/evil"

func readAndroid(t *testing.T, name string) string {
	t.Helper()
	b, err := os.ReadFile(filepath.Join(androidSrc, name))
	if err != nil {
		t.Fatalf("reading the Android source %s: %v", name, err)
	}
	return string(b)
}

// The value of every UserManager constant, taken from the Android framework
func androidValues(t *testing.T) map[string]string {
	t.Helper()
	f, err := os.Open("data/android-user-restrictions.txt")
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	values := map[string]string{}
	s := bufio.NewScanner(f)
	for s.Scan() {
		name, value, ok := strings.Cut(s.Text(), "=")
		if ok {
			values[name] = value
		}
	}
	return values
}

// The restrictions the Android app offers, by their values
func androidRestrictions(t *testing.T) []string {
	src := readAndroid(t, "UserRestrictionsRepository.kt")
	values := androidValues(t)
	var keys []string
	for _, m := range regexp.MustCompile(`UserManager\.(DISALLOW_[A-Z0-9_]+)`).FindAllStringSubmatch(src, -1) {
		v, ok := values[m[1]]
		if !ok {
			t.Errorf("%s is new to this list: add its value to data/android-user-restrictions.txt", m[1])
			continue
		}
		keys = append(keys, v)
	}
	if len(keys) < 50 {
		t.Fatalf("found only %d restrictions in UserRestrictionsRepository.kt; has its format changed?", len(keys))
	}
	// The templates may use restrictions the list does not show
	for _, m := range regexp.MustCompile(`UserManager\.(DISALLOW_[A-Z0-9_]+)`).FindAllStringSubmatch(readAndroid(t, "Profiles.kt"), -1) {
		if v, ok := values[m[1]]; ok {
			keys = append(keys, v)
		} else {
			t.Errorf("%s (Profiles.kt) is not in data/android-user-restrictions.txt", m[1])
		}
	}
	return keys
}

// The entries of a Kotlin enum class, by the first argument or the name
func kotlinEnum(t *testing.T, file, enum string, firstArg bool) []string {
	t.Helper()
	src := readAndroid(t, file)
	start := strings.Index(src, "enum class "+enum)
	if start < 0 {
		t.Fatalf("enum class %s not found in %s", enum, file)
	}
	body := src[strings.Index(src[start:], "{")+start+1:]
	if end := strings.Index(body, ";"); end >= 0 && end < strings.Index(body, "}") {
		body = body[:end]
	} else {
		body = body[:strings.Index(body, "}")]
	}
	var out []string
	re := regexp.MustCompile(`([A-Z][A-Za-z0-9]*)\s*(\(\s*"([^"]*)")?`)
	for _, m := range re.FindAllStringSubmatch(body, -1) {
		if firstArg {
			out = append(out, m[3])
		} else {
			out = append(out, m[1])
		}
	}
	return out
}

func TestEveryAndroidRestrictionIsDecided(t *testing.T) {
	for _, key := range androidRestrictions(t) {
		if _, ok := UserRestrictions[key]; !ok {
			t.Errorf("Android restriction %q has no iPhone decision in UserRestrictions: map it, or mark it Inherent or Unsupported with the reason", key)
		}
	}
}

func TestEveryDeviceStateIsDecided(t *testing.T) {
	for _, key := range kotlinEnum(t, "PolicyGateway.kt", "DeviceState", true) {
		if _, ok := DeviceStates[key]; !ok {
			t.Errorf("Android device state %q has no iPhone decision in DeviceStates", key)
		}
	}
}

func TestEveryBlockKindIsDecided(t *testing.T) {
	kinds := kotlinEnum(t, "PolicyGateway.kt", "BlockKind", false)
	if len(kinds) < 7 {
		t.Fatalf("found only %v in BlockKind", kinds)
	}
	for _, kind := range kinds {
		if _, ok := BlockKinds[kind]; !ok {
			t.Errorf("Android block kind %q has no iPhone decision in BlockKinds", kind)
		}
	}
}

// Nothing in the catalog for a restriction Android does not have: a typo would otherwise sit
// here unused while the real one is missing
func TestNoStrayEntries(t *testing.T) {
	known := map[string]bool{}
	for _, k := range androidRestrictions(t) {
		known[k] = true
	}
	var stray []string
	for k := range UserRestrictions {
		if !known[k] {
			stray = append(stray, k)
		}
	}
	sort.Strings(stray)
	if len(stray) > 0 {
		t.Errorf("not Android restrictions the app offers: %v", stray)
	}
}

func TestEveryRuleIsExactlyOneThing(t *testing.T) {
	check := func(name string, r Rule) {
		kinds := 0
		if len(r.Settings) > 0 || r.AppList {
			kinds++
		}
		if r.Inherent != "" {
			kinds++
		}
		if r.Unsupported != "" {
			kinds++
		}
		if kinds != 1 {
			t.Errorf("%s must be exactly one of mapped, inherent or unsupported", name)
		}
	}
	for k, r := range UserRestrictions {
		check(k, r)
	}
	for k, r := range DeviceStates {
		check(k, r)
	}
	for k, r := range BlockKinds {
		if k != "UserRestriction" && k != "DeviceState" {
			check(k, r)
		}
	}
}

// Every key the catalog sends is one Apple's schema has for iOS, and a boolean whose meaning
// matches the value: an "allow" key blocks when false, a "force" or "require" key when true
func TestSettingsMatchAppleSchema(t *testing.T) {
	keys, err := Schema()
	if err != nil {
		t.Fatal(err)
	}
	all := map[string]Rule{}
	for k, r := range UserRestrictions {
		all["restriction "+k] = r
	}
	for k, r := range DeviceStates {
		all["device state "+k] = r
	}
	for name, r := range all {
		for _, s := range r.Settings {
			info, ok := keys[s.Key]
			switch {
			case !ok:
				t.Errorf("%s: %s is not a Restrictions key", name, s.Key)
			case info.Introduced == "n/a":
				t.Errorf("%s: %s is not available on iOS", name, s.Key)
			case info.Removed != "":
				t.Errorf("%s: %s was removed in iOS %s", name, s.Key, info.Removed)
			case info.Type != "<boolean>":
				t.Errorf("%s: %s is %s, not a boolean", name, s.Key, info.Type)
			case strings.HasPrefix(s.Key, "allow") && s.Value:
				t.Errorf("%s: %s=true allows rather than blocks", name, s.Key)
			case (strings.HasPrefix(s.Key, "force") || strings.HasPrefix(s.Key, "require")) && !s.Value:
				t.Errorf("%s: %s=false does not enforce anything", name, s.Key)
			}
		}
	}
	for _, k := range appListKeys {
		if info, ok := keys[k]; !ok || info.Type != "<array>" {
			t.Errorf("app list key %s missing from the schema", k)
		}
	}
}

func TestPayload(t *testing.T) {
	payload, skipped := Payload([]Block{
		{"UserRestriction", "no_install_apps"},
		{"UserRestriction", "no_install_unknown_sources"},
		{"UserRestriction", "no_add_user"},
		{"UserRestriction", "no_bluetooth"},
		{"DeviceState", "camera"},
		{"Hidden", "com.google.ios.youtube"},
		{"Suspended", "com.supercell.clash"},
		{"Mdd", "com.example"},
	})
	want := map[string]any{
		"allowAppInstallation": false, "allowMarketplaceAppInstallation": false,
		"allowWebDistributionAppInstallation": false, "allowEnterpriseAppTrust": false,
		"allowCamera": false,
	}
	for k, v := range want {
		if payload[k] != v {
			t.Errorf("%s = %v, want %v", k, payload[k], v)
		}
	}
	apps, _ := payload["blockedAppBundleIDs"].([]string)
	if len(apps) != 2 || apps[0] != "com.google.ios.youtube" || apps[1] != "com.supercell.clash" {
		t.Errorf("blocked apps %v", apps)
	}
	if len(skipped) != 2 || skipped[0].Key != "no_bluetooth" || skipped[1].Kind != "Mdd" {
		t.Errorf("skipped %v", skipped)
	}
	if !(Rule{AppList: true}).NeedsSupervision() {
		t.Error("blocking apps needs supervision")
	}
	if UserRestrictions["no_config_date_time"].NeedsSupervision() != true || DeviceStates["camera"].NeedsSupervision() {
		t.Error("supervision is not read from the schema")
	}
}

func TestEveryReasonHasHebrew(t *testing.T) {
	check := func(name string, r Rule) {
		for _, text := range []string{r.Inherent, r.Unsupported, r.Note} {
			if text != "" && Hebrew[text] == "" {
				t.Errorf("%s: no Hebrew for %q; add it to hebrew.go", name, text)
			}
		}
	}
	for k, r := range UserRestrictions {
		check(k, r)
	}
	for k, r := range DeviceStates {
		check(k, r)
	}
	for k, r := range BlockKinds {
		check(k, r)
	}
}
