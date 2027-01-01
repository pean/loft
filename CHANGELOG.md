# Changelog

All notable changes to loft are listed here, newest first. loft has no
releases or version numbers yet, so changes are grouped by the day they
landed. The headings under a day follow
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## 2027-01-01

### macOS

#### Changed

- Snooze always has the same choices. This weekend no longer goes missing from
  Friday, nor next week on Sunday. On a Saturday this weekend is the Sunday,
  and on a Sunday it says Next weekend.

### Android

#### Changed

- Swipes need less of the row, with room for three actions each way: they
  change at 15, 30 and 45% of its width. Right archives, moves, then snoozes;
  left deletes, then stars.
- Letting go of a swipe slides the row all the way out in that direction, so its
  colour shows what you chose. After a star it slides back in, and for a move or
  a snooze it stays out until you have picked where or when.
- Snooze always has the same choices. This weekend no longer goes missing from
  Friday, nor next week on Sunday. On a Saturday this weekend is the Sunday,
  and on a Sunday it says Next weekend.

#### Fixed

- Scrolling the list no longer nudges conversations sideways: a swipe starts only
  when the finger moves clearly sideways, and not with the touch that stops a
  scrolling list.

## 2026-12-30

### macOS

#### Added

- Snooze (`z`): hide a conversation until later today (in three hours),
  tomorrow, this weekend, next week (all at 08:00), or a date you pick. It
  comes back to the inbox, unread, with a notification, even with the window
  closed. This weekend is left out from Friday and next week on Sunday, when
  tomorrow is the same day. `.` repeats the last snooze and `U` undoes it.
- Snoozed, under All starred and in each group and account (`gz` for all,
  `gZ` for a group's): what is snoozed, soonest first, with when each comes
  back. `z` there changes the time and moving to Inbox brings it back at once.
  Snoozing is kept in Gmail as a label (`loft/snoozed/…`), so it works the
  same on every device.

#### Changed

- Enter on a section in the sidebar, or on a message in a conversation, folds
  or unfolds it. The vim fold keys (`za`, `zo`, `zc`, `zR`, `zM`) are gone, to
  make room for `z`.

### Android

#### Added

- Snooze, with the same choices as on the Mac: a button in the conversation and
  the selection bar, and a swipe past three quarters of the row to the left.
  It asks when in a sheet, like moving to a label. In a Flyover it goes on to the
  next conversation. Snoozed mail comes back to the inbox, unread, with a
  notification, at the next check: up to about 15 minutes late when loft is
  closed.
- Snoozed, under All starred and in each group and account: what is snoozed,
  soonest first, with when each comes back. Moving to Inbox brings it back at once.

## 2026-12-29

### macOS

#### Fixed

- Mail laid out in tables no longer comes out narrow: images in a table cell
  keep the size the mail gave them, and words only wrap where they have to.
  Mail wider than the window is shrunk to fit.

### Android

#### Fixed

- Mail laid out in tables no longer comes out narrow: images in a table cell
  keep the size the mail gave them, and words only wrap where they have to.
  Mail wider than the phone is still shrunk to fit. Closes #76.

## 2026-12-27

### macOS

#### Added

- With more than one account, a new mail notification says which one the mail
  came to, after the sender's name.

### Android

#### Added

- With more than one account, a new mail notification says which one the mail
  came to, at the top beside loft's name. The lock screen still only says "New
  mail".

## 2026-12-26

### macOS

#### Added

- A notification about a mail has an Options menu with Archive and Delete, and
  Open, which brings loft's window up (so does clicking the notification).
  The menu only shows when notifications are set to Alerts in System Settings.

#### Fixed

- When two or three new mails arrive at once, each gets its own notification;
  before, only the first did.
- Writing a new mail no longer moves the cursor to the To field, or to the top
  of the text, when it is first saved to Drafts a few seconds in.
- An image in a mail is shown also when another image's name in the same mail
  starts with the same letters.
- The hint on an account's Inbox in the sidebar names the right `g` number
  when the accounts are in more than one group, and none past the fourth.
- A conversation that failed to load in the background, say on a dropped
  connection, is tried again after ten minutes instead of staying slow to open
  until the next launch.

### Android

#### Added

- A notification about a mail has Archive and Delete buttons. Without a
  connection they wait and go with the next check, or when you open loft.
- Flyover, a button between search and compose: go through the inbox one
  conversation at a time, read or not, top to bottom. Archive, delete and move
  go on to the next one, Skip leaves it in the inbox, Previous goes back to
  the last one still in the inbox, and back leaves the Flyover. At the end you
  see what you archived, deleted,
  moved and skipped.

#### Changed

- The reader has one bar less: the ⋮ menu moved up next to reply and forward,
  and the back arrow and "3 of 87" only show in a Flyover.
- The drawer's filter is a magnifier next to the title: tap it for the field,
  "Find mailbox or label".
- The buttons in the reader and selection bars have no labels under them, and
  their icons have the desktop colours: green archive, red delete, mauve label,
  yellow star (filled when starred) and blue unread.

#### Fixed

- loft's icon fills its shape in notifications and on the home screen, instead
  of sitting small inside a white circle.
- Coming back to the search results from a conversation, after archiving or
  deleting it, no longer puts the cursor in the search field and opens the
  keyboard. (#61)

## 2026-12-23

### macOS

#### Changed

- The signed builds now live in a private repo, so loft looks for updates
  there with a read-only token, saved in `~/.local/state/loft/builds-token`.
  Without it, Check for Updates says where to put it. The Homebrew cask is
  gone: the first install is a download from the private releases.
- Release builds have the Google client built in, so `[google]` is no longer
  needed in the config; with one, loft uses that client instead.
- The beta channel is now called dev: the menu item is loft > Dev Channel.

### Android

#### Changed

- The signed builds now live in a private repo: point Obtainium at it, with a
  read-only token. Test builds are versioned `-devN` instead of `-betaN`.

## 2026-12-22

### macOS

#### Added

- A group with two or more accounts has its own Inbox and Starred in the
  sidebar, listing just those accounts. `gI` and `gS` open them for the
  group you are in; press again for the next group.
- A notification for each new inbox mail, with the sender and subject, or one
  for the lot when several arrive together. It comes from the same check as
  the list, every minute, and not while loft is the window in front of you.
  Closing the window now leaves loft running so that it can tell you; click
  its icon in the Dock to bring the window back, and quit with `Cmd-q`.

#### Changed

- Remote images are off until you allow them for a sender (`i`), and that
  choice sticks. Earlier "images off" choices are gone: every sender starts
  blocked.
- Tracking parameters (`utm_*`, `fbclid`, `gclid` and the like) are removed
  from links when you open them.
- Tracking pixels are dropped even when images are allowed, and the reader
  notes how many trackers it blocked.

#### Fixed

- Undoing an archive or a move no longer puts a conversation in the inbox if
  it wasn't there before, for example one you found by search or in a label.
- A code block in a mail you write is one block: a shaded block in the
  editor, in Preview and in the sent mail, instead of lines that looked like
  plain text. Only fenced blocks (```) are shaded while you write.
- `.` repeats a move to Inbox instead of saying the account has no such label,
  and a label key (`M`) can be set to Inbox.
- The keys keep working after a click in an HTML mail, `za` to fold the message
  among them, and the click selects that message.
- Mail with its own dark mode no longer gets a black background on loft's light
  paper.

#### Changed

- The README no longer says the Keychain's **Always Allow** stays across
  updates: macOS asks once after each one.

### Android

#### Added

- A group with two or more accounts has its own Inbox and Starred at the top
  of its section in the drawer, listing just those accounts.
- A notification for each new inbox mail, with the sender and subject, or one
  for the lot when several arrive together. loft looks about every 15
  minutes, even when it is closed, which is the shortest time Android allows;
  the lock screen only says "New mail". Tapping opens loft, and notifications
  go away when you open it. It asks for permission to send notifications once
  you have an account.
- loft is a mail app: it shows in Android's chooser for email links, opens a
  new mail with the address, subject and text filled in, and takes text and
  files shared from other apps. Press and hold the app icon for Compose.
- Write mail, in Markdown with a preview: new mail, reply to everyone and
  forward, with attachments. New mail asks which account sends it.
- What you write is saved to Drafts while you write and when you close it.
  Without a connection it is kept on the phone and saved later.
- Continue a draft, from Drafts or from its conversation.
- Archive, Trash and labels have the inbox's swipes and buttons: move to a
  label, delete, star and mark unread. A short swipe right still moves the
  conversation to the inbox.
- Open in Gmail, and save all attachments to Downloads, in a conversation's
  menu.
- A Draft tag on conversations with a draft you haven't sent.
- Groups, like on desktop: press and hold an account > Group to put it in one.
  Accounts in a group are listed under a heading that folds and share a colour.
  Press and hold a heading to rename the group or move it.
- Move accounts up and down from the same menu.
- Find a mailbox or label by typing in the drawer.
- An account that has lost access shows Sign in in the drawer and on the red
  line above the list. Adding the account again signs it in too.

#### Changed

- A conversation opens every unread message, not only the newest.
- Folded messages show when they have attachments, and when the sender may not
  be who they say.
- A draft no longer moves its conversation up the list or adds to its count.
- Remote images are off until you allow them for a sender, in the
  conversation's menu, and that choice sticks. Earlier "images off" choices
  are gone: every sender starts blocked.
- Tracking parameters (`utm_*`, `fbclid`, `gclid` and the like) are removed
  from links when you open them.
- Tracking pixels are dropped even when images are allowed, and the
  conversation notes how many trackers it blocked.

- Errors reading mail stay above the list, with Retry, until a read works.

#### Fixed

- A code block in a mail you write is one block: shaded while you write, in
  Preview and in the sent mail, not lines of plain text.
- Light text in HTML mail is readable when the dark background it was made for
  is missing.
- Mail with its own dark mode no longer gets a black background when the phone
  is in dark mode.

## 2026-12-21

### macOS

#### Added

- All starred, under All inboxes: every account's starred conversations in one
  list (`gs`).
- Archive and Trash under each account. `m` moves mail out of them, to the
  inbox or a label.
- Right-click > Inspect Element opens the web inspector, in release builds too,
  for finding out why something doesn't work.

#### Fixed

- Clicking a link in an HTML mail opens it in the browser and leaves the mail
  as it was, instead of folding it to a strip or doing nothing. Links that
  loft's page script misses are now caught by the window itself.
- Light text on a background that didn't load (a dark banner image, say) is
  readable again.
- Move to label (`m`) lists Inbox, so you can move mail back to the inbox.
- Moving mail from Sent or Drafts works instead of failing, moving from Starred
  keeps the star, and a search result can be moved to the inbox.
- Deleted mail no longer shows under Starred or its labels.

#### Changed

- An empty inbox now says "Nothing in flight" instead of "Inbox zero", over a
  gradient sky and a rooftop skyline with a loft on top.
- Account groups are coloured pink, teal, peach, lavender, then sapphire, so
  they never share a colour with the archive, delete, label and star icons.

### Android

#### Added

- The drawer opens every mailbox: All inboxes, All starred, and for each account
  Inbox, Drafts, Sent, Starred, Archive, Trash and its labels. Tap an account or
  Labels to fold it; loft remembers what is folded. Back returns to All inboxes.
- In Archive, Trash and labels, a swipe right moves the conversation to the
  inbox.
- Search with Gmail's syntax, in all accounts or only the one you have open.
  Chips insert the common operators. Results stay in the list until you delete
  them.

#### Fixed

- Swiping to star a conversation a second time unstars it.

#### Changed

- An empty inbox now says "Nothing in flight" instead of "Inbox zero", over a
  gradient sky and a rooftop skyline with a loft on top.

## 2026-12-20

### macOS

#### Added

- Install with Homebrew (`brew install --cask pean/loft/loft`). loft updates
  itself: it looks for a new build at launch, asks, and restarts.
- loft > Check for Updates… and loft > Beta Channel. Beta builds come from the
  beta branch, stable ones from main; both are the same app with the same
  accounts and settings, so switching channels loses nothing.
- Builds are signed with a certificate of your own, so the Keychain's
  **Always Allow** stays across updates.

### Android

#### Added

- Beta and stable updates through Obtainium: a test build from the beta branch is a
  pre-release, and a change merged into main a regular release, so the phone
  updates without a computer.
- Tap a conversation to read it: earlier messages are folded to a line and the
  newest is open. HTML mail is sanitised and shown on a light card that runs
  no scripts, shrunk to fit the phone. Opening mail marks it read.
- Images are on; a conversation's menu turns them off for a sender, and they
  stay off.
- Attachments open in the phone's other apps, and links in the browser.
- A warning on mail whose sender failed Gmail's checks.
- Inbox conversations are kept on the phone, so they open at once and offline.
- Triage by swiping a conversation: right archives, right and further opens
  the label sheet to move it, left deletes, left and further stars, or unstars when it already has a star (the swipe says Unstar).
  A swipe counts from a quarter of the row, a long one from half, where the
  colour and icon change with a tick (a faint hint until the swipe counts, then the colour fills in, the icon grows and the phone ticks), and a row keeps its colour as it slides away.
- The menu opens only from its button, not by swiping from the edge, so it can't get in the way of a swipe on a row.
- Every action shows Undo and goes to Gmail a few seconds later, in order. If
  the phone is offline it waits and is sent when loft next opens.
- Long-press a conversation to mark it; tap to mark more. The bar at the
  bottom archives, deletes, labels, stars or marks unread what is marked, and
  can mark all conversations from the same sender or all in view.
- A conversation's bottom bar has archive, delete, move, star and unread;
  archive, delete and unread return to the list.
- The label sheet lists the account's recently used labels, then a filter over
  all of them, and makes a new label.

#### Fixed

- Obtainium no longer says it can't compare versions: beta and stable builds are
  both numbered like 0.1.8, a beta with a -beta8 suffix (the first update
  from an older beta may need the app removed from Obtainium and added again).

## 2026-12-19

### Android

#### Added

- A bar at the bottom opens the mailboxes. Its search and compose buttons
  don't work yet.

#### Changed

- The inbox shows an unread dot instead of avatars, and the app is always
  dark, in the wallpaper's colours.
- Account chips are in pastel colours.

#### Fixed

- Add account always shows the account picker, so a second account can be
  added.
- Sign-in errors show on the first screen too.

## 2026-12-18

### Android

#### Added

- The unified inbox on the phone, read-only for now: every account's inbox in
  one list with sender, account chip, date, subject with message count,
  snippet and a star. Pull to refresh, and it refreshes by itself every minute
  while the app is open.
- Add account from the first screen or the drawer: Android's account picker,
  Google's one-time approval, then a short name for the chip. Long-press an
  account in the drawer to rename or remove it. The drawer also shows one
  account's inbox on its own.
- The list is cached on the phone, so it shows at once and offline.

## 2026-12-17

### macOS

#### Added

- `h` / `l` move between the three panes (mailboxes, list, conversation), and
  the active pane is shown with a blue line. In the mailboxes `j` / `k` move
  and `l` or `Enter` opens. ([#7])
- vim folds: `za` / `zo` / `zc` / `zR` / `zM` fold sections in the mailboxes
  and messages in a conversation.
- `*` marks every conversation in view from the selected one's sender; `*`
  again unmarks them.
- Starred in the sidebar for every account, next to Drafts and Sent.
- `.` repeats the last triage action (archive, delete, move, star, unread) on
  the selection or the marked conversations. Star and unread repeat the
  result, not the toggle; a move finds the label by name in the conversation's
  account. ([#2])
- `Space` and `Ctrl-f` / `Ctrl-b` page the open message down and up, from the
  list too. ([#3])

#### Changed

- A new app icon: a bird on a stack of mail. The 1024px source is
  `src-tauri/icons/app-icon.png`; `npx tauri icon` regenerates the rest.
- One key per action, vim's where there is one. `o` is replaced by `za`,
  `Shift-Space` is gone, and `h` in the list moves to the mailboxes instead of
  clearing marks and search (`Esc` still does that).

[#2]: https://github.com/pean/loft/issues/2
[#3]: https://github.com/pean/loft/issues/3
[#7]: https://github.com/pean/loft/issues/7
