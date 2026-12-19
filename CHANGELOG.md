# Changelog

All notable changes to loft are listed here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/). loft has no
releases or version numbers yet, so everything sits under Unreleased.

## [Unreleased]

### Desktop

#### Added

- `.` repeats the last triage action (archive, delete, move, star,
  unread) on the selection or the marked conversations. Star and unread
  repeat the result, not the toggle; a move finds the label by name in
  the conversation's account. ([#2])
- `Space` and `Ctrl-f` / `Ctrl-b` page the open message down and up, from
  the list too. ([#3])
- Starred in the sidebar for every account, next to Drafts and Sent.
- `*` marks every conversation in view from the selected one's sender;
  `*` again unmarks them.
- `h` / `l` move between the three panes (mailboxes, list, conversation),
  and the active pane is shown with a blue line. In the mailboxes `j` /
  `k` move and `l` or `Enter` opens. ([#7])
- vim folds: `za` / `zo` / `zc` / `zR` / `zM` fold sections in the
  mailboxes and messages in a conversation.

#### Changed

- A new app icon: a bird on a stack of mail. The 1024px source is
  `src-tauri/icons/app-icon.png`; `npx tauri icon` regenerates the rest.
- One key per action, vim's where there is one. `o` is replaced by `za`,
  `Shift-Space` is gone, and `h` in the list moves to the mailboxes
  instead of clearing marks and search (`Esc` still does that).

### Android

#### Added

- Tap a conversation to read it: earlier messages are folded to a line and
  the newest is open. HTML mail is sanitised and shown on a light card that
  runs no scripts, shrunk to fit the phone. Opening mail doesn't mark it
  read yet.
- Images are on; a conversation's menu turns them off for a sender, and they
  stay off.
- Attachments open in the phone's other apps, and links in the browser.
- A warning on mail whose sender failed Gmail's checks.
- The unified inbox on the phone, read-only for now: every account's
  inbox in one list with an unread dot, sender, account chip, date, subject
  with message count, snippet and a star. Pull to refresh, and it refreshes
  by itself every minute while the app is open. Always dark, in the
  wallpaper's colours.
- A bar at the bottom opens the mailboxes. Its search and compose buttons
  don't work yet.
- Add account from the first screen or the drawer: Android's account
  picker, Google's one-time approval, then a short name for the chip.
  Long-press an account in the drawer to rename or remove it. The drawer
  also shows one account's inbox on its own.
- The inbox and its conversations are kept on the phone, so they show at
  once and offline.

[#2]: https://github.com/pean/loft/issues/2
[#3]: https://github.com/pean/loft/issues/3
[#7]: https://github.com/pean/loft/issues/7
