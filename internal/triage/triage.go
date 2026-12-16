// Package triage holds the label picker for "move".
package triage

import (
	"bytes"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"sort"
	"strings"

	"github.com/pean/loft/internal/snooze"
)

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
	if strings.TrimSpace(label) == "" {
		return nil, fmt.Errorf("move: empty label")
	}
	return []string{"-inbox", "+" + label}, nil
}
