package rex

import (
	"bytes"
	"testing"
)

func TestBlockID(t *testing.T) {
	for _, raw := range []string{
		`{"block_id":"b1"}`,
		`{"block":{"id":"b1"},"session":"s"}`,
		`{"id":"b1"}`,
	} {
		if id, err := blockID([]byte(raw)); err != nil || id != "b1" {
			t.Errorf("blockID(%s) = %q, %v", raw, id, err)
		}
	}
	if _, err := blockID([]byte(`{"session":"s"}`)); err == nil {
		t.Error("missing id should be an error")
	}
}

func TestStatus(t *testing.T) {
	var b bytes.Buffer
	Status(&b, Done, "mail", "3 unread")
	want := "\x1b]7501;state=done:app=mail:msg=MyB1bnJlYWQ=\x1b\\"
	if b.String() != want {
		t.Errorf("got %q want %q", b.String(), want)
	}
}
