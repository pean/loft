// Package snooze is loft's own snooze: the Gmail API doesn't expose Gmail's
// snooze, so loft takes the message out of the inbox (tag "snoozed", which
// lieer syncs to Gmail as a label you can see on your phone) and remembers
// when to bring it back. The sync loop wakes due messages: +inbox +unread.
package snooze

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"sort"
	"time"

	"github.com/pean/loft/internal/notmuch"
)

// Tag marks snoozed messages in notmuch (and, via lieer, in Gmail).
const Tag = "snoozed"

type Entry struct {
	MessageID string    `json:"message_id"`
	Until     time.Time `json:"until"`
	Subject   string    `json:"subject,omitempty"`
}

type Store struct{ Path string }

func (s Store) load() (map[string]Entry, error) {
	b, err := os.ReadFile(s.Path)
	if errors.Is(err, os.ErrNotExist) {
		return map[string]Entry{}, nil
	}
	if err != nil {
		return nil, err
	}
	var list []Entry
	if err := json.Unmarshal(b, &list); err != nil {
		return nil, err
	}
	m := make(map[string]Entry, len(list))
	for _, e := range list {
		m[e.MessageID] = e
	}
	return m, nil
}

func (s Store) save(m map[string]Entry) error {
	list := make([]Entry, 0, len(m))
	for _, e := range m {
		list = append(list, e)
	}
	sort.Slice(list, func(i, j int) bool { return list[i].Until.Before(list[j].Until) })
	b, _ := json.MarshalIndent(list, "", "  ")
	if err := os.MkdirAll(filepath.Dir(s.Path), 0o700); err != nil {
		return err
	}
	tmp := s.Path + ".tmp"
	if err := os.WriteFile(tmp, b, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, s.Path)
}

// lock serialises read-modify-write between `loft mail snooze` and the sync
// loop. mkdir is atomic everywhere.
func (s Store) lock() (func(), error) {
	dir := s.Path + ".lock"
	if err := os.MkdirAll(filepath.Dir(s.Path), 0o700); err != nil {
		return nil, err
	}
	for i := 0; i < 50; i++ {
		if err := os.Mkdir(dir, 0o700); err == nil {
			return func() { os.Remove(dir) }, nil
		}
		if fi, err := os.Stat(dir); err == nil && time.Since(fi.ModTime()) > time.Minute {
			os.Remove(dir) // stale
			continue
		}
		time.Sleep(50 * time.Millisecond)
	}
	return nil, errors.New("snooze: store is locked")
}

func (s Store) Add(e Entry) error {
	unlock, err := s.lock()
	if err != nil {
		return err
	}
	defer unlock()
	m, err := s.load()
	if err != nil {
		return err
	}
	m[e.MessageID] = e
	return s.save(m)
}

// Remove drops snoozes (undo).
func (s Store) Remove(ids ...string) error {
	unlock, err := s.lock()
	if err != nil {
		return err
	}
	defer unlock()
	m, err := s.load()
	if err != nil {
		return err
	}
	for _, id := range ids {
		delete(m, id)
	}
	return s.save(m)
}

// List returns all snoozes, soonest first.
func (s Store) List() ([]Entry, error) {
	m, err := s.load()
	if err != nil {
		return nil, err
	}
	var list []Entry
	for _, e := range m {
		list = append(list, e)
	}
	sort.Slice(list, func(i, j int) bool { return list[i].Until.Before(list[j].Until) })
	return list, nil
}

// Wake brings back every message due at now, using tag (normally
// notmuch). Entries whose tagging fails are kept for the next round.
func (s Store) Wake(now time.Time, tag func(messageID string) error) ([]Entry, error) {
	unlock, err := s.lock()
	if err != nil {
		return nil, err
	}
	defer unlock()
	m, err := s.load()
	if err != nil {
		return nil, err
	}
	var woke []Entry
	for id, e := range m {
		if e.Until.After(now) {
			continue
		}
		if err := tag(id); err != nil {
			continue
		}
		woke = append(woke, e)
		delete(m, id)
	}
	if len(woke) == 0 {
		return nil, nil
	}
	return woke, s.save(m)
}

// NotmuchWake puts a snoozed conversation back in the inbox, unread.
func NotmuchWake(messageID string) error {
	return notmuch.Tag(notmuch.IDQuery(messageID), "+inbox", "+unread", "-"+Tag)
}
