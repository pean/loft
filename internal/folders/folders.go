// Package folders is the left-hand block: unified and per-account folders
// with unread counts. Enter shows the folder in the list block (via
// runDir/folder, which the list polls). The sync loop runs in the same process, so the Rex
// badge lands on this block's tab and counts refresh right after a sync.
//
// Deliberately stdlib-only: raw mode via stty, plain ANSI drawing.
package folders

import (
	"fmt"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
	"unicode/utf8"

	"github.com/pean/loft/internal/config"
	"github.com/pean/loft/internal/keys"
	"github.com/pean/loft/internal/mailsync"
	"github.com/pean/loft/internal/mailview"
	"github.com/pean/loft/internal/notmuch"
	"github.com/pean/loft/internal/paths"
	"github.com/pean/loft/internal/querymap"
	"github.com/pean/loft/internal/rex"
	"github.com/pean/loft/internal/snooze"
	"github.com/pean/loft/internal/term"
)

type ui struct {
	mu         sync.Mutex // guards terminal writes and the fields below
	out        *os.File
	runDir     string
	folders    []querymap.Folder
	counts     map[string]int
	cursor     int
	active     string
	status     string
	rows, cols int
}

func Run(accts config.Accounts, runDir string, snoozes snooze.Store, interval time.Duration) error {
	fs, err := querymap.Load()
	if err != nil {
		return fmt.Errorf("folders: %w (run `loft mail map` first)", err)
	}
	restore, err := rawMode()
	if err != nil {
		return err
	}
	defer restore()

	u := &ui{out: os.Stdout, runDir: runDir, folders: fs, counts: map[string]int{}, status: "syncing…"}
	if len(fs) > 0 {
		u.active = fs[0].Name
	}
	u.write("\x1b[?1049h\x1b[?25l")
	defer u.write("\x1b[?25h\x1b[?1049l")
	u.resize()

	kb := term.NewKeyboard()
	winch := make(chan os.Signal, 1)
	signal.Notify(winch, syscall.SIGWINCH)
	quit := make(chan os.Signal, 1)
	signal.Notify(quit, syscall.SIGTERM, syscall.SIGHUP, os.Interrupt)

	redraw := make(chan struct{}, 1)
	refresh := make(chan struct{}, 1)
	syncNow := make(chan struct{}, 1)
	poke(refresh)

	// unread counts, recomputed on demand
	go func() {
		for range refresh {
			u.mu.Lock()
			snapshot := append([]querymap.Folder(nil), u.folders...)
			u.mu.Unlock()
			counts := map[string]int{}
			for _, f := range snapshot {
				counts[f.Name], _ = notmuch.Count(f.UnreadQuery())
			}
			u.mu.Lock()
			u.counts = counts
			u.mu.Unlock()
			poke(redraw)
		}
	}()

	// sync loop: badge Rex, then refresh counts
	go func() {
		for {
			res := mailsync.Once(accts, runDir, snoozes)
			u.mu.Lock()
			u.status = res.Summary()
			switch {
			case len(res.Failed) > 0:
				rex.Status(u.out, rex.Error, "mail", res.Summary())
			case res.NewMail:
				rex.Status(u.out, rex.Done, "mail", strconv.Itoa(res.Unread)+" unread")
			}
			u.mu.Unlock()
			poke(refresh)
			select {
			case <-time.After(interval):
			case <-syncNow:
			}
		}
	}()

	u.draw()
	for {
		select {
		case k, ok := <-kb.C:
			if !ok {
				return nil
			}
			switch u.key(k) {
			case actQuit:
				return nil
			case actReload:
				if fs, err := querymap.Load(); err == nil {
					u.mu.Lock()
					u.folders = fs
					u.cursor = min(u.cursor, max(len(fs)-1, 0))
					u.mu.Unlock()
				}
				poke(refresh)
			case actSync:
				u.mu.Lock()
				u.status = "syncing…"
				u.mu.Unlock()
				poke(syncNow)
			}
			u.draw()
		case <-redraw:
			u.draw()
		case <-winch:
			u.resize()
			u.draw()
		case <-quit:
			return nil
		}
	}
}

type action int

const (
	actNone action = iota
	actQuit
	actReload
	actSync
)

func (u *ui) key(k string) action {
	u.mu.Lock()
	defer u.mu.Unlock()
	switch k {
	case "j", "\x1b[B", "\x1bOB":
		u.cursor = min(u.cursor+1, len(u.folders)-1)
	case "k", "\x1b[A", "\x1bOA":
		u.cursor = max(u.cursor-1, 0)
	case "g":
		u.cursor = 0
	case "G":
		u.cursor = len(u.folders) - 1
	case "\r", "\n", "l":
		if u.cursor < len(u.folders) {
			f := u.folders[u.cursor]
			u.active = f.Name
			Show(u.runDir, f)
		}
	case "r":
		return actReload
	case "s":
		return actSync
	case "q":
		return actQuit
	case "?":
		go mailview.ShowPage(paths.Run(), keys.HTML())
	}
	return actNone
}

func (u *ui) draw() {
	u.mu.Lock()
	defer u.mu.Unlock()
	w := max(u.cols, 10)

	var lines []string
	lines = append(lines, pad(" \x1b[1mmail\x1b[0m", w-utf8.RuneCountInString(u.status)-1, 6)+"\x1b[90m"+u.status+"\x1b[0m", "")
	lastAcct := ""
	for i, f := range u.folders {
		if acct := f.Account(); acct != lastAcct {
			lines = append(lines, "", " \x1b[1;90m"+acct+"\x1b[0m")
			lastAcct = acct
		}
		name := f.Short()
		if f.Account() != "" {
			name = "  " + name
		}
		count := ""
		if n := u.counts[f.Name]; n > 0 {
			count = strconv.Itoa(n)
		}
		marker := " "
		if f.Name == u.active {
			marker = "▌"
		}
		line := marker + pad(" "+name, w-2-len(count), 0) + count + " "
		if i == u.cursor {
			line = "\x1b[7m" + line + "\x1b[0m"
		} else if count != "" {
			line = "\x1b[1m" + line + "\x1b[0m"
		}
		lines = append(lines, line)
	}
	if u.rows > 0 && len(lines) > u.rows {
		lines = lines[:u.rows]
	}

	var b strings.Builder
	b.WriteString("\x1b[H")
	for _, l := range lines {
		b.WriteString(l + "\x1b[K\r\n")
	}
	b.WriteString("\x1b[J")
	u.out.WriteString(b.String()) // one write: never interleaves with OSC 7501
}

// pad truncates or pads s to width visible runes. invisible is the number of
// bytes of escape codes in s that don't take up space.
func pad(s string, width, invisible int) string {
	n := utf8.RuneCountInString(s) - invisible
	if n > width {
		r := []rune(s)
		return string(r[:max(width+invisible-1, 0)]) + "…"
	}
	return s + strings.Repeat(" ", max(width-n, 0))
}

func (u *ui) write(s string) {
	u.mu.Lock()
	defer u.mu.Unlock()
	u.out.WriteString(s)
}

func (u *ui) resize() {
	cmd := exec.Command("stty", "size")
	cmd.Stdin = os.Stdin
	out, err := cmd.Output()
	if err != nil {
		return
	}
	var r, c int
	fmt.Sscan(string(out), &r, &c)
	u.mu.Lock()
	u.rows, u.cols = r, c
	u.mu.Unlock()
}

func rawMode() (func(), error) {
	get := exec.Command("stty", "-g")
	get.Stdin = os.Stdin
	saved, err := get.Output()
	if err != nil {
		return nil, fmt.Errorf("folders: not a terminal: %w", err)
	}
	set := exec.Command("stty", "-icanon", "-echo", "min", "1", "time", "0")
	set.Stdin = os.Stdin
	if err := set.Run(); err != nil {
		return nil, err
	}
	return func() {
		r := exec.Command("stty", strings.TrimSpace(string(saved)))
		r.Stdin = os.Stdin
		r.Run()
	}, nil
}

// Show tells the list block to switch to folder f.
func Show(runDir string, f querymap.Folder) error {
	tmp := filepath.Join(runDir, "folder.tmp")
	if err := os.WriteFile(tmp, []byte(f.Name+"\n"+f.Query+"\n"), 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, filepath.Join(runDir, "folder"))
}

func poke(ch chan struct{}) {
	select {
	case ch <- struct{}{}:
	default:
	}
}
