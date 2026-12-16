package triage

import (
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"

	"github.com/pean/loft/internal/snooze"
)

const raw = "Message-ID: <abc123@mail.gmail.com>\r\nSubject: =?utf-8?q?R=C3=A4nta?=\r\nFrom: a@b.c\r\n\r\nbody\r\n"

func TestHeader(t *testing.T) {
	id, subj, err := Header(strings.NewReader(raw))
	if err != nil || id != "abc123@mail.gmail.com" || subj != "Ränta" {
		t.Errorf("Header = %q %q %v", id, subj, err)
	}
	if _, _, err := Header(strings.NewReader("From: a@b.c\r\n\r\nx")); err == nil {
		t.Error("missing Message-ID should fail")
	}
}

func TestSnoozeRecords(t *testing.T) {
	store := snooze.Store{Path: filepath.Join(t.TempDir(), "s.json")}
	now := time.Date(2026, 12, 16, 21, 50, 0, 0, time.Local)
	e, err := Snooze(strings.NewReader(raw), "tomorrow", store, now)
	if err != nil {
		t.Fatal(err)
	}
	list, _ := store.List()
	if len(list) != 1 || list[0].MessageID != "abc123@mail.gmail.com" || !list[0].Until.Equal(e.Until) {
		t.Errorf("stored %v", list)
	}
	if _, err := Snooze(strings.NewReader(raw), "whenever", store, now); err == nil {
		t.Error("bad time should fail before anything is stored")
	}
}

func TestFilterLabels(t *testing.T) {
	got := filterLabels([]string{"inbox", "Work", "unread", "category_promotions", "receipts", "snoozed", "", "flagged"})
	if !reflect.DeepEqual(got, []string{"receipts", "Work"}) {
		t.Errorf("labels = %v", got)
	}
}

func TestMoveTags(t *testing.T) {
	if tags, err := MoveTags("Receipts"); err != nil || !reflect.DeepEqual(tags, []string{"-inbox", "+Receipts"}) {
		t.Errorf("MoveTags = %v %v", tags, err)
	}
	if _, err := MoveTags("My Label"); err == nil {
		t.Error("labels with spaces aren't safe over aerc IPC yet")
	}
}
