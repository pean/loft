// Package reader is the right-hand block. It keeps chawan showing the
// message that `loft mail view` handed over, and swaps it when a new one
// arrives. It owns the chawan process, so swapping is just stopping its own
// child: no pkill.
package reader

import (
	"fmt"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"strings"
	"syscall"
	"time"

	"github.com/pean/loft/internal/rex"
)

const poll = 150 * time.Millisecond

func Run(runDir string) error {
	if rex.InRex() {
		// lets the list scroll this block (Ctrl-e / Ctrl-y)
		os.WriteFile(filepath.Join(runDir, "reader-block"), []byte(rex.Block()), 0o600)
	}
	next := filepath.Join(runDir, "next")
	read := func() string {
		b, _ := os.ReadFile(next)
		return strings.TrimSpace(string(b))
	}

	shown, idle := "", false
	for {
		want := read()
		if want != "" && want != shown && exists(want) {
			shown, idle = want, false
			show(want, func() bool { w := read(); return w != "" && w != shown })
			continue
		}
		if !idle {
			fmt.Print("\x1b[2J\x1b[H\x1b[90m\n  loft reader\n  Select a conversation in the list (j/k, Enter).\x1b[0m\n")
			idle = true
		}
		time.Sleep(poll)
	}
}

// show runs chawan on path until it exits or replaced() reports a newer
// message, in which case chawan is stopped.
func show(path string, replaced func() bool) {
	cmd := exec.Command("cha", "-I", "UTF-8", "-o", "buffer.images=true", "--", path)
	cmd.Stdin, cmd.Stdout, cmd.Stderr = os.Stdin, os.Stdout, os.Stderr

	signal.Ignore(os.Interrupt) // Ctrl-C belongs to chawan while it runs
	defer signal.Reset(os.Interrupt)

	if err := cmd.Start(); err != nil {
		fmt.Fprintf(os.Stderr, "loft reader: %v\n", err)
		time.Sleep(time.Second)
		return
	}
	done := make(chan struct{})
	go func() {
		t := time.NewTicker(poll)
		defer t.Stop()
		for {
			select {
			case <-done:
				return
			case <-t.C:
				if replaced() {
					cmd.Process.Signal(syscall.SIGTERM)
					return
				}
			}
		}
	}()
	cmd.Wait()
	close(done)

	// chawan may have been stopped mid-draw: leave the alt screen, show the
	// cursor, and reset the tty
	fmt.Print("\x1b[?1049l\x1b[?25h")
	stty := exec.Command("stty", "sane")
	stty.Stdin = os.Stdin
	stty.Run()
}

func exists(p string) bool { _, err := os.Stat(p); return err == nil }
