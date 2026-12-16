package mailview

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/pean/loft/internal/config"
)

var accts = config.Accounts{
	{Email: "peter@gmail.com", Repo: "/m/personal", Label: "Personal"},
	{Email: "work@corp.com", Repo: "/m/work", Label: "Work"},
}

func render(t *testing.T, fixture string, remote bool) (string, Result, string) {
	t.Helper()
	f, err := os.Open(filepath.Join("testdata", fixture))
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	msg, err := Parse(f)
	if err != nil {
		t.Fatal(err)
	}
	out := t.TempDir()
	res, err := Render(msg, out, Options{AllowRemote: remote, Accounts: accts})
	if err != nil {
		t.Fatal(err)
	}
	page, _ := os.ReadFile(res.Index)
	return string(page), res, filepath.Dir(res.Index)
}

func TestHTMLMessage(t *testing.T) {
	page, res, dir := render(t, "html.eml", false)

	for _, want := range []string{
		"Hej Peter, åäö",      // iso-8859-1 body decoded to UTF-8
		"Ränta &amp; nyheter", // encoded subject
		"[Personal]",          // account label from To:
		"faktura.pdf",         // attachment listed
		`data-blocked-src="https://track.example`, // tracker neutralised
		"background:none",
	} {
		if !strings.Contains(page, want) {
			t.Errorf("page missing %q", want)
		}
	}
	if res.Blocked != 3 {
		t.Errorf("blocked = %d, want 3 (img, css url, link)", res.Blocked)
	}
	if strings.Contains(page, "cid:") {
		t.Error("cid: reference not rewritten")
	}
	if strings.Contains(page, `charset="iso-8859-1"`) {
		t.Error("original meta charset kept")
	}
	if strings.Count(page, "<body") != 1 {
		t.Error("email's own <body> not unwrapped")
	}
	matches, _ := filepath.Glob(filepath.Join(dir, "*.png"))
	if len(matches) != 1 {
		t.Errorf("inline image files = %v", matches)
	}
}

func TestRemoteAllowed(t *testing.T) {
	page, res, _ := render(t, "html.eml", true)
	if res.Blocked != 0 || !strings.Contains(page, `src="https://track.example`) {
		t.Errorf("remote content should be kept, blocked=%d", res.Blocked)
	}
}

func TestPlainMessage(t *testing.T) {
	page, _, _ := render(t, "plain.eml", false)
	for _, want := range []string{
		`<a href="https://example.com/x">`,
		`<span class="loft-quote">&gt; quoted line</span>`,
		"[Work]",
	} {
		if !strings.Contains(page, want) {
			t.Errorf("page missing %q", want)
		}
	}
	if strings.Contains(page, "Date:") {
		t.Error("Date row shown for a message without Date")
	}
}

func TestCharsets(t *testing.T) {
	cases := []struct {
		in       []byte
		cs, want string
	}{
		{[]byte{0xe5, 0xe4, 0xf6}, "iso-8859-1", "åäö"},
		{[]byte{0x80, 0x93, 0x94}, "windows-1252", "€“”"},
		{[]byte{0xa4}, "iso-8859-15", "€"},
		{[]byte("åäö"), "utf-8", "åäö"},
		{[]byte{0xe5}, "", "å"}, // undeclared, not UTF-8: Latin-1 guess
	}
	for _, c := range cases {
		if got := toUTF8(c.in, c.cs); got != c.want {
			t.Errorf("toUTF8(%x, %q) = %q, want %q", c.in, c.cs, got, c.want)
		}
	}
}

func TestPruneKeepsNewest(t *testing.T) {
	root := t.TempDir()
	for _, d := range []string{"msg-1", "msg-2", "msg-3"} {
		os.Mkdir(filepath.Join(root, d), 0o700)
	}
	Prune(root, 2)
	if _, err := os.Stat(filepath.Join(root, "msg-1")); !os.IsNotExist(err) {
		t.Error("oldest render not pruned")
	}
	if _, err := os.Stat(filepath.Join(root, "msg-3")); err != nil {
		t.Error("newest render pruned")
	}
}
