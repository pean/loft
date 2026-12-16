// Package keys is the single source of truth for loft's key bindings.
// The cheat sheet (`loft keys`, `?`) and contrib/aerc/binds.conf are both
// generated from Table, so they can't drift apart.
package keys

import (
	"fmt"
	"html"
	"io"
	"strings"

	"github.com/pean/loft/internal/aerc"
)

type Bind struct {
	Section string
	Keys    string // as typed; for aerc binds also the binds.conf key
	Desc    string
	Aerc    string // aerc binds.conf value; "" = not an aerc bind we define
	Context string // aerc section, e.g. "messages"; "" for non-aerc keys
}

func chain(tags ...string) string { return aerc.BindLine(aerc.AdvanceChain(tags)) }

func snooze(when string) string {
	return ":pipe -b -m loft mail snooze " + when + "<Enter>" + chain("-inbox", "+snoozed")
}

const view = ":pipe -b -m loft mail view<Enter>"

// Table lists every key, in cheat-sheet order.
var Table = []Bind{
	// message list: navigation
	{"Message list", "j", "next message, preview", ":next<Enter>" + view, "messages"},
	{"Message list", "k", "previous message, preview", ":prev<Enter>" + view, "messages"},
	{"Message list", "<Enter>", "preview and mark read", ":read<Enter>" + view, "messages"},
	{"Message list", "s", "star / unstar", ":tag !flagged<Enter>", "messages"},
	{"Message list", "u", "toggle unread", ":tag !unread<Enter>", "messages"},
	{"Message list", "?", "this cheat sheet (in the reader)", ":exec loft keys --reader<Enter>", "messages"},

	// triage
	{"Triage (moves on to the next message)", "a", "archive", chain("-inbox", "-unread"), "messages"},
	{"Triage (moves on to the next message)", "d", "delete (Gmail trash)", chain("+trash", "-inbox", "-unread"), "messages"},
	{"Triage (moves on to the next message)", "m", "move to label (fzf; type a new name to create one)", ":pipe -s -m loft mail move<Enter>", "messages"},
	{"Triage (moves on to the next message)", "zt", "snooze until tomorrow 08:00", snooze("tomorrow"), "messages"},
	{"Triage (moves on to the next message)", "ze", "snooze until evening 18:00", snooze("evening"), "messages"},
	{"Triage (moves on to the next message)", "zw", "snooze until the weekend", snooze("weekend"), "messages"},
	{"Triage (moves on to the next message)", "zn", "snooze until next week", snooze("next week"), "messages"},
	{"Triage (moves on to the next message)", "zl", "snooze 3 hours", snooze("later"), "messages"},
	{"Triage (moves on to the next message)", "zz", "snooze until… (mon, 2d, 18:00, 24/12)", ":prompt 'Snooze until: ' pipe -b -m loft mail snooze --advance<Enter>", "messages"},

	// reader, driven from the list
	{"Reader", "R", "reload with remote images", ":pipe -b -m loft mail view --remote<Enter>", "messages"},
	{"Reader", "B", "open in your real browser", ":pipe -b -m loft mail view --browser<Enter>", "messages"},
	{"Reader", "<C-d>", "scroll reader down", ":exec loft key ctrl+d<Enter>", "messages"},
	{"Reader", "<C-u>", "scroll reader up", ":exec loft key ctrl+u<Enter>", "messages"},
	{"Reader", "O", "open in aerc's own viewer (attachments)", ":view<Enter>", "messages"},

	// compose
	{"Compose", "M", "add HTML part from Markdown (review screen)", ":multipart text/html<Enter>", "compose::review"},

	// aerc's own defaults worth knowing (not written to binds.conf)
	{"aerc defaults (check your binds.conf)", "g / G", "first / last message", "", ""},
	{"aerc defaults (check your binds.conf)", "/  n  N", "search, next / previous result", "", ""},
	{"aerc defaults (check your binds.conf)", "v / V", "mark / visual mark (then triage them all)", "", ""},
	{"aerc defaults (check your binds.conf)", "J / K", "next / previous folder", "", ""},
	{"aerc defaults (check your binds.conf)", "C", "compose", "", ""},
	{"aerc defaults (check your binds.conf)", "rr / Rr", "reply all / reply", "", ""},
	{"aerc defaults (check your binds.conf)", ":", "command line", "", ""},

	// folder block
	{"Folder block", "j / k", "move", "", ""},
	{"Folder block", "g / G", "first / last folder", "", ""},
	{"Folder block", "l / <Enter>", "open folder in aerc", "", ""},
	{"Folder block", "s", "sync now", "", ""},
	{"Folder block", "r", "reload folder list", "", ""},
	{"Folder block", "?", "this cheat sheet (in the reader)", "", ""},
	{"Folder block", "q", "quit", "", ""},

	// snooze times
	{"Snooze times (zz)", "tomorrow  evening  weekend  next week  later", "presets", "", ""},
	{"Snooze times (zz)", "mon … sun", "that weekday 08:00", "", ""},
	{"Snooze times (zz)", "30m  2h  3d  1w", "from now", "", ""},
	{"Snooze times (zz)", "18:00   24/12   2027-01-07 13:00", "time, day/month, date", "", ""},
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

// display turns "<C-d>" into "Ctrl-d" and "<Enter>" into "Enter".
func display(k string) string {
	r := strings.NewReplacer("<C-", "Ctrl-", "<Enter>", "Enter", ">", "")
	return r.Replace(k)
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
			width = max(width, len([]rune(display(b.Keys))))
		}
		for _, b := range by[s] {
			k := display(b.Keys)
			fmt.Fprintf(w, "  %s%s%s  %s%s%s\n", bold, k, reset+strings.Repeat(" ", width-len([]rune(k))), dim, b.Desc, reset)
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
				html.EscapeString(display(k.Keys)), html.EscapeString(k.Desc))
		}
		b.WriteString("</table>")
	}
	b.WriteString(`<p class="d">j/k in aerc brings the message back.</p></body></html>`)
	return b.String()
}

// AercConf renders the aerc binds from Table (contrib/aerc/binds.conf).
func AercConf() string {
	var b strings.Builder
	b.WriteString(`# loft key bindings for aerc. Generated by ` + "`loft keys --aerc`" + `: edit
# internal/keys/keys.go, not this file.
#
# Merge into ~/.config/aerc/binds.conf. aerc installs its full default file
# there on first run, so remove the default lines for these keys.
#
# Triage binds mark the current message, move to the next, then tag the
# *marked* message, so auto-advance doesn't depend on aerc dropping it from
# the list. Mark several messages first (v / V) to triage them in one go.
`)
	ctx := ""
	sec := ""
	for _, k := range Table {
		if k.Aerc == "" {
			continue
		}
		if k.Context != ctx {
			fmt.Fprintf(&b, "\n[%s]\n", k.Context)
			ctx, sec = k.Context, ""
		}
		if k.Section != sec {
			fmt.Fprintf(&b, "\n# %s\n", k.Section)
			sec = k.Section
		}
		fmt.Fprintf(&b, "# %s\n%s = %s\n", k.Desc, k.Keys, k.Aerc)
	}
	return b.String()
}
