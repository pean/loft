// Package config loads the accounts file:
//
//	# address            lieer repository     label
//	peter@gmail.com      ~/.mail/personal     Personal
//	peter@company.com    ~/.mail/work         Work
//
// It is the single list of accounts that every loft command reads.
package config

import (
	"bufio"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"

	"github.com/pean/loft/internal/paths"
)

type Account struct {
	Email string // lower-cased
	Repo  string // absolute path to the lieer repository
	Label string
}

type Accounts []Account

// Path of the accounts file ($LOFT_ACCOUNTS overrides).
func Path() string {
	if p := os.Getenv("LOFT_ACCOUNTS"); p != "" {
		return p
	}
	return filepath.Join(paths.Config(), "accounts")
}

func Load() (Accounts, error) {
	f, err := os.Open(Path())
	if err != nil {
		return nil, fmt.Errorf("accounts: %w", err)
	}
	defer f.Close()
	return Parse(f)
}

func Parse(r io.Reader) (Accounts, error) {
	var out Accounts
	sc := bufio.NewScanner(r)
	for n := 1; sc.Scan(); n++ {
		line, _, _ := strings.Cut(sc.Text(), "#")
		fields := strings.Fields(line)
		if len(fields) == 0 {
			continue
		}
		if len(fields) < 3 {
			return nil, fmt.Errorf("accounts line %d: want: address repository label", n)
		}
		out = append(out, Account{
			Email: strings.ToLower(fields[0]),
			Repo:  paths.Expand(fields[1]),
			Label: strings.Join(fields[2:], " "),
		})
	}
	return out, sc.Err()
}

// ByEmail finds the account for an address (case-insensitive).
func (a Accounts) ByEmail(addr string) (Account, bool) {
	addr = strings.ToLower(addr)
	for _, acc := range a {
		if acc.Email == addr {
			return acc, true
		}
	}
	return Account{}, false
}
