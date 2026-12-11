package texts

import (
	"encoding/xml"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"

	"github.com/a-319/lesser-evil/ios/server/internal/kotlin"
)

// Languages taken from the app, by the folder their strings are in
var languages = map[string]string{"en": "values", "iw": "values-iw"}

// uiPrefixes and uiNames pick the strings the server's pages use, beyond the restriction labels
var uiPrefixes = []string{"profile_", "end_rule_", "template_", "end_action_", "block_label_"}

var uiNames = []string{
	"active_profile", "no_profile", "no_profile_general", "add_time", "end_profile", "time_left",
	"for_how_long", "until_ended", "minutes", "when_time_ends", "choose_profile",
	"choose_profile_desc", "profiles_intro", "general_block_permissions", "active_now",
	"has_password", "has_schedule", "new_profile", "start_from", "copy_of_profile", "activate_now",
	"change", "who_can_end", "shortcut", "create_shortcut", "schedule", "schedule_desc",
	"add_time_window", "every_day", "on_which_days", "from_time", "until_time", "may_lift",
	"duplicate", "delete_profile_confirm", "general_blocks_desc", "general_blocks_empty",
	"general_blocks_password_hint", "nobody_may_lift", "may_lift_list", "password",
	"confirm_password", "minimum_length_4", "set", "remove", "delete", "cancel", "confirm",
	"create", "close", "activate", "profiles", "profile", "disable_cam", "disable_screen_capture",
	"disable_status_bar", "master_mute", "user_restriction", "applications", "enter_as_user",
	"unlock", "my_profile", "manage_profiles", "app_name", "failed", "permission_denied", "minutes_n", "minutes_a_day",
	// Used by the iPhone app
	"add_time_not_allowed", "has_app_limits", "daily_app_limits", "daily_app_limits_desc", "password_in_use",
}

// DeviceStateLabels names the string of each device state, as the app's screens do
var DeviceStateLabels = map[string]string{
	"camera": "disable_cam", "screen_capture": "disable_screen_capture",
	"status_bar": "disable_status_bar", "master_volume": "master_mute",
}

// Generate reads the texts from the Android app's sources.
func Generate() (*Texts, error) {
	src, err := kotlin.Read("UserRestrictionsRepository.kt")
	if err != nil {
		return nil, err
	}
	values, err := kotlin.AndroidValues()
	if err != nil {
		return nil, err
	}
	t := &Texts{Labels: map[string]string{}, Strings: map[string]map[string]string{}}
	wanted := map[string]bool{}
	for _, n := range uiNames {
		wanted[n] = true
	}
	for _, n := range DeviceStateLabels {
		wanted[n] = true
	}
	entry := regexp.MustCompile("Restriction\\(UserManager\\.(DISALLOW_[A-Z0-9_]+),\\s*R\\.string\\.`?([a-z0-9_]+)`?")
	titles := map[string]string{}
	for _, m := range regexp.MustCompile(`(?m)^\s*([A-Z][a-z]+)\(R\.string\.([a-z0-9_]+),`).FindAllStringSubmatch(src[strings.Index(src, "enum class UserRestrictionCategory"):], -1) {
		titles[strings.ToLower(m[1])] = m[2]
	}
	for _, list := range regexp.MustCompile(`(?s)val ([a-z]+) = listOf\((.*?)\n    \)`).FindAllStringSubmatch(src, -1) {
		cat := Category{ID: list[1], Title: titles[list[1]]}
		if cat.Title == "" {
			return nil, fmt.Errorf("no title for the category %s", list[1])
		}
		wanted[cat.Title] = true
		for _, m := range entry.FindAllStringSubmatch(list[2], -1) {
			value, ok := values[m[1]]
			if !ok {
				return nil, fmt.Errorf("%s has no value in restrictions/data", m[1])
			}
			cat.Restrictions = append(cat.Restrictions, value)
			t.Labels[value] = m[2]
			wanted[m[2]] = true
		}
		t.Categories = append(t.Categories, cat)
	}
	if len(t.Categories) != 6 {
		return nil, fmt.Errorf("found %d categories in UserRestrictionsRepository.kt", len(t.Categories))
	}
	res := filepath.Join(kotlin.SourceDir(), "../../../res")
	for lang, dir := range languages {
		all, err := readStrings(filepath.Join(res, dir, "strings.xml"))
		if err != nil {
			return nil, err
		}
		picked := map[string]string{}
		for name, text := range all {
			base, _, _ := strings.Cut(name, "#") // a plural's forms go with its name
			if wanted[base] || hasPrefix(base) {
				picked[name] = text
			}
		}
		t.Strings[lang] = picked
	}
	for name := range wanted {
		_, single := t.Strings["en"][name]
		_, plural := t.Strings["en"][name+"#other"]
		if !single && !plural {
			return nil, fmt.Errorf("the app has no string %q", name)
		}
	}
	return t, nil
}

func hasPrefix(name string) bool {
	for _, p := range uiPrefixes {
		if strings.HasPrefix(name, p) {
			return true
		}
	}
	return false
}

// readStrings reads a strings.xml, undoing Android's escapes and turning its placeholders
// (%1$s, %d) into {1}, {2} for the pages.
func readStrings(path string) (map[string]string, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	var doc struct {
		Strings []struct {
			Name string `xml:"name,attr"`
			Text string `xml:",chardata"`
		} `xml:"string"`
		Plurals []struct {
			Name  string `xml:"name,attr"`
			Items []struct {
				Quantity string `xml:"quantity,attr"`
				Text     string `xml:",chardata"`
			} `xml:"item"`
		} `xml:"plurals"`
	}
	if err := xml.NewDecoder(f).Decode(&doc); err != nil {
		return nil, fmt.Errorf("%s: %w", path, err)
	}
	out := map[string]string{}
	for _, s := range doc.Strings {
		out[s.Name] = unescape(s.Text)
	}
	for _, p := range doc.Plurals {
		for _, item := range p.Items {
			out[p.Name+"#"+item.Quantity] = unescape(item.Text)
		}
	}
	return out, nil
}

var placeholder = regexp.MustCompile(`%(\d)\$[sd]|%[sd]`)

func unescape(s string) string {
	s = strings.NewReplacer(`\'`, `'`, `\"`, `"`, `\n`, "\n", `\@`, `@`, `\?`, `?`).Replace(s)
	s = strings.TrimSpace(s)
	n := 0
	return placeholder.ReplaceAllStringFunc(s, func(m string) string {
		if sub := placeholder.FindStringSubmatch(m); sub[1] != "" {
			return "{" + sub[1] + "}"
		}
		n++
		return fmt.Sprintf("{%d}", n)
	})
}

// SortedKeys is for stable output
func SortedKeys[V any](m map[string]V) []string {
	keys := make([]string, 0, len(m))
	for k := range m {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	return keys
}
