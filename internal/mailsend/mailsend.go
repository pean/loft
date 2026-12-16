// Package mailsend is aerc's `outgoing` command for a unified multi-account
// setup: it reads the message, picks the lieer repository from From:, and
// hands the message to `gmi send -t`.
//
// Recipient arguments from aerc are ignored on purpose: the Gmail API only
// supports -t mode (recipients are read from the headers).
package mailsend

import (
	"bytes"
	"fmt"
	"io"
	"net/mail"
	"os"
	"os/exec"

	"github.com/pean/loft/internal/config"
)

// Route returns the account a raw message should be sent from.
func Route(raw []byte, accts config.Accounts) (config.Account, error) {
	m, err := mail.ReadMessage(bytes.NewReader(raw))
	if err != nil {
		return config.Account{}, err
	}
	from, err := m.Header.AddressList("From")
	if err != nil || len(from) == 0 {
		return config.Account{}, fmt.Errorf("no usable From: header")
	}
	acc, ok := accts.ByEmail(from[0].Address)
	if !ok {
		return config.Account{}, fmt.Errorf("no account for From: %s (see %s)", from[0].Address, config.Path())
	}
	return acc, nil
}

func Send(stdin io.Reader, accts config.Accounts) error {
	raw, err := io.ReadAll(stdin)
	if err != nil {
		return err
	}
	acc, err := Route(raw, accts)
	if err != nil {
		return err
	}
	cmd := exec.Command("gmi", "send", "-t", "-C", acc.Repo)
	cmd.Stdin = bytes.NewReader(raw)
	cmd.Stdout, cmd.Stderr = os.Stdout, os.Stderr
	return cmd.Run()
}
