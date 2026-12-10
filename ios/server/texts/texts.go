// Package texts gives the server the Android app's own words: the names of the restrictions,
// how they are grouped, and the wording of the profile screens, in English and Hebrew.
//
// They are generated from the app's strings.xml and UserRestrictionsRepository.kt into
// data/texts.json (go generate), and a test fails when that copy is out of date - so a
// translation fixed in the app reaches the iPhone side by running one command.
package texts

//go:generate go run ../cmd/gentexts

import (
	_ "embed"
	"encoding/json"
)

// Category is one group of restrictions, in the app's order.
type Category struct {
	ID           string   `json:"id"`
	Title        string   `json:"title"`
	Restrictions []string `json:"restrictions"`
}

// Texts is everything taken from the app.
type Texts struct {
	Categories []Category `json:"categories"`
	// Labels maps a restriction's value to the name of its string
	Labels map[string]string `json:"labels"`
	// Strings maps a language to string names and their text
	Strings map[string]map[string]string `json:"strings"`
}

//go:embed data/texts.json
var embedded []byte

// Load returns the texts the server was built with.
func Load() (*Texts, error) {
	var t Texts
	err := json.Unmarshal(embedded, &t)
	return &t, err
}
