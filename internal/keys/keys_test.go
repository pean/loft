package keys

import (
	"bytes"
	"os"
	"strings"
	"testing"
)

// contrib/aerc/binds.conf must be exactly what the table generates.
// Regenerate with: go run ./cmd/loft keys --aerc > contrib/aerc/binds.conf
func TestContribBindsAreGenerated(t *testing.T) {
	b, err := os.ReadFile("../../contrib/aerc/binds.conf")
	if err != nil {
		t.Fatal(err)
	}
	if string(b) != AercConf() {
		t.Error("contrib/aerc/binds.conf is out of date: go run ./cmd/loft keys --aerc > contrib/aerc/binds.conf")
	}
}

func TestNoDuplicateAercKeys(t *testing.T) {
	seen := map[string]bool{}
	for _, b := range Table {
		if b.Aerc == "" {
			continue
		}
		id := b.Context + " " + b.Keys
		if seen[id] {
			t.Errorf("key %q bound twice in [%s]", b.Keys, b.Context)
		}
		seen[id] = true
	}
}

func TestCheatSheetCoversEveryAercBind(t *testing.T) {
	var buf bytes.Buffer
	Text(&buf, false)
	sheet := buf.String()
	page := HTML()
	for _, b := range Table {
		k := display(b.Keys)
		if !strings.Contains(sheet, k) || !strings.Contains(page, k) {
			t.Errorf("%q missing from the cheat sheet", k)
		}
	}
	if strings.Contains(sheet, "\x1b[") {
		t.Error("color codes in a no-color cheat sheet")
	}
}

func TestDisplay(t *testing.T) {
	if got := display("<C-d>"); got != "Ctrl-d" {
		t.Errorf("display = %q", got)
	}
	if got := display("l / <Enter>"); got != "l / Enter" {
		t.Errorf("display = %q", got)
	}
}
