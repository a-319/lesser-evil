package restrictions

import (
	_ "embed"
	"fmt"
	"sync"

	"gopkg.in/yaml.v3"
)

// Apple's schema of the Restrictions payload, from github.com/apple/device-management
//
//go:embed data/com.apple.applicationaccess.yaml
var schemaYAML []byte

// KeyInfo is what Apple's schema says about one payload key on iOS.
type KeyInfo struct {
	Type       string
	Supervised bool
	// Introduced is the first iOS version, empty for keys there from the start, or "n/a"
	// when the key is not for iOS
	Introduced string
	// Removed is the iOS version that dropped it, if any
	Removed string
}

var (
	schemaOnce sync.Once
	schemaKeys map[string]KeyInfo
	schemaErr  error
)

// Schema returns Apple's description of every Restrictions key, by key.
func Schema() (map[string]KeyInfo, error) {
	schemaOnce.Do(func() {
		var doc struct {
			PayloadKeys []struct {
				Key         string `yaml:"key"`
				Type        string `yaml:"type"`
				SupportedOS struct {
					IOS *struct {
						Introduced string `yaml:"introduced"`
						Removed    string `yaml:"removed"`
						Supervised bool   `yaml:"supervised"`
					} `yaml:"iOS"`
				} `yaml:"supportedOS"`
			} `yaml:"payloadkeys"`
		}
		if err := yaml.Unmarshal(schemaYAML, &doc); err != nil {
			schemaErr = fmt.Errorf("reading Apple's restrictions schema: %w", err)
			return
		}
		schemaKeys = map[string]KeyInfo{}
		for _, k := range doc.PayloadKeys {
			info := KeyInfo{Type: k.Type}
			if ios := k.SupportedOS.IOS; ios != nil {
				info.Supervised = ios.Supervised
				info.Introduced = ios.Introduced
				info.Removed = ios.Removed
			}
			schemaKeys[k.Key] = info
		}
	})
	return schemaKeys, schemaErr
}

// NeedsSupervision reports whether any setting of the rule works only on a supervised device.
func (r Rule) NeedsSupervision() bool {
	keys, err := Schema()
	if err != nil {
		return true
	}
	if r.AppList {
		return keys[appListKeys[0]].Supervised
	}
	for _, s := range r.Settings {
		if keys[s.Key].Supervised {
			return true
		}
	}
	return false
}
