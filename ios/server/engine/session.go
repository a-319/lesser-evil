package engine

import "github.com/a-319/lesser-evil/ios/server/model"

// Session is who is making a request: the admin, or a person in one of a device's profiles.
type Session struct {
	Admin bool
	// Device and Profile: the profile session's device and profile
	Device  string
	Profile int
	// Verified: the profile's password was entered, which some end rules ask for
	Verified bool
}

// Proof is what this session proved, for the active profile's rules.
func (s Session) Proof() model.Proof {
	switch {
	case s.Admin:
		return model.ProofAdmin
	case s.Verified:
		return model.ProofPassword(s.Profile)
	default:
		return model.ProofNone
	}
}

// sessionCurrent reports whether a profile session's profile is still the active one. A profile
// that stopped has nothing left to act as, the same as on Android.
func sessionCurrent(d *Device, s Session) bool {
	return s.Admin || (d.Active != nil && d.Active.ID == s.Profile && d.UDID == s.Device)
}

// SessionCurrent is sessionCurrent for the API.
func (e *Engine) SessionCurrent(udid string, s Session) bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	d := e.state.Devices[udid]
	return d != nil && sessionCurrent(d, s)
}
