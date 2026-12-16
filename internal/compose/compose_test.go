package compose

import (
	"bytes"
	"net/mail"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/pean/loft/internal/config"
	"github.com/pean/loft/internal/mailview"
)

var self = config.Accounts{
	{Email: "peter@gmail.com", Label: "Personal"},
	{Email: "peter@company.com", Label: "Work"},
}

const orig = "From: Anna Svensson <anna@corp.se>\r\n" +
	"To: peter@company.com, Bo <bo@corp.se>\r\n" +
	"Cc: Peter <peter@gmail.com>, cleo@corp.se\r\n" +
	"Subject: Q1 planning\r\n" +
	"Date: Tue, 15 Dec 2026 18:40:00 +0100\r\n" +
	"Message-ID: <q1@corp.se>\r\n" +
	"References: <start@corp.se>\r\n" +
	"\r\nHi,\r\n\r\nsee draft.\r\n> earlier\r\n"

func parse(t *testing.T, raw string) *mailview.Message {
	m, err := mailview.Parse(strings.NewReader(raw))
	if err != nil {
		t.Fatal(err)
	}
	return m
}

func TestReplyAll(t *testing.T) {
	d := Reply(parse(t, orig), true, "Peter <peter@company.com>", self)
	if got := d.Get("To"); got != `"Anna Svensson" <anna@corp.se>, "Bo" <bo@corp.se>` {
		t.Errorf("To = %s (self must be left out)", got)
	}
	if got := d.Get("Cc"); got != "<cleo@corp.se>" {
		t.Errorf("Cc = %s", got)
	}
	if d.Get("Subject") != "Re: Q1 planning" || d.Get("In-Reply-To") != "<q1@corp.se>" ||
		d.Get("References") != "<start@corp.se> <q1@corp.se>" {
		t.Errorf("threading headers: %v", d.Headers)
	}
	// the quote line shows the original's time in the local timezone
	when := time.Date(2026, 12, 15, 18, 40, 0, 0, time.FixedZone("CET", 3600)).Local().Format("Mon 2 Jan 2006 15:04")
	if !strings.Contains(d.Body, "On "+when+", Anna Svensson wrote:\n> Hi,\n>\n> see draft.\n>> earlier\n") {
		t.Errorf("quote:\n%s", d.Body)
	}
}

func TestReplyKeepsSvPrefix(t *testing.T) {
	m := parse(t, strings.Replace(orig, "Subject: Q1 planning", "Subject: SV: Q1 planning", 1))
	if s := Reply(m, false, "peter@gmail.com", self).Get("Subject"); s != "SV: Q1 planning" {
		t.Errorf("Subject = %q", s)
	}
}

func TestDraftRoundTrip(t *testing.T) {
	d := Reply(parse(t, orig), false, "Peter <peter@company.com>", self)
	d.Headers["Attach"] = []string{"~/a.pdf", "/tmp/b.png"}
	back, err := Parse(d.Text())
	if err != nil {
		t.Fatal(err)
	}
	if back.Get("To") != d.Get("To") || len(back.Headers["Attach"]) != 2 || back.Body != d.Body {
		t.Errorf("round trip lost data:\n%s", back.Text())
	}
	lines := strings.Split(d.Text(), "\n")
	if l := d.BodyLine(); lines[l-1] != "" || lines[l-2] != "" {
		t.Errorf("BodyLine %d should land on the empty line after the headers", l)
	}
}

func TestBuild(t *testing.T) {
	HTML = func(md string) (string, error) { return "<p>" + md + "</p>", nil }
	dir := t.TempDir()
	att := filepath.Join(dir, "faktura.pdf")
	os.WriteFile(att, bytes.Repeat([]byte("x"), 200), 0o600)

	d := New("Peter Andersson <peter@gmail.com>")
	d.Set("To", "Åsa <asa@x.se>")
	d.Set("Bcc", "me@x.se")
	d.Set("Subject", "Räkning")
	d.Headers["Attach"] = []string{att}
	d.Body = "**Hej** Åsa\n"

	raw, err := Build(d, true, time.Date(2026, 12, 16, 22, 0, 0, 0, time.UTC))
	if err != nil {
		t.Fatal(err)
	}
	m, err := mail.ReadMessage(bytes.NewReader(raw))
	if err != nil {
		t.Fatal(err)
	}
	if m.Header.Get("Bcc") != "<me@x.se>" {
		t.Error("Bcc must be kept for gmi send -t")
	}
	parsed := parse(t, string(raw))
	if s := parsed.DecodedHeader("Subject"); s != "Räkning" {
		t.Errorf("Subject = %q", s)
	}
	var types []string
	for _, p := range parsed.Parts {
		types = append(types, p.MediaType)
		if p.MediaType == "text/plain" && strings.ReplaceAll(p.Text(), "\r\n", "\n") != "**Hej** Åsa\n" {
			t.Errorf("plain body = %q", p.Text())
		}
		if p.MediaType == "application/pdf" && (p.Filename != "faktura.pdf" || len(p.Data) != 200) {
			t.Errorf("attachment = %q %d bytes", p.Filename, len(p.Data))
		}
	}
	if strings.Join(types, ",") != "text/plain,text/html,application/pdf" {
		t.Errorf("parts = %v", types)
	}
	if !strings.Contains(string(raw), "\r\n") || strings.Contains(strings.ReplaceAll(string(raw), "\r\n", ""), "\n") {
		t.Error("message must use CRLF line endings throughout")
	}
}

func TestBuildNeedsRecipient(t *testing.T) {
	if _, err := Build(New("peter@gmail.com"), false, time.Now()); err == nil {
		t.Error("draft without recipients must not build")
	}
}
