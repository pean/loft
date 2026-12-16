// Package compose writes mail: drafts with editable headers (opened in
// $EDITOR), replies with quoting and threading headers, and the MIME
// message sent through lieer. The body is Markdown; with HTML on, pandoc
// adds a text/html alternative.
package compose

import (
	"bufio"
	"bytes"
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"mime"
	"mime/multipart"
	"mime/quotedprintable"
	"net/mail"
	"net/textproto"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"github.com/pean/loft/internal/config"
	"github.com/pean/loft/internal/mailview"
	"github.com/pean/loft/internal/paths"
)

// headerOrder is how drafts present headers.
var headerOrder = []string{"From", "To", "Cc", "Bcc", "Subject", "In-Reply-To", "References", "Attach"}

// Draft is a message being written.
type Draft struct {
	Headers map[string][]string // canonical keys; Attach may repeat
	Body    string
}

func (d *Draft) Get(k string) string {
	if v := d.Headers[k]; len(v) > 0 {
		return v[0]
	}
	return ""
}

func (d *Draft) Set(k, v string) { d.Headers[k] = []string{v} }

// New is an empty draft from the given address.
func New(from string) *Draft {
	d := &Draft{Headers: map[string][]string{}}
	d.Set("From", from)
	for _, k := range []string{"To", "Cc", "Subject", "Attach"} {
		d.Set(k, "")
	}
	return d
}

var reReplyPrefix = regexp.MustCompile(`(?i)^\s*(re|sv|aw|vs|antw)\s*:`)

// Reply builds a reply to orig. self lists your own addresses (left out of
// reply-all); from is the address to send from.
func Reply(orig *mailview.Message, all bool, from string, self config.Accounts) *Draft {
	d := New(from)
	isSelf := func(a *mail.Address) bool { _, ok := self.ByEmail(a.Address); return ok }

	to := orig.Addresses("Reply-To")
	if len(to) == 0 {
		to = orig.Addresses("From")
	}
	var cc []*mail.Address
	if all {
		to = append(to, orig.Addresses("To")...)
		cc = orig.Addresses("Cc")
	}
	seen := map[string]bool{}
	keep := func(list []*mail.Address) []string {
		var out []string
		for _, a := range list {
			k := strings.ToLower(a.Address)
			if seen[k] || isSelf(a) {
				continue
			}
			seen[k] = true
			out = append(out, a.String())
		}
		return out
	}
	toList := keep(to)
	if len(toList) == 0 { // replying to your own message: back to its recipients
		seen = map[string]bool{}
		toList = keep(orig.Addresses("To"))
	}
	d.Set("To", strings.Join(toList, ", "))
	d.Set("Cc", strings.Join(keep(cc), ", "))

	subj := orig.DecodedHeader("Subject")
	if !reReplyPrefix.MatchString(subj) {
		subj = "Re: " + subj
	}
	d.Set("Subject", subj)

	if mid := strings.TrimSpace(orig.Header.Get("Message-Id")); mid != "" {
		d.Set("In-Reply-To", mid)
		refs := strings.TrimSpace(orig.Header.Get("References"))
		if refs == "" {
			refs = strings.TrimSpace(orig.Header.Get("In-Reply-To"))
		}
		d.Set("References", strings.TrimSpace(refs+" "+mid))
	}

	who := orig.DecodedHeader("From")
	if a := orig.Addresses("From"); len(a) > 0 {
		who = a[0].Name
		if who == "" {
			who = a[0].Address
		}
	}
	when := ""
	if t, err := orig.Header.Date(); err == nil {
		when = t.Local().Format("Mon 2 Jan 2006 15:04") + ", "
	}
	d.Body = "\n\nOn " + when + who + " wrote:\n" + Quote(QuoteText(orig))
	return d
}

// QuoteText is the text to quote: the plain part, or the HTML part dumped
// to text with chawan (tags stripped if chawan isn't there).
func QuoteText(m *mailview.Message) string {
	for _, p := range m.Parts {
		if p.MediaType == "text/plain" && !p.IsAttachment() {
			return p.Text()
		}
	}
	for _, p := range m.Parts {
		if p.MediaType == "text/html" && !p.IsAttachment() {
			cmd := exec.Command("cha", "-d", "-T", "text/html", "-I", "UTF-8")
			cmd.Stdin = strings.NewReader(p.Text())
			if out, err := cmd.Output(); err == nil {
				return string(out)
			}
			return reTags.ReplaceAllString(p.Text(), "")
		}
	}
	return ""
}

var reTags = regexp.MustCompile(`(?s)<[^>]*>`)

// Quote prefixes every line with "> ".
func Quote(s string) string {
	s = strings.TrimRight(strings.ReplaceAll(s, "\r\n", "\n"), "\n")
	var b strings.Builder
	for _, l := range strings.Split(s, "\n") {
		if strings.HasPrefix(l, ">") {
			b.WriteString(">" + l + "\n")
		} else if l == "" {
			b.WriteString(">\n")
		} else {
			b.WriteString("> " + l + "\n")
		}
	}
	return b.String()
}

// Text renders the draft for the editor.
func (d *Draft) Text() string {
	var b strings.Builder
	for _, k := range headerOrder {
		vals, ok := d.Headers[k]
		if !ok {
			continue
		}
		for _, v := range vals {
			fmt.Fprintf(&b, "%s: %s\n", k, v)
		}
	}
	b.WriteString("\n" + d.Body)
	return b.String()
}

// BodyLine is the 1-based line where the body starts (for the editor cursor).
func (d *Draft) BodyLine() int {
	return strings.Count(d.Text()[:len(d.Text())-len(d.Body)], "\n") + 1
}

// Parse reads a draft back from the editor.
func Parse(text string) (*Draft, error) {
	d := &Draft{Headers: map[string][]string{}}
	head, body, ok := strings.Cut(text, "\n\n")
	if !ok {
		head, body = text, ""
	}
	last := ""
	for _, line := range strings.Split(head, "\n") {
		if line == "" {
			continue
		}
		if (line[0] == ' ' || line[0] == '\t') && last != "" {
			vals := d.Headers[last]
			vals[len(vals)-1] += " " + strings.TrimSpace(line)
			continue
		}
		k, v, ok := strings.Cut(line, ":")
		if !ok {
			return nil, fmt.Errorf("draft: not a header line: %q (leave a blank line before the text)", line)
		}
		k = textproto.CanonicalMIMEHeaderKey(strings.TrimSpace(k))
		d.Headers[k] = append(d.Headers[k], strings.TrimSpace(v))
		last = k
	}
	d.Body = body
	return d, nil
}

// HTML converts Markdown to HTML. Replaceable in tests.
var HTML = func(md string) (string, error) {
	cmd := exec.Command("pandoc", "-f", "gfm", "-t", "html", "--standalone", "--metadata", "pagetitle=mail")
	cmd.Stdin = strings.NewReader(md)
	out, err := cmd.Output()
	return string(out), err
}

// HasPandoc reports whether Markdown → HTML is available.
func HasPandoc() bool { _, err := exec.LookPath("pandoc"); return err == nil }

// Build turns a draft into an RFC 5322 message (CRLF line endings).
func Build(d *Draft, withHTML bool, now time.Time) ([]byte, error) {
	from, err := mail.ParseAddress(d.Get("From"))
	if err != nil {
		return nil, fmt.Errorf("From: %w", err)
	}
	var hdr strings.Builder
	w := func(k, v string) { fmt.Fprintf(&hdr, "%s: %s\r\n", k, v) }
	w("From", from.String())

	recipients := 0
	for _, k := range []string{"To", "Cc", "Bcc"} {
		v := strings.TrimSpace(d.Get(k))
		if v == "" {
			continue
		}
		list, err := mail.ParseAddressList(v)
		if err != nil {
			return nil, fmt.Errorf("%s: %w", k, err)
		}
		out := make([]string, len(list))
		for i, a := range list {
			out[i] = a.String()
		}
		recipients += len(list)
		w(k, strings.Join(out, ", ")) // Bcc kept: lieer/Gmail need it in -t mode
	}
	if recipients == 0 {
		return nil, errors.New("no recipients: fill in To:")
	}
	w("Subject", mime.QEncoding.Encode("utf-8", d.Get("Subject")))
	w("Date", now.Format(time.RFC1123Z))
	w("Message-ID", messageID(from.Address, now))
	for _, k := range []string{"In-Reply-To", "References"} {
		if v := d.Get(k); v != "" {
			w(k, v)
		}
	}
	w("MIME-Version", "1.0")

	body := strings.TrimRight(d.Body, "\n") + "\n"
	var parts []part
	text := part{"text/plain; charset=utf-8", "quoted-printable", qp(body), ""}
	if withHTML {
		h, err := HTML(body)
		if err != nil {
			return nil, fmt.Errorf("markdown to html (pandoc): %w", err)
		}
		parts = append(parts, multipartOf("alternative", text, part{"text/html; charset=utf-8", "quoted-printable", qp(h), ""}))
	} else {
		parts = append(parts, text)
	}
	for _, path := range d.Headers["Attach"] {
		path = strings.TrimSpace(path)
		if path == "" {
			continue
		}
		p, err := attachment(paths.Expand(path))
		if err != nil {
			return nil, err
		}
		parts = append(parts, p)
	}

	top := parts[0]
	if len(parts) > 1 {
		top = multipartOf("mixed", parts...)
	}
	var out bytes.Buffer
	out.WriteString(hdr.String())
	out.WriteString(top.headers())
	out.WriteString("\r\n")
	out.WriteString(top.body)
	return out.Bytes(), nil
}

type part struct {
	contentType, encoding, body, disposition string
}

func (p part) headers() string {
	h := "Content-Type: " + p.contentType + "\r\n"
	if p.encoding != "" {
		h += "Content-Transfer-Encoding: " + p.encoding + "\r\n"
	}
	if p.disposition != "" {
		h += "Content-Disposition: " + p.disposition + "\r\n"
	}
	return h
}

func multipartOf(kind string, parts ...part) part {
	var buf bytes.Buffer
	mw := multipart.NewWriter(&buf)
	for _, p := range parts {
		h := textproto.MIMEHeader{"Content-Type": {p.contentType}}
		if p.encoding != "" {
			h.Set("Content-Transfer-Encoding", p.encoding)
		}
		if p.disposition != "" {
			h.Set("Content-Disposition", p.disposition)
		}
		pw, _ := mw.CreatePart(h)
		pw.Write([]byte(p.body))
	}
	mw.Close()
	return part{contentType: "multipart/" + kind + "; boundary=" + mw.Boundary(), body: buf.String()}
}

func attachment(path string) (part, error) {
	data, err := os.ReadFile(path)
	if err != nil {
		return part{}, fmt.Errorf("Attach: %w", err)
	}
	name := filepath.Base(path)
	ct := mime.TypeByExtension(strings.ToLower(filepath.Ext(name)))
	if ct == "" {
		ct = "application/octet-stream"
	}
	enc := base64.StdEncoding.EncodeToString(data)
	var lines strings.Builder
	for len(enc) > 76 {
		lines.WriteString(enc[:76] + "\r\n")
		enc = enc[76:]
	}
	lines.WriteString(enc + "\r\n")
	return part{
		contentType: mime.FormatMediaType(ct, map[string]string{"name": name}),
		encoding:    "base64",
		body:        lines.String(),
		disposition: mime.FormatMediaType("attachment", map[string]string{"filename": name}),
	}, nil
}

func qp(s string) string {
	var buf bytes.Buffer
	w := quotedprintable.NewWriter(&buf)
	w.Write([]byte(strings.ReplaceAll(strings.ReplaceAll(s, "\r\n", "\n"), "\n", "\r\n")))
	w.Close()
	return buf.String()
}

func messageID(from string, now time.Time) string {
	domain := "loft.local"
	if _, d, ok := strings.Cut(from, "@"); ok {
		domain = d
	}
	b := make([]byte, 8)
	rand.Read(b)
	return fmt.Sprintf("<%d.%s@%s>", now.UnixNano(), hex.EncodeToString(b), domain)
}

// Unchanged reports whether the editor left a fresh draft untouched.
func Unchanged(before, after string) bool {
	return strings.TrimSpace(before) == strings.TrimSpace(after)
}

// AskKey prints a prompt and reads one key from the terminal.
func AskKey(prompt string) byte {
	fmt.Print(prompt)
	stty := func(args ...string) {
		c := exec.Command("stty", args...)
		c.Stdin = os.Stdin
		c.Run()
	}
	stty("-icanon", "-echo", "min", "1")
	defer stty("icanon", "echo")
	b, _ := bufio.NewReader(os.Stdin).ReadByte()
	fmt.Println()
	return b
}
