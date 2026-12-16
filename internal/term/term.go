// Package term is the small terminal toolkit shared by loft's blocks:
// raw mode via stty, size, key reading, and width-aware padding.
// Stdlib only.
package term

import (
	"fmt"
	"os"
	"os/exec"
	"strings"
	"unicode/utf8"
)

const (
	AltScreen  = "\x1b[?1049h\x1b[?25l"
	MainScreen = "\x1b[?25h\x1b[?1049l"
	Bold       = "\x1b[1m"
	Dim        = "\x1b[90m"
	Reverse    = "\x1b[7m"
	Reset      = "\x1b[0m"
)

func stty(args ...string) ([]byte, error) {
	cmd := exec.Command("stty", args...)
	cmd.Stdin = os.Stdin
	return cmd.Output()
}

// Raw puts the terminal in character mode without echo and returns a
// function that restores it.
func Raw() (func(), error) {
	saved, err := stty("-g")
	if err != nil {
		return nil, fmt.Errorf("not a terminal: %w", err)
	}
	if _, err := stty("-icanon", "-echo", "min", "1", "time", "0"); err != nil {
		return nil, err
	}
	return func() { stty(strings.TrimSpace(string(saved))) }, nil
}

// Size returns rows and columns.
func Size() (rows, cols int) {
	out, err := stty("size")
	if err != nil {
		return 24, 80
	}
	fmt.Sscan(string(out), &rows, &cols)
	return rows, cols
}

// RuneWidth is the number of cells r takes: 2 for wide CJK and emoji.
func RuneWidth(r rune) int {
	switch {
	case r == 0:
		return 0
	case r >= 0x1100 && r <= 0x115F, r >= 0x2E80 && r <= 0xA4CF, r >= 0xAC00 && r <= 0xD7A3,
		r >= 0xF900 && r <= 0xFAFF, r >= 0xFE30 && r <= 0xFE4F, r >= 0xFF00 && r <= 0xFF60,
		r >= 0xFFE0 && r <= 0xFFE6, r >= 0x1F300 && r <= 0x1FAFF, r >= 0x20000 && r <= 0x3FFFD:
		return 2
	}
	return 1
}

// Width is the display width of s, ignoring ANSI escape sequences.
func Width(s string) int {
	w, esc := 0, false
	for _, r := range s {
		switch {
		case esc:
			if (r >= 'A' && r <= 'Z') || (r >= 'a' && r <= 'z') {
				esc = false
			}
		case r == 0x1b:
			esc = true
		default:
			w += RuneWidth(r)
		}
	}
	return w
}

// Fit truncates plain text s to width cells (with …) or pads it with spaces.
func Fit(s string, width int) string {
	if width <= 0 {
		return ""
	}
	if w := Width(s); w <= width {
		return s + strings.Repeat(" ", width-w)
	}
	var b strings.Builder
	w := 0
	for _, r := range s {
		rw := RuneWidth(r)
		if w+rw > width-1 {
			break
		}
		b.WriteRune(r)
		w += rw
	}
	return b.String() + "…" + strings.Repeat(" ", max(width-w-1, 0))
}

// Clean replaces control characters (from untrusted mail headers) so they
// can't move the cursor or inject escape sequences.
func Clean(s string) string {
	if !strings.ContainsFunc(s, isControl) {
		return s
	}
	return strings.Map(func(r rune) rune {
		if isControl(r) {
			return ' '
		}
		return r
	}, s)
}

func isControl(r rune) bool {
	return r < 0x20 || r == 0x7f || (r >= 0x80 && r < 0xa0) || r == utf8.RuneError
}

// Suspend hands the terminal to fn (nvim, fzf, a prompt): it pauses the
// block's keyboard so no keys are stolen, leaves the alternate screen and
// raw mode, runs fn, then restores the block.
func Suspend(kb *Keyboard, restoreRaw func(), fn func() error) error {
	kb.Pause()
	defer kb.Resume()
	os.Stdout.WriteString(MainScreen)
	restoreRaw()
	err := fn()
	stty("-icanon", "-echo", "min", "1", "time", "0")
	os.Stdout.WriteString(AltScreen)
	return err
}
