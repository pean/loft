# Changelog

All notable changes to loft are listed here, newest first. loft has no
releases or version numbers yet, so changes are grouped by the day they
landed, with the time (Swedish time) on each. The headings under a day follow
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## 2026-12-20

### Android

#### Added

- 00:24 Tap a conversation to read it: earlier messages are folded to a line
  and the newest is open. HTML mail is sanitised and shown on a light card
  that runs no scripts, shrunk to fit the phone. Opening mail doesn't mark it
  read yet.
- 00:24 Images are on; a conversation's menu turns them off for a sender, and
  they stay off.
- 00:24 Attachments open in the phone's other apps, and links in the browser.
- 00:24 A warning on mail whose sender failed Gmail's checks.
- 00:24 Inbox conversations are kept on the phone, so they open at once and
  offline.

## 2026-12-19

### Android

#### Added

- 23:48 A bar at the bottom opens the mailboxes. Its search and compose
  buttons don't work yet.

#### Changed

- 23:48 The inbox shows an unread dot instead of avatars, and the app is
  always dark, in the wallpaper's colours.
- 09:38 Account chips are in pastel colours.

#### Fixed

- 23:48 Add account always shows the account picker, so a second account can
  be added.
- 23:48 Sign-in errors show on the first screen too.

## 2026-12-18

### Android

#### Added

- 23:36 The unified inbox on the phone, read-only for now: every account's
  inbox in one list with sender, account chip, date, subject with message
  count, snippet and a star. Pull to refresh, and it refreshes by itself every
  minute while the app is open.
- 23:36 Add account from the first screen or the drawer: Android's account
  picker, Google's one-time approval, then a short name for the chip.
  Long-press an account in the drawer to rename or remove it. The drawer
  also shows one account's inbox on its own.
- 23:36 The list is cached on the phone, so it shows at once and offline.

## 2026-12-17

### Desktop

#### Added

- 21:13 `h` / `l` move between the three panes (mailboxes, list,
  conversation), and the active pane is shown with a blue line. In the
  mailboxes `j` / `k` move and `l` or `Enter` opens. ([#7])
- 21:13 vim folds: `za` / `zo` / `zc` / `zR` / `zM` fold sections in the
  mailboxes, and from 21:14 messages in a conversation.
- 21:10 `*` marks every conversation in view from the selected one's sender;
  `*` again unmarks them.
- 20:57 Starred in the sidebar for every account, next to Drafts and Sent.
- 18:15 `.` repeats the last triage action (archive, delete, move, star,
  unread) on the selection or the marked conversations. Star and unread
  repeat the result, not the toggle; a move finds the label by name in
  the conversation's account. ([#2])
- 18:15 `Space` and `Ctrl-f` / `Ctrl-b` page the open message down and up,
  from the list too. ([#3])

#### Changed

- 22:48 A new app icon: a bird on a stack of mail. The 1024px source is
  `src-tauri/icons/app-icon.png`; `npx tauri icon` regenerates the rest.
- 21:14 One key per action, vim's where there is one. `o` is replaced by `za`,
  `Shift-Space` is gone, and `h` in the list moves to the mailboxes
  instead of clearing marks and search (`Esc` still does that).

[#2]: https://github.com/pean/loft/issues/2
[#3]: https://github.com/pean/loft/issues/3
[#7]: https://github.com/pean/loft/issues/7
