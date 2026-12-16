// Package triage holds the bits of snooze and move that need the message
// itself or a picker; the plain tag changes live in aerc binds.
package triage

import (
	"bytes"
	"errors"
	"fmt"
	"io"
	"mime"
	"net/mail"
	"os"
	"os/exec"
	"sort"
	"strings"
	"syscall"
	"time"

	"github.com/pean/loft/internal/snooze"
)

// Header reads Message-ID and Subject from a raw message.
func Header(r io.Reader) (id, subject string, err error) {
	m, err := mail.ReadMessage(r)
	if err != nil {
		return "", "", err
	}
	id = strings.Trim(strings.TrimSpace(m.Header.Get("Message-Id")), "<>")
	if id == "" {
		return "", "", errors.New("message has no Message-ID")
	}
	subject = m.Header.Get("Subject")
	if d, err := new(mime.WordDecoder).DecodeHeader(subject); err == nil {
		subject = d
	}
	return id, subject, nil
}

// Snooze records a snooze for the message on r.
func Snooze(r io.Reader, when string, store snooze.Store, now time.Time) (snooze.Entry, error) {
	until, err := snooze.Parse(when, now)
	if err != nil {
		return snooze.Entry{}, err
	}
	id, subj, err := Header(r)
	if err != nil {
		return snooze.Entry{}, err
	}
	e := snooze.Entry{MessageID: id, Until: until, Subject: subj}
	return e, store.Add(e)
}

// systemTags are notmuch/lieer tags that aren't "folders" to move to.
var systemTags = map[string]bool{
	"inbox": true, "unread": true, "flagged": true, "sent": true, "draft": true,
	"trash": true, "spam": true, "important": true, "attachment": true,
	"replied": true, "signed": true, "encrypted": true, "passed": true,
	"new": true, "muted": true, snooze.Tag: true,
}

// Labels lists the user labels known to notmuch.
func Labels() ([]string, error) {
	out, err := exec.Command("notmuch", "search", "--output=tags", "*").Output()
	if err != nil {
		return nil, err
	}
	return filterLabels(strings.Split(string(out), "\n")), nil
}

func filterLabels(tags []string) []string {
	var labels []string
	for _, t := range tags {
		t = strings.TrimSpace(t)
		if t == "" || systemTags[t] || strings.HasPrefix(t, "category_") || strings.HasPrefix(t, "CATEGORY_") {
			continue
		}
		labels = append(labels, t)
	}
	sort.Slice(labels, func(i, j int) bool { return strings.ToLower(labels[i]) < strings.ToLower(labels[j]) })
	return labels
}

// PickLabel shows an fzf picker on the terminal. Typing a name that doesn't
// exist and pressing Enter creates that label. "" means cancelled.
func PickLabel(labels []string) (string, error) {
	cmd := exec.Command("fzf", "--print-query", "--prompt", "Move to: ",
		"--height", "40%", "--layout", "reverse", "--no-info")
	cmd.Stdin = strings.NewReader(strings.Join(labels, "\n"))
	cmd.Stderr = os.Stderr // fzf draws on the tty itself
	var out bytes.Buffer
	cmd.Stdout = &out
	err := cmd.Run()
	lines := strings.Split(strings.TrimRight(out.String(), "\n"), "\n")
	var ee *exec.ExitError
	switch {
	case err == nil && len(lines) >= 2: // query + selection
		return strings.TrimSpace(lines[1]), nil
	case errors.As(err, &ee) && ee.ExitCode() == 1 && len(lines) >= 1: // no match: the query is a new label
		return strings.TrimSpace(lines[0]), nil
	case errors.As(err, &ee) && ee.ExitCode() == 130: // Esc
		return "", nil
	case err != nil:
		return "", fmt.Errorf("fzf: %w", err)
	}
	return "", nil
}

// MoveTags are the tag changes for "move to label": Gmail-style, the
// message leaves the inbox and gets the label.
func MoveTags(label string) ([]string, error) {
	if label == "" || strings.ContainsAny(label, " \t\"'") {
		return nil, fmt.Errorf("move: label %q not supported (no spaces or quotes yet)", label)
	}
	return []string{"-inbox", "+" + label}, nil
}

// Detach starts loft again in the background, outliving the current process,
// so it can drive aerc after aerc's terminal tab for the picker has closed.
func Detach(args ...string) error {
	self, err := os.Executable()
	if err != nil {
		return err
	}
	cmd := exec.Command(self, args...)
	cmd.SysProcAttr = &syscall.SysProcAttr{Setsid: true}
	return cmd.Start()
}
