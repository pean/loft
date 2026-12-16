// Package paths knows where loft keeps config and runtime state.
package paths

import (
	"os"
	"path/filepath"
	"strings"
)

// Run is the runtime directory shared by all loft processes of this user:
// rendered messages, the reader handoff file, the sync lock.
func Run() string {
	base := os.Getenv("XDG_RUNTIME_DIR")
	if base == "" {
		base = os.TempDir() // $TMPDIR on macOS
	}
	dir := filepath.Join(base, "loft")
	_ = os.MkdirAll(dir, 0o700)
	return dir
}

// Config is ~/.config/loft (or $XDG_CONFIG_HOME/loft).
func Config() string {
	if x := os.Getenv("XDG_CONFIG_HOME"); x != "" {
		return filepath.Join(x, "loft")
	}
	return filepath.Join(Home(), ".config", "loft")
}

// State is ~/.local/state/loft (or $XDG_STATE_HOME/loft): data that must
// survive reboots, like snoozes.
func State() string {
	if x := os.Getenv("XDG_STATE_HOME"); x != "" {
		return filepath.Join(x, "loft")
	}
	return filepath.Join(Home(), ".local", "state", "loft")
}

func Home() string {
	h, _ := os.UserHomeDir()
	return h
}

// Expand replaces a leading ~ with the home directory.
func Expand(p string) string {
	if p == "~" {
		return Home()
	}
	if strings.HasPrefix(p, "~/") {
		return filepath.Join(Home(), p[2:])
	}
	return p
}
