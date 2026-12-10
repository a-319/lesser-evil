package model

import (
	"regexp"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/a-319/lesser-evil/ios/server/internal/kotlin"
)

func profilesKt(t *testing.T) string {
	src, err := kotlin.Read("Profiles.kt")
	if err != nil {
		t.Fatal(err)
	}
	return src
}

// The enums are the Android app's, entry for entry
func TestEnumsMatchAndroid(t *testing.T) {
	src := profilesKt(t)
	compare := func(enum string, ours []string) {
		theirs := kotlin.EnumEntries(src, enum)
		if len(theirs) == 0 {
			t.Fatalf("enum %s not found in Profiles.kt", enum)
		}
		if !slices.Equal(theirs, ours) {
			t.Errorf("%s: Android has %v, the server %v. Port the change to model.go", enum, theirs, ours)
		}
	}
	str := func(xs ...string) []string { return xs }
	compare("EndRule", str(string(AdminOnly), string(ProfilePassword), string(Anyone), string(NobodyUntilTimeEnds)))
	compare("EndAction", str(string(NoProfile), string(LockScreen)))
	compare("ActivationSource", str(string(Manual), string(Shortcut), string(Schedule)))
	var templates []string
	for _, tm := range Templates {
		templates = append(templates, string(tm))
	}
	compare("ProfileTemplate", templates)
}

// Each template has the same restrictions as on Android
func TestTemplatesMatchAndroid(t *testing.T) {
	src := profilesKt(t)
	values, err := kotlin.AndroidValues()
	if err != nil {
		t.Fatal(err)
	}
	body := src[strings.Index(src, "val blocks: List<StoredBlock> get()"):]
	body = body[:strings.Index(body, "}.map")]
	for _, tm := range Templates {
		if tm == Empty {
			continue
		}
		start := strings.Index(body, string(tm)+" -> listOf(")
		if start < 0 {
			t.Fatalf("template %s not found in Profiles.kt", tm)
		}
		branch := body[start:]
		branch = branch[:strings.Index(branch, ")\n")]
		var theirs []string
		for _, m := range regexp.MustCompile(`UserManager\.(DISALLOW_[A-Z0-9_]+)`).FindAllStringSubmatch(branch, -1) {
			theirs = append(theirs, values[m[1]])
		}
		if !slices.Equal(theirs, TemplateRestrictions[tm]) {
			t.Errorf("template %s: Android has %v, the server %v", tm, theirs, TemplateRestrictions[tm])
		}
	}
}

func TestRules(t *testing.T) {
	now := time.Date(2026, 12, 8, 12, 0, 0, 0, time.UTC)
	later := now.Add(30 * time.Minute)
	p := &Profile{ID: 2}
	untimed := &Active{ID: 2, EndAction: NoProfile}
	timed := &Active{ID: 2, Deadline: &later, EndAction: NoProfile}
	locking := &Active{ID: 2, Deadline: &later, EndAction: LockScreen}

	p.EndRule = Anyone
	if !CanEnd(untimed, p, ProofNone, now) {
		t.Error("Anyone: no proof")
	}
	p.EndRule = AdminOnly
	if CanEnd(untimed, p, ProofPassword(2), now) || !CanEnd(untimed, p, ProofAdmin, now) {
		t.Error("AdminOnly")
	}
	p.EndRule = ProfilePassword
	if !CanEnd(untimed, p, ProofPassword(2), now) || CanEnd(untimed, p, ProofPassword(1), now) || CanEnd(untimed, p, ProofNone, now) {
		t.Error("ProfilePassword")
	}
	p.EndRule = NobodyUntilTimeEnds
	if !CanEnd(untimed, p, ProofAdmin, now) || CanEnd(untimed, p, ProofPassword(2), now) {
		t.Error("strict without a timer is admin only")
	}
	if CanEnd(timed, p, ProofAdmin, now) {
		t.Error("strict with time left: not even the admin")
	}
	if !CanEnd(timed, p, ProofAdmin, later.Add(time.Second)) {
		t.Error("strict after the time: the admin may")
	}
	if !CanEnd(timed, p, ProofSystem, now) {
		t.Error("the server may always end")
	}
	p.EndRule = AdminOnly
	if !CanAddTime(timed, p, ProofNone, now) {
		t.Error("ending by lifting: anyone may add time")
	}
	if CanAddTime(locking, p, ProofNone, now) || !CanAddTime(locking, p, ProofAdmin, now) {
		t.Error("ending by locking: the end rule decides")
	}
	if CanAddTime(untimed, p, ProofAdmin, now) {
		t.Error("no timer, no time to add")
	}
}

func TestSchedule(t *testing.T) {
	tz, _ := time.LoadLocation("Asia/Jerusalem")
	at := func(d, h, m int) time.Time { return time.Date(2026, 12, d, h, m, 0, 0, tz) } // the 8th is a Tuesday
	weekdays := 0
	for d := 1; d <= 5; d++ {
		weekdays |= 1 << d
	}
	p := &Profile{ID: 1, Schedule: []ScheduleWindow{{weekdays, 8 * 60, 13 * 60}}}
	if e := WindowEnd(p, at(8, 9, 0)); e == nil || !e.Equal(at(8, 13, 0)) {
		t.Errorf("inside: %v", e)
	}
	if WindowEnd(p, at(8, 13, 0)) != nil || WindowEnd(p, at(8, 7, 59)) != nil || WindowEnd(p, at(12, 9, 0)) != nil {
		t.Error("outside")
	}
	night := &Profile{ID: 2, Schedule: []ScheduleWindow{{1 << 5, 22 * 60, 7 * 60}}} // Friday night
	if e := WindowEnd(night, at(11, 23, 0)); e == nil || !e.Equal(at(12, 7, 0)) {
		t.Errorf("overnight, evening: %v", e)
	}
	if e := WindowEnd(night, at(12, 6, 0)); e == nil || !e.Equal(at(12, 7, 0)) {
		t.Errorf("overnight, morning: %v", e)
	}
	if WindowEnd(night, at(11, 6, 0)) != nil {
		t.Error("the morning before is not in it")
	}
	all := []Profile{*p, *night}
	for _, c := range []struct{ now, want time.Time }{
		{at(8, 14, 0), at(9, 8, 0)},
		{at(11, 14, 0), at(11, 22, 0)},
		{at(12, 8, 0), at(14, 8, 0)},
	} {
		if s := NextScheduleStart(all, c.now); s == nil || !s.Equal(c.want) {
			t.Errorf("next start after %v: %v, want %v", c.now, s, c.want)
		}
	}
}
