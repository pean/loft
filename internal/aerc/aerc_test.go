package aerc

import (
	"testing"
)

func TestAdvanceChain(t *testing.T) {
	got := BindLine(AdvanceChain([]string{"-inbox", "-unread"}))
	want := ":mark<Enter>:next<Enter>:tag -inbox -unread<Enter>:unmark -a<Enter>:read<Enter>:pipe -b -m loft mail view<Enter>"
	if got != want {
		t.Errorf("chain\n got %s\nwant %s", got, want)
	}
}
