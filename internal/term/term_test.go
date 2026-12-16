package term

import "testing"

func TestWidthAndFit(t *testing.T) {
	if w := Width("\x1b[1mÅsa\x1b[0m"); w != 3 {
		t.Errorf("Width ignores escapes: %d", w)
	}
	if w := Width("📎a"); w != 3 {
		t.Errorf("emoji is 2 cells: %d", w)
	}
	cases := map[string]string{
		"abc":         "abc  ",
		"Ränta nyhet": "Ränt…",
		"📎📎📎":         "📎📎…",
	}
	for in, want := range cases {
		if got := Fit(in, 5); got != want || Width(got) != 5 {
			t.Errorf("Fit(%q,5) = %q (width %d), want %q", in, got, Width(got), want)
		}
	}
}

func TestClean(t *testing.T) {
	if got := Clean("Hi\x1b[2J\tthere\n"); got != "Hi [2J there " {
		t.Errorf("Clean = %q", got)
	}
}
