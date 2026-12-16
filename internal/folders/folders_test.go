package folders

import (
	"testing"
	"unicode/utf8"

	"github.com/pean/loft/internal/querymap"
)

func TestPad(t *testing.T) {
	if got := pad("Inbox", 8, 0); got != "Inbox   " {
		t.Errorf("pad = %q", got)
	}
	if got := pad("Ränta nyheter", 6, 0); utf8.RuneCountInString(got) != 6 || got[len(got)-3:] != "…" {
		t.Errorf("truncate = %q", got)
	}
	// escape codes don't count towards the width
	if got := pad("\x1b[1mab", 4, 4); got != "\x1b[1mab  " {
		t.Errorf("invisible = %q", got)
	}
}

func TestKeys(t *testing.T) {
	u := &ui{folders: []querymap.Folder{{Name: "Inbox"}, {Name: "Sent"}, {Name: "Work/Inbox"}}}
	steps := []struct {
		key    string
		cursor int
	}{
		{"j", 1}, {"\x1b[B", 2}, {"j", 2}, // clamps at the bottom
		{"k", 1}, {"\x1bOA", 0}, {"k", 0}, // clamps at the top
		{"G", 2}, {"g", 0},
	}
	for _, s := range steps {
		u.key(s.key)
		if u.cursor != s.cursor {
			t.Fatalf("after %q cursor = %d, want %d", s.key, u.cursor, s.cursor)
		}
	}
	if u.key("q") != actQuit || u.key("r") != actReload || u.key("s") != actSync {
		t.Error("q/r/s actions")
	}
}
