//go:build freebsd

package term

import (
	"syscall"
	"time"
)

// readable waits up to d for input on fd.
func readable(fd int, d time.Duration) (bool, error) {
	set := syscall.FdSet{}
	set.X__fds_bits[0] = 1 << fd
	tv := syscall.NsecToTimeval(d.Nanoseconds())
	if err := syscall.Select(fd+1, &set, nil, nil, &tv); err != nil {
		return false, err
	}
	return set.X__fds_bits[0]&(1<<fd) != 0, nil
}
