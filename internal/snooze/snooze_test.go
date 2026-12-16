package snooze

import (
	"errors"
	"path/filepath"
	"testing"
	"time"
)

// Wednesday 16 Dec 2026, 21:50
var now = time.Date(2026, 12, 16, 21, 50, 0, 0, time.Local)

func TestParse(t *testing.T) {
	cases := map[string]string{
		"tomorrow":         "2026-12-17 08:00",
		"t":                "2026-12-17 08:00",
		"evening":          "2026-12-17 18:00", // 18:00 today has passed
		"later":            "2026-12-17 00:50",
		"weekend":          "2026-12-19 08:00",
		"next week":        "2026-12-21 08:00",
		"Next  Week":       "2026-12-21 08:00",
		"mon":              "2026-12-21 08:00",
		"friday":           "2026-12-18 08:00",
		"wed":              "2026-12-23 08:00", // today is Wednesday: next week's
		"2h":               "2026-12-16 23:50",
		"3d":               "2026-12-19 21:50",
		"1w":               "2026-12-23 21:50",
		"30m":              "2026-12-16 22:20",
		"22:30":            "2026-12-16 22:30",
		"07:15":            "2026-12-17 07:15", // passed today: tomorrow
		"2026-12-24":       "2026-12-24 08:00",
		"2027-01-07 13:00": "2027-01-07 13:00",
		"24/12":            "2026-12-24 08:00",
		"1/12":             "2027-12-01 08:00", // passed this year
		"6/1 09.30":        "2027-01-06 09:30",
	}
	for in, want := range cases {
		got, err := Parse(in, now)
		if err != nil {
			t.Errorf("Parse(%q): %v", in, err)
			continue
		}
		if g := got.Format("2006-01-02 15:04"); g != want {
			t.Errorf("Parse(%q) = %s, want %s", in, g, want)
		}
	}
}

func TestParseRejects(t *testing.T) {
	for _, in := range []string{"", "soonish", "25:00", "2026-02-30", "2020-01-01", "0h", "31/2"} {
		if _, err := Parse(in, now); err == nil {
			t.Errorf("Parse(%q) should fail", in)
		}
	}
}

func TestStoreWake(t *testing.T) {
	s := Store{Path: filepath.Join(t.TempDir(), "snooze.json")}
	s.Add(Entry{MessageID: "due@x", Until: now.Add(-time.Minute)})
	s.Add(Entry{MessageID: "later@x", Until: now.Add(time.Hour)})
	s.Add(Entry{MessageID: "broken@x", Until: now.Add(-time.Hour)})

	var tagged []string
	woke, err := s.Wake(now, func(id string) error {
		if id == "broken@x" {
			return errors.New("notmuch locked")
		}
		tagged = append(tagged, id)
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	if len(woke) != 1 || woke[0].MessageID != "due@x" || len(tagged) != 1 {
		t.Errorf("woke %v tagged %v", woke, tagged)
	}
	left, _ := s.List()
	if len(left) != 2 || left[0].MessageID != "broken@x" {
		t.Errorf("left = %v (failed wake must be retried, soonest first)", left)
	}
}

func TestStoreCreatesStateDir(t *testing.T) {
	s := Store{Path: filepath.Join(t.TempDir(), "not", "yet", "snooze.json")}
	if err := s.Add(Entry{MessageID: "a@x", Until: now}); err != nil {
		t.Fatalf("first snooze on a fresh machine: %v", err)
	}
}

func TestIDQuery(t *testing.T) {
	if q := IDQuery(`a"b@x`); q != `id:"a""b@x"` {
		t.Errorf("IDQuery = %s", q)
	}
}
