// Package model holds the child profiles and their rules, the same ones the Android app has
// (Profiles.kt). Names and meanings follow it one for one, so a change there has an obvious
// place here; the tests compare the enums with the Kotlin source.
package model

import (
	"time"
)

// EndRule says who may end a profile early, switch away from it, or loosen its timer.
type EndRule string

const (
	AdminOnly           EndRule = "AdminOnly"
	ProfilePassword     EndRule = "ProfilePassword"
	Anyone              EndRule = "Anyone"
	NobodyUntilTimeEnds EndRule = "NobodyUntilTimeEnds"
)

var EndRules = []EndRule{AdminOnly, ProfilePassword, Anyone, NobodyUntilTimeEnds}

// EndAction is what happens when a timed profile runs out.
type EndAction string

const (
	NoProfile  EndAction = "NoProfile"
	LockScreen EndAction = "LockScreen"
)

var EndActions = []EndAction{NoProfile, LockScreen}

// ActivationSource is what turned a profile on.
type ActivationSource string

const (
	Manual   ActivationSource = "Manual"
	Shortcut ActivationSource = "Shortcut"
	Schedule ActivationSource = "Schedule"
)

var ActivationSources = []ActivationSource{Manual, Shortcut, Schedule}

// Block is one restriction: a kind as in the Android app's BlockKind, and its key - a
// restriction's value, a device state's key, or an app's bundle ID.
type Block struct {
	Kind string `json:"kind"`
	Key  string `json:"key"`
	// Liftable: the profile may lift this block of its own (Android: ReleaseRule.ByOwner)
	Liftable bool `json:"liftable,omitempty"`
}

// GeneralBlock is one of the admin's restrictions, which apply whatever profile is on.
type GeneralBlock struct {
	Kind string `json:"kind"`
	Key  string `json:"key"`
	// Allowed: profiles that may lift it while they are active
	Allowed []int `json:"allowed,omitempty"`
}

// ScheduleWindow is a weekly window in which a profile turns itself on. Days has bit n for the
// n-th day of the week counting Sunday as 0; Start and End are minutes after midnight, and a
// window whose end is not after its start runs past midnight.
type ScheduleWindow struct {
	Days  int `json:"days"`
	Start int `json:"start"`
	End   int `json:"end"`
}

const AllDays = 0b1111111

type Profile struct {
	ID           int              `json:"id"`
	Name         string           `json:"name"`
	PasswordHash string           `json:"passwordHash,omitempty"`
	EndRule      EndRule          `json:"endRule"`
	Blocks       []Block          `json:"blocks"`
	Schedule     []ScheduleWindow `json:"schedule"`
}

// Active is the profile that is on. The server's clock is the one that counts, which the
// device holder cannot change.
type Active struct {
	ID        int              `json:"id"`
	Deadline  *time.Time       `json:"deadline,omitempty"`
	EndAction EndAction        `json:"endAction"`
	Source    ActivationSource `json:"source"`
	// Lifted: general blocks this profile lifted by permission, put back when it stops
	Lifted []Block `json:"lifted,omitempty"`
}

// Remaining is how long the active profile has left, or nil without a timer.
func (a *Active) Remaining(now time.Time) *time.Duration {
	if a == nil || a.Deadline == nil {
		return nil
	}
	d := a.Deadline.Sub(now)
	return &d
}

// Proof is what a person proved before asking for a change to the active profile.
type Proof struct {
	Admin bool
	// Profile whose password was entered, or -1
	Profile int
	// System: the server itself, ending a profile whose time is up
	System bool
}

var (
	ProofAdmin  = Proof{Admin: true, Profile: -1}
	ProofNone   = Proof{Profile: -1}
	ProofSystem = Proof{System: true, Profile: -1}
)

func ProofPassword(profile int) Proof { return Proof{Profile: profile} }

// CanEnd reports whether proof may end the active profile, switch away from it or shorten its
// time - Android's ProfileManager.canEnd.
func CanEnd(active *Active, profile *Profile, proof Proof, now time.Time) bool {
	if active == nil || proof.System {
		return true
	}
	rule := AdminOnly
	if profile != nil {
		rule = profile.EndRule
	}
	switch rule {
	case Anyone:
		return true
	case ProfilePassword:
		return proof.Admin || proof.Profile == active.ID
	case NobodyUntilTimeEnds:
		if left := active.Remaining(now); left != nil && *left > 0 {
			return false
		}
		return proof.Admin
	default:
		return proof.Admin
	}
}

// CanAddTime reports whether proof may add time. When the profile ends by lifting its
// restrictions, more time keeps them on longer, which anyone may ask for; when it ends by
// locking the screen, more time is more time with the device, so the end rule decides.
func CanAddTime(active *Active, profile *Profile, proof Proof, now time.Time) bool {
	if active == nil || active.Deadline == nil {
		return false
	}
	return active.EndAction == NoProfile || CanEnd(active, profile, proof, now)
}

func hasDay(days, day int) bool { return (days>>day)&1 == 1 }

func midnight(t time.Time) time.Time {
	y, m, d := t.Date()
	return time.Date(y, m, d, 0, 0, 0, 0, t.Location())
}

// addDays moves by calendar days, so a daylight saving change does not shift windows.
func addDays(day time.Time, n int) time.Time {
	y, m, d := day.Date()
	return time.Date(y, m, d+n, 0, 0, 0, 0, day.Location())
}

func at(day time.Time, minute int) time.Time { return day.Add(time.Duration(minute) * time.Minute) }

// WindowEnd is when profile's window containing now ends, or nil if none contains it. now
// carries the device's time zone.
func WindowEnd(p *Profile, now time.Time) *time.Time {
	minute := now.Hour()*60 + now.Minute()
	today := int(now.Weekday())
	yesterday := (today + 6) % 7
	day := midnight(now)
	var best *time.Time
	for _, w := range p.Schedule {
		overnight := w.End <= w.Start
		var end time.Time
		switch {
		case !overnight && hasDay(w.Days, today) && minute >= w.Start && minute < w.End:
			end = at(day, w.End)
		case overnight && hasDay(w.Days, today) && minute >= w.Start:
			end = at(addDays(day, 1), w.End)
		case overnight && hasDay(w.Days, yesterday) && minute < w.End:
			end = at(day, w.End)
		default:
			continue
		}
		if best == nil || end.After(*best) {
			e := end
			best = &e
		}
	}
	return best
}

// NextScheduleStart is the next moment after now that any of profiles' windows starts.
func NextScheduleStart(profiles []Profile, now time.Time) *time.Time {
	day := midnight(now)
	today := int(now.Weekday())
	var best *time.Time
	for _, p := range profiles {
		for _, w := range p.Schedule {
			for offset := 0; offset <= 7; offset++ {
				if !hasDay(w.Days, (today+offset)%7) {
					continue
				}
				start := at(addDays(day, offset), w.Start)
				if start.After(now) && (best == nil || start.Before(*best)) {
					s := start
					best = &s
				}
			}
		}
	}
	return best
}

// Template is a ready-made set of restrictions to start a profile from, as on Android.
type Template string

const (
	Empty      Template = "Empty"
	YoungChild Template = "YoungChild"
	Teen       Template = "Teen"
	Guest      Template = "Guest"
)

var Templates = []Template{Empty, YoungChild, Teen, Guest}

// TemplateRestrictions are the user restrictions of each template, the same as Android's.
// Android's young child template also hides the Play Store by its package; on an iPhone the
// install restriction already removes the App Store.
var TemplateRestrictions = map[Template][]string{
	Empty: {},
	YoungChild: {"no_install_apps", "no_uninstall_apps", "no_install_unknown_sources",
		"no_factory_reset", "no_add_user", "no_debugging_features", "no_safe_boot",
		"no_modify_accounts", "no_config_vpn", "no_config_credentials", "no_config_tethering",
		"no_usb_file_transfer"},
	Teen: {"no_install_unknown_sources", "no_factory_reset", "no_add_user",
		"no_debugging_features", "no_safe_boot", "no_config_vpn"},
	Guest: {"no_install_apps", "no_uninstall_apps", "no_install_unknown_sources",
		"no_factory_reset", "no_add_user", "no_debugging_features", "no_safe_boot",
		"no_modify_accounts", "no_config_wifi", "no_config_bluetooth", "no_config_tethering",
		"no_usb_file_transfer", "no_config_credentials", "no_config_vpn"},
}

// TemplateBlocks are a template's restrictions as blocks, kept for the admin.
func TemplateBlocks(t Template) []Block {
	var blocks []Block
	for _, r := range TemplateRestrictions[t] {
		blocks = append(blocks, Block{Kind: "UserRestriction", Key: r})
	}
	return blocks
}
