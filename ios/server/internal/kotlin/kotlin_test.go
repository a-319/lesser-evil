package kotlin

import (
	"slices"
	"testing"
)

func TestEnumEntries(t *testing.T) {
	src := `
enum class A { One, Two, Three }
enum class B(val title: Int, val x: String) {
    // a Comment
    First(R.string.a, "x, y"),
    Second(f(1, 2), "z");

    val blocks get() = Third
}
enum class C {
    /** Doc */
    Only
}`
	for _, c := range []struct {
		enum string
		want []string
	}{{"A", []string{"One", "Two", "Three"}}, {"B", []string{"First", "Second"}}, {"C", []string{"Only"}}} {
		if got := EnumEntries(src, c.enum); !slices.Equal(got, c.want) {
			t.Errorf("%s: %v, want %v", c.enum, got, c.want)
		}
	}
}
