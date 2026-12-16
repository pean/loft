// Package mailsync runs `gmi sync` for every account and reports what
// changed, so callers can badge Rex and refresh the folder block.
package mailsync

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/pean/loft/internal/config"
	"github.com/pean/loft/internal/notmuch"
	"github.com/pean/loft/internal/snooze"
)

const unreadQuery = "tag:inbox and tag:unread and not tag:trash and not tag:spam"

type Result struct {
	Woke    int // snoozed messages put back in the inbox
	Unread  int
	NewMail bool     // unread went up since the last sync
	Failed  []string // labels of accounts whose sync failed
	Skipped bool     // another sync was running
	At      time.Time
}

// Once wakes due snoozes, then syncs all accounts (so the wake-ups are pushed
// to Gmail in the same round). runDir holds the lock, last unread count and
// log.
func Once(accts config.Accounts, runDir string, snoozes snooze.Store) Result {
	res := Result{At: time.Now()}
	lock := filepath.Join(runDir, "sync.lock")
	if fi, err := os.Stat(lock); err == nil && time.Since(fi.ModTime()) > 15*time.Minute {
		os.Remove(lock) // stale: a sync died holding it
	}
	if err := os.Mkdir(lock, 0o700); err != nil {
		res.Skipped = true
		return res
	}
	defer os.Remove(lock)

	logf, _ := os.OpenFile(filepath.Join(runDir, "sync.log"), os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o600)
	if logf != nil {
		defer logf.Close()
	}

	woke, err := snoozes.Wake(time.Now(), snooze.NotmuchWake)
	if err != nil && logf != nil {
		fmt.Fprintf(logf, "--- snooze: %v\n", err)
	}
	res.Woke = len(woke)

	for _, a := range accts {
		if err := gmiSync(a.Repo, logf); err != nil {
			// notmuch can be briefly locked by the list: retry once
			time.Sleep(2 * time.Second)
			if err := gmiSync(a.Repo, logf); err != nil {
				res.Failed = append(res.Failed, a.Label)
			}
		}
	}

	res.Unread, _ = notmuch.Count(unreadQuery)
	stateFile := filepath.Join(runDir, "unread")
	prevRaw, _ := os.ReadFile(stateFile)
	prev, _ := strconv.Atoi(strings.TrimSpace(string(prevRaw)))
	res.NewMail = res.Unread > prev
	os.WriteFile(stateFile, []byte(strconv.Itoa(res.Unread)), 0o600)
	return res
}

func gmiSync(repo string, log *os.File) error {
	cmd := exec.Command("gmi", "sync")
	cmd.Dir = repo
	if log != nil {
		fmt.Fprintf(log, "--- %s gmi sync in %s\n", time.Now().Format(time.RFC3339), repo)
		cmd.Stdout, cmd.Stderr = log, log
	}
	return cmd.Run()
}

// Summary is a one-line status for the folder block header.
func (r Result) Summary() string {
	switch {
	case r.Skipped:
		return "sync already running"
	case len(r.Failed) > 0:
		return "sync failed: " + strings.Join(r.Failed, ", ")
	}
	s := "synced " + r.At.Format("15:04")
	if r.Woke > 0 {
		s += fmt.Sprintf(" · %d woke", r.Woke)
	}
	return s
}
