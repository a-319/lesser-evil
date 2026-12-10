package texts

import (
	"encoding/json"
	"testing"
)

func TestUpToDate(t *testing.T) {
	fresh, err := Generate()
	if err != nil {
		t.Fatal(err)
	}
	want, _ := json.MarshalIndent(fresh, "", "  ")
	got, _ := Load()
	have, _ := json.MarshalIndent(got, "", "  ")
	if string(want) != string(have) {
		t.Fatal("texts/data/texts.json is out of date with the Android app: run `go generate ./...` in ios/server")
	}
}

func TestUnescape(t *testing.T) {
	for in, want := range map[string]string{
		`The profile\'s restrictions`: "The profile's restrictions",
		`%1$s · %2$d min`:             "{1} · {2} min",
		`%d minutes`:                  "{1} minutes",
	} {
		if got := unescape(in); got != want {
			t.Errorf("%q: %q, want %q", in, got, want)
		}
	}
}

func TestHebrew(t *testing.T) {
	got, _ := Load()
	if got.Strings["iw"]["end_rule_strict"] != "אף אחד עד שהזמן נגמר" {
		t.Errorf("Hebrew strings: %q", got.Strings["iw"]["end_rule_strict"])
	}
	if got.Labels["no_install_apps"] == "" || len(got.Categories) != 6 {
		t.Error("labels and categories")
	}
}
