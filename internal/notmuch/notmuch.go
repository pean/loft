// Package notmuch shells out to the notmuch CLI.
package notmuch

import (
	"os/exec"
	"strconv"
	"strings"
)

func Count(query string) (int, error) {
	out, err := exec.Command("notmuch", "count", query).Output()
	if err != nil {
		return 0, err
	}
	return strconv.Atoi(strings.TrimSpace(string(out)))
}

func DatabasePath() (string, error) {
	out, err := exec.Command("notmuch", "config", "get", "database.path").Output()
	return strings.TrimSpace(string(out)), err
}
