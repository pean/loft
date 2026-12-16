package keys

import (
	"bytes"
	"os"
	"regexp"
	"strings"
	"testing"
)

// Every key the list block handles (case "x" in list.go) must appear in the
// cheat sheet, so it can't silently fall behind.
func TestCheatSheetCoversListKeys(t *testing.T) {
	src, err := os.ReadFile("../list/list.go")
	if err != nil {
		t.Fatal(err)
	}
	names := map[string]string{
		`\r`: "Enter", `\n`: "Enter", `\x04`: "Ctrl-d", `\x15`: "Ctrl-u", `\x06`: "Ctrl-f",
		`\x02`: "Ctrl-b", `\x05`: "Ctrl-e", `\x19`: "Ctrl-y", `\x1b`: "Esc", " ": "Space",
	}
	var sheet bytes.Buffer
	Text(&sheet, false)
	re := regexp.MustCompile(`case ((?:"[^"]*",? ?)+):`)
	for _, m := range re.FindAllStringSubmatch(string(src), -1) {
		for _, k := range regexp.MustCompile(`"([^"]*)"`).FindAllStringSubmatch(m[1], -1) {
			key := k[1]
			if strings.HasPrefix(key, `\x1b[`) || strings.HasPrefix(key, `\x1bO`) || key == `\x7f` || key == `\b` || key == `\x03` {
				continue // arrows, paging and input-line editing
			}
			if n, ok := names[key]; ok {
				key = n
			}
			if !strings.Contains(sheet.String(), key) {
				t.Errorf("key %q handled in list.go but missing from the cheat sheet", key)
			}
		}
	}
}

func TestNoColorWhenAsked(t *testing.T) {
	var buf bytes.Buffer
	Text(&buf, false)
	if strings.Contains(buf.String(), "\x1b[") {
		t.Error("color codes in a no-color cheat sheet")
	}
	if !strings.Contains(HTML(), "<h1>loft keys</h1>") {
		t.Error("html cheat sheet")
	}
}
