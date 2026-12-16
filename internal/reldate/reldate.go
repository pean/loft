// Package reldate formats message dates for the list: relative today,
// then day and time.
package reldate

import (
	"fmt"
	"time"
)

// Format renders t as seen at now:
//
//	now            under a minute ago
//	10m ago        today, under an hour
//	3h ago         earlier today
//	Yesterday 18:40
//	Mon 09:12      within the last week
//	Dec 2 14:05    this year
//	2025-12-02     older
//
// A time in the future (clock skew) counts as "now".
func Format(t, now time.Time) string {
	t, now = t.Local(), now.Local()
	d := now.Sub(t)
	today := time.Date(now.Year(), now.Month(), now.Day(), 0, 0, 0, 0, now.Location())

	switch {
	case d < time.Minute:
		return "now"
	case !t.Before(today) && d < time.Hour:
		return fmt.Sprintf("%dm ago", int(d.Minutes()))
	case !t.Before(today):
		return fmt.Sprintf("%dh ago", int(d.Hours()))
	case !t.Before(today.AddDate(0, 0, -1)):
		return "Yesterday " + t.Format("15:04")
	case !t.Before(today.AddDate(0, 0, -6)):
		return t.Format("Mon 15:04")
	case t.Year() == now.Year():
		return t.Format("Jan 2 15:04")
	}
	return t.Format("2006-01-02")
}
