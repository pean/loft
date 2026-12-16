package mailsend

import (
	"testing"

	"github.com/pean/loft/internal/config"
)

var accts = config.Accounts{
	{Email: "peter@gmail.com", Repo: "/m/personal", Label: "Personal"},
	{Email: "peter@company.com", Repo: "/m/work", Label: "Work"},
}

func TestRouteByFrom(t *testing.T) {
	raw := []byte("From: Peter <Peter@Company.com>\r\nTo: x@y.z\r\nSubject: s\r\n\r\nbody\r\n")
	acc, err := Route(raw, accts)
	if err != nil {
		t.Fatal(err)
	}
	if acc.Repo != "/m/work" {
		t.Errorf("routed to %s, want /m/work", acc.Repo)
	}
}

func TestRouteUnknownSenderFails(t *testing.T) {
	raw := []byte("From: someone@else.com\r\nTo: x@y.z\r\n\r\nb\r\n")
	if _, err := Route(raw, accts); err == nil {
		t.Error("unknown sender must not be sent from a default account")
	}
}
