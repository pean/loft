// Package mailview renders an email to a self-contained HTML page for the
// reader block: inline cid: images and attachments become local files, and
// remote content (tracking pixels, remote CSS) is blocked unless asked for.
package mailview

import (
	"fmt"
	"html"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"time"

	"github.com/pean/loft/internal/config"
)

type Options struct {
	AllowRemote bool
	Accounts    config.Accounts // to label which account a message belongs to
}

type Result struct {
	Index   string // path to index.html
	Blocked int    // remote resources blocked
}

const css = `
.loft-hdr { border-bottom: 1px solid #888; padding-bottom: .5em; margin-bottom: 1em; }
.loft-hdr .subj { font-weight: bold; }
.loft-hdr .meta { color: #888; }
.loft-acct { color: #6a9; }
.loft-banner { color: #c84; }
.loft-att { border-top: 1px solid #888; margin-top: 1em; padding-top: .5em; }
pre.loft-plain { white-space: pre-wrap; }
.loft-quote { color: #888; }
hr.loft-sep { margin: 2em 0; }
`

var (
	reRemoteAttr = regexp.MustCompile(`(?i)\b(src|background|poster|srcset)(\s*=\s*)("https?://[^"]*"|'https?://[^']*'|https?://[^\s>]+)`)
	reRemoteCSS  = regexp.MustCompile(`(?i)url\(\s*["']?https?://[^)]*\)`)
	reRemoteLink = regexp.MustCompile(`(?i)<link\b[^>]*\bhref\s*=\s*["']?https?://[^>]*>`)
	reMetaCS     = regexp.MustCompile(`(?i)<meta\b[^>]*(charset|http-equiv\s*=\s*["']?content-type)[^>]*>`)
	reCID        = regexp.MustCompile(`(?i)cid:([^"'\s)>]+)`)
	reStyle      = regexp.MustCompile(`(?is)<style\b.*?</style>`)
	reBody       = regexp.MustCompile(`(?is)<body\b[^>]*>(.*)</body>`)
	reURL        = regexp.MustCompile(`https?://[^\s<>"')\]]+`)
	reUnsafeName = regexp.MustCompile(`[^\p{L}\p{N}._\- ]`)
)

// Render writes one message into a new directory under outRoot.
func Render(msg *Message, outRoot string, opt Options) (Result, error) {
	return RenderThread([]*Message{msg}, 0, outRoot, opt)
}

// RenderThread writes a conversation, oldest first, as one page. omitted is
// the number of earlier messages left out (shown as a note at the top).
func RenderThread(msgs []*Message, omitted int, outRoot string, opt Options) (Result, error) {
	dir := filepath.Join(outRoot, fmt.Sprintf("msg-%d", time.Now().UnixNano()))
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return Result{}, err
	}
	var body strings.Builder
	blocked := 0
	for i, msg := range msgs {
		if i > 0 {
			body.WriteString(`<hr class="loft-sep">`)
		}
		frag, n, err := renderOne(msg, dir, fmt.Sprintf("m%d-", i), opt)
		if err != nil {
			return Result{}, err
		}
		body.WriteString(frag)
		blocked += n
	}

	title := ""
	if len(msgs) > 0 {
		title = msgs[0].DecodedHeader("Subject")
	}
	var b strings.Builder
	fmt.Fprintf(&b, `<!DOCTYPE html><html><head><meta charset="utf-8"><title>%s</title><style>%s</style></head><body>`,
		html.EscapeString(title), css)
	if omitted > 0 {
		fmt.Fprintf(&b, `<p class="loft-banner">%d earlier message(s) in this conversation not shown.</p>`, omitted)
	}
	if blocked > 0 {
		fmt.Fprintf(&b, `<p class="loft-banner">%d remote resource(s) blocked. Press i in the list to load them.</p>`, blocked)
	}
	b.WriteString(body.String())
	b.WriteString("</body></html>")

	index := filepath.Join(dir, "index.html")
	if err := os.WriteFile(index, []byte(b.String()), 0o600); err != nil {
		return Result{}, err
	}
	return Result{Index: index, Blocked: blocked}, nil
}

// renderOne returns one message as an HTML fragment, writing its inline
// images and attachments into dir with the given file prefix.
func renderOne(msg *Message, dir, prefix string, opt Options) (string, int, error) {
	bodyIdx := msg.BodyIndex()
	hasBody := bodyIdx >= 0
	var body Part
	if hasBody {
		body = msg.Parts[bodyIdx]
	}
	cids := map[string]string{}
	type att struct {
		name, file string
		size       int
	}
	var atts []att

	for i, p := range msg.Parts {
		if i == bodyIdx {
			continue
		}
		textBody := strings.HasPrefix(p.MediaType, "text/") && p.Disposition == "" && p.Filename == "" && p.CID == ""
		if textBody {
			continue // an alternative of the body (e.g. the plain part)
		}
		name := safeName(p.Filename, fmt.Sprintf("part-%d.%s", i, subtype(p.MediaType)))
		file := fmt.Sprintf("%s%d-%s", prefix, i, name)
		if err := os.WriteFile(filepath.Join(dir, file), p.Data, 0o600); err != nil {
			return "", 0, err
		}
		if p.CID != "" {
			cids[p.CID] = file
		}
		if p.IsAttachment() || (p.CID == "" && p.Filename != "") {
			atts = append(atts, att{name, file, len(p.Data)})
		}
	}

	var content string
	blocked := 0
	switch {
	case !hasBody:
		content = "<p><i>(no text body)</i></p>"
	case body.MediaType == "text/html":
		content = reMetaCS.ReplaceAllString(body.Text(), "") // we always write UTF-8
		content = reCID.ReplaceAllStringFunc(content, func(m string) string {
			if f, ok := cids[m[4:]]; ok {
				return f
			}
			return m
		})
		if !opt.AllowRemote {
			content, blocked = blockRemote(content)
		}
		// unwrap the email's own document, keeping its <style> blocks
		if m := reBody.FindStringSubmatch(content); m != nil {
			content = strings.Join(reStyle.FindAllString(content, -1), "") + m[1]
		}
	default:
		content = plainToHTML(body.Text())
	}

	var b strings.Builder
	b.WriteString(`<div class="loft-msg">`)
	b.WriteString(headerBlock(msg, accountLabel(msg, opt.Accounts)))
	b.WriteString(content)
	if len(atts) > 0 {
		b.WriteString(`<div class="loft-att">Attachments:<ul>`)
		for _, a := range atts {
			fmt.Fprintf(&b, `<li><a href="%s">%s</a> (%d KB)</li>`,
				html.EscapeString(a.file), html.EscapeString(a.name), a.size/1024+1)
		}
		b.WriteString("</ul></div>")
	}
	b.WriteString("</div>")
	return b.String(), blocked, nil
}

func blockRemote(s string) (string, int) {
	n := 0
	s = reRemoteAttr.ReplaceAllStringFunc(s, func(m string) string {
		n++
		sub := reRemoteAttr.FindStringSubmatch(m)
		return "data-blocked-" + strings.ToLower(sub[1]) + sub[2] + sub[3]
	})
	s = reRemoteCSS.ReplaceAllStringFunc(s, func(string) string { n++; return "none" })
	s = reRemoteLink.ReplaceAllStringFunc(s, func(string) string { n++; return "" })
	return s, n
}

func plainToHTML(text string) string {
	lines := strings.Split(strings.ReplaceAll(text, "\r\n", "\n"), "\n")
	for i, l := range lines {
		l = html.EscapeString(l)
		l = reURL.ReplaceAllString(l, `<a href="$0">$0</a>`)
		if strings.HasPrefix(l, "&gt;") {
			l = `<span class="loft-quote">` + l + "</span>"
		}
		lines[i] = l
	}
	return `<pre class="loft-plain">` + strings.Join(lines, "\n") + "</pre>"
}

func headerBlock(msg *Message, label string) string {
	esc := html.EscapeString
	var b strings.Builder
	subj := msg.DecodedHeader("Subject")
	if subj == "" {
		subj = "(no subject)"
	}
	b.WriteString(`<div class="loft-hdr"><div class="subj">` + esc(subj))
	if label != "" {
		b.WriteString(` <span class="loft-acct">[` + esc(label) + `]</span>`)
	}
	b.WriteString("</div>")
	for _, h := range []string{"From", "To", "Cc"} {
		if v := formatAddrs(msg, h); v != "" {
			fmt.Fprintf(&b, `<div class="meta">%s: %s</div>`, h, esc(v))
		}
	}
	if d, err := msg.Header.Date(); err == nil {
		fmt.Fprintf(&b, `<div class="meta">Date: %s</div>`, d.Local().Format("Mon 2006-01-02 15:04"))
	}
	b.WriteString("</div>")
	return b.String()
}

func formatAddrs(msg *Message, key string) string {
	list := msg.Addresses(key)
	if list == nil {
		return msg.DecodedHeader(key)
	}
	out := make([]string, len(list))
	for i, a := range list {
		if a.Name != "" {
			out[i] = a.Name + " <" + a.Address + ">"
		} else {
			out[i] = a.Address
		}
	}
	return strings.Join(out, ", ")
}

func accountLabel(msg *Message, accts config.Accounts) string {
	for _, h := range []string{"Delivered-To", "X-Original-To", "To", "Cc", "From"} {
		for _, a := range msg.Addresses(h) {
			if acc, ok := accts.ByEmail(a.Address); ok {
				return acc.Label
			}
		}
	}
	return ""
}

func subtype(mt string) string {
	_, s, _ := strings.Cut(mt, "/")
	s, _, _ = strings.Cut(s, "+")
	if s == "" {
		return "bin"
	}
	return s
}

func safeName(name, fallback string) string {
	name = filepath.Base(name)
	if name == "." || name == "/" || name == "" {
		name = fallback
	}
	return reUnsafeName.ReplaceAllString(name, "_")
}

// Prune keeps the newest `keep` rendered messages in root.
func Prune(root string, keep int) {
	entries, _ := os.ReadDir(root)
	var dirs []string
	for _, e := range entries {
		if e.IsDir() && strings.HasPrefix(e.Name(), "msg-") {
			dirs = append(dirs, e.Name())
		}
	}
	sort.Strings(dirs)
	if len(dirs) <= keep {
		return
	}
	for _, d := range dirs[:len(dirs)-keep] {
		os.RemoveAll(filepath.Join(root, d))
	}
}

// ShowPage puts a ready-made HTML page (e.g. the cheat sheet) in the reader.
func ShowPage(root, page string) error {
	dir := filepath.Join(root, fmt.Sprintf("msg-%d", time.Now().UnixNano()))
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	index := filepath.Join(dir, "index.html")
	if err := os.WriteFile(index, []byte(page), 0o600); err != nil {
		return err
	}
	return Handoff(root, index)
}

// Handoff tells the reader block to show index.
func Handoff(root, index string) error {
	tmp := filepath.Join(root, "next.tmp")
	if err := os.WriteFile(tmp, []byte(index), 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, filepath.Join(root, "next"))
}
