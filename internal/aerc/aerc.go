// Package aerc drives a running aerc over its IPC: `aerc :<command>` runs the
// command in the running instance, as if typed.
package aerc

import (
	"os/exec"
	"strings"
)

// AdvanceChain is the triage sequence: mark the current message, move to
// the next, apply the tag changes to the marked message, clear the marks,
// then open the new current message (read + preview).
//
// Marking first makes this independent of whether aerc drops the tagged
// message from the list straight away. If other messages were already
// marked, the tags apply to all of them: bulk triage for free.
//
// The same chain is written out as key binds in contrib/aerc/binds.conf.
func AdvanceChain(tags []string) [][]string {
	return [][]string{
		{":mark"},
		{":next"},
		append([]string{":tag"}, tags...),
		{":unmark", "-a"},
		{":read"},
		{":pipe", "-b", "-m", "loft", "mail", "view"},
	}
}

// Advance runs AdvanceChain in the running aerc.
func Advance(tags []string) error {
	for _, cmd := range AdvanceChain(tags) {
		if err := exec.Command("aerc", cmd...).Run(); err != nil {
			return err
		}
	}
	return nil
}

// BindLine renders a chain as an aerc binds.conf value.
func BindLine(chain [][]string) string {
	var b strings.Builder
	for _, c := range chain {
		b.WriteString(strings.Join(c, " ") + "<Enter>")
	}
	return b.String()
}
