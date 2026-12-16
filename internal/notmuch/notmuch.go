// Package notmuch shells out to the notmuch CLI.
package notmuch

import (
	"encoding/json"
	"fmt"
	"os/exec"
	"strconv"
	"strings"
	"time"
)

func Count(query string) (int, error) {
	out, err := exec.Command("notmuch", "count", query).Output()
	if err != nil {
		return 0, err
	}
	return strconv.Atoi(strings.TrimSpace(string(out)))
}

func DatabasePath() (string, error) { return ConfigGet("database.path") }

func ConfigGet(key string) (string, error) {
	out, err := exec.Command("notmuch", "config", "get", key).Output()
	return strings.TrimSpace(string(out)), err
}

// Thread is one conversation as `notmuch search --output=summary` sees it.
type Thread struct {
	ID        string   `json:"thread"`
	Timestamp int64    `json:"timestamp"`
	Matched   int      `json:"matched"`
	Total     int      `json:"total"`
	Authors   string   `json:"authors"`
	Subject   string   `json:"subject"`
	Tags      []string `json:"tags"`
}

func (t Thread) Time() time.Time { return time.Unix(t.Timestamp, 0) }

func (t Thread) Has(tag string) bool {
	for _, x := range t.Tags {
		if x == tag {
			return true
		}
	}
	return false
}

// Query selects every message of the thread.
func (t Thread) Query() string { return "thread:" + t.ID }

// Senders is the authors list without notmuch's "matched| unmatched" split.
func (t Thread) Senders() string {
	return strings.Join(strings.Fields(strings.ReplaceAll(t.Authors, "|", ",")), " ")
}

// Search returns the newest threads matching query.
func Search(query string, limit int) ([]Thread, error) {
	out, err := exec.Command("notmuch", "search", "--format=json", "--output=summary",
		"--sort=newest-first", "--limit="+strconv.Itoa(limit), query).Output()
	if err != nil {
		return nil, fmt.Errorf("notmuch search: %w", err)
	}
	return ParseSearch(out)
}

func ParseSearch(out []byte) ([]Thread, error) {
	var ts []Thread
	if err := json.Unmarshal(out, &ts); err != nil {
		return nil, fmt.Errorf("notmuch search: %w", err)
	}
	return ts, nil
}

// ThreadIDs lists the thread ids matching query (without the "thread:" prefix).
func ThreadIDs(query string) (map[string]bool, error) {
	out, err := exec.Command("notmuch", "search", "--output=threads", query).Output()
	if err != nil {
		return nil, err
	}
	ids := map[string]bool{}
	for _, l := range strings.Split(string(out), "\n") {
		if id, ok := strings.CutPrefix(strings.TrimSpace(l), "thread:"); ok {
			ids[id] = true
		}
	}
	return ids, nil
}

// MessageIDs lists message ids (without "id:") for query, oldest first.
func MessageIDs(query string) ([]string, error) {
	out, err := exec.Command("notmuch", "search", "--output=messages", "--sort=oldest-first", query).Output()
	if err != nil {
		return nil, err
	}
	var ids []string
	for _, l := range strings.Split(string(out), "\n") {
		if id, ok := strings.CutPrefix(strings.TrimSpace(l), "id:"); ok {
			ids = append(ids, id)
		}
	}
	return ids, nil
}

// Raw returns one message as stored.
func Raw(messageID string) ([]byte, error) {
	return exec.Command("notmuch", "show", "--format=raw", IDQuery(messageID)).Output()
}

// Tag applies tag changes ("+inbox", "-unread") to query.
func Tag(query string, changes ...string) error {
	args := append([]string{"tag"}, changes...)
	args = append(args, "--", query)
	if out, err := exec.Command("notmuch", args...).CombinedOutput(); err != nil {
		return fmt.Errorf("notmuch tag: %v: %s", err, out)
	}
	return nil
}

// Lastmod changes whenever the database does: a cheap "did anything change".
func Lastmod() string {
	out, _ := exec.Command("notmuch", "count", "--lastmod", "*").Output()
	return strings.TrimSpace(string(out))
}

// IDQuery quotes a Message-ID for a notmuch id: search term.
func IDQuery(messageID string) string {
	return `id:"` + strings.ReplaceAll(messageID, `"`, `""`) + `"`
}
