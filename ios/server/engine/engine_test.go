package engine

import (
	"context"
	"encoding/base64"
	"errors"
	"path/filepath"
	"slices"
	"testing"
	"time"

	"howett.net/plist"

	"github.com/a-319/lesser-evil/ios/server/mdm"
	"github.com/a-319/lesser-evil/ios/server/model"
)

// recorder stands in for NanoMDM and keeps what was queued
type recorder struct {
	cmds []sent
	fail bool
}

type sent struct {
	Type       string
	UUID       string
	Identifier string
	Profile    map[string]any // the configuration profile an InstallProfile carries
}

func (r *recorder) Enqueue(_ context.Context, udid string, cmd mdm.Command) error {
	if r.fail {
		return errors.New("NanoMDM is down")
	}
	raw, err := cmd.Plist()
	if err != nil {
		return err
	}
	var decoded struct {
		Command struct {
			RequestType string
			Identifier  string
			Payload     []byte
		}
	}
	if _, err := plist.Unmarshal(raw, &decoded); err != nil {
		return err
	}
	s := sent{Type: decoded.Command.RequestType, UUID: cmd.UUID, Identifier: decoded.Command.Identifier}
	if len(decoded.Command.Payload) > 0 {
		if _, err := plist.Unmarshal(decoded.Command.Payload, &s.Profile); err != nil {
			return err
		}
		s.Identifier = s.Profile["PayloadIdentifier"].(string)
	}
	r.cmds = append(r.cmds, s)
	return nil
}

func (r *recorder) take() []sent {
	out := r.cmds
	r.cmds = nil
	return out
}

// settings of the one payload an installed configuration profile holds
func settings(s sent) map[string]any {
	content := s.Profile["PayloadContent"].([]any)
	return content[0].(map[string]any)
}

func find(cmds []sent, typ, identifier string) *sent {
	for i := range cmds {
		if cmds[i].Type == typ && (identifier == "" || cmds[i].Identifier == identifier) {
			return &cmds[i]
		}
	}
	return nil
}

const udid = "00008110-001234567890801E"

func setup(t *testing.T) (*Engine, *recorder, *time.Time) {
	t.Helper()
	rec := &recorder{}
	e, err := Open(filepath.Join(t.TempDir(), "state.json"), rec)
	if err != nil {
		t.Fatal(err)
	}
	now := time.Date(2026, 12, 8, 10, 0, 0, 0, time.UTC)
	e.Now = func() time.Time { return now }
	e.PublicURL = "https://mdm.example.org"
	enroll(e, "mdm.Authenticate")
	enroll(e, "mdm.TokenUpdate")
	return e, rec, &now
}

func enroll(e *Engine, topic string) {
	ev := &mdm.Event{Topic: topic}
	ev.Checkin = &struct {
		UDID       string `json:"udid"`
		RawPayload []byte `json:"raw_payload"`
	}{UDID: udid}
	e.HandleEvent(ev)
}

func answer(e *Engine, uuid, status string, body map[string]any) {
	body["CommandUUID"] = uuid
	body["Status"] = status
	raw, _ := plist.Marshal(body, plist.XMLFormat)
	ev := &mdm.Event{Topic: "mdm.Connect"}
	ev.Ack = &struct {
		UDID        string `json:"udid"`
		Status      string `json:"status"`
		CommandUUID string `json:"command_uuid"`
		RawPayload  []byte `json:"raw_payload"`
	}{udid, status, uuid, raw}
	e.HandleEvent(ev)
}

func TestEnrollment(t *testing.T) {
	e, rec, _ := setup(t)
	cmds := rec.take()
	info := find(cmds, "DeviceInformation", "")
	apps := find(cmds, "InstalledApplicationList", "")
	if info == nil || apps == nil {
		t.Fatalf("a new device is asked who it is: %v", cmds)
	}
	panel := find(cmds, "InstallProfile", mdm.PanelIdentifier)
	if panel == nil || settings(*panel)["URL"] != "https://mdm.example.org/?device="+udid {
		t.Errorf("the device gets its way into the pages: %+v", panel)
	}
	if find(cmds, "InstallProfile", mdm.GeneralIdentifier) != nil || find(cmds, "InstallProfile", mdm.ProfileIdentifier) != nil {
		t.Error("no restrictions to install yet")
	}
	answer(e, info.UUID, "Acknowledged", map[string]any{"QueryResponses": map[string]any{
		"DeviceName": "Noa's iPhone", "IsSupervised": true, "OSVersion": "26.1"}})
	answer(e, apps.UUID, "Acknowledged", map[string]any{"InstalledApplicationList": []map[string]any{
		{"Identifier": "com.google.ios.youtube", "Name": "YouTube"},
		{"Identifier": "com.burbn.instagram", "Name": "Instagram"}}})
	d, _ := e.Device(udid)
	if d.Name != "Noa's iPhone" || d.Supervised == nil || !*d.Supervised || d.OSVersion != "26.1" {
		t.Errorf("device details: %+v", d)
	}
	if len(d.Apps) != 2 || d.Apps[0].Name != "Instagram" {
		t.Errorf("apps, by name: %v", d.Apps)
	}
}

func TestProfilesOnTheDevice(t *testing.T) {
	e, rec, now := setup(t)
	rec.take()

	if err := e.SetGeneralBlock(udid, "DeviceState", "camera", true); err != nil {
		t.Fatal(err)
	}
	g := find(rec.take(), "InstallProfile", mdm.GeneralIdentifier)
	if g == nil || settings(*g)["allowCamera"] != false || g.Profile["PayloadRemovalDisallowed"] != true {
		t.Fatalf("general restrictions installed: %+v", g)
	}

	child, _ := e.CreateProfile(udid, "Noa", model.YoungChild, nil)
	teen, _ := e.CreateProfile(udid, "Yoni", model.Teen, nil)
	if err := e.SetProfileBlock(udid, child, Session{Admin: true}, model.Block{Kind: "Hidden", Key: "com.google.ios.youtube"}, true); err != nil {
		t.Fatal(err)
	}
	if len(rec.take()) != 0 {
		t.Error("an inactive profile is not sent")
	}

	if err := e.Activate(udid, child, 30, model.LockScreen, model.Shortcut, model.ProofNone); err != nil {
		t.Fatal("anyone may turn a profile on:", err)
	}
	p := find(rec.take(), "InstallProfile", mdm.ProfileIdentifier)
	if p == nil {
		t.Fatal("the profile is installed")
	}
	s := settings(*p)
	if s["allowAppInstallation"] != false || s["allowAppRemoval"] != false {
		t.Errorf("template restrictions: %v", s)
	}
	if apps, _ := s["blockedAppBundleIDs"].([]any); len(apps) != 1 || apps[0] != "com.google.ios.youtube" {
		t.Errorf("blocked app: %v", s["blockedAppBundleIDs"])
	}

	if err := e.Activate(udid, teen, 0, model.NoProfile, model.Manual, model.ProofNone); !errors.Is(err, ErrNotAllowed) {
		t.Errorf("switching away needs the rule: %v", err)
	}
	if err := e.AddTime(udid, 10, model.ProofNone); !errors.Is(err, ErrNotAllowed) {
		t.Errorf("ending by locking: a child may not add time: %v", err)
	}
	if err := e.AddTime(udid, 10, model.ProofAdmin); err != nil {
		t.Error(err)
	}

	*now = now.Add(39 * time.Minute)
	e.Tick()
	if len(rec.take()) != 0 {
		t.Error("nothing happens before the time is up")
	}
	*now = now.Add(time.Minute + time.Second)
	e.Tick()
	cmds := rec.take()
	if find(cmds, "RemoveProfile", mdm.ProfileIdentifier) == nil || find(cmds, "DeviceLock", "") == nil {
		t.Errorf("expiry removes the profile and locks: %v", cmds)
	}
	if d, _ := e.Device(udid); d.Active != nil {
		t.Error("nothing is active after expiry")
	}

	// Switching by the admin replaces the profile under the same identifier
	_ = e.Activate(udid, child, 0, model.NoProfile, model.Manual, model.ProofNone)
	rec.take()
	if err := e.Activate(udid, teen, 0, model.NoProfile, model.Manual, model.ProofAdmin); err != nil {
		t.Fatal(err)
	}
	cmds = rec.take()
	if p := find(cmds, "InstallProfile", mdm.ProfileIdentifier); p == nil || settings(*p)["allowAppInstallation"] != nil {
		t.Errorf("the teen's profile replaced the child's: %v", cmds)
	}
	if find(cmds, "RemoveProfile", "") != nil {
		t.Error("a replaced profile is not removed first")
	}
}

func TestLiftingByPermission(t *testing.T) {
	e, rec, _ := setup(t)
	id, _ := e.CreateProfile(udid, "Teen", model.Empty, nil)
	other, _ := e.CreateProfile(udid, "Other", model.Empty, nil)
	_ = e.SetGeneralBlock(udid, "UserRestriction", "no_install_apps", true)
	_ = e.SetGeneralBlock(udid, "DeviceState", "camera", true)
	_ = e.SetGeneralAllowed(udid, "UserRestriction", "no_install_apps", id, true)
	_ = e.Activate(udid, id, 0, model.NoProfile, model.Manual, model.ProofNone)
	rec.take()

	teen := Session{Device: udid, Profile: id}
	if err := e.LiftGeneral(udid, teen, "DeviceState", "camera", true); !errors.Is(err, ErrForbidden) {
		t.Errorf("not allowed: %v", err)
	}
	if err := e.LiftGeneral(udid, Session{Device: udid, Profile: other}, "UserRestriction", "no_install_apps", true); !errors.Is(err, ErrForbidden) {
		t.Errorf("only the active profile: %v", err)
	}
	if err := e.LiftGeneral(udid, teen, "UserRestriction", "no_install_apps", true); err != nil {
		t.Fatal(err)
	}
	g := find(rec.take(), "InstallProfile", mdm.GeneralIdentifier)
	if g == nil || settings(*g)["allowAppInstallation"] != nil || settings(*g)["allowCamera"] != false {
		t.Fatalf("lifted while the profile is on: %+v", g)
	}
	_ = e.End(udid, model.ProofAdmin)
	g = find(rec.take(), "InstallProfile", mdm.GeneralIdentifier)
	if g == nil || settings(*g)["allowAppInstallation"] != false {
		t.Errorf("back on when the profile stops: %+v", g)
	}
}

func TestProfileSessionRights(t *testing.T) {
	e, _, _ := setup(t)
	id, _ := e.CreateProfile(udid, "Self", model.Empty, nil)
	admin := Session{Admin: true}
	me := Session{Device: udid, Profile: id}
	block := model.Block{Kind: "UserRestriction", Key: "no_config_vpn"}
	mine := model.Block{Kind: "DeviceState", Key: "camera"}
	_ = e.SetProfileBlock(udid, id, admin, block, true)

	if err := e.SetProfileBlock(udid, id, me, mine, true); !errors.Is(err, ErrForbidden) {
		t.Error("not while the profile is off")
	}
	_ = e.Activate(udid, id, 0, model.NoProfile, model.Manual, model.ProofNone)
	if err := e.SetProfileBlock(udid, id, me, mine, true); err != nil {
		t.Fatal("a profile may add to itself:", err)
	}
	if err := e.SetProfileBlock(udid, id, me, block, false); !errors.Is(err, ErrForbidden) {
		t.Error("but not lift what the admin set")
	}
	if err := e.SetProfileBlock(udid, id, me, mine, false); err != nil {
		t.Error("and may lift what it set itself:", err)
	}
	_ = e.SetBlockLiftable(udid, id, block.Kind, block.Key, true)
	if err := e.SetProfileBlock(udid, id, me, block, false); err != nil {
		t.Error("once the admin allows it:", err)
	}
	if err := e.UpdateProfile(udid, id, me, nil, nil, ptr("1234")); err != nil {
		t.Error("a profile sets its own password:", err)
	}
	if got, ok := e.ProfileForPassword(udid, "1234"); !ok || got != id {
		t.Error("and is found by it")
	}
	if err := e.UpdateProfile(udid, id, me, ptr("x"), nil, nil); !errors.Is(err, ErrForbidden) {
		t.Error("but not its name")
	}
	other, _ := e.CreateProfile(udid, "Other", model.Empty, nil)
	if err := e.UpdateProfile(udid, other, Session{Admin: true}, nil, nil, ptr("1234")); !errors.Is(err, ErrInvalid) {
		t.Error("two profiles cannot share a password")
	}
	if err := e.AddScheduleWindow(udid, id, me, model.ScheduleWindow{Days: model.AllDays, Start: 60, End: 120}); err != nil {
		t.Error("a profile may add to its schedule:", err)
	}
}

func ptr[T any](v T) *T { return &v }

func TestErrorIsRetried(t *testing.T) {
	e, rec, _ := setup(t)
	rec.take()
	_ = e.SetGeneralBlock(udid, "DeviceState", "camera", true)
	g := find(rec.take(), "InstallProfile", mdm.GeneralIdentifier)
	answer(e, g.UUID, "Error", map[string]any{"ErrorChain": []map[string]any{{"LocalizedDescription": "The profile could not be installed"}}})
	if d, _ := e.Device(udid); d.LastError == "" {
		t.Error("the error is kept")
	}
	e.Tick()
	if find(rec.take(), "InstallProfile", mdm.GeneralIdentifier) == nil {
		t.Error("and the profile is sent again")
	}
	e.Tick()
	if len(rec.take()) != 0 {
		t.Error("but not again once it went out")
	}
	rec.fail = true
	_ = e.SetGeneralBlock(udid, "UserRestriction", "no_config_vpn", true)
	rec.fail = false
	e.Tick()
	if find(rec.take(), "InstallProfile", mdm.GeneralIdentifier) == nil {
		t.Error("a change NanoMDM did not take is sent on the next tick")
	}
}

func TestSchedule(t *testing.T) {
	e, rec, now := setup(t)
	_ = e.SetDeviceSettings(udid, "", "Asia/Jerusalem")
	id, _ := e.CreateProfile(udid, "School", model.Guest, nil)
	// 10:00 UTC is 12:00 in Jerusalem; the window is 11:00 to 13:00 there
	_ = e.AddScheduleWindow(udid, id, Session{Admin: true}, model.ScheduleWindow{Days: model.AllDays, Start: 11 * 60, End: 13 * 60})
	rec.take()
	e.Tick()
	d, _ := e.Device(udid)
	if d.Active == nil || d.Active.Source != model.Schedule || !d.Active.Deadline.Equal(now.Add(time.Hour)) {
		t.Fatalf("on by the schedule until 13:00 there: %+v", d.Active)
	}
	if find(rec.take(), "InstallProfile", mdm.ProfileIdentifier) == nil {
		t.Error("and installed")
	}
	_ = e.End(udid, model.ProofAdmin)
	e.Tick()
	if d, _ := e.Device(udid); d.Active != nil {
		t.Error("ended early, it does not come straight back")
	}
	*now = now.Add(23 * time.Hour)
	e.Tick()
	if d, _ := e.Device(udid); d.Active == nil {
		t.Error("but does the next day")
	}
}

func TestShortcuts(t *testing.T) {
	e, rec, _ := setup(t)
	id, _ := e.CreateProfile(udid, "Noa", model.Empty, nil)
	rec.take()
	sc, err := e.CreateShortcut(udid, id, 30, model.NoProfile, "")
	if err != nil {
		t.Fatal(err)
	}
	clip := find(rec.take(), "InstallProfile", mdm.ShortcutPrefix+sc.Token)
	if clip == nil || settings(*clip)["URL"] != "https://mdm.example.org/s/"+sc.Token || settings(*clip)["Label"] != "Noa · 30" {
		t.Fatalf("a home screen icon is installed: %+v", clip)
	}
	name, _, err := e.RunShortcut(sc.Token)
	if err != nil || name != "Noa" {
		t.Fatal(name, err)
	}
	if d, _ := e.Device(udid); d.Active == nil || d.Active.Source != model.Shortcut || d.Active.Deadline == nil {
		t.Error("the shortcut turned the profile on for its time")
	}
	if _, _, err := e.RunShortcut("nope"); err == nil {
		t.Error("an unknown link does nothing")
	}
	_ = e.DeleteShortcut(udid, sc.Token)
	if find(rec.take(), "RemoveProfile", mdm.ShortcutPrefix+sc.Token) == nil {
		t.Error("deleting it removes the icon")
	}
}

func TestStateIsKept(t *testing.T) {
	rec := &recorder{}
	path := filepath.Join(t.TempDir(), "state.json")
	e, _ := Open(path, rec)
	enroll(e, "mdm.TokenUpdate")
	id, _ := e.CreateProfile(udid, "Noa", model.Teen, nil)
	_ = e.Activate(udid, id, 0, model.NoProfile, model.Manual, model.ProofNone)
	_ = e.SetAdminPassword("secret")
	again, err := Open(path, rec)
	if err != nil {
		t.Fatal(err)
	}
	d, _ := again.Device(udid)
	if d.Active == nil || d.Active.ID != id || len(d.Profiles) != 1 || !again.CheckAdminPassword("secret") {
		t.Errorf("kept across a restart: %+v", d)
	}
	if again.CheckAdminPassword("wrong") {
		t.Error("a wrong password")
	}
	if !slices.Contains([]string{"Noa"}, d.Profiles[0].Name) {
		t.Error(d.Profiles)
	}
	_ = base64.StdEncoding
}
