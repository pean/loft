// Package rex talks to the Rex multiplexer: its CLI for blocks, and the
// OSC 7501 program-status sequence for tab badges.
package rex

import (
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"os/exec"
)

// InRex reports whether we're running inside a Rex terminal block.
func InRex() bool { return os.Getenv("REX_BLOCK") != "" }

// Block is the id of the block we're running in.
func Block() string { return os.Getenv("REX_BLOCK") }

// Split splits a block, runs command in the new block through the user's
// interactive shell (so PATH matches a normal tab) and returns its id.
// dir is "right" or "below".
func Split(block, dir string, command ...string) (string, error) {
	args := []string{"split", "-b", block, "--split=" + dir, "--json", "--interactive", "--"}
	out, err := exec.Command("rex", append(args, command...)...).Output()
	if err != nil {
		return "", fmt.Errorf("rex split: %w", err)
	}
	return blockID(out)
}

// blockID digs the new block's id out of `rex split --json`, which reports
// {"block_ids":["block:…"],…}. Older shapes are kept as fallbacks.
func blockID(raw []byte) (string, error) {
	var v map[string]any
	if err := json.Unmarshal(raw, &v); err != nil {
		return "", fmt.Errorf("rex split: %w", err)
	}
	if ids, ok := v["block_ids"].([]any); ok && len(ids) > 0 {
		if s, ok := ids[0].(string); ok {
			return s, nil
		}
	}
	if s, ok := v["block_id"].(string); ok {
		return s, nil
	}
	if b, ok := v["block"].(map[string]any); ok {
		if s, ok := b["id"].(string); ok {
			return s, nil
		}
	}
	if s, ok := v["id"].(string); ok {
		return s, nil
	}
	return "", fmt.Errorf("rex split: no block id in %s", raw)
}

// SendKey sends key presses to a block.
func SendKey(block string, keys ...string) error {
	return exec.Command("rex", append([]string{"send-key", "-b", block}, keys...)...).Run()
}

// Open opens a file or URL on the client machine (your real browser).
func Open(target string) error {
	return exec.Command("rex", "open", target).Run()
}

// Status states for OSC 7501.
const (
	Idle    = "idle"
	Working = "working"
	Blocked = "blocked"
	Done    = "done" // stays until the tab is looked at
	Error   = "error"
	Clear   = "clear"
)

// Status writes an OSC 7501 program-status sequence. Write it in a single
// call to the block's own terminal so it can't interleave with redraws.
func Status(w io.Writer, state, app, msg string) error {
	seq := fmt.Sprintf("\x1b]7501;state=%s:app=%s:msg=%s\x1b\\",
		state, app, base64.StdEncoding.EncodeToString([]byte(msg)))
	_, err := io.WriteString(w, seq)
	return err
}
