// Package keys is the single source of truth for loft's key bindings: the
// cheat sheet (`loft keys`, `?`) is generated from Table, and a test checks
// that every key the list block handles is in it.
package keys

import (
	"fmt"
	"html"
	"io"
	"strings"
)

type Bind struct {
	Section string
	Keys    string
	Desc    string
}

// Table lists every key, in cheat-sheet order.
var Table = []Bind{
	{"Move", "j / k", "next / previous conversation (previews it)"},
	{"Move", "gg / G", "first / last"},
	{"Move", "Ctrl-d / Ctrl-u", "half a page down / up"},
	{"Move", "Ctrl-f / Ctrl-b", "a page down / up"},

	{"Read", "Enter / l", "open: preview and mark read"},
	{"Read", "Ctrl-e / Ctrl-y", "scroll the reader down / up"},
	{"Read", "i", "load remote images"},
	{"Read", "B", "open in your real browser"},

	{"Triage (moves on to the next conversation)", "a", "archive"},
	{"Triage (moves on to the next conversation)", "d", "delete (Gmail trash)"},
	{"Triage (moves on to the next conversation)", "m", "move to label (fzf; type a new name to create one)"},
	{"Triage (moves on to the next conversation)", "zt / ze / zw", "snooze: tomorrow 08:00 / evening 18:00 / weekend"},
	{"Triage (moves on to the next conversation)", "zn / zl", "snooze: next week / 3 hours"},
	{"Triage (moves on to the next conversation)", "zz", "snooze until… (mon, 2d, 18:00, 24/12)"},
	{"Triage (moves on to the next conversation)", "U", "undo the last triage"},
	{"Triage (moves on to the next conversation)", "s / u", "star / toggle unread (stays put)"},

	{"Select & search", "v / Space", "mark conversation (triage acts on all marked)"},
	{"Select & search", "/", "search within the folder (notmuch query)"},
	{"Select & search", "Esc", "clear search and marks"},

	{"Write", "c", "new mail"},
	{"Write", "r / R", "reply / reply all"},
	{"Write", "y e h q", "after editing: send, edit again, html on/off, keep draft"},

	{"Other", "?", "this cheat sheet (in the reader)"},
	{"Other", "q", "quit the block"},

	{"Folder block", "j / k", "move"},
	{"Folder block", "g / G", "first / last folder"},
	{"Folder block", "l / Enter", "show the folder in the list"},
	{"Folder block", "s", "sync now"},
	{"Folder block", "r", "reload folder list"},
	{"Folder block", "?", "this cheat sheet (in the reader)"},
	{"Folder block", "q", "quit"},

	{"Snooze times (zz)", "tomorrow  evening  weekend  next week  later", "presets"},
	{"Snooze times (zz)", "mon … sun", "that weekday 08:00"},
	{"Snooze times (zz)", "30m  2h  3d  1w", "from now"},
	{"Snooze times (zz)", "18:00   24/12   2027-01-07 13:00", "time, day/month, date"},
}

func sections() ([]string, map[string][]Bind) {
	var order []string
	by := map[string][]Bind{}
	for _, b := range Table {
		if _, ok := by[b.Section]; !ok {
			order = append(order, b.Section)
		}
		by[b.Section] = append(by[b.Section], b)
	}
	return order, by
}

// Text writes the cheat sheet for a terminal.
func Text(w io.Writer, color bool) {
	bold, dim, reset := "", "", ""
	if color {
		bold, dim, reset = "\x1b[1m", "\x1b[90m", "\x1b[0m"
	}
	order, by := sections()
	for i, s := range order {
		if i > 0 {
			fmt.Fprintln(w)
		}
		fmt.Fprintf(w, "%s%s%s\n", bold, s, reset)
		width := 0
		for _, b := range by[s] {
			width = max(width, len([]rune(b.Keys)))
		}
		for _, b := range by[s] {
			fmt.Fprintf(w, "  %s%s%s%s  %s%s%s\n", bold, b.Keys, reset,
				strings.Repeat(" ", width-len([]rune(b.Keys))), dim, b.Desc, reset)
		}
	}
}

// HTML is the cheat sheet as a page for the reader block.
func HTML() string {
	var b strings.Builder
	b.WriteString(`<!DOCTYPE html><html><head><meta charset="utf-8"><title>loft keys</title>
<style>h2{margin:1em 0 .2em} td.k{font-weight:bold;padding-right:2em;white-space:nowrap} td.d{color:#888}</style></head><body><h1>loft keys</h1>`)
	order, by := sections()
	for _, s := range order {
		fmt.Fprintf(&b, "<h2>%s</h2><table>", html.EscapeString(s))
		for _, k := range by[s] {
			fmt.Fprintf(&b, `<tr><td class="k">%s</td><td class="d">%s</td></tr>`,
				html.EscapeString(k.Keys), html.EscapeString(k.Desc))
		}
		b.WriteString("</table>")
	}
	b.WriteString(`<p class="d">j / k in the list brings the conversation back.</p></body></html>`)
	return b.String()
}
