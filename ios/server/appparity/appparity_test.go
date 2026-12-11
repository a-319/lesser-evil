package appparity

import (
	"encoding/json"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"slices"
	"sort"
	"strings"
	"testing"

	"github.com/a-319/lesser-evil/ios/server/internal/kotlin"
)

func appDir() string {
	_, here, _, _ := runtime.Caller(0)
	return filepath.Join(filepath.Dir(here), "../../app")
}

func readSwift(t *testing.T, rel string) string {
	t.Helper()
	b, err := os.ReadFile(filepath.Join(appDir(), rel))
	if err != nil {
		t.Fatal(err)
	}
	return string(b)
}

func allSwift(t *testing.T) map[string]string {
	t.Helper()
	files := map[string]string{}
	err := filepath.Walk(appDir(), func(path string, info os.FileInfo, err error) error {
		if err == nil && strings.HasSuffix(path, ".swift") {
			b, _ := os.ReadFile(path)
			rel, _ := filepath.Rel(appDir(), path)
			files[rel] = string(b)
		}
		return err
	})
	if err != nil || len(files) < 10 {
		t.Fatalf("reading the app's Swift sources: %v (%d files)", err, len(files))
	}
	return files
}

// The restriction values the Android app offers, in its list and its templates
func androidRestrictions(t *testing.T) []string {
	t.Helper()
	values, err := kotlin.AndroidValues()
	if err != nil {
		t.Fatal(err)
	}
	var keys []string
	for _, file := range []string{"UserRestrictionsRepository.kt", "Profiles.kt"} {
		src, err := kotlin.Read(file)
		if err != nil {
			t.Fatal(err)
		}
		for _, m := range regexp.MustCompile(`UserManager\.(DISALLOW_[A-Z0-9_]+)`).FindAllStringSubmatch(src, -1) {
			v, ok := values[m[1]]
			if !ok {
				t.Fatalf("%s has no value in ios/server/restrictions/data", m[1])
			}
			keys = append(keys, v)
		}
	}
	return keys
}

func catalogKeys(t *testing.T) map[string]string {
	t.Helper()
	keys := map[string]string{}
	for _, m := range regexp.MustCompile(`(?m)^\s*"([a-z0-9_]+)": \.(mapped|inherent|unsupported)`).
		FindAllStringSubmatch(readSwift(t, "Shared/Catalog.swift"), -1) {
		keys[m[1]] = m[2]
	}
	if len(keys) < 60 {
		t.Fatalf("found only %d entries in Catalog.swift; has its one-entry-per-line format changed?", len(keys))
	}
	return keys
}

func TestEveryAndroidRestrictionIsDecided(t *testing.T) {
	keys := catalogKeys(t)
	for _, k := range androidRestrictions(t) {
		if _, ok := keys[k]; !ok {
			t.Errorf("Android restriction %q has no entry in ios/app/Shared/Catalog.swift: map it to a Screen Time setting, or mark it .inherent or .unsupported with a reason", k)
		}
	}
	src, _ := kotlin.Read("PolicyGateway.kt")
	body := src[strings.Index(src, "enum class DeviceState"):]
	for _, m := range regexp.MustCompile(`[A-Z][A-Za-z]+\("([a-z_]+)"\)`).FindAllStringSubmatch(body[:strings.Index(body, ";")], -1) {
		if _, ok := keys[m[1]]; !ok {
			t.Errorf("Android device state %q has no entry in Catalog.swift", m[1])
		}
	}
}

func TestNoStrayCatalogEntries(t *testing.T) {
	known := map[string]bool{"camera": true, "screen_capture": true, "status_bar": true, "master_volume": true}
	for _, k := range androidRestrictions(t) {
		known[k] = true
	}
	var stray []string
	for k := range catalogKeys(t) {
		if !known[k] && !strings.HasPrefix(k, "ios_") {
			stray = append(stray, k)
		}
	}
	sort.Strings(stray)
	if len(stray) > 0 {
		t.Errorf("Catalog.swift has entries Android does not (only ios_ keys may be the app's own): %v", stray)
	}
}

// The raw values of a Swift String enum, in order
func swiftEnum(t *testing.T, src, name string) []string {
	t.Helper()
	start := strings.Index(src, "enum "+name+": String")
	if start < 0 {
		t.Fatalf("enum %s not found", name)
	}
	body := src[start:]
	body = body[:strings.Index(body, "\n}")]
	var out []string
	for _, m := range regexp.MustCompile(`case [a-zA-Z]+ = "([A-Za-z]+)"`).FindAllStringSubmatch(body, -1) {
		out = append(out, m[1])
	}
	return out
}

func TestEnumsMatchAndroid(t *testing.T) {
	model := readSwift(t, "Shared/Model.swift")
	profiles, err := kotlin.Read("Profiles.kt")
	if err != nil {
		t.Fatal(err)
	}
	for kotlinName, swiftName := range map[string]string{
		"EndRule": "EndRule", "EndAction": "EndAction", "ActivationSource": "ActivationSource",
		"ProfileTemplate": "ProfileTemplate",
	} {
		theirs := kotlin.EnumEntries(profiles, kotlinName)
		ours := swiftEnum(t, model, swiftName)
		if len(theirs) == 0 || !slices.Equal(theirs, ours) {
			t.Errorf("%s: Android has %v, the iPhone app %v. Port the change to ios/app/Shared/Model.swift", kotlinName, theirs, ours)
		}
	}
}

func TestTemplatesMatchAndroid(t *testing.T) {
	model := readSwift(t, "Shared/Model.swift")
	profiles, _ := kotlin.Read("Profiles.kt")
	values, _ := kotlin.AndroidValues()
	kt := profiles[strings.Index(profiles, "val blocks: List<StoredBlock> get()"):]
	kt = kt[:strings.Index(kt, "}.map")]
	for _, tm := range []string{"YoungChild", "Teen", "Guest"} {
		branch := kt[strings.Index(kt, tm+" -> listOf("):]
		branch = branch[:strings.Index(branch, ")\n")]
		var theirs []string
		for _, m := range regexp.MustCompile(`UserManager\.(DISALLOW_[A-Z0-9_]+)`).FindAllStringSubmatch(branch, -1) {
			theirs = append(theirs, values[m[1]])
		}
		swiftCase := "case ." + strings.ToLower(tm[:1]) + tm[1:] + ": return ["
		sw := model[strings.Index(model, swiftCase)+len(swiftCase):]
		sw = sw[:strings.Index(sw, "]")]
		var ours []string
		for _, m := range regexp.MustCompile(`"([a-z0-9_]+)"`).FindAllStringSubmatch(sw, -1) {
			ours = append(ours, m[1])
		}
		if !slices.Equal(theirs, ours) {
			t.Errorf("template %s: Android has %v, the iPhone app %v", tm, theirs, ours)
		}
	}
}

// Every string the app names exists, in Hebrew and in English: from the Android texts the
// server generates, or the app's own
func TestEveryStringExists(t *testing.T) {
	var texts struct {
		Strings map[string]map[string]string `json:"strings"`
	}
	_, here, _, _ := runtime.Caller(0)
	b, err := os.ReadFile(filepath.Join(filepath.Dir(here), "../texts/data/texts.json"))
	if err != nil || json.Unmarshal(b, &texts) != nil {
		t.Fatal("reading texts.json", err)
	}
	textsSwift := readSwift(t, "Shared/Texts.swift")
	own := map[string]map[string]bool{"iw": {}, "en": {}}
	for _, lang := range []string{"iw", "en"} {
		start := strings.Index(textsSwift, `"`+lang+`": [`)
		block := textsSwift[start:]
		block = block[:strings.Index(block, "\n        ],")]
		for _, m := range regexp.MustCompile(`(?m)^\s*"([a-z0-9_]+)": "`).FindAllStringSubmatch(block, -1) {
			own[lang][m[1]] = true
		}
	}
	for k := range own["iw"] {
		if !own["en"][k] {
			t.Errorf("own string %q has Hebrew but no English", k)
		}
	}
	for k := range own["en"] {
		if !own["iw"][k] {
			t.Errorf("own string %q has English but no Hebrew", k)
		}
	}
	has := func(name string) bool {
		_, a := texts.Strings["en"][name]
		_, b := texts.Strings["en"][name+"#other"]
		return a || b || (own["iw"][name] && own["en"][name])
	}
	// Literal names passed to Texts.t / Texts.plural, the reasons in the catalog, and the
	// names built from a rule or template
	var names []string
	for file, src := range allSwift(t) {
		for _, m := range regexp.MustCompile(`Texts\.(?:t|plural)\("([a-z0-9_]+)"\s*[,)]`).FindAllStringSubmatch(src, -1) {
			names = append(names, file+": "+m[1])
		}
		for _, m := range regexp.MustCompile(`Texts\.t\([^()]*\? "([a-z0-9_]+)" : "([a-z0-9_]+)"`).FindAllStringSubmatch(src, -1) {
			names = append(names, file+": "+m[1], file+": "+m[2])
		}
		for _, m := range regexp.MustCompile(`\.(?:inherent|unsupported)\("([a-z0-9_]+)"\)`).FindAllStringSubmatch(src, -1) {
			names = append(names, file+": "+m[1])
		}
	}
	for _, r := range []string{"admin", "password", "anyone", "strict"} {
		names = append(names, "end rules: end_rule_"+r, "end rules: end_rule_"+r+"_desc")
	}
	for _, tm := range []string{"empty", "young_child", "teen", "guest"} {
		names = append(names, "templates: template_"+tm, "templates: template_"+tm+"_desc")
	}
	if len(names) < 50 {
		t.Fatalf("found only %d string names in the app; has Texts.t changed?", len(names))
	}
	for _, n := range names {
		_, name, _ := strings.Cut(n, ": ")
		if !has(name) {
			t.Errorf("%s: no string %q in the Android texts or Texts.swift (both languages)", strings.Split(n, ":")[0], name)
		}
	}
}
