//go:build linux

package term

import (
	"syscall"
	"time"
)

// readable waits up to d for input on fd 0.
func readable(fd int, d time.Duration) (bool, error) {
	set := syscall.FdSet{}
	set.Bits[0] = 1 << fd
	tv := syscall.NsecToTimeval(d.Nanoseconds())
	n, err := syscall.Select(fd+1, &set, nil, nil, &tv)
	return n > 0, err
}
