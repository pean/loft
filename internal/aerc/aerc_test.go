package aerc

import (
	"os"
	"strings"
	"testing"
)

func TestAdvanceChain(t *testing.T) {
	got := BindLine(AdvanceChain([]string{"-inbox", "-unread"}))
	want := ":mark<Enter>:next<Enter>:tag -inbox -unread<Enter>:unmark -a<Enter>:read<Enter>:pipe -b -m loft mail view<Enter>"
	if got != want {
		t.Errorf("chain\n got %s\nwant %s", got, want)
	}
}

// The shipped binds must stay in sync with AdvanceChain.
func TestContribBindsMatchChain(t *testing.T) {
	b, err := os.ReadFile("../../contrib/aerc/binds.conf")
	if err != nil {
		t.Fatal(err)
	}
	binds := string(b)
	for name, tags := range map[string][]string{
		"archive": {"-inbox", "-unread"},
		"delete":  {"+trash", "-inbox", "-unread"},
		"snooze":  {"-inbox", "+snoozed"},
	} {
		if !strings.Contains(binds, BindLine(AdvanceChain(tags))) {
			t.Errorf("binds.conf has no %s bind matching AdvanceChain(%v)", name, tags)
		}
	}
}
