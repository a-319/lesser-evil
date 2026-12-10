// Package engine keeps each iPhone's profiles and makes the device match them.
//
// It is the server's counterpart of the Android app's ProfileManager and PolicyGateway: the same
// operations under the same rules. The difference is where they take effect. On Android a
// change is made to the device directly; here the engine works out which configuration profiles
// the device should have - the general restrictions, the active profile's, the shortcuts - and
// sends whatever differs from what it last sent.
package engine

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"os"
	"path/filepath"
	"slices"
	"sort"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/bcrypt"

	"github.com/a-319/lesser-evil/ios/server/mdm"
	"github.com/a-319/lesser-evil/ios/server/model"
	"github.com/a-319/lesser-evil/ios/server/restrictions"
)

// Shortcut is a home screen icon that turns a profile on, the iPhone's form of the Android
// app's profile shortcut. Its token is the secret in its link.
type Shortcut struct {
	Token     string          `json:"token"`
	ProfileID int             `json:"profileId"`
	Minutes   int             `json:"minutes,omitempty"`
	EndAction model.EndAction `json:"endAction"`
	Label     string          `json:"label"`
}

// Device is one enrolled iPhone and everything about it.
type Device struct {
	UDID       string    `json:"udid"`
	Name       string    `json:"name"`
	Model      string    `json:"model,omitempty"`
	OSVersion  string    `json:"osVersion,omitempty"`
	Supervised *bool     `json:"supervised,omitempty"`
	Enrolled   bool      `json:"enrolled"`
	LastSeen   time.Time `json:"lastSeen"`
	// TimeZone is the IANA zone schedules are read in
	TimeZone  string               `json:"timeZone,omitempty"`
	General   []model.GeneralBlock `json:"general"`
	Profiles  []model.Profile      `json:"profiles"`
	Active    *model.Active        `json:"active,omitempty"`
	Skips     map[int]time.Time    `json:"skips,omitempty"`
	Apps      []mdm.App            `json:"apps,omitempty"`
	Shortcuts []Shortcut           `json:"shortcuts,omitempty"`
	// Sent is the content last sent for each profile identifier; Pending maps a command
	// awaiting its answer to the identifier it installs or removes
	Sent      map[string]string `json:"sent,omitempty"`
	Pending   map[string]string `json:"pending,omitempty"`
	LastError string            `json:"lastError,omitempty"`
}

func (d *Device) profile(id int) *model.Profile {
	for i := range d.Profiles {
		if d.Profiles[i].ID == id {
			return &d.Profiles[i]
		}
	}
	return nil
}

func (d *Device) location() *time.Location {
	if d.TimeZone != "" {
		if loc, err := time.LoadLocation(d.TimeZone); err == nil {
			return loc
		}
	}
	return time.Local
}

type state struct {
	Devices   map[string]*Device `json:"devices"`
	AdminHash string             `json:"adminHash,omitempty"`
	// Topic is the push certificate's topic, which the enrollment profile names
	Topic string `json:"topic,omitempty"`
}

// Sender queues commands for a device; NanoMDM's client in production.
type Sender interface {
	Enqueue(ctx context.Context, udid string, cmd mdm.Command) error
}

// Engine holds every device's state, saved to a file after each change.
type Engine struct {
	mu     sync.Mutex
	path   string
	state  state
	sender Sender
	// PublicURL is where shortcut links point
	PublicURL string
	Now       func() time.Time
}

// Errors the API turns into answers.
var (
	ErrNoDevice   = errors.New("no such device")
	ErrNoProfile  = errors.New("no such profile")
	ErrNotAllowed = errors.New("the active profile's rule does not allow this")
	ErrForbidden  = errors.New("not allowed for this session")
	ErrInvalid    = errors.New("invalid request")
)

// Open loads the state file at path, or starts empty.
func Open(path string, sender Sender) (*Engine, error) {
	e := &Engine{path: path, sender: sender, Now: time.Now}
	e.state.Devices = map[string]*Device{}
	b, err := os.ReadFile(path)
	if err == nil {
		if err := json.Unmarshal(b, &e.state); err != nil {
			return nil, fmt.Errorf("reading %s: %w", path, err)
		}
		if e.state.Devices == nil {
			e.state.Devices = map[string]*Device{}
		}
	} else if !os.IsNotExist(err) {
		return nil, err
	}
	return e, nil
}

func (e *Engine) save() {
	b, err := json.MarshalIndent(e.state, "", "  ")
	if err != nil {
		log.Printf("saving state: %v", err)
		return
	}
	tmp := e.path + ".tmp"
	if err := os.MkdirAll(filepath.Dir(e.path), 0o700); err != nil {
		log.Printf("saving state: %v", err)
		return
	}
	if err := os.WriteFile(tmp, b, 0o600); err != nil {
		log.Printf("saving state: %v", err)
		return
	}
	if err := os.Rename(tmp, e.path); err != nil {
		log.Printf("saving state: %v", err)
	}
}

// Admin password

func (e *Engine) AdminPasswordSet() bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.state.AdminHash != ""
}

// SetAdminPassword sets the admin password; only the first time, or by the admin.
func (e *Engine) SetAdminPassword(password string) error {
	if len(password) < 4 {
		return ErrInvalid
	}
	hash, err := bcrypt.GenerateFromPassword([]byte(password), bcrypt.DefaultCost)
	if err != nil {
		return err
	}
	e.mu.Lock()
	defer e.mu.Unlock()
	e.state.AdminHash = string(hash)
	e.save()
	return nil
}

func (e *Engine) CheckAdminPassword(password string) bool {
	e.mu.Lock()
	hash := e.state.AdminHash
	e.mu.Unlock()
	return hash != "" && bcrypt.CompareHashAndPassword([]byte(hash), []byte(password)) == nil
}

// Topic is the push certificate's topic, once one was uploaded.
func (e *Engine) Topic() string {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.state.Topic
}

func (e *Engine) SetTopic(topic string) {
	e.mu.Lock()
	defer e.mu.Unlock()
	e.state.Topic = topic
	e.save()
}

// ProfileForPassword finds the profile of a device whose password this is.
func (e *Engine) ProfileForPassword(udid, password string) (int, bool) {
	e.mu.Lock()
	defer e.mu.Unlock()
	d := e.state.Devices[udid]
	if d == nil {
		return 0, false
	}
	for _, p := range d.Profiles {
		if p.PasswordHash != "" && bcrypt.CompareHashAndPassword([]byte(p.PasswordHash), []byte(password)) == nil {
			return p.ID, true
		}
	}
	return 0, false
}

// DeviceForPassword finds the device one of whose profiles has this password, for signing in
// without naming a device. Passwords are only unique within a device; the first match is taken.
func (e *Engine) DeviceForPassword(password string) string {
	e.mu.Lock()
	var udids []string
	for udid := range e.state.Devices {
		udids = append(udids, udid)
	}
	e.mu.Unlock()
	sort.Strings(udids)
	for _, udid := range udids {
		if _, ok := e.ProfileForPassword(udid, password); ok {
			return udid
		}
	}
	return ""
}

// Reading

// Devices returns a copy of every device, by name.
func (e *Engine) Devices() []Device {
	e.mu.Lock()
	defer e.mu.Unlock()
	var out []Device
	for _, d := range e.state.Devices {
		out = append(out, copyDevice(d))
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Name < out[j].Name })
	return out
}

// Device returns a copy of one device.
func (e *Engine) Device(udid string) (Device, error) {
	e.mu.Lock()
	defer e.mu.Unlock()
	d := e.state.Devices[udid]
	if d == nil {
		return Device{}, ErrNoDevice
	}
	return copyDevice(d), nil
}

func copyDevice(d *Device) Device {
	b, _ := json.Marshal(d)
	var c Device
	_ = json.Unmarshal(b, &c)
	return c
}

// change runs f on a device under the lock, then brings the device up to date and saves.
func (e *Engine) change(udid string, f func(d *Device) error) error {
	e.mu.Lock()
	defer e.mu.Unlock()
	d := e.state.Devices[udid]
	if d == nil {
		return ErrNoDevice
	}
	if err := f(d); err != nil {
		return err
	}
	e.reconcile(d)
	e.save()
	return nil
}

// Devices and their details

func (e *Engine) SetDeviceSettings(udid, name, timeZone string) error {
	return e.change(udid, func(d *Device) error {
		if timeZone != "" {
			if _, err := time.LoadLocation(timeZone); err != nil {
				return ErrInvalid
			}
			d.TimeZone = timeZone
		}
		if strings.TrimSpace(name) != "" {
			d.Name = strings.TrimSpace(name)
		}
		return nil
	})
}

// RemoveDevice forgets a device, for one that left management.
func (e *Engine) RemoveDevice(udid string) {
	e.mu.Lock()
	defer e.mu.Unlock()
	delete(e.state.Devices, udid)
	e.save()
}

// Profiles

func (e *Engine) CreateProfile(udid, name string, template model.Template, copyOf *int) (int, error) {
	name = strings.TrimSpace(name)
	if name == "" || !slices.Contains(model.Templates, template) {
		return 0, ErrInvalid
	}
	var id int
	err := e.change(udid, func(d *Device) error {
		for _, p := range d.Profiles {
			id = max(id, p.ID+1)
		}
		profile := model.Profile{ID: id, Name: name, EndRule: model.AdminOnly, Blocks: model.TemplateBlocks(template)}
		if copyOf != nil {
			src := d.profile(*copyOf)
			if src == nil {
				return ErrNoProfile
			}
			profile = *src
			profile.ID, profile.Name, profile.PasswordHash = id, name, ""
			profile.Blocks = slices.Clone(src.Blocks)
			profile.Schedule = slices.Clone(src.Schedule)
		}
		d.Profiles = append(d.Profiles, profile)
		return nil
	})
	return id, err
}

func (e *Engine) DeleteProfile(udid string, id int) error {
	return e.change(udid, func(d *Device) error {
		if d.profile(id) == nil {
			return ErrNoProfile
		}
		if d.Active != nil && d.Active.ID == id {
			d.Active = nil
		}
		d.Profiles = slices.DeleteFunc(d.Profiles, func(p model.Profile) bool { return p.ID == id })
		for i := range d.General {
			d.General[i].Allowed = slices.DeleteFunc(d.General[i].Allowed, func(p int) bool { return p == id })
		}
		d.Shortcuts = slices.DeleteFunc(d.Shortcuts, func(s Shortcut) bool { return s.ProfileID == id })
		delete(d.Skips, id)
		return nil
	})
}

// UpdateProfile changes a profile's name, end rule or password. Only the admin may change the
// name and the rule; a profile may change its own password.
func (e *Engine) UpdateProfile(udid string, id int, s Session, name *string, rule *model.EndRule, password *string) error {
	if (name != nil || rule != nil) && !s.Admin {
		return ErrForbidden
	}
	if password != nil && !s.Admin && s.Profile != id {
		return ErrForbidden
	}
	var hash string
	if password != nil && *password != "" {
		if len(*password) < 4 {
			return ErrInvalid
		}
		h, err := bcrypt.GenerateFromPassword([]byte(*password), bcrypt.DefaultCost)
		if err != nil {
			return err
		}
		hash = string(h)
	}
	return e.change(udid, func(d *Device) error {
		p := d.profile(id)
		if p == nil {
			return ErrNoProfile
		}
		if password != nil && *password != "" {
			// Two profiles with one password could not be told apart at the login
			for _, other := range d.Profiles {
				if other.ID != id && other.PasswordHash != "" &&
					bcrypt.CompareHashAndPassword([]byte(other.PasswordHash), []byte(*password)) == nil {
					return ErrInvalid
				}
			}
		}
		if name != nil && strings.TrimSpace(*name) != "" {
			p.Name = strings.TrimSpace(*name)
		}
		if rule != nil {
			if !slices.Contains(model.EndRules, *rule) {
				return ErrInvalid
			}
			p.EndRule = *rule
		}
		if password != nil {
			p.PasswordHash = hash
		}
		return nil
	})
}

// SetProfileBlock adds or removes one of a profile's restrictions. The admin may do either; a
// profile may add to its own, and remove only those it is allowed to lift - the same as the
// Android app, where what a profile makes for itself is its own to lift.
func (e *Engine) SetProfileBlock(udid string, id int, s Session, b model.Block, blocked bool) error {
	if _, ok := restrictions.Lookup(b.Kind, b.Key); !ok || b.Key == "" {
		return ErrInvalid
	}
	return e.change(udid, func(d *Device) error {
		if !s.Admin && (s.Profile != id || !sessionCurrent(d, s)) {
			return ErrForbidden
		}
		p := d.profile(id)
		if p == nil {
			return ErrNoProfile
		}
		i := slices.IndexFunc(p.Blocks, func(x model.Block) bool { return x.Kind == b.Kind && x.Key == b.Key })
		switch {
		case blocked && i < 0:
			p.Blocks = append(p.Blocks, model.Block{Kind: b.Kind, Key: b.Key, Liftable: !s.Admin})
		case !blocked && i >= 0:
			if !s.Admin && !p.Blocks[i].Liftable {
				return ErrForbidden
			}
			p.Blocks = slices.Delete(p.Blocks, i, i+1)
		}
		return nil
	})
}

// SetBlockLiftable lets a profile lift one of its own restrictions, or not. Admin only.
func (e *Engine) SetBlockLiftable(udid string, id int, kind, key string, liftable bool) error {
	return e.change(udid, func(d *Device) error {
		p := d.profile(id)
		if p == nil {
			return ErrNoProfile
		}
		for i := range p.Blocks {
			if p.Blocks[i].Kind == kind && p.Blocks[i].Key == key {
				p.Blocks[i].Liftable = liftable
				return nil
			}
		}
		return ErrInvalid
	})
}

// General restrictions

func (e *Engine) SetGeneralBlock(udid, kind, key string, blocked bool) error {
	if _, ok := restrictions.Lookup(kind, key); !ok || key == "" {
		return ErrInvalid
	}
	return e.change(udid, func(d *Device) error {
		i := slices.IndexFunc(d.General, func(g model.GeneralBlock) bool { return g.Kind == kind && g.Key == key })
		if blocked && i < 0 {
			d.General = append(d.General, model.GeneralBlock{Kind: kind, Key: key})
		} else if !blocked && i >= 0 {
			d.General = slices.Delete(d.General, i, i+1)
			if d.Active != nil {
				d.Active.Lifted = slices.DeleteFunc(d.Active.Lifted, func(b model.Block) bool { return b.Kind == kind && b.Key == key })
			}
		}
		return nil
	})
}

// SetGeneralAllowed lets profile lift a general restriction while it is active, or not.
func (e *Engine) SetGeneralAllowed(udid, kind, key string, profile int, allowed bool) error {
	return e.change(udid, func(d *Device) error {
		for i := range d.General {
			g := &d.General[i]
			if g.Kind != kind || g.Key != key {
				continue
			}
			g.Allowed = slices.DeleteFunc(g.Allowed, func(p int) bool { return p == profile })
			if allowed {
				g.Allowed = append(g.Allowed, profile)
			} else if d.Active != nil && d.Active.ID == profile {
				// Taking the permission away puts it back on now
				d.Active.Lifted = slices.DeleteFunc(d.Active.Lifted, func(b model.Block) bool { return b.Kind == kind && b.Key == key })
			}
			return nil
		}
		return ErrInvalid
	})
}

// LiftGeneral lifts a general restriction for the active profile, by permission, or puts it
// back. It comes back on by itself when the profile stops.
func (e *Engine) LiftGeneral(udid string, s Session, kind, key string, lifted bool) error {
	return e.change(udid, func(d *Device) error {
		if s.Admin || d.Active == nil || d.Active.ID != s.Profile || !sessionCurrent(d, s) {
			return ErrForbidden
		}
		i := slices.IndexFunc(d.General, func(g model.GeneralBlock) bool { return g.Kind == kind && g.Key == key })
		if i < 0 || !slices.Contains(d.General[i].Allowed, s.Profile) {
			return ErrForbidden
		}
		d.Active.Lifted = slices.DeleteFunc(d.Active.Lifted, func(b model.Block) bool { return b.Kind == kind && b.Key == key })
		if lifted {
			d.Active.Lifted = append(d.Active.Lifted, model.Block{Kind: kind, Key: key})
		}
		return nil
	})
}

// Schedule

func (e *Engine) AddScheduleWindow(udid string, id int, s Session, w model.ScheduleWindow) error {
	if w.Days&model.AllDays == 0 || w.Start < 0 || w.Start >= 1440 || w.End < 0 || w.End >= 1440 {
		return ErrInvalid
	}
	return e.change(udid, func(d *Device) error {
		// Adding a window only ever turns the profile on, so the profile may add its own
		if !s.Admin && (s.Profile != id || !sessionCurrent(d, s)) {
			return ErrForbidden
		}
		p := d.profile(id)
		if p == nil {
			return ErrNoProfile
		}
		p.Schedule = append(p.Schedule, w)
		return nil
	})
}

func (e *Engine) RemoveScheduleWindow(udid string, id, index int) error {
	return e.change(udid, func(d *Device) error {
		p := d.profile(id)
		if p == nil {
			return ErrNoProfile
		}
		if index < 0 || index >= len(p.Schedule) {
			return ErrInvalid
		}
		p.Schedule = slices.Delete(p.Schedule, index, index+1)
		return nil
	})
}

// Activation

// Activate turns profile id on. Turning a profile on only adds restrictions, so it needs no
// proof; switching away from another one is ending that one, which does. A profile already on
// keeps its timer: a new one could end it sooner.
func (e *Engine) Activate(udid string, id, minutes int, action model.EndAction, source model.ActivationSource, proof model.Proof) error {
	if !slices.Contains(model.EndActions, action) {
		return ErrInvalid
	}
	return e.change(udid, func(d *Device) error {
		return e.activate(d, id, minutes, action, source, proof)
	})
}

func (e *Engine) activate(d *Device, id, minutes int, action model.EndAction, source model.ActivationSource, proof model.Proof) error {
	if d.profile(id) == nil {
		return ErrNoProfile
	}
	now := e.Now()
	if d.Active != nil {
		if d.Active.ID == id {
			return nil
		}
		if !model.CanEnd(d.Active, d.profile(d.Active.ID), proof, now) {
			return ErrNotAllowed
		}
		e.stop(d, false, true)
	}
	active := &model.Active{ID: id, EndAction: action, Source: source}
	if minutes > 0 {
		deadline := now.Add(time.Duration(minutes) * time.Minute)
		active.Deadline = &deadline
	}
	d.Active = active
	return nil
}

// End ends the active profile, if proof allows it.
func (e *Engine) End(udid string, proof model.Proof) error {
	return e.change(udid, func(d *Device) error {
		if d.Active == nil {
			return nil
		}
		if !model.CanEnd(d.Active, d.profile(d.Active.ID), proof, e.Now()) {
			return ErrNotAllowed
		}
		e.stop(d, false, true)
		return nil
	})
}

func (e *Engine) stop(d *Device, expired, skipSchedule bool) {
	current := d.Active
	d.Active = nil
	// A scheduled profile someone ended early stays off until its window is over, or it
	// would come straight back on
	if current.Source == model.Schedule && skipSchedule && !expired {
		if p := d.profile(current.ID); p != nil {
			if end := model.WindowEnd(p, e.Now().In(d.location())); end != nil {
				if d.Skips == nil {
					d.Skips = map[int]time.Time{}
				}
				d.Skips[current.ID] = *end
			}
		}
	}
	if expired && current.EndAction == model.LockScreen {
		e.send(d, mdm.DeviceLock(), "")
	}
}

func (e *Engine) AddTime(udid string, minutes int, proof model.Proof) error {
	if minutes <= 0 || minutes > 24*60 {
		return ErrInvalid
	}
	return e.change(udid, func(d *Device) error {
		if d.Active == nil {
			return nil
		}
		now := e.Now()
		if !model.CanAddTime(d.Active, d.profile(d.Active.ID), proof, now) {
			return ErrNotAllowed
		}
		base := *d.Active.Deadline
		if base.Before(now) {
			base = now
		}
		deadline := base.Add(time.Duration(minutes) * time.Minute)
		d.Active.Deadline = &deadline
		return nil
	})
}

// Shortcuts

// CreateShortcut adds a home screen icon to the device that turns profile id on.
func (e *Engine) CreateShortcut(udid string, id, minutes int, action model.EndAction, label string) (Shortcut, error) {
	var sc Shortcut
	err := e.change(udid, func(d *Device) error {
		p := d.profile(id)
		if p == nil {
			return ErrNoProfile
		}
		if strings.TrimSpace(label) == "" {
			label = p.Name
			if minutes > 0 {
				label = fmt.Sprintf("%s · %d", p.Name, minutes)
			}
		}
		sc = Shortcut{Token: strings.ReplaceAll(strings.ToLower(mdm.NewUUID()), "-", ""),
			ProfileID: id, Minutes: minutes, EndAction: action, Label: label}
		d.Shortcuts = append(d.Shortcuts, sc)
		return nil
	})
	return sc, err
}

func (e *Engine) DeleteShortcut(udid, token string) error {
	return e.change(udid, func(d *Device) error {
		d.Shortcuts = slices.DeleteFunc(d.Shortcuts, func(s Shortcut) bool { return s.Token == token })
		return nil
	})
}

// RunShortcut is a tap on a shortcut icon: it turns its profile on, as the Android app's
// shortcut does. It returns the profile's name.
func (e *Engine) RunShortcut(token string) (string, *Shortcut, error) {
	e.mu.Lock()
	var udid string
	var sc *Shortcut
	for id, d := range e.state.Devices {
		for i := range d.Shortcuts {
			if d.Shortcuts[i].Token == token {
				udid, sc = id, &d.Shortcuts[i]
			}
		}
	}
	e.mu.Unlock()
	if sc == nil {
		return "", nil, ErrInvalid
	}
	found := *sc
	var name string
	err := e.change(udid, func(d *Device) error {
		if p := d.profile(found.ProfileID); p != nil {
			name = p.Name
		}
		return e.activate(d, found.ProfileID, found.Minutes, found.EndAction, model.Shortcut, model.ProofNone)
	})
	return name, &found, err
}

// Keeping the device up to date

// Tick ends profiles whose time is up, starts scheduled ones and brings every device up to
// date. It runs every few seconds.
func (e *Engine) Tick() {
	e.mu.Lock()
	defer e.mu.Unlock()
	now := e.Now()
	changed := false
	for _, d := range e.state.Devices {
		if !d.Enrolled {
			continue
		}
		if left := d.Active.Remaining(now); left != nil && *left <= 0 {
			e.stop(d, true, false)
			changed = true
		}
		if e.reconcileSchedule(d, now) {
			changed = true
		}
		if e.reconcile(d) {
			changed = true
		}
	}
	if changed {
		e.save()
	}
}

func (e *Engine) reconcileSchedule(d *Device, now time.Time) bool {
	for id, until := range d.Skips {
		if !until.After(now) {
			delete(d.Skips, id)
		}
	}
	// A profile turned on by a person is not overruled by a schedule
	if d.Active != nil {
		return false
	}
	local := now.In(d.location())
	for i := range d.Profiles {
		p := &d.Profiles[i]
		if _, skipped := d.Skips[p.ID]; skipped {
			continue
		}
		if end := model.WindowEnd(p, local); end != nil {
			deadline := *end
			d.Active = &model.Active{ID: p.ID, Deadline: &deadline, EndAction: model.NoProfile, Source: model.Schedule}
			return true
		}
	}
	return false
}

// Wanted is what the device should have installed: for each profile identifier, the payload
// settings, or nothing for a profile it should not have.
func (d *Device) Wanted(publicURL string) map[string][]map[string]any {
	wanted := map[string][]map[string]any{}
	var general []restrictions.Block
	for _, g := range d.General {
		lifted := d.Active != nil && slices.ContainsFunc(d.Active.Lifted, func(b model.Block) bool {
			return b.Kind == g.Kind && b.Key == g.Key
		})
		if !lifted {
			general = append(general, restrictions.Block{Kind: g.Kind, Key: g.Key})
		}
	}
	if settings, _ := restrictions.Payload(general); len(settings) > 0 {
		wanted[mdm.GeneralIdentifier] = []map[string]any{mdm.RestrictionsPayload(settings)}
	}
	if d.Active != nil {
		if p := d.profile(d.Active.ID); p != nil {
			var blocks []restrictions.Block
			for _, b := range p.Blocks {
				blocks = append(blocks, restrictions.Block{Kind: b.Kind, Key: b.Key})
			}
			if settings, _ := restrictions.Payload(blocks); len(settings) > 0 {
				wanted[mdm.ProfileIdentifier] = []map[string]any{mdm.RestrictionsPayload(settings)}
			}
		}
	}
	// The device's own way into the pages, signed in as whoever holds it
	wanted[mdm.PanelIdentifier] = []map[string]any{
		mdm.WebClipPayload("lesser.evil", strings.TrimSuffix(publicURL, "/")+"/?device="+d.UDID),
	}
	for _, s := range d.Shortcuts {
		wanted[mdm.ShortcutPrefix+s.Token] = []map[string]any{
			mdm.WebClipPayload(s.Label, strings.TrimSuffix(publicURL, "/")+"/s/"+s.Token),
		}
	}
	return wanted
}

func fingerprint(payloads []map[string]any) string {
	b, _ := json.Marshal(payloads) // map keys are sorted, so equal content gives equal text
	sum := sha256.Sum256(b)
	return hex.EncodeToString(sum[:])
}

// reconcile sends whatever makes the device match Wanted. It reports whether it sent anything.
func (e *Engine) reconcile(d *Device) bool {
	if !d.Enrolled {
		return false
	}
	if d.Sent == nil {
		d.Sent = map[string]string{}
	}
	wanted := d.Wanted(e.PublicURL)
	sent := false
	ids := make([]string, 0, len(wanted))
	for id := range wanted {
		ids = append(ids, id)
	}
	sort.Strings(ids)
	for _, id := range ids {
		payloads := wanted[id]
		fp := fingerprint(payloads)
		if d.Sent[id] == fp {
			continue
		}
		name := "lesser.evil"
		switch {
		case id == mdm.GeneralIdentifier:
			name = "lesser.evil · general restrictions"
		case id == mdm.ProfileIdentifier:
			if p := d.profile(d.Active.ID); p != nil {
				name = "lesser.evil · " + p.Name
			}
		case strings.HasPrefix(id, mdm.ShortcutPrefix):
			name = "lesser.evil · shortcut"
		case id == mdm.PanelIdentifier:
			name = "lesser.evil · panel"
		}
		profile, err := mdm.ConfigurationProfile(id, name, payloads...)
		if err != nil {
			log.Printf("building %s: %v", id, err)
			continue
		}
		if e.send(d, mdm.InstallProfile(profile), id) {
			d.Sent[id] = fp
			sent = true
		}
	}
	for id := range d.Sent {
		if _, ok := wanted[id]; !ok {
			if e.send(d, mdm.RemoveProfile(id), id) {
				delete(d.Sent, id)
				sent = true
			}
		}
	}
	return sent
}

func (e *Engine) send(d *Device, cmd mdm.Command, identifier string) bool {
	if e.sender == nil {
		return false
	}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	if err := e.sender.Enqueue(ctx, d.UDID, cmd); err != nil {
		d.LastError = err.Error()
		log.Printf("device %s: %v", d.UDID, err)
		return false
	}
	if d.Pending == nil {
		d.Pending = map[string]string{}
	}
	d.Pending[cmd.UUID] = cmd.Type + " " + identifier
	return true
}

// Answers from devices

// HandleEvent takes in what NanoMDM's webhook reports.
func (e *Engine) HandleEvent(ev *mdm.Event) {
	udid := ev.UDID()
	if udid == "" {
		return
	}
	e.mu.Lock()
	defer e.mu.Unlock()
	d := e.state.Devices[udid]
	switch ev.Topic {
	case "mdm.Authenticate", "mdm.TokenUpdate":
		if d == nil {
			d = &Device{UDID: udid, Name: udid}
			e.state.Devices[udid] = d
		}
		first := !d.Enrolled
		d.Enrolled = true
		d.LastSeen = e.Now()
		// A new enrollment starts with nothing installed, so everything is sent again
		if ev.Topic == "mdm.Authenticate" || first {
			d.Sent = map[string]string{}
		}
		if ev.Topic == "mdm.TokenUpdate" {
			e.send(d, mdm.DeviceInformation(), "")
			e.send(d, mdm.InstalledApplicationList(), "")
			e.reconcile(d)
		}
	case "mdm.CheckOut":
		if d != nil {
			d.Enrolled = false
			d.Sent = nil
			d.Pending = nil
		}
	case "mdm.Connect":
		if d == nil || ev.Ack == nil {
			break
		}
		d.LastSeen = e.Now()
		e.handleReport(d, ev.Ack.CommandUUID, ev.Ack.Status, ev.Ack.RawPayload)
	}
	e.save()
}

func (e *Engine) handleReport(d *Device, uuid, status string, raw []byte) {
	what, ok := d.Pending[uuid]
	if !ok || status == "Idle" || status == "NotNow" {
		return
	}
	delete(d.Pending, uuid)
	kind, identifier, _ := strings.Cut(what, " ")
	report, err := mdm.ParseReport(raw)
	if err != nil {
		log.Printf("device %s: reading the answer to %s: %v", d.UDID, kind, err)
		return
	}
	if status == "Error" {
		d.LastError = fmt.Sprintf("%s: %s", kind, report.Error())
		// Sent again on the next tick
		if identifier != "" {
			delete(d.Sent, identifier)
		}
		return
	}
	switch kind {
	case "DeviceInformation":
		q := report.QueryResponses
		if name, ok := q["DeviceName"].(string); ok && (d.Name == d.UDID || d.Name == "") {
			d.Name = name
		}
		if v, ok := q["Model"].(string); ok {
			d.Model = v
		}
		if v, ok := q["OSVersion"].(string); ok {
			d.OSVersion = v
		}
		if v, ok := q["IsSupervised"].(bool); ok {
			d.Supervised = &v
		}
	case "InstalledApplicationList":
		apps := report.InstalledApplicationList
		sort.Slice(apps, func(i, j int) bool { return strings.ToLower(apps[i].Name) < strings.ToLower(apps[j].Name) })
		d.Apps = apps
	}
}

// RefreshDevice asks a device again for its details and apps.
func (e *Engine) RefreshDevice(udid string) error {
	return e.change(udid, func(d *Device) error {
		e.send(d, mdm.DeviceInformation(), "")
		e.send(d, mdm.InstalledApplicationList(), "")
		return nil
	})
}

// Resend forgets what was sent to a device, so everything is installed again on the next tick.
func (e *Engine) Resend(udid string) error {
	return e.change(udid, func(d *Device) error {
		d.Sent = map[string]string{}
		d.LastError = ""
		return nil
	})
}
