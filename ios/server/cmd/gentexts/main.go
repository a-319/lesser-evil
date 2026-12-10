// Command gentexts copies the Android app's texts into texts/data/texts.json. Run it with
// go generate ./... from ios/server after changing the app's strings.
package main

import (
	"encoding/json"
	"log"
	"os"
	"path/filepath"
	"runtime"

	"github.com/a-319/lesser-evil/ios/server/texts"
)

func main() {
	t, err := texts.Generate()
	if err != nil {
		log.Fatal(err)
	}
	b, err := json.MarshalIndent(t, "", "  ")
	if err != nil {
		log.Fatal(err)
	}
	_, here, _, _ := runtime.Caller(0)
	out := filepath.Join(filepath.Dir(here), "../../texts/data/texts.json")
	if err := os.WriteFile(out, append(b, '\n'), 0o644); err != nil {
		log.Fatal(err)
	}
	log.Printf("wrote %s", out)
}
