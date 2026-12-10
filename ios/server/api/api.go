// Package api serves the admin pages and the JSON API they and a future iPhone app use, the
// shortcut links, the enrollment profile and NanoMDM's webhook.
package api

import (
	"context"
	"crypto/rand"
	"embed"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"html/template"
	"io"
	"io/fs"
	"log"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/a-319/lesser-evil/ios/server/engine"
	"github.com/a-319/lesser-evil/ios/server/mdm"
	"github.com/a-319/lesser-evil/ios/server/model"
	"github.com/a-319/lesser-evil/ios/server/restrictions"
	"github.com/a-319/lesser-evil/ios/server/texts"
)

//go:embed web
var web embed.FS

// Config is what the server needs from its environment.
type Config struct {
	PublicURL     string
	SCEPChallenge string
	WebhookKey    string
	NanoMDM       *mdm.Client
}

// Server answers every HTTP request.
type Server struct {
	cfg      Config
	engine   *engine.Engine
	texts    *texts.Texts
	mu       sync.Mutex
	sessions map[string]session
	failed   map[string]*failures
}

type session struct {
	engine.Session
	expires time.Time
}

// failures counts wrong passwords per address. After a few, that address waits before it may
// try again, longer each time - the same as the Android app's lock screen.
type failures struct {
	count int
	until time.Time
}

const sessionLength = 12 * time.Hour

func New(cfg Config, e *engine.Engine, t *texts.Texts) *Server {
	return &Server{cfg: cfg, engine: e, texts: t, sessions: map[string]session{}, failed: map[string]*failures{}}
}

// Handler routes every request.
func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	static, _ := fs.Sub(web, "web")
	mux.Handle("GET /", http.FileServerFS(static))
	mux.HandleFunc("GET /s/{token}", s.runShortcut)
	mux.HandleFunc("POST /webhook", s.webhook)

	mux.HandleFunc("GET /api/status", s.status)
	mux.HandleFunc("POST /api/setup", s.setup)
	mux.HandleFunc("POST /api/login", s.login)
	mux.HandleFunc("POST /api/login/free", s.loginFree)
	mux.HandleFunc("POST /api/logout", s.logout)
	mux.HandleFunc("GET /api/texts", s.getTexts)
	mux.HandleFunc("GET /api/catalog", s.catalog)
	mux.HandleFunc("GET /api/devices/{udid}/public", s.publicDevice)

	admin := func(f func(http.ResponseWriter, *http.Request)) http.HandlerFunc {
		return func(w http.ResponseWriter, r *http.Request) {
			if sess, ok := s.session(r); !ok || !sess.Admin {
				fail(w, http.StatusUnauthorized, "admin only")
				return
			}
			f(w, r)
		}
	}
	mux.HandleFunc("PUT /api/password", admin(s.setAdminPassword))
	mux.HandleFunc("PUT /api/pushcert", admin(s.pushCert))
	mux.HandleFunc("GET /api/enroll", admin(s.enroll))
	mux.HandleFunc("GET /api/devices", admin(s.devices))
	mux.HandleFunc("PATCH /api/devices/{udid}", admin(s.deviceSettings))
	mux.HandleFunc("DELETE /api/devices/{udid}", admin(s.removeDevice))
	mux.HandleFunc("POST /api/devices/{udid}/refresh", admin(s.refresh))
	mux.HandleFunc("POST /api/devices/{udid}/resend", admin(s.resend))
	mux.HandleFunc("POST /api/devices/{udid}/profiles", admin(s.createProfile))
	mux.HandleFunc("DELETE /api/devices/{udid}/profiles/{id}", admin(s.deleteProfile))
	mux.HandleFunc("PUT /api/devices/{udid}/profiles/{id}/liftable", admin(s.liftable))
	mux.HandleFunc("DELETE /api/devices/{udid}/profiles/{id}/schedule/{index}", admin(s.removeWindow))
	mux.HandleFunc("PUT /api/devices/{udid}/general", admin(s.general))
	mux.HandleFunc("PUT /api/devices/{udid}/general/allowed", admin(s.generalAllowed))
	mux.HandleFunc("POST /api/devices/{udid}/shortcuts", admin(s.createShortcut))
	mux.HandleFunc("DELETE /api/devices/{udid}/shortcuts/{token}", admin(s.deleteShortcut))

	// Open to a profile session of the same device as well; the engine applies the rules
	mux.HandleFunc("GET /api/devices/{udid}", s.device)
	mux.HandleFunc("PATCH /api/devices/{udid}/profiles/{id}", s.updateProfile)
	mux.HandleFunc("PUT /api/devices/{udid}/profiles/{id}/blocks", s.profileBlock)
	mux.HandleFunc("POST /api/devices/{udid}/profiles/{id}/schedule", s.addWindow)
	mux.HandleFunc("PUT /api/devices/{udid}/lift", s.lift)
	mux.HandleFunc("POST /api/devices/{udid}/activate", s.activate)
	mux.HandleFunc("POST /api/devices/{udid}/end", s.end)
	mux.HandleFunc("POST /api/devices/{udid}/addtime", s.addTime)
	return securityHeaders(mux)
}

func securityHeaders(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("X-Content-Type-Options", "nosniff")
		w.Header().Set("X-Frame-Options", "DENY")
		w.Header().Set("Referrer-Policy", "no-referrer")
		next.ServeHTTP(w, r)
	})
}

// Sessions

func newToken() string {
	b := make([]byte, 32)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

func (s *Server) startSession(sess engine.Session) string {
	token := newToken()
	s.mu.Lock()
	defer s.mu.Unlock()
	now := time.Now()
	for t, old := range s.sessions {
		if old.expires.Before(now) {
			delete(s.sessions, t)
		}
	}
	s.sessions[token] = session{sess, now.Add(sessionLength)}
	return token
}

func (s *Server) session(r *http.Request) (engine.Session, bool) {
	token := strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")
	if token == "" {
		return engine.Session{}, false
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	sess, ok := s.sessions[token]
	if !ok || sess.expires.Before(time.Now()) {
		return engine.Session{}, false
	}
	return sess.Session, true
}

// forDevice is the session of a request about device udid: the admin, or that device's profile.
func (s *Server) forDevice(w http.ResponseWriter, r *http.Request) (engine.Session, string, bool) {
	udid := r.PathValue("udid")
	sess, ok := s.session(r)
	if !ok || (!sess.Admin && sess.Device != udid) {
		fail(w, http.StatusUnauthorized, "not signed in")
		return sess, udid, false
	}
	return sess, udid, true
}

// Helpers

func fail(w http.ResponseWriter, code int, message string) {
	reply(w, code, map[string]string{"error": message})
}

func reply(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

func read(w http.ResponseWriter, r *http.Request, v any) bool {
	if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(v); err != nil {
		fail(w, http.StatusBadRequest, "invalid request")
		return false
	}
	return true
}

// done answers an engine operation's result.
func done(w http.ResponseWriter, err error) {
	switch {
	case err == nil:
		reply(w, http.StatusOK, map[string]bool{"ok": true})
	case errors.Is(err, engine.ErrNoDevice), errors.Is(err, engine.ErrNoProfile):
		fail(w, http.StatusNotFound, err.Error())
	case errors.Is(err, engine.ErrNotAllowed):
		fail(w, http.StatusForbidden, "not_allowed")
	case errors.Is(err, engine.ErrForbidden):
		fail(w, http.StatusForbidden, "forbidden")
	case errors.Is(err, engine.ErrInvalid):
		fail(w, http.StatusBadRequest, "invalid")
	default:
		log.Print(err)
		fail(w, http.StatusInternalServerError, "failed")
	}
}

func intPath(w http.ResponseWriter, r *http.Request, name string) (int, bool) {
	n, err := strconv.Atoi(r.PathValue(name))
	if err != nil {
		fail(w, http.StatusBadRequest, "invalid "+name)
		return 0, false
	}
	return n, true
}

// Signing in

// clientAddress is who is guessing. Behind Caddy that is the address it forwards; the server
// itself is not reachable from outside the deployment's network.
func clientAddress(r *http.Request) string {
	if fwd := r.Header.Get("X-Forwarded-For"); fwd != "" {
		first, _, _ := strings.Cut(fwd, ",")
		return strings.TrimSpace(first)
	}
	host := r.RemoteAddr
	if i := strings.LastIndex(host, ":"); i > 0 {
		host = host[:i]
	}
	return host
}

// lockedOut reports how long an address still has to wait before trying a password again.
func (s *Server) lockedOut(addr string) time.Duration {
	s.mu.Lock()
	defer s.mu.Unlock()
	if f := s.failed[addr]; f != nil {
		if wait := time.Until(f.until); wait > 0 {
			return wait
		}
	}
	return 0
}

func (s *Server) recordFailure(addr string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	f := s.failed[addr]
	if f == nil {
		f = &failures{}
		s.failed[addr] = f
	}
	f.count++
	if f.count >= 5 {
		wait := 30 * time.Second << min(f.count-5, 5)
		f.until = time.Now().Add(min(wait, 10*time.Minute))
	}
}

func (s *Server) clearFailures(addr string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	delete(s.failed, addr)
}

func (s *Server) status(w http.ResponseWriter, r *http.Request) {
	sess, signedIn := s.session(r)
	reply(w, http.StatusOK, map[string]any{
		"adminPasswordSet": s.engine.AdminPasswordSet(),
		"pushCertificate":  s.engine.Topic() != "",
		"signedIn":         signedIn,
		"admin":            signedIn && sess.Admin,
		"device":           sess.Device,
		"profile":          sess.Profile,
	})
}

// setup sets the admin password the first time, from the first person to open the pages -
// which is why the setup guide has the admin do it before the address is given to anyone.
func (s *Server) setup(w http.ResponseWriter, r *http.Request) {
	var body struct{ Password string }
	if !read(w, r, &body) {
		return
	}
	if s.engine.AdminPasswordSet() {
		fail(w, http.StatusConflict, "already set up")
		return
	}
	if err := s.engine.SetAdminPassword(body.Password); err != nil {
		done(w, err)
		return
	}
	reply(w, http.StatusOK, map[string]string{"token": s.startSession(engine.Session{Admin: true})})
}

// login takes the admin password, or a profile's password on a device. A profile's password
// turns that profile on when nothing is; with another profile on, that one is ended only if its
// rule lets this password do so - the same as entering it at the Android app's lock screen.
func (s *Server) login(w http.ResponseWriter, r *http.Request) {
	var body struct{ Password, Device string }
	if !read(w, r, &body) {
		return
	}
	addr := clientAddress(r)
	if wait := s.lockedOut(addr); wait > 0 {
		w.Header().Set("Retry-After", strconv.Itoa(int(wait.Seconds())+1))
		fail(w, http.StatusTooManyRequests, "wait")
		return
	}
	if s.engine.CheckAdminPassword(body.Password) {
		s.clearFailures(addr)
		reply(w, http.StatusOK, map[string]any{"token": s.startSession(engine.Session{Admin: true}), "admin": true})
		return
	}
	device := body.Device
	if device == "" {
		device = s.engine.DeviceForPassword(body.Password)
	}
	if device != "" {
		if id, ok := s.engine.ProfileForPassword(device, body.Password); ok {
			body.Device = device
			err := s.engine.Activate(body.Device, id, 0, model.NoProfile, model.Manual, model.ProofPassword(id))
			if err != nil {
				done(w, err)
				return
			}
			s.clearFailures(addr)
			token := s.startSession(engine.Session{Device: body.Device, Profile: id, Verified: true})
			reply(w, http.StatusOK, map[string]any{"token": token, "profile": id})
			return
		}
	}
	s.recordFailure(addr)
	fail(w, http.StatusUnauthorized, "wrong password")
}

// loginFree enters a device without a password: as its active profile when that profile has no
// password, or, with none active, by choosing one to turn on, which only adds restrictions.
func (s *Server) loginFree(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Device  string
		Profile *int
	}
	if !read(w, r, &body) {
		return
	}
	d, err := s.engine.Device(body.Device)
	if err != nil {
		done(w, err)
		return
	}
	id := -1
	switch {
	case d.Active != nil:
		id = d.Active.ID
	case body.Profile != nil:
		if err := s.engine.Activate(body.Device, *body.Profile, 0, model.NoProfile, model.Manual, model.ProofNone); err != nil {
			done(w, err)
			return
		}
		id = *body.Profile
	default:
		fail(w, http.StatusBadRequest, "choose a profile")
		return
	}
	for _, p := range d.Profiles {
		if p.ID == id && p.PasswordHash != "" {
			fail(w, http.StatusForbidden, "password_needed")
			return
		}
	}
	reply(w, http.StatusOK, map[string]any{
		"token": s.startSession(engine.Session{Device: body.Device, Profile: id}), "profile": id,
	})
}

func (s *Server) logout(w http.ResponseWriter, r *http.Request) {
	token := strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")
	s.mu.Lock()
	delete(s.sessions, token)
	s.mu.Unlock()
	done(w, nil)
}

func (s *Server) setAdminPassword(w http.ResponseWriter, r *http.Request) {
	var body struct{ Password string }
	if read(w, r, &body) {
		done(w, s.engine.SetAdminPassword(body.Password))
	}
}

// Setup

func (s *Server) pushCert(w http.ResponseWriter, r *http.Request) {
	pem, err := io.ReadAll(io.LimitReader(r.Body, 1<<20))
	if err != nil || !strings.Contains(string(pem), "PRIVATE KEY") || !strings.Contains(string(pem), "CERTIFICATE") {
		fail(w, http.StatusBadRequest, "send the push certificate and its private key, both PEM, one after the other")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 30*time.Second)
	defer cancel()
	topic, err := s.cfg.NanoMDM.UploadPushCert(ctx, pem)
	if err != nil {
		fail(w, http.StatusBadGateway, err.Error())
		return
	}
	s.engine.SetTopic(topic)
	reply(w, http.StatusOK, map[string]string{"topic": topic})
}

func (s *Server) enroll(w http.ResponseWriter, r *http.Request) {
	topic := s.engine.Topic()
	if topic == "" {
		fail(w, http.StatusConflict, "upload the push certificate first")
		return
	}
	profile, err := mdm.EnrollmentProfile(s.cfg.PublicURL, s.cfg.SCEPChallenge, topic)
	if err != nil {
		done(w, err)
		return
	}
	w.Header().Set("Content-Type", "application/x-apple-aspen-config")
	w.Header().Set("Content-Disposition", `attachment; filename="lesser-evil-enroll.mobileconfig"`)
	_, _ = w.Write(profile)
}

// Reading

func (s *Server) getTexts(w http.ResponseWriter, r *http.Request) {
	reply(w, http.StatusOK, s.texts)
}

// CatalogEntry is one restriction as the pages offer it.
type CatalogEntry struct {
	Kind        string `json:"kind"`
	Key         string `json:"key"`
	Label       string `json:"label"`
	Category    string `json:"category"`
	Support     string `json:"support"`
	Reason      string `json:"reason,omitempty"`
	Note        string `json:"note,omitempty"`
	ReasonIw    string `json:"reasonIw,omitempty"`
	NoteIw      string `json:"noteIw,omitempty"`
	Supervision bool   `json:"supervision,omitempty"`
}

func entry(kind, key, label, category string, rule restrictions.Rule) CatalogEntry {
	e := CatalogEntry{Kind: kind, Key: key, Label: label, Category: category, Note: rule.Note}
	switch {
	case rule.Unsupported != "":
		e.Support, e.Reason = "unsupported", rule.Unsupported
	case rule.Inherent != "":
		e.Support, e.Reason = "inherent", rule.Inherent
	default:
		e.Support, e.Supervision = "mapped", rule.NeedsSupervision()
	}
	e.ReasonIw, e.NoteIw = restrictions.Hebrew[e.Reason], restrictions.Hebrew[e.Note]
	return e
}

// catalog lists every restriction the pages offer, in the app's groups, with what it does on
// an iPhone.
func (s *Server) catalog(w http.ResponseWriter, r *http.Request) {
	var out []CatalogEntry
	for _, key := range []string{"camera", "screen_capture", "status_bar", "master_volume"} {
		out = append(out, entry("DeviceState", key, texts.DeviceStateLabels[key], "device", restrictions.DeviceStates[key]))
	}
	for _, c := range s.texts.Categories {
		for _, key := range c.Restrictions {
			out = append(out, entry("UserRestriction", key, s.texts.Labels[key], c.ID, restrictions.UserRestrictions[key]))
		}
	}
	for _, kind := range []string{"Hidden", "Suspended", "UninstallBlocked", "Ucd", "Mdd"} {
		out = append(out, entry(kind, "", "", "apps", restrictions.BlockKinds[kind]))
	}
	reply(w, http.StatusOK, out)
}

// publicDevice tells the person holding a device what they need to sign in on it: its name
// and its profiles' names. The device's own home screen icon opens the pages with its UDID, so
// nothing lists the devices to someone who does not already hold one.
func (s *Server) publicDevice(w http.ResponseWriter, r *http.Request) {
	d, err := s.engine.Device(r.PathValue("udid"))
	if err != nil || !d.Enrolled {
		fail(w, http.StatusNotFound, "no such device")
		return
	}
	type profile struct {
		ID          int    `json:"id"`
		Name        string `json:"name"`
		HasPassword bool   `json:"hasPassword"`
	}
	profiles := []profile{}
	for _, p := range d.Profiles {
		profiles = append(profiles, profile{p.ID, p.Name, p.PasswordHash != ""})
	}
	var active *int
	if d.Active != nil {
		active = &d.Active.ID
	}
	reply(w, http.StatusOK, map[string]any{"udid": d.UDID, "name": d.Name, "profiles": profiles, "active": active})
}

// view is a device as a session sees it, without the profiles' password hashes
func view(d engine.Device, sess engine.Session, now time.Time) map[string]any {
	profiles := make([]map[string]any, 0, len(d.Profiles))
	for _, p := range d.Profiles {
		profiles = append(profiles, map[string]any{
			"id": p.ID, "name": p.Name, "hasPassword": p.PasswordHash != "", "endRule": p.EndRule,
			"blocks": p.Blocks, "schedule": p.Schedule,
		})
	}
	var profile *model.Profile
	if d.Active != nil {
		for i := range d.Profiles {
			if d.Profiles[i].ID == d.Active.ID {
				profile = &d.Profiles[i]
			}
		}
	}
	proof := sess.Proof()
	out := map[string]any{
		"udid": d.UDID, "name": d.Name, "model": d.Model, "osVersion": d.OSVersion,
		"supervised": d.Supervised, "enrolled": d.Enrolled, "lastSeen": d.LastSeen,
		"timeZone": d.TimeZone, "general": d.General, "profiles": profiles, "active": d.Active,
		"apps": d.Apps, "lastError": d.LastError,
		"canEnd":     model.CanEnd(d.Active, profile, proof, now),
		"canAddTime": model.CanAddTime(d.Active, profile, proof, now),
		"now":        now,
	}
	if sess.Admin {
		out["shortcuts"] = d.Shortcuts
	}
	return out
}

func (s *Server) devices(w http.ResponseWriter, r *http.Request) {
	sess, _ := s.session(r)
	var out []map[string]any
	for _, d := range s.engine.Devices() {
		out = append(out, view(d, sess, s.engine.Now()))
	}
	reply(w, http.StatusOK, out)
}

func (s *Server) device(w http.ResponseWriter, r *http.Request) {
	sess, udid, ok := s.forDevice(w, r)
	if !ok {
		return
	}
	d, err := s.engine.Device(udid)
	if err != nil {
		done(w, err)
		return
	}
	v := view(d, sess, s.engine.Now())
	if !sess.Admin {
		v["session"] = map[string]any{"profile": sess.Profile, "current": s.engine.SessionCurrent(udid, sess)}
	}
	reply(w, http.StatusOK, v)
}

// Admin operations

func (s *Server) deviceSettings(w http.ResponseWriter, r *http.Request) {
	var body struct{ Name, TimeZone string }
	if read(w, r, &body) {
		done(w, s.engine.SetDeviceSettings(r.PathValue("udid"), body.Name, body.TimeZone))
	}
}

func (s *Server) removeDevice(w http.ResponseWriter, r *http.Request) {
	s.engine.RemoveDevice(r.PathValue("udid"))
	done(w, nil)
}

func (s *Server) refresh(w http.ResponseWriter, r *http.Request) {
	done(w, s.engine.RefreshDevice(r.PathValue("udid")))
}

func (s *Server) resend(w http.ResponseWriter, r *http.Request) {
	done(w, s.engine.Resend(r.PathValue("udid")))
}

func (s *Server) createProfile(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Name     string
		Template model.Template
		CopyOf   *int
	}
	if !read(w, r, &body) {
		return
	}
	if body.Template == "" {
		body.Template = model.Empty
	}
	id, err := s.engine.CreateProfile(r.PathValue("udid"), body.Name, body.Template, body.CopyOf)
	if err != nil {
		done(w, err)
		return
	}
	reply(w, http.StatusOK, map[string]int{"id": id})
}

func (s *Server) deleteProfile(w http.ResponseWriter, r *http.Request) {
	if id, ok := intPath(w, r, "id"); ok {
		done(w, s.engine.DeleteProfile(r.PathValue("udid"), id))
	}
}

func (s *Server) liftable(w http.ResponseWriter, r *http.Request) {
	id, ok := intPath(w, r, "id")
	var body struct {
		Kind, Key string
		Liftable  bool
	}
	if ok && read(w, r, &body) {
		done(w, s.engine.SetBlockLiftable(r.PathValue("udid"), id, body.Kind, body.Key, body.Liftable))
	}
}

func (s *Server) removeWindow(w http.ResponseWriter, r *http.Request) {
	id, ok := intPath(w, r, "id")
	index, ok2 := intPath(w, r, "index")
	if ok && ok2 {
		done(w, s.engine.RemoveScheduleWindow(r.PathValue("udid"), id, index))
	}
}

func (s *Server) general(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Kind, Key string
		Blocked   bool
	}
	if read(w, r, &body) {
		done(w, s.engine.SetGeneralBlock(r.PathValue("udid"), body.Kind, body.Key, body.Blocked))
	}
}

func (s *Server) generalAllowed(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Kind, Key string
		Profile   int
		Allowed   bool
	}
	if read(w, r, &body) {
		done(w, s.engine.SetGeneralAllowed(r.PathValue("udid"), body.Kind, body.Key, body.Profile, body.Allowed))
	}
}

func (s *Server) createShortcut(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Profile   int
		Minutes   int
		EndAction model.EndAction
		Label     string
	}
	if !read(w, r, &body) {
		return
	}
	if body.EndAction == "" {
		body.EndAction = model.NoProfile
	}
	sc, err := s.engine.CreateShortcut(r.PathValue("udid"), body.Profile, body.Minutes, body.EndAction, body.Label)
	if err != nil {
		done(w, err)
		return
	}
	reply(w, http.StatusOK, sc)
}

func (s *Server) deleteShortcut(w http.ResponseWriter, r *http.Request) {
	done(w, s.engine.DeleteShortcut(r.PathValue("udid"), r.PathValue("token")))
}

// Operations for the admin and for profiles

func (s *Server) updateProfile(w http.ResponseWriter, r *http.Request) {
	sess, udid, ok := s.forDevice(w, r)
	id, ok2 := intPath(w, r, "id")
	var body struct {
		Name     *string
		EndRule  *model.EndRule
		Password *string
	}
	if ok && ok2 && read(w, r, &body) {
		done(w, s.engine.UpdateProfile(udid, id, sess, body.Name, body.EndRule, body.Password))
	}
}

func (s *Server) profileBlock(w http.ResponseWriter, r *http.Request) {
	sess, udid, ok := s.forDevice(w, r)
	id, ok2 := intPath(w, r, "id")
	var body struct {
		Kind, Key string
		Blocked   bool
	}
	if ok && ok2 && read(w, r, &body) {
		done(w, s.engine.SetProfileBlock(udid, id, sess, model.Block{Kind: body.Kind, Key: body.Key}, body.Blocked))
	}
}

func (s *Server) addWindow(w http.ResponseWriter, r *http.Request) {
	sess, udid, ok := s.forDevice(w, r)
	id, ok2 := intPath(w, r, "id")
	var window model.ScheduleWindow
	if ok && ok2 && read(w, r, &window) {
		done(w, s.engine.AddScheduleWindow(udid, id, sess, window))
	}
}

func (s *Server) lift(w http.ResponseWriter, r *http.Request) {
	sess, udid, ok := s.forDevice(w, r)
	var body struct {
		Kind, Key string
		Lifted    bool
	}
	if ok && read(w, r, &body) {
		done(w, s.engine.LiftGeneral(udid, sess, body.Kind, body.Key, body.Lifted))
	}
}

func (s *Server) activate(w http.ResponseWriter, r *http.Request) {
	sess, udid, ok := s.forDevice(w, r)
	var body struct {
		Profile   int
		Minutes   int
		EndAction model.EndAction
	}
	if !ok || !read(w, r, &body) {
		return
	}
	if body.EndAction == "" {
		body.EndAction = model.NoProfile
	}
	done(w, s.engine.Activate(udid, body.Profile, body.Minutes, body.EndAction, model.Manual, sess.Proof()))
}

func (s *Server) end(w http.ResponseWriter, r *http.Request) {
	if sess, udid, ok := s.forDevice(w, r); ok {
		done(w, s.engine.End(udid, sess.Proof()))
	}
}

func (s *Server) addTime(w http.ResponseWriter, r *http.Request) {
	sess, udid, ok := s.forDevice(w, r)
	var body struct{ Minutes int }
	if ok && read(w, r, &body) {
		done(w, s.engine.AddTime(udid, body.Minutes, sess.Proof()))
	}
}

// Shortcut links and the webhook

var shortcutPage = template.Must(template.New("s").Parse(`<!doctype html>
<html lang="he" dir="rtl"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>{{.Title}}</title>
<style>
body{font-family:-apple-system,system-ui,sans-serif;display:flex;align-items:center;justify-content:center;
min-height:100vh;margin:0;padding:16px;box-sizing:border-box;background:#f2f2f7;color:#1c1c1e;text-align:center}
@media (prefers-color-scheme:dark){body{background:#000;color:#f2f2f7}}
p{font-size:1.4rem;line-height:1.5;max-width:28rem}
</style></head><body><p>{{.Message}}</p></body></html>`))

// runShortcut is a tap on a home screen shortcut: it turns its profile on, as the Android app's
// shortcut does, and says so.
func (s *Server) runShortcut(w http.ResponseWriter, r *http.Request) {
	name, sc, err := s.engine.RunShortcut(r.PathValue("token"))
	iw := s.texts.Strings["iw"]
	message := iw["failed"]
	switch {
	case err == nil && sc.Minutes > 0:
		message = format(iw["profile_turned_on_for"], name, sc.Minutes)
	case err == nil:
		message = format(iw["profile_turned_on"], name)
	case errors.Is(err, engine.ErrNotAllowed):
		message = iw["profile_switch_not_allowed"]
	case errors.Is(err, engine.ErrInvalid):
		w.WriteHeader(http.StatusNotFound)
	}
	if message == "" {
		message = "—"
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	_ = shortcutPage.Execute(w, map[string]string{"Title": name, "Message": message})
}

func format(pattern string, args ...any) string {
	for i, a := range args {
		pattern = strings.ReplaceAll(pattern, fmt.Sprintf("{%d}", i+1), fmt.Sprint(a))
	}
	return pattern
}

// webhook takes NanoMDM's events. It listens on the internal network only (see the
// deployment); with a key set, a request must also carry NanoMDM's signature.
func (s *Server) webhook(w http.ResponseWriter, r *http.Request) {
	body, err := io.ReadAll(io.LimitReader(r.Body, 16<<20))
	if err != nil {
		fail(w, http.StatusBadRequest, "unreadable")
		return
	}
	if s.cfg.WebhookKey != "" && !mdm.VerifyHMAC([]byte(s.cfg.WebhookKey), body, r.Header.Get("X-Hmac-Signature")) {
		fail(w, http.StatusUnauthorized, "bad signature")
		return
	}
	var ev mdm.Event
	if err := json.Unmarshal(body, &ev); err != nil {
		fail(w, http.StatusBadRequest, "not an event")
		return
	}
	s.engine.HandleEvent(&ev)
	w.WriteHeader(http.StatusNoContent)
}
