// loft: a terminal home for mail (and later Slack and calendar), built
// around Rex blocks.
package main

import (
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/pean/loft/internal/aerc"
	"github.com/pean/loft/internal/config"
	"github.com/pean/loft/internal/folders"
	"github.com/pean/loft/internal/keys"
	"github.com/pean/loft/internal/mailsend"
	"github.com/pean/loft/internal/mailsync"
	"github.com/pean/loft/internal/mailview"
	"github.com/pean/loft/internal/notmuch"
	"github.com/pean/loft/internal/paths"
	"github.com/pean/loft/internal/querymap"
	"github.com/pean/loft/internal/reader"
	"github.com/pean/loft/internal/rex"
	"github.com/pean/loft/internal/snooze"
	"github.com/pean/loft/internal/triage"
)

var version = "dev" // set by goreleaser

const usage = `loft - mail in Rex blocks

Usage:
  loft layout               build the mail window: folders | aerc | reader
  loft mail view [flags]    render the message on stdin into the reader
      --remote              load remote images and CSS
      --browser             open in your real browser (rex open)
      --print               only render, print the path
  loft mail send            aerc's outgoing command (routes by From:)
  loft mail reader          the reader block
  loft mail folders         the folder block (runs the sync loop)
  loft mail map             write aerc's query-map from the accounts file
  loft mail snooze <when>   snooze the message on stdin (tomorrow, mon, 2d, 18:00, 24/12…)
      --advance             then move on to the next message (for :prompt binds)
  loft mail snoozed         list snoozed messages
  loft mail move            pick a label (fzf), move the message there, move on
  loft mail advance -- <tags…>  mark, next, tag, open next (drives aerc over IPC)
  loft sync                 sync all accounts once
  loft keys                 key cheat sheet (also: ? in aerc or the folder block)
      --reader              show it in the reader block
      --aerc                print the aerc binds.conf it's generated from
  loft key <keys...>        send keys to the reader block (scroll from aerc)
  loft version
`

func main() {
	if err := run(os.Args[1:]); err != nil {
		fmt.Fprintln(os.Stderr, "loft:", err)
		os.Exit(1)
	}
}

func run(args []string) error {
	if len(args) == 0 {
		fmt.Print(usage)
		return nil
	}
	switch args[0] {
	case "mail":
		if len(args) < 2 {
			return errors.New("mail: want view, send, reader, folders or map")
		}
		return mail(args[1], args[2:])
	case "layout":
		return layout()
	case "sync":
		accts, err := config.Load()
		if err != nil {
			return err
		}
		res := mailsync.Once(accts, paths.Run(), snoozeStore())
		fmt.Println(res.Summary())
		if len(res.Failed) > 0 {
			return errors.New("see " + paths.Run() + "/sync.log")
		}
		return nil
	case "keys":
		fl := flag.NewFlagSet("keys", flag.ContinueOnError)
		inReader := fl.Bool("reader", false, "show the cheat sheet in the reader block")
		aercConf := fl.Bool("aerc", false, "print aerc binds.conf lines")
		if err := fl.Parse(args[1:]); err != nil {
			return err
		}
		switch {
		case *aercConf:
			fmt.Print(keys.AercConf())
		case *inReader:
			return mailview.ShowPage(paths.Run(), keys.HTML())
		default:
			fi, _ := os.Stdout.Stat()
			keys.Text(os.Stdout, fi != nil && fi.Mode()&os.ModeCharDevice != 0)
		}
		return nil
	case "key":
		b, err := os.ReadFile(paths.Run() + "/reader-block")
		if err != nil {
			return errors.New("no reader block registered")
		}
		return rex.SendKey(string(b), args[1:]...)
	case "version", "--version", "-v":
		fmt.Println("loft", version)
		return nil
	case "help", "--help", "-h":
		fmt.Print(usage)
		return nil
	}
	return fmt.Errorf("unknown command %q (try loft help)", args[0])
}

func mail(sub string, args []string) error {
	switch sub {
	case "view":
		fl := flag.NewFlagSet("view", flag.ContinueOnError)
		remote := fl.Bool("remote", false, "load remote content")
		browser := fl.Bool("browser", false, "open in real browser")
		print := fl.Bool("print", false, "print the rendered path only")
		if err := fl.Parse(args); err != nil {
			return err
		}
		accts, _ := config.Load() // labels are optional
		msg, err := mailview.Parse(os.Stdin)
		if err != nil {
			return err
		}
		run := paths.Run()
		res, err := mailview.Render(msg, run, mailview.Options{AllowRemote: *remote, Accounts: accts})
		if err != nil {
			return err
		}
		mailview.Prune(run, 20)
		switch {
		case *print:
			fmt.Println(res.Index)
			return nil
		case *browser:
			return rex.Open(res.Index)
		}
		return mailview.Handoff(run, res.Index)

	case "send":
		accts, err := config.Load()
		if err != nil {
			return err
		}
		return mailsend.Send(os.Stdin, accts)

	case "reader":
		return reader.Run(paths.Run())

	case "folders":
		accts, err := config.Load()
		if err != nil {
			return err
		}
		return folders.Run(accts, paths.Run(), snoozeStore(), syncInterval())

	case "snooze":
		fl := flag.NewFlagSet("snooze", flag.ContinueOnError)
		advance := fl.Bool("advance", false, "then mark, move to the next message and tag (for :prompt binds)")
		if err := fl.Parse(args); err != nil {
			return err
		}
		e, err := triage.Snooze(os.Stdin, strings.Join(fl.Args(), " "), snoozeStore(), time.Now())
		if err != nil {
			return err
		}
		fmt.Println("snoozed until", e.Until.Format("Mon 2 Jan 15:04"))
		if *advance {
			return aerc.Advance(snoozeTags)
		}
		return nil

	case "snoozed":
		list, err := snoozeStore().List()
		if err != nil {
			return err
		}
		for _, e := range list {
			fmt.Printf("%s  %s\n", e.Until.Format("Mon 2 Jan 15:04"), e.Subject)
		}
		return nil

	case "move":
		io.Copy(io.Discard, os.Stdin) // the message itself isn't needed: aerc tags it
		labels, err := triage.Labels()
		if err != nil {
			return err
		}
		label, err := triage.PickLabel(labels)
		if err != nil || label == "" {
			return err
		}
		tags, err := triage.MoveTags(label)
		if err != nil {
			return err
		}
		// aerc's terminal tab for the picker has to close before aerc takes
		// commands again: advance from a detached process after a beat.
		return triage.Detach(append([]string{"mail", "advance", "--delay", "300ms", "--"}, tags...)...)

	case "advance":
		fl := flag.NewFlagSet("advance", flag.ContinueOnError)
		delay := fl.Duration("delay", 0, "wait before driving aerc")
		if err := fl.Parse(args); err != nil {
			return err
		}
		time.Sleep(*delay)
		return aerc.Advance(fl.Args())

	case "map":
		accts, err := config.Load()
		if err != nil {
			return err
		}
		root, err := notmuch.DatabasePath()
		if err != nil {
			return fmt.Errorf("notmuch database.path: %w", err)
		}
		if err := os.MkdirAll(filepath.Dir(querymap.Path()), 0o755); err != nil {
			return err
		}
		if err := os.WriteFile(querymap.Path(), []byte(querymap.Generate(accts, root)), 0o644); err != nil {
			return err
		}
		fmt.Println("wrote", querymap.Path())
		return nil
	}
	return fmt.Errorf("unknown mail command %q", sub)
}

// layout turns the current block into the folder block, with aerc and the
// reader split off to the right: folders 25% | aerc 25% | reader 50%.
func layout() error {
	if !rex.InRex() {
		return errors.New("layout: run this inside a Rex terminal block")
	}
	self := rex.Block()
	readerBlock, err := rex.Split(self, "right")
	if err != nil {
		return err
	}
	listBlock, err := rex.Split(self, "right")
	if err != nil {
		return err
	}
	if err := rex.Send(listBlock, "aerc"); err != nil {
		return err
	}
	if err := rex.Send(readerBlock, "loft mail reader"); err != nil {
		return err
	}
	return mail("folders", nil)
}

var snoozeTags = []string{"-inbox", "+" + snooze.Tag}

func snoozeStore() snooze.Store {
	return snooze.Store{Path: filepath.Join(paths.State(), "snooze.json")}
}

func syncInterval() time.Duration {
	if s, err := strconv.Atoi(os.Getenv("LOFT_SYNC_INTERVAL")); err == nil && s > 0 {
		return time.Duration(s) * time.Second
	}
	return 2 * time.Minute
}
