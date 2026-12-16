package querymap

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/pean/loft/internal/config"
)

func TestGenerateAndLoad(t *testing.T) {
	accts := config.Accounts{
		{Email: "a@x", Repo: "/mail/personal", Label: "Personal"},
		{Email: "b@x", Repo: "/elsewhere/work", Label: "Work"},
	}
	out := Generate(accts, "/mail")
	if !strings.Contains(out, "Personal/Inbox=tag:inbox and path:personal/**") {
		t.Errorf("per-account inbox missing:\n%s", out)
	}
	if !strings.Contains(out, "# Work: /elsewhere/work is not under /mail, skipped") {
		t.Errorf("repo outside the notmuch root should be skipped:\n%s", out)
	}

	path := filepath.Join(t.TempDir(), "loft.map")
	os.WriteFile(path, []byte(out), 0o644)
	t.Setenv("LOFT_QUERYMAP", path)
	fs, err := Load()
	if err != nil {
		t.Fatal(err)
	}
	if fs[0].Name != "Inbox" || fs[len(fs)-1].Name != "Personal/All" {
		t.Errorf("unexpected order: first %q last %q", fs[0].Name, fs[len(fs)-1].Name)
	}
	if f := fs[len(fs)-1]; f.Account() != "Personal" || f.Short() != "All" {
		t.Errorf("Account/Short = %q/%q", f.Account(), f.Short())
	}
}

func TestUnreadQuery(t *testing.T) {
	if q := (Folder{Query: "tag:inbox"}).UnreadQuery(); !strings.Contains(q, "not tag:trash") {
		t.Errorf("inbox count should exclude trash: %s", q)
	}
	if q := (Folder{Query: "tag:trash"}).UnreadQuery(); strings.Contains(q, "not tag:trash") {
		t.Errorf("trash count must not exclude trash: %s", q)
	}
}
