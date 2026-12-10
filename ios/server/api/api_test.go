package api

import (
	"bytes"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"

	"github.com/a-319/lesser-evil/ios/server/engine"
	"github.com/a-319/lesser-evil/ios/server/texts"
)

const udid = "DEV1"

func setup(t *testing.T) (*httptest.Server, *engine.Engine) {
	t.Helper()
	e, err := engine.Open(filepath.Join(t.TempDir(), "s.json"), nil)
	if err != nil {
		t.Fatal(err)
	}
	tx, err := texts.Load()
	if err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(New(Config{PublicURL: "https://mdm.example.org", SCEPChallenge: "c", WebhookKey: "k"}, e, tx).Handler())
	t.Cleanup(srv.Close)
	return srv, e
}

func call(t *testing.T, srv *httptest.Server, method, path, token string, body any) (int, map[string]any) {
	t.Helper()
	var buf bytes.Buffer
	if body != nil {
		_ = json.NewEncoder(&buf).Encode(body)
	}
	req, _ := http.NewRequest(method, srv.URL+path, &buf)
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var out map[string]any
	_ = json.NewDecoder(resp.Body).Decode(&out)
	return resp.StatusCode, out
}

func webhook(t *testing.T, srv *httptest.Server, key string, event string) int {
	body := []byte(event)
	req, _ := http.NewRequest("POST", srv.URL+"/webhook", bytes.NewReader(body))
	mac := hmac.New(sha256.New, []byte(key))
	mac.Write(body)
	req.Header.Set("X-Hmac-Signature", base64.StdEncoding.EncodeToString(mac.Sum(nil)))
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	return resp.StatusCode
}

func TestFlow(t *testing.T) {
	srv, e := setup(t)

	// Enrollment arrives through the webhook, and only with the right signature
	event := `{"topic":"mdm.TokenUpdate","created_at":"2026-12-08T10:00:00Z","checkin_event":{"udid":"DEV1","raw_payload":""}}`
	if code := webhook(t, srv, "wrong", event); code != http.StatusUnauthorized {
		t.Errorf("an unsigned webhook is refused: %d", code)
	}
	if code := webhook(t, srv, "k", event); code != http.StatusNoContent {
		t.Fatalf("webhook: %d", code)
	}
	if d, err := e.Device(udid); err != nil || !d.Enrolled {
		t.Fatal("enrolled by the webhook")
	}

	// First run: whoever sets the password first is the admin, once
	if code, _ := call(t, srv, "GET", "/api/devices", "", nil); code != http.StatusUnauthorized {
		t.Error("nothing without signing in")
	}
	code, out := call(t, srv, "POST", "/api/setup", "", map[string]string{"password": "admin-pass"})
	admin, _ := out["token"].(string)
	if code != 200 || admin == "" {
		t.Fatal("setup", code, out)
	}
	if code, _ := call(t, srv, "POST", "/api/setup", "", map[string]string{"password": "other"}); code != http.StatusConflict {
		t.Error("setup only once")
	}

	_, out = call(t, srv, "POST", "/api/devices/DEV1/profiles", admin, map[string]string{"name": "Noa", "template": "YoungChild"})
	noa := int(out["id"].(float64))
	_, out = call(t, srv, "POST", "/api/devices/DEV1/profiles", admin, map[string]string{"name": "Yoni"})
	yoni := int(out["id"].(float64))
	pw := "noa-1234"
	if code, _ := call(t, srv, "PATCH", "/api/devices/DEV1/profiles/"+itoa(noa), admin, map[string]any{"password": pw}); code != 200 {
		t.Fatal("password set")
	}

	// The page for the person holding the device names its profiles, and nothing more
	code, out = call(t, srv, "GET", "/api/devices/DEV1/public", "", nil)
	if code != 200 || len(out["profiles"].([]any)) != 2 || strings.Contains(mustJSON(out), "passwordHash") {
		t.Errorf("public page: %v", out)
	}

	// Entering a profile's password, without naming the device, turns it on and signs in
	code, out = call(t, srv, "POST", "/api/login", "", map[string]string{"password": pw})
	child, _ := out["token"].(string)
	if code != 200 || child == "" {
		t.Fatal("profile login", code, out)
	}
	if d, _ := e.Device(udid); d.Active == nil || d.Active.ID != noa {
		t.Error("the profile was turned on")
	}
	if code, _ := call(t, srv, "GET", "/api/devices", child, nil); code != http.StatusUnauthorized {
		t.Error("a profile session does not list devices")
	}
	code, out = call(t, srv, "GET", "/api/devices/DEV1", child, nil)
	if code != 200 || out["shortcuts"] != nil || strings.Contains(mustJSON(out), "passwordHash") {
		t.Errorf("a profile sees its device without secrets: %v", out)
	}
	if code, out := call(t, srv, "POST", "/api/devices/DEV1/end", child, nil); code != http.StatusForbidden || out["error"] != "not_allowed" {
		t.Errorf("admin-only profile is not ended by its own password: %d %v", code, out)
	}
	if code, _ := call(t, srv, "PUT", "/api/devices/DEV1/general", child, map[string]any{"kind": "DeviceState", "key": "camera", "blocked": true}); code != http.StatusUnauthorized {
		t.Error("general restrictions are the admin's")
	}
	if code, _ := call(t, srv, "PUT", "/api/devices/DEV1/profiles/"+itoa(noa)+"/blocks", child, map[string]any{"kind": "DeviceState", "key": "camera", "blocked": true}); code != 200 {
		t.Error("a profile may add to itself")
	}

	// Entering without a password: not into a profile that has one
	if code, out := call(t, srv, "POST", "/api/login/free", "", map[string]any{"device": "DEV1"}); code != http.StatusForbidden || out["error"] != "password_needed" {
		t.Errorf("free entry into a profile with a password: %d %v", code, out)
	}
	call(t, srv, "POST", "/api/devices/DEV1/end", admin, nil)
	code, out = call(t, srv, "POST", "/api/login/free", "", map[string]any{"device": "DEV1", "profile": yoni})
	if code != 200 {
		t.Errorf("choosing a profile without a password: %d %v", code, out)
	}
	if code, _ := call(t, srv, "GET", "/api/devices/OTHER", out["token"].(string), nil); code != http.StatusUnauthorized {
		t.Error("a profile session is for its own device")
	}

	// A shortcut link turns its profile on and says so in Hebrew
	call(t, srv, "POST", "/api/devices/DEV1/end", admin, nil)
	_, out = call(t, srv, "POST", "/api/devices/DEV1/shortcuts", admin, map[string]any{"profile": noa, "minutes": 30})
	resp, err := http.Get(srv.URL + "/s/" + out["token"].(string))
	if err != nil {
		t.Fatal(err)
	}
	var page bytes.Buffer
	_, _ = page.ReadFrom(resp.Body)
	resp.Body.Close()
	if !strings.Contains(page.String(), "Noa הופעל ל־30 דקות") {
		t.Errorf("shortcut page: %s", page.String())
	}

	// Catalog: every restriction, with what it does on an iPhone
	req, _ := http.NewRequest("GET", srv.URL+"/api/catalog", nil)
	resp, _ = http.DefaultClient.Do(req)
	var catalog []CatalogEntry
	_ = json.NewDecoder(resp.Body).Decode(&catalog)
	resp.Body.Close()
	kinds := map[string]int{}
	for _, c := range catalog {
		kinds[c.Support]++
		if c.Kind == "UserRestriction" && c.Label == "" {
			t.Errorf("%s has no label", c.Key)
		}
	}
	if kinds["mapped"] < 30 || kinds["inherent"] < 5 || kinds["unsupported"] < 10 {
		t.Errorf("catalog: %v", kinds)
	}
}

func itoa(n int) string { b, _ := json.Marshal(n); return string(b) }

func mustJSON(v any) string { b, _ := json.Marshal(v); return string(b) }

func TestGuessingIsSlowedDown(t *testing.T) {
	srv, _ := setup(t)
	call(t, srv, "POST", "/api/setup", "", map[string]string{"password": "right-one"})
	for i := 0; i < 5; i++ {
		if code, _ := call(t, srv, "POST", "/api/login", "", map[string]string{"password": "wrong"}); code != http.StatusUnauthorized {
			t.Fatalf("guess %d: %d", i, code)
		}
	}
	if code, _ := call(t, srv, "POST", "/api/login", "", map[string]string{"password": "right-one"}); code != http.StatusTooManyRequests {
		t.Errorf("after five wrong guesses even the right password waits: %d", code)
	}
}
