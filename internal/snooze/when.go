package snooze

import (
	"fmt"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// Morning is the hour snoozes land on when only a day is given.
const Morning = 8

// Evening is the hour for "evening".
const Evening = 18

var (
	reDuration = regexp.MustCompile(`^(\d+)\s*(m|min|h|d|w)$`)
	reClock    = regexp.MustCompile(`^(\d{1,2})[:.](\d{2})$`)
	reISODate  = regexp.MustCompile(`^(\d{4})-(\d{2})-(\d{2})(?:\s+(\d{1,2})[:.](\d{2}))?$`)
	reDayMonth = regexp.MustCompile(`^(\d{1,2})/(\d{1,2})(?:\s+(\d{1,2})[:.](\d{2}))?$`) // 24/12, European order
)

var weekdays = map[string]time.Weekday{
	"sun": time.Sunday, "sunday": time.Sunday,
	"mon": time.Monday, "monday": time.Monday,
	"tue": time.Tuesday, "tuesday": time.Tuesday,
	"wed": time.Wednesday, "wednesday": time.Wednesday,
	"thu": time.Thursday, "thursday": time.Thursday,
	"fri": time.Friday, "friday": time.Friday,
	"sat": time.Saturday, "saturday": time.Saturday,
}

// Parse turns a human snooze time into an absolute time after now.
//
//	later            in 3 hours
//	evening          today 18:00 (tomorrow if that has passed)
//	tomorrow         tomorrow 08:00
//	weekend          Saturday 08:00
//	next week        Monday 08:00
//	mon … sun        that weekday 08:00 (next week if it's today)
//	30m 2h 3d 1w     a duration from now
//	18:00            today at 18:00 (tomorrow if passed)
//	2026-12-24       that day 08:00, optional "HH:MM"
//	24/12            day/month 08:00 (next year if passed), optional "HH:MM"
func Parse(s string, now time.Time) (time.Time, error) {
	s = strings.ToLower(strings.Join(strings.Fields(s), " "))
	at := func(d time.Time, h, m int) time.Time {
		return time.Date(d.Year(), d.Month(), d.Day(), h, m, 0, 0, now.Location())
	}
	nextDay := func(wd time.Weekday) time.Time {
		days := (int(wd) - int(now.Weekday()) + 7) % 7
		if days == 0 {
			days = 7
		}
		return at(now.AddDate(0, 0, days), Morning, 0)
	}
	notPast := func(t time.Time, bump func(time.Time) time.Time) time.Time {
		if !t.After(now) {
			return bump(t)
		}
		return t
	}

	switch s {
	case "later", "l":
		return now.Add(3 * time.Hour), nil
	case "evening", "tonight", "e":
		return notPast(at(now, Evening, 0), func(t time.Time) time.Time { return t.AddDate(0, 0, 1) }), nil
	case "tomorrow", "tom", "t":
		return at(now.AddDate(0, 0, 1), Morning, 0), nil
	case "weekend", "w": // on a weekend: the next one
		return nextDay(time.Saturday), nil
	case "next week", "nw", "n":
		return nextDay(time.Monday), nil
	}
	if wd, ok := weekdays[s]; ok {
		return nextDay(wd), nil
	}
	if m := reDuration.FindStringSubmatch(s); m != nil {
		n, _ := strconv.Atoi(m[1])
		unit := map[string]time.Duration{"m": time.Minute, "min": time.Minute, "h": time.Hour, "d": 24 * time.Hour, "w": 7 * 24 * time.Hour}[m[2]]
		if n <= 0 {
			return time.Time{}, fmt.Errorf("snooze: %q is not in the future", s)
		}
		return now.Add(time.Duration(n) * unit), nil
	}
	if m := reClock.FindStringSubmatch(s); m != nil {
		h, mm, err := clock(m[1], m[2])
		if err != nil {
			return time.Time{}, err
		}
		return notPast(at(now, h, mm), func(t time.Time) time.Time { return t.AddDate(0, 0, 1) }), nil
	}
	if m := reISODate.FindStringSubmatch(s); m != nil {
		y, _ := strconv.Atoi(m[1])
		mo, _ := strconv.Atoi(m[2])
		d, _ := strconv.Atoi(m[3])
		h, mm := Morning, 0
		if m[4] != "" {
			var err error
			if h, mm, err = clock(m[4], m[5]); err != nil {
				return time.Time{}, err
			}
		}
		t := time.Date(y, time.Month(mo), d, h, mm, 0, 0, now.Location())
		if t.Month() != time.Month(mo) || !t.After(now) {
			return time.Time{}, fmt.Errorf("snooze: %q is not a future date", s)
		}
		return t, nil
	}
	if m := reDayMonth.FindStringSubmatch(s); m != nil {
		d, _ := strconv.Atoi(m[1])
		mo, _ := strconv.Atoi(m[2])
		h, mm := Morning, 0
		if m[3] != "" {
			var err error
			if h, mm, err = clock(m[3], m[4]); err != nil {
				return time.Time{}, err
			}
		}
		t := time.Date(now.Year(), time.Month(mo), d, h, mm, 0, 0, now.Location())
		if t.Month() != time.Month(mo) || mo < 1 || mo > 12 {
			return time.Time{}, fmt.Errorf("snooze: %q is not a date (day/month)", s)
		}
		return notPast(t, func(t time.Time) time.Time { return t.AddDate(1, 0, 0) }), nil
	}
	return time.Time{}, fmt.Errorf("snooze: don't understand %q (try tomorrow, mon, 2d, 18:00, 24/12)", s)
}

func clock(hs, ms string) (int, int, error) {
	h, _ := strconv.Atoi(hs)
	m, _ := strconv.Atoi(ms)
	if h > 23 || m > 59 {
		return 0, 0, fmt.Errorf("snooze: %s:%s is not a time", hs, ms)
	}
	return h, m, nil
}
