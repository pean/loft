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

[#2]: https://github.com/pean/loft/issues/2
[#3]: https://github.com/pean/loft/issues/3
[#7]: https://github.com/pean/loft/issues/7
