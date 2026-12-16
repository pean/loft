// Package list is the middle block: conversations of the current folder,
// two lines each (sender, account, date / subject, count), with vim keys,
// native triage that moves on to the next conversation, undo, search, and
// compose/reply in $EDITOR.
//
// The folder comes from the folder block via runDir/folder; the database is
// polled (notmuch lastmod) so syncs show up by themselves.
package list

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

	"github.com/pean/loft/internal/compose"
	"github.com/pean/loft/internal/config"
	"github.com/pean/loft/internal/keys"
	"github.com/pean/loft/internal/mailsend"
	"github.com/pean/loft/internal/mailview"
	"github.com/pean/loft/internal/notmuch"
	"github.com/pean/loft/internal/querymap"
	"github.com/pean/loft/internal/reldate"
	"github.com/pean/loft/internal/rex"
	"github.com/pean/loft/internal/snooze"
	"github.com/pean/loft/internal/term"
	"github.com/pean/loft/internal/triage"
)

const (
	limit        = 300 // conversations loaded per folder
	threadCap    = 10  // newest messages of a conversation shown in the reader
	rowHeight    = 3   // two lines + spacer
	pollInterval = 2 * time.Second
)

type Opts struct {
	Accounts config.Accounts
	RunDir   string
	Snoozes  snooze.Store
	Root     string // notmuch database.path, for per-account labels
}

type undo struct {
	desc    string
	threads []string // conversation ids, to put the cursor back
	query   string
	changes []string
	snoozed []string // message ids to drop from the snooze store
}

type model struct {
	mu      sync.Mutex
	o       Opts
	folder  querymap.Folder
	search  string
	threads []notmuch.Thread
	acct    map[string]string // thread id -> account label
	marked  map[string]bool
	cursor  int
	top     int
	rows    int
	cols    int
	status  string
	pending string // first key of a chord: "g", "z"
	input   *input
	undos   []undo
	lastmod string
	folderF string // last seen contents of runDir/folder
	remote  bool   // load remote images for the current preview
	raw     func() // restores the terminal from raw mode
	kb      *term.Keyboard
}

type input struct {
	prompt string
	text   string
	done   func(m *model, text string)
}

func Run(o Opts) error {
	restore, err := term.Raw()
	if err != nil {
		return err
	}
	defer restore()
	os.Stdout.WriteString(term.AltScreen)
	defer os.Stdout.WriteString(term.MainScreen)

	kb := term.NewKeyboard()
	m := &model{o: o, acct: map[string]string{}, marked: map[string]bool{}, raw: restore, kb: kb}
	m.rows, m.cols = term.Size()
	m.folder = querymap.Folder{Name: "Inbox", Query: "tag:inbox"}
	m.readFolder()
	m.reload()
	m.draw()
	m.preview(false)

	winch := make(chan os.Signal, 1)
	signal.Notify(winch, syscall.SIGWINCH)
	quit := make(chan os.Signal, 1)
	signal.Notify(quit, syscall.SIGTERM, syscall.SIGHUP)
	poll := time.NewTicker(pollInterval)
	clock := time.NewTicker(30 * time.Second) // keep "10m ago" honest

	for {
		select {
		case k, ok := <-kb.C:
			if !ok || m.key(k) {
				return nil
			}
			m.draw()
		case <-poll.C:
			changed := m.readFolder()
			if lm := notmuch.Lastmod(); changed || lm != m.lastmod {
				m.reload()
				m.draw()
			}
		case <-clock.C:
			m.draw()
		case <-winch:
			m.rows, m.cols = term.Size()
			m.draw()
		case <-quit:
			return nil
		}
	}
}

// readFolder picks up a folder chosen in the folder block.
func (m *model) readFolder() bool {
	b, err := os.ReadFile(filepath.Join(m.o.RunDir, "folder"))
	if err != nil || string(b) == m.folderF {
		return false
	}
	m.folderF = string(b)
	name, q, ok := strings.Cut(strings.TrimSpace(string(b)), "\n")
	if !ok {
		return false
	}
	m.folder = querymap.Folder{Name: name, Query: q}
	m.search, m.cursor, m.top = "", 0, 0
	m.marked = map[string]bool{}
	return true
}

func (m *model) query() string {
	q := "(" + m.folder.Query + ")"
	if !strings.Contains(m.folder.Query, "tag:trash") && !strings.Contains(m.folder.Query, "tag:spam") {
		q += " and not tag:trash and not tag:spam"
	}
	if m.search != "" {
		q += " and (" + m.search + ")"
	}
	return q
}

// reload re-queries notmuch, keeping the cursor on the same conversation if
// it's still there, else at the same position (= the next one).
func (m *model) reload() {
	m.lastmod = notmuch.Lastmod()
	q := m.query()
	ts, err := notmuch.Search(q, limit)
	if err != nil {
		m.status = err.Error()
		return
	}
	cur := ""
	if m.cursor < len(m.threads) {
		cur = m.threads[m.cursor].ID
	}
	m.threads = ts
	m.cursor = min(m.cursor, max(len(ts)-1, 0))
	for i, t := range ts {
		if t.ID == cur {
			m.cursor = i
		}
	}
	m.acct = map[string]string{}
	if len(m.o.Accounts) > 1 && m.o.Root != "" {
		for _, a := range m.o.Accounts {
			rel, err := filepath.Rel(m.o.Root, a.Repo)
			if err != nil || strings.HasPrefix(rel, "..") {
				continue
			}
			ids, _ := notmuch.ThreadIDs("(" + q + ") and path:" + filepath.ToSlash(rel) + "/**")
			for id := range ids {
				m.acct[id] = a.Label
			}
		}
	}
}

func (m *model) current() (notmuch.Thread, bool) {
	if m.cursor < len(m.threads) {
		return m.threads[m.cursor], true
	}
	return notmuch.Thread{}, false
}

// targetThreads: the marked conversations, or the current one.
func (m *model) targetThreads() []notmuch.Thread {
	var ts []notmuch.Thread
	for _, t := range m.threads {
		if m.marked[t.ID] {
			ts = append(ts, t)
		}
	}
	if len(ts) == 0 {
		if t, ok := m.current(); ok {
			ts = []notmuch.Thread{t}
		}
	}
	return ts
}

func (m *model) targets() (query string, n int) {
	ts := m.targetThreads()
	qs := make([]string, len(ts))
	for i, t := range ts {
		qs[i] = t.Query()
	}
	return strings.Join(qs, " or "), len(qs)
}

func (m *model) visible() int { return max((m.rows-2)/rowHeight, 1) }

func (m *model) move(delta int) {
	if len(m.threads) == 0 {
		return
	}
	m.cursor = min(max(m.cursor+delta, 0), len(m.threads)-1)
}

// key handles one key press. Returns true to quit.
func (m *model) key(k string) bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.input != nil {
		m.typeInput(k)
		return false
	}
	m.status = ""
	if m.pending != "" {
		chord := m.pending + k
		m.pending = ""
		return m.chord(chord)
	}
	old := m.cursor
	switch k {
	case "j", "\x1b[B", "\x1bOB":
		m.move(1)
	case "k", "\x1b[A", "\x1bOA":
		m.move(-1)
	case "\x04": // Ctrl-d
		m.move(m.visible() / 2)
	case "\x15": // Ctrl-u
		m.move(-m.visible() / 2)
	case "\x06", "\x1b[6~": // Ctrl-f, PgDn
		m.move(m.visible())
	case "\x02", "\x1b[5~": // Ctrl-b, PgUp
		m.move(-m.visible())
	case "G":
		m.move(len(m.threads))
	case "g", "z":
		m.pending = k
	case "\r", "\n", "l":
		m.open()
	case "a":
		m.triage("archived", []string{"-inbox", "-unread"}, []string{"+inbox"}, nil)
	case "d":
		m.triage("deleted", []string{"+trash", "-inbox", "-unread"}, []string{"-trash", "+inbox"}, nil)
	case "m":
		m.moveToLabel()
	case "s":
		m.toggle("flagged")
	case "u":
		m.toggle("unread")
	case "v", " ":
		if t, ok := m.current(); ok {
			m.marked[t.ID] = !m.marked[t.ID]
			m.move(1)
		}
	case "U":
		m.undo()
	case "/":
		m.input = &input{prompt: "/", text: m.search, done: func(m *model, s string) {
			m.search, m.cursor, m.top = strings.TrimSpace(s), 0, 0
			m.reload()
			m.preview(false)
		}}
	case "\x1b": // Esc
		if m.search != "" {
			m.search, m.cursor, m.top = "", 0, 0
			m.reload()
			m.preview(false)
		}
		m.marked = map[string]bool{}
	case "i":
		m.remote = true
		m.preview(false)
		m.remote = false
	case "B":
		m.browser()
	case "\x05": // Ctrl-e: scroll the reader
		m.readerKey("ctrl+d")
	case "\x19": // Ctrl-y
		m.readerKey("ctrl+u")
	case "c":
		m.compose(nil, false)
	case "r":
		m.reply(false)
	case "R":
		m.reply(true)
	case "?":
		go mailview.ShowPage(m.o.RunDir, keys.HTML())
	case "q":
		return true
	}
	if m.cursor != old {
		m.preview(false)
	}
	return false
}

func (m *model) chord(c string) bool {
	switch c {
	case "gg":
		if m.cursor != 0 {
			m.cursor = 0
			m.preview(false)
		}
	case "zt":
		m.snooze("tomorrow")
	case "ze":
		m.snooze("evening")
	case "zw":
		m.snooze("weekend")
	case "zn":
		m.snooze("next week")
	case "zl":
		m.snooze("later")
	case "zz":
		m.input = &input{prompt: "Snooze until: ", done: func(m *model, s string) { m.snooze(s) }}
	}
	return false
}

func (m *model) typeInput(k string) {
	in := m.input
	switch k {
	case "\r", "\n":
		m.input = nil
		in.done(m, in.text)
	case "\x1b", "\x03":
		m.input = nil
	case "\x7f", "\b":
		if r := []rune(in.text); len(r) > 0 {
			in.text = string(r[:len(r)-1])
		}
	default:
		if !strings.HasPrefix(k, "\x1b") && term.Clean(k) == k {
			in.text += k
		}
	}
}

// open previews the conversation and marks it read.
func (m *model) open() {
	t, ok := m.current()
	if !ok {
		return
	}
	if t.Has("unread") {
		notmuch.Tag(t.Query(), "-unread")
		m.reload()
	}
	m.preview(false)
}

// triage tags the targets, remembers how to undo it, and moves on.
func (m *model) triage(desc string, changes, inverse []string, snoozed []string) {
	q, n := m.targets()
	if q == "" {
		return
	}
	if err := notmuch.Tag(q, changes...); err != nil {
		m.status = err.Error()
		return
	}
	var ids []string
	for _, t := range m.targetThreads() {
		ids = append(ids, t.ID)
	}
	m.undos = append(m.undos, undo{desc, ids, q, inverse, snoozed})
	if len(m.undos) > 50 {
		m.undos = m.undos[1:]
	}
	actedOn := ""
	if t, ok := m.current(); ok {
		actedOn = t.ID
	}
	m.marked = map[string]bool{}
	m.reload()
	// still listed (e.g. archiving from All)? then step past it
	if t, ok := m.current(); ok && t.ID == actedOn {
		m.move(1)
	}
	m.status = fmt.Sprintf("%s %d · U to undo", desc, n)
	m.open() // auto-advance: open the next conversation
}

func (m *model) undo() {
	if len(m.undos) == 0 {
		m.status = "nothing to undo"
		return
	}
	u := m.undos[len(m.undos)-1]
	m.undos = m.undos[:len(m.undos)-1]
	if err := notmuch.Tag(u.query, u.changes...); err != nil {
		m.status = err.Error()
		return
	}
	if len(u.snoozed) > 0 {
		m.o.Snoozes.Remove(u.snoozed...)
	}
	m.reload()
	for i, t := range m.threads {
		if len(u.threads) > 0 && t.ID == u.threads[0] {
			m.cursor = i
		}
	}
	m.status = "undid " + u.desc
	m.preview(false)
}

func (m *model) toggle(tag string) {
	t, ok := m.current()
	if !ok {
		return
	}
	if t.Has(tag) {
		notmuch.Tag(t.Query(), "-"+tag)
	} else if ids, _ := notmuch.MessageIDs(t.Query()); len(ids) > 0 {
		notmuch.Tag(notmuch.IDQuery(ids[len(ids)-1]), "+"+tag) // newest message, like Gmail
	}
	m.reload()
}

func (m *model) snooze(when string) {
	until, err := snooze.Parse(when, time.Now())
	if err != nil {
		m.status = err.Error()
		return
	}
	var ids []string
	for _, t := range m.targetThreads() {
		msgs, _ := notmuch.MessageIDs(t.Query())
		if len(msgs) == 0 {
			continue
		}
		id := msgs[len(msgs)-1]
		if err := m.o.Snoozes.Add(snooze.Entry{MessageID: id, Until: until, Subject: t.Subject}); err != nil {
			m.status = err.Error()
			return
		}
		ids = append(ids, id)
	}
	m.triage("snoozed until "+until.Format("Mon 2 Jan 15:04")+":", []string{"-inbox", "+" + snooze.Tag},
		[]string{"+inbox", "-" + snooze.Tag}, ids)
}

func (m *model) moveToLabel() {
	labels, err := triage.Labels()
	if err != nil {
		m.status = err.Error()
		return
	}
	var label string
	term.Suspend(m.kb, m.raw, func() error {
		label, err = triage.PickLabel(labels)
		return err
	})
	if err != nil || label == "" {
		m.status = fmt.Sprint(err)
		if err == nil {
			m.status = ""
		}
		return
	}
	tags, err := triage.MoveTags(label)
	if err != nil {
		m.status = err.Error()
		return
	}
	m.triage("moved to "+label+":", tags, []string{"+inbox", "-" + label}, nil)
}

// preview renders the current conversation into the reader block.
func (m *model) preview(browser bool) {
	t, ok := m.current()
	if !ok {
		return
	}
	go func(t notmuch.Thread, remote bool) {
		ids, err := notmuch.MessageIDs(t.Query())
		if err != nil {
			return
		}
		omitted := max(len(ids)-threadCap, 0)
		var msgs []*mailview.Message
		for _, id := range ids[omitted:] {
			raw, err := notmuch.Raw(id)
			if err != nil {
				continue
			}
			if msg, err := mailview.Parse(strings.NewReader(string(raw))); err == nil {
				msgs = append(msgs, msg)
			}
		}
		res, err := mailview.RenderThread(msgs, omitted, m.o.RunDir, mailview.Options{AllowRemote: remote, Accounts: m.o.Accounts})
		if err != nil {
			return
		}
		mailview.Prune(m.o.RunDir, 20)
		if browser {
			rex.Open(res.Index)
			return
		}
		mailview.Handoff(m.o.RunDir, res.Index)
	}(t, m.remote)
}

func (m *model) browser() { m.preview(true) }

func (m *model) readerKey(k string) {
	b, err := os.ReadFile(filepath.Join(m.o.RunDir, "reader-block"))
	if err == nil {
		go rex.SendKey(strings.TrimSpace(string(b)), k)
	}
}

// --- compose -------------------------------------------------------------

func (m *model) reply(all bool) {
	t, ok := m.current()
	if !ok {
		return
	}
	ids, err := notmuch.MessageIDs(t.Query())
	if err != nil || len(ids) == 0 {
		return
	}
	raw, err := notmuch.Raw(ids[len(ids)-1])
	if err != nil {
		m.status = err.Error()
		return
	}
	orig, err := mailview.Parse(strings.NewReader(string(raw)))
	if err != nil {
		m.status = err.Error()
		return
	}
	d := compose.Reply(orig, all, m.fromFor(orig), m.o.Accounts)
	m.compose(d, true)
	if m.status == "sent" {
		notmuch.Tag(notmuch.IDQuery(ids[len(ids)-1]), "+replied")
	}
}

// fromFor picks the account a reply should come from: the one the message
// was sent to, else the current folder's account, else the first.
func (m *model) fromFor(orig *mailview.Message) string {
	for _, h := range []string{"Delivered-To", "X-Original-To", "To", "Cc"} {
		for _, a := range orig.Addresses(h) {
			if _, ok := m.o.Accounts.ByEmail(a.Address); ok {
				return m.address(a.Address)
			}
		}
	}
	return m.defaultFrom()
}

func (m *model) defaultFrom() string {
	if acct := m.folder.Account(); acct != "" {
		for _, a := range m.o.Accounts {
			if a.Label == acct {
				return m.address(a.Email)
			}
		}
	}
	if len(m.o.Accounts) > 0 {
		return m.address(m.o.Accounts[0].Email)
	}
	return ""
}

func (m *model) address(email string) string {
	name, _ := notmuch.ConfigGet("user.name")
	if name == "" {
		return email
	}
	return name + " <" + email + ">"
}

// compose runs the editor loop for a draft (nil = new mail).
func (m *model) compose(d *compose.Draft, reply bool) {
	if d == nil {
		d = compose.New(m.defaultFrom())
	}
	dir := filepath.Join(filepath.Dir(m.o.Snoozes.Path), "drafts")
	os.MkdirAll(dir, 0o700)
	path := filepath.Join(dir, time.Now().Format("20060102-150405")+".md")
	fresh := d.Text()
	os.WriteFile(path, []byte(fresh), 0o600)

	withHTML := compose.HasPandoc()
	result := ""
	term.Suspend(m.kb, m.raw, func() error {
		line := d.BodyLine()
		for {
			if err := editor(path, line); err != nil {
				result = err.Error()
				return nil
			}
			text, _ := os.ReadFile(path)
			if compose.Unchanged(fresh, string(text)) && !reply {
				os.Remove(path)
				result = "discarded (empty)"
				return nil
			}
			htmlState := "off"
			if withHTML {
				htmlState = "on"
			}
			switch compose.AskKey(fmt.Sprintf("\n[y] send  [e] edit  [h] html: %s  [q] quit, keep draft  ", htmlState)) {
			case 'y':
				draft, err := compose.Parse(string(text))
				if err == nil {
					var raw []byte
					if raw, err = compose.Build(draft, withHTML, time.Now()); err == nil {
						err = mailsend.SendRaw(raw, m.o.Accounts)
					}
				}
				if err != nil {
					fmt.Println("not sent:", err)
					compose.AskKey("press a key to edit again ")
					continue
				}
				os.Remove(path)
				result = "sent"
				return nil
			case 'h':
				withHTML = !withHTML
			case 'q':
				result = "draft kept: " + path
				return nil
			}
		}
	})
	m.status = result
}

func editor(path string, line int) error {
	ed := os.Getenv("VISUAL")
	if ed == "" {
		ed = os.Getenv("EDITOR")
	}
	if ed == "" {
		ed = "nvim"
	}
	args := strings.Fields(ed)
	args = append(args, "+"+strconv.Itoa(line), path)
	cmd := exec.Command(args[0], args[1:]...)
	cmd.Stdin, cmd.Stdout, cmd.Stderr = os.Stdin, os.Stdout, os.Stderr
	return cmd.Run()
}

// --- drawing -------------------------------------------------------------

func (m *model) draw() {
	m.mu.Lock()
	defer m.mu.Unlock()
	w := max(m.cols, 20)
	vis := m.visible()
	if m.cursor < m.top {
		m.top = m.cursor
	}
	if m.cursor >= m.top+vis {
		m.top = m.cursor - vis + 1
	}

	var b strings.Builder
	b.WriteString("\x1b[H")
	title := " " + m.folder.Name
	if m.search != "" {
		title += "  /" + m.search
	}
	count := fmt.Sprintf("%d ", len(m.threads))
	b.WriteString(term.Bold + term.Fit(term.Clean(title), w-len(count)) + term.Reset + term.Dim + count + term.Reset + "\x1b[K\r\n")

	now := time.Now()
	for i := m.top; i < min(m.top+vis, len(m.threads)); i++ {
		l1, l2 := m.row(m.threads[i], w, now)
		if i == m.cursor {
			l1, l2 = term.Reverse+stripStyle(l1)+term.Reset, term.Reverse+stripStyle(l2)+term.Reset
		}
		b.WriteString(l1 + "\x1b[K\r\n" + l2 + "\x1b[K\r\n\x1b[K\r\n")
	}
	if len(m.threads) == 0 {
		b.WriteString(term.Dim + "  nothing here" + term.Reset + "\x1b[K\r\n")
	}
	b.WriteString("\x1b[J")

	// bottom line: input, status, or hint
	foot := term.Dim + " ? keys" + term.Reset
	switch {
	case m.input != nil:
		foot = " " + m.input.prompt + m.input.text + "█"
	case m.pending != "":
		foot = " " + m.pending + "…"
	case m.status != "":
		foot = " " + term.Fit(m.status, w-2)
	}
	fmt.Fprintf(&b, "\x1b[%d;1H%s\x1b[K", m.rows, foot)
	os.Stdout.WriteString(b.String())
}

// row renders a conversation as two lines.
//
//	▌●★ Anna Svensson, Bo      Work   10m ago
//	    Q1 planning: draft for review (3) 📎
func (m *model) row(t notmuch.Thread, w int, now time.Time) (string, string) {
	mark, dot, star := " ", " ", " "
	if m.marked[t.ID] {
		mark = "▌"
	}
	if t.Has("unread") {
		dot = "●"
	}
	if t.Has("flagged") {
		star = "★"
	}
	date := reldate.Format(t.Time(), now)
	acct := m.acct[t.ID]
	right := acct
	if right != "" {
		right += "  "
	}
	right += date
	prefix := mark + dot + star + " "
	sender := term.Fit(term.Clean(t.Senders()), max(w-term.Width(prefix)-term.Width(right)-2, 4))

	subj := term.Clean(t.Subject)
	if subj == "" {
		subj = "(no subject)"
	}
	suffix := ""
	if t.Total > 1 {
		suffix += fmt.Sprintf(" (%d)", t.Total)
	}
	if t.Has("attachment") {
		suffix += " 📎"
	}
	subject := term.Fit(subj, max(w-4-term.Width(suffix)-1, 4))

	style, end := "", ""
	if t.Has("unread") {
		style, end = term.Bold, term.Reset
	}
	l1 := prefix + style + sender + end + "  " + term.Dim + right + term.Reset
	l2 := "    " + style + subject + end + term.Dim + suffix + term.Reset
	return l1, l2
}

func stripStyle(s string) string {
	for _, c := range []string{term.Bold, term.Dim, term.Reset} {
		s = strings.ReplaceAll(s, c, "")
	}
	return s
}
