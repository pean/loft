package notmuch

import "testing"

func TestParseSearch(t *testing.T) {
	out := []byte(`[{"thread": "000000000000a1b2", "timestamp": 1797457200, "date_relative": "x",
	  "matched": 2, "total": 3, "authors": "Anna Svensson, Peter| GitHub",
	  "subject": "Q1 planning", "query": ["id:a@x or id:b@x", "id:c@x"], "tags": ["inbox", "unread"]}]`)
	ts, err := ParseSearch(out)
	if err != nil {
		t.Fatal(err)
	}
	th := ts[0]
	if th.Query() != "thread:000000000000a1b2" || th.Total != 3 || !th.Has("unread") || th.Has("flagged") {
		t.Errorf("thread = %+v", th)
	}
	if s := th.Senders(); s != "Anna Svensson, Peter, GitHub" {
		t.Errorf("Senders = %q", s)
	}
}

func TestIDQuery(t *testing.T) {
	if q := IDQuery(`a"b@x`); q != `id:"a""b@x"` {
		t.Errorf("IDQuery = %s", q)
	}
}
