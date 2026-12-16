package term

import (
	"errors"
	"os"
	"sync"
	"syscall"
	"time"
)

// Keyboard reads key presses from stdin in the background, but can be
// paused while another program (nvim, fzf, a prompt) owns the terminal.
// A plain background Read can't be stopped and would steal that program's
// keys, so the loop only reads after select(2) says input is waiting, and
// never while paused.
type Keyboard struct {
	C      chan string
	mu     sync.Mutex
	paused bool
}

func NewKeyboard() *Keyboard {
	k := &Keyboard{C: make(chan string)}
	go k.loop()
	return k
}

func (k *Keyboard) loop() {
	buf := make([]byte, 64)
	for {
		k.mu.Lock()
		if k.paused {
			k.mu.Unlock()
			time.Sleep(20 * time.Millisecond)
			continue
		}
		n := 0
		ready, err := readable(0, 50*time.Millisecond)
		if err == nil && ready {
			n, err = os.Stdin.Read(buf)
		}
		k.mu.Unlock()
		if err != nil && !errors.Is(err, syscall.EINTR) {
			close(k.C)
			return
		}
		if n > 0 {
			k.C <- string(buf[:n])
		}
	}
}

// Pause stops reading; it returns once no read is in progress.
func (k *Keyboard) Pause() {
	k.mu.Lock()
	k.paused = true
	k.mu.Unlock()
}

func (k *Keyboard) Resume() {
	k.mu.Lock()
	k.paused = false
	k.mu.Unlock()
}
