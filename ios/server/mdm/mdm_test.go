package mdm

import (
	"testing"

	"howett.net/plist"
)

// Answers recorded from NanoMDM v0.9.0
func TestEnqueueResult(t *testing.T) {
	cmd := DeviceLock()
	pushFailed := `{"status":{"D1":{"push_error":"push data missing for id"}},"command_uuid":"BA51","request_type":"DeviceLock"}`
	if err := enqueueResult(cmd, "D1", 500, "500 Internal Server Error", []byte(pushFailed)); err != nil {
		t.Errorf("queued with a failed push is queued: %v", err)
	}
	notQueued := `{"status":{"D1":{"command_error":"storage error"}},"command_uuid":"BA51"}`
	if err := enqueueResult(cmd, "D1", 500, "500", []byte(notQueued)); err == nil {
		t.Error("a command that was not queued is an error")
	}
	if err := enqueueResult(cmd, "D1", 401, "401 Unauthorized", []byte("Unauthorized")); err == nil {
		t.Error("a wrong key is an error")
	}
	if err := enqueueResult(cmd, "D1", 200, "200 OK", []byte(`{"command_uuid":"X","status":{"D1":{"push_result":"abc"}}}`)); err != nil {
		t.Error(err)
	}
}

func TestConfigurationProfile(t *testing.T) {
	raw, err := ConfigurationProfile(GeneralIdentifier, "General", RestrictionsPayload(map[string]any{"allowCamera": false}))
	if err != nil {
		t.Fatal(err)
	}
	var p struct {
		PayloadType              string
		PayloadIdentifier        string
		PayloadRemovalDisallowed bool
		PayloadContent           []map[string]any
	}
	if _, err := plist.Unmarshal(raw, &p); err != nil {
		t.Fatal(err)
	}
	c := p.PayloadContent[0]
	if p.PayloadType != "Configuration" || p.PayloadIdentifier != GeneralIdentifier || !p.PayloadRemovalDisallowed ||
		c["PayloadType"] != "com.apple.applicationaccess" || c["allowCamera"] != false ||
		c["PayloadUUID"] == "" || c["PayloadIdentifier"] != GeneralIdentifier+".0" {
		t.Errorf("%+v", p)
	}
}

func TestParseReport(t *testing.T) {
	raw := []byte(`<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0"><dict>
<key>CommandUUID</key><string>U1</string><key>Status</key><string>Error</string>
<key>ErrorChain</key><array><dict><key>LocalizedDescription</key><string>Profile Installation Failed</string></dict>
<dict><key>LocalizedDescription</key><string>The restrictions need a supervised device</string></dict></array>
</dict></plist>`)
	r, err := ParseReport(raw)
	if err != nil || r.Status != "Error" || r.Error() != "Profile Installation Failed: The restrictions need a supervised device" {
		t.Errorf("%+v %v", r, err)
	}
}
