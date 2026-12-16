package reldate

import (
	"testing"
	"time"
)

func TestFormat(t *testing.T) {
	now := time.Date(2026, 12, 16, 22, 40, 0, 0, time.Local) // Wednesday
	at := func(d, h, m int) time.Time { return time.Date(2026, 12, d, h, m, 0, 0, time.Local) }
	cases := []struct {
		t    time.Time
		want string
	}{
		{now.Add(-20 * time.Second), "now"},
		{now.Add(time.Minute), "now"}, // clock skew
		{now.Add(-10 * time.Minute), "10m ago"},
		{now.Add(-59 * time.Minute), "59m ago"},
		{now.Add(-3*time.Hour - 20*time.Minute), "3h ago"},
		{at(16, 0, 5), "22h ago"}, // still today
		{at(15, 23, 59), "Yesterday 23:59"},
		{at(15, 18, 40), "Yesterday 18:40"},
		{at(14, 9, 12), "Mon 09:12"},
		{at(10, 8, 0), "Thu 08:00"},
		{at(9, 8, 0), "Dec 9 08:00"},
		{time.Date(2026, 2, 3, 14, 5, 0, 0, time.Local), "Feb 3 14:05"},
		{time.Date(2025, 12, 2, 14, 5, 0, 0, time.Local), "2025-12-02"},
	}
	for _, c := range cases {
		if got := Format(c.t, now); got != c.want {
			t.Errorf("Format(%s) = %q, want %q", c.t.Format(time.DateTime), got, c.want)
		}
	}
}

func TestJustAfterMidnight(t *testing.T) {
	now := time.Date(2026, 12, 17, 0, 10, 0, 0, time.Local)
	if got := Format(now.Add(-30*time.Minute), now); got != "Yesterday 23:40" {
		t.Errorf("30 minutes ago, before midnight = %q (today only is relative)", got)
	}
}
