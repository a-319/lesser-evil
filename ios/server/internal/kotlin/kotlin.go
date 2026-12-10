// Package kotlin reads the few facts the server shares with the Android app straight from its
// Kotlin source, so the tests can tell when the two have drifted apart.
package kotlin

import (
	"bufio"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"strings"
)

// SourceDir is the Android app's source directory.
func SourceDir() string {
	_, here, _, _ := runtime.Caller(0)
	return filepath.Join(filepath.Dir(here), "../../../../app/src/main/java/lesser/evil")
}

// Read returns one of the app's source files.
func Read(name string) (string, error) {
	b, err := os.ReadFile(filepath.Join(SourceDir(), name))
	return string(b), err
}

// EnumEntries lists the entries of an enum class in src, by name.
func EnumEntries(src, enum string) []string {
	start := strings.Index(src, "enum class "+enum)
	if start < 0 {
		return nil
	}
	body := src[start:]
	body = body[strings.Index(body, "{")+1:]
	end := strings.Index(body, "}")
	if semi := strings.Index(body, ";"); semi >= 0 && semi < end {
		end = semi
	}
	body = body[:end]
	// Drop comments, which may hold capitalised words
	body = regexp.MustCompile(`(?s)/\*.*?\*/|//[^\n]*`).ReplaceAllString(body, "")
	// Drop each entry's arguments, which may hold commas, then split what is left
	for {
		flat := regexp.MustCompile(`\([^()]*\)`).ReplaceAllString(body, "")
		if flat == body {
			break
		}
		body = flat
	}
	var out []string
	for _, part := range strings.Split(body, ",") {
		if m := regexp.MustCompile(`^\s*([A-Z][A-Za-z0-9]*)\s*$`).FindStringSubmatch(part); m != nil {
			out = append(out, m[1])
		}
	}
	return out
}

// AndroidValues maps every UserManager constant to its value, from the framework's own
// constants kept in restrictions/data.
func AndroidValues() (map[string]string, error) {
	_, here, _, _ := runtime.Caller(0)
	f, err := os.Open(filepath.Join(filepath.Dir(here), "../../restrictions/data/android-user-restrictions.txt"))
	if err != nil {
		return nil, err
	}
	defer f.Close()
	values := map[string]string{}
	s := bufio.NewScanner(f)
	for s.Scan() {
		if name, value, ok := strings.Cut(s.Text(), "="); ok {
			values[name] = value
		}
	}
	return values, s.Err()
}
