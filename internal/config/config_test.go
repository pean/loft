package config

import (
	"strings"
	"testing"
)

func TestParse(t *testing.T) {
	in := `# address  repo  label
Peter@Gmail.com   /m/personal   Personal   # trailing comment

work@corp.com     /m/work       Work Stuff
`
	accts, err := Parse(strings.NewReader(in))
	if err != nil {
		t.Fatal(err)
	}
	if len(accts) != 2 {
		t.Fatalf("got %d accounts", len(accts))
	}
	if a, ok := accts.ByEmail("PETER@gmail.com"); !ok || a.Repo != "/m/personal" {
		t.Errorf("ByEmail is not case-insensitive: %+v", a)
	}
	if accts[1].Label != "Work Stuff" {
		t.Errorf("multi-word label = %q", accts[1].Label)
	}
}

func TestParseRejectsShortLines(t *testing.T) {
	if _, err := Parse(strings.NewReader("peter@gmail.com /m/personal\n")); err == nil {
		t.Error("line without label accepted")
	}
}
