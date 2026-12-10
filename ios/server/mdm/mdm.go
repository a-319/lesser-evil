// Package mdm speaks to the iPhone through NanoMDM: it builds configuration profiles and
// commands, hands them to NanoMDM's API, and reads what devices report back through its
// webhook.
package mdm

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"strings"
	"time"

	"howett.net/plist"
)

// NewUUID returns a random UUID in the upper-case form Apple uses.
func NewUUID() string {
	var b [16]byte
	_, _ = rand.Read(b[:])
	b[6] = b[6]&0x0f | 0x40
	b[8] = b[8]&0x3f | 0x80
	return strings.ToUpper(fmt.Sprintf("%x-%x-%x-%x-%x", b[0:4], b[4:6], b[6:8], b[8:10], b[10:16]))
}

// Profile identifiers. Installing a profile with an identifier already installed replaces it.
const (
	GeneralIdentifier = "lesser.evil.general"
	ProfileIdentifier = "lesser.evil.profile"
	ShortcutPrefix    = "lesser.evil.shortcut."
	PanelIdentifier   = "lesser.evil.panel"
)

// ConfigurationProfile wraps payloads in a .mobileconfig. A profile the server installs cannot
// be removed on the device (on a supervised one; elsewhere only by leaving management).
func ConfigurationProfile(identifier, name string, payloads ...map[string]any) ([]byte, error) {
	content := make([]any, 0, len(payloads))
	for i, p := range payloads {
		p["PayloadIdentifier"] = fmt.Sprintf("%s.%d", identifier, i)
		p["PayloadUUID"] = NewUUID()
		p["PayloadVersion"] = 1
		content = append(content, p)
	}
	return plist.MarshalIndent(map[string]any{
		"PayloadContent":           content,
		"PayloadDisplayName":       name,
		"PayloadIdentifier":        identifier,
		"PayloadOrganization":      "lesser.evil",
		"PayloadRemovalDisallowed": true,
		"PayloadType":              "Configuration",
		"PayloadUUID":              NewUUID(),
		"PayloadVersion":           1,
	}, plist.XMLFormat, "\t")
}

// RestrictionsPayload is a Restrictions payload holding settings.
func RestrictionsPayload(settings map[string]any) map[string]any {
	p := map[string]any{"PayloadType": "com.apple.applicationaccess"}
	for k, v := range settings {
		p[k] = v
	}
	return p
}

// WebClipPayload puts an icon on the home screen that opens link - the iPhone's form of the
// Android app's profile shortcut.
func WebClipPayload(label, link string) map[string]any {
	return map[string]any{
		"PayloadType":         "com.apple.webClip.managed",
		"Label":               label,
		"URL":                 link,
		"IsRemovable":         true,
		"FullScreen":          false,
		"IgnoreManifestScope": true,
	}
}

// Command is an MDM command to be queued.
type Command struct {
	UUID string
	Type string
	body map[string]any
}

func newCommand(requestType string, fields map[string]any) Command {
	body := map[string]any{"RequestType": requestType}
	for k, v := range fields {
		body[k] = v
	}
	return Command{UUID: NewUUID(), Type: requestType, body: body}
}

// Plist is the command as NanoMDM's enqueue API takes it.
func (c Command) Plist() ([]byte, error) {
	return plist.MarshalIndent(map[string]any{"CommandUUID": c.UUID, "Command": c.body},
		plist.XMLFormat, "\t")
}

func InstallProfile(profile []byte) Command {
	return newCommand("InstallProfile", map[string]any{"Payload": profile})
}

func RemoveProfile(identifier string) Command {
	return newCommand("RemoveProfile", map[string]any{"Identifier": identifier})
}

// DeviceLock locks the screen, for a profile that ends that way.
func DeviceLock() Command { return newCommand("DeviceLock", nil) }

// DeviceInformation asks for what the admin pages show about a device.
func DeviceInformation() Command {
	return newCommand("DeviceInformation", map[string]any{
		"Queries": []string{"DeviceName", "Model", "OSVersion", "IsSupervised", "SerialNumber"},
	})
}

// InstalledApplicationList asks for the apps, which are offered for blocking.
func InstalledApplicationList() Command {
	return newCommand("InstalledApplicationList", map[string]any{"ManagedAppsOnly": false})
}

// ProfileList asks which profiles are installed, to put right anything that drifted.
func ProfileList() Command { return newCommand("ProfileList", nil) }

// Client talks to NanoMDM's API.
type Client struct {
	BaseURL string
	APIKey  string
	HTTP    *http.Client
}

// Enqueue queues cmd for a device and sends it a push, so it is carried out now.
func (c *Client) Enqueue(ctx context.Context, udid string, cmd Command) error {
	body, err := cmd.Plist()
	if err != nil {
		return err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPut,
		strings.TrimSuffix(c.BaseURL, "/")+"/v1/enqueue/"+url.PathEscape(udid), bytes.NewReader(body))
	if err != nil {
		return err
	}
	req.SetBasicAuth("nanomdm", c.APIKey)
	client := c.HTTP
	if client == nil {
		client = &http.Client{Timeout: 30 * time.Second}
	}
	resp, err := client.Do(req)
	if err != nil {
		return fmt.Errorf("queueing %s: %w", cmd.Type, err)
	}
	defer resp.Body.Close()
	answer, _ := io.ReadAll(io.LimitReader(resp.Body, 64<<10))
	return enqueueResult(cmd, udid, resp.StatusCode, resp.Status, answer)
}

// enqueueResult reads NanoMDM's answer to an enqueue. It answers 500 when the push failed even
// though the command was queued, and the device will still fetch it at its next check-in; so
// only a failure to queue is an error, and a failed push is merely logged. Treating it as an
// error would queue the same command again on every tick.
func enqueueResult(cmd Command, udid string, code int, status string, answer []byte) error {
	var result struct {
		Status map[string]struct {
			PushError    string `json:"push_error"`
			CommandError string `json:"command_error"`
		} `json:"status"`
		PushError    string `json:"push_error"`
		CommandError string `json:"command_error"`
		CommandUUID  string `json:"command_uuid"`
	}
	if err := json.Unmarshal(answer, &result); err != nil || result.CommandUUID == "" {
		if code >= 300 {
			return fmt.Errorf("queueing %s: NanoMDM answered %s: %s", cmd.Type, status, answer)
		}
		return nil
	}
	if result.CommandError != "" {
		return fmt.Errorf("queueing %s: %s", cmd.Type, result.CommandError)
	}
	s := result.Status[udid]
	if s.CommandError != "" {
		return fmt.Errorf("queueing %s: %s", cmd.Type, s.CommandError)
	}
	if push := s.PushError + result.PushError; push != "" {
		log.Printf("device %s: %s queued, but the push failed (it is fetched at the next check-in): %s",
			udid, cmd.Type, push)
	}
	return nil
}

// UploadPushCert hands NanoMDM the push certificate and its key, both PEM, and returns the
// certificate's topic.
func (c *Client) UploadPushCert(ctx context.Context, pem []byte) (string, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodPut,
		strings.TrimSuffix(c.BaseURL, "/")+"/v1/pushcert", bytes.NewReader(pem))
	if err != nil {
		return "", err
	}
	req.SetBasicAuth("nanomdm", c.APIKey)
	client := c.HTTP
	if client == nil {
		client = &http.Client{Timeout: 30 * time.Second}
	}
	resp, err := client.Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	answer, _ := io.ReadAll(io.LimitReader(resp.Body, 64<<10))
	var result struct {
		Topic string `json:"topic"`
		Error string `json:"error"`
	}
	_ = json.Unmarshal(answer, &result)
	if resp.StatusCode >= 300 || result.Topic == "" {
		return "", fmt.Errorf("NanoMDM answered %s: %s", resp.Status, strings.TrimSpace(string(answer)))
	}
	return result.Topic, nil
}

// EnrollmentProfile is what a device installs to come under management: a SCEP payload for its
// identity certificate and the MDM payload naming this server. On a supervised device it cannot
// be removed.
func EnrollmentProfile(publicURL, scepChallenge, topic string) ([]byte, error) {
	base := strings.TrimSuffix(publicURL, "/")
	scepUUID := NewUUID()
	return plist.MarshalIndent(map[string]any{
		"PayloadContent": []any{
			map[string]any{
				"PayloadContent": map[string]any{
					"Key Type": "RSA", "Challenge": scepChallenge, "Key Usage": 5,
					"Keysize": 2048, "URL": base + "/scep",
				},
				"PayloadIdentifier": "lesser.evil.enroll.scep",
				"PayloadType":       "com.apple.security.scep",
				"PayloadUUID":       scepUUID,
				"PayloadVersion":    1,
			},
			map[string]any{
				"AccessRights":            8191,
				"CheckOutWhenRemoved":     true,
				"IdentityCertificateUUID": scepUUID,
				"PayloadIdentifier":       "lesser.evil.enroll.mdm",
				"PayloadType":             "com.apple.mdm",
				"PayloadUUID":             NewUUID(),
				"PayloadVersion":          1,
				"ServerCapabilities":      []string{"com.apple.mdm.per-user-connections"},
				"ServerURL":               base + "/mdm",
				"SignMessage":             true,
				"Topic":                   topic,
			},
		},
		"PayloadDisplayName":       "lesser.evil",
		"PayloadDescription":       "Parental controls",
		"PayloadIdentifier":        "lesser.evil.enroll",
		"PayloadRemovalDisallowed": true,
		"PayloadType":              "Configuration",
		"PayloadUUID":              NewUUID(),
		"PayloadVersion":           1,
	}, plist.XMLFormat, "\t")
}

// Event is what NanoMDM's webhook sends, reduced to what the server uses.
type Event struct {
	Topic string `json:"topic"`
	Ack   *struct {
		UDID        string `json:"udid"`
		Status      string `json:"status"`
		CommandUUID string `json:"command_uuid"`
		RawPayload  []byte `json:"raw_payload"`
	} `json:"acknowledge_event"`
	Checkin *struct {
		UDID       string `json:"udid"`
		RawPayload []byte `json:"raw_payload"`
	} `json:"checkin_event"`
}

// UDID is the device the event is about.
func (e *Event) UDID() string {
	if e.Ack != nil {
		return e.Ack.UDID
	}
	if e.Checkin != nil {
		return e.Checkin.UDID
	}
	return ""
}

// VerifyHMAC checks the signature NanoMDM puts on a webhook request when given a key.
func VerifyHMAC(key, body []byte, signature string) bool {
	mac := hmac.New(sha256.New, key)
	mac.Write(body)
	want := mac.Sum(nil)
	got, err := base64.StdEncoding.DecodeString(signature)
	return err == nil && hmac.Equal(want, got)
}

// Report is the body of a device's answer to a command.
type Report struct {
	Status      string `plist:"Status"`
	CommandUUID string `plist:"CommandUUID"`
	ErrorChain  []struct {
		LocalizedDescription string `plist:"LocalizedDescription"`
	} `plist:"ErrorChain"`
	QueryResponses           map[string]any `plist:"QueryResponses"`
	InstalledApplicationList []App          `plist:"InstalledApplicationList"`
	ProfileList              []struct {
		PayloadIdentifier string `plist:"PayloadIdentifier"`
	} `plist:"ProfileList"`
}

// App is one installed app as a device reports it.
type App struct {
	Identifier string `plist:"Identifier" json:"id"`
	Name       string `plist:"Name" json:"name"`
}

// ParseReport reads a device's answer.
func ParseReport(raw []byte) (*Report, error) {
	var r Report
	if _, err := plist.Unmarshal(raw, &r); err != nil {
		return nil, err
	}
	return &r, nil
}

// Error is the device's explanation of a failed command.
func (r *Report) Error() string {
	var parts []string
	for _, e := range r.ErrorChain {
		parts = append(parts, e.LocalizedDescription)
	}
	return strings.Join(parts, ": ")
}
