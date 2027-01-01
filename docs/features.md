# Features

What loft can do on each client, kept in the same commit as the change. It is
the start of the manual, and it is how the parity rule in `AGENTS.md` is
checked: an empty cell is a gap, and a gap is either built or turned into an
agreed exception.

Cells: **yes**, **gap** (not built yet), **exception** (agreed not to build,
reason in the notes), **n/a**.

On macOS an action is a key; on Android it is a gesture. The keys are in the
`?` cheat sheet (`src/components/CheatSheet.tsx`).

## Accounts

| Feature | macOS | Android | Notes |
| --- | --- | --- | --- |
| Several Gmail accounts, one unified inbox | yes | yes | |
| Add an account | yes (config file) | yes (Google's picker) | |
| Rename an account | yes (config file) | yes (long press) | |
| Remove an account | yes (config file) | yes (long press) | |
| Sign in again when access is lost | yes | yes | |
| Groups, with a shared colour | yes (config file) | yes (long press) | |
| Account order | yes (config file) | yes (long press) | |
| Colour per account on conversations | yes | yes | |

## Mailboxes

| Feature | macOS | Android | Notes |
| --- | --- | --- | --- |
| All inboxes, All starred | yes | yes | |
| A group's own Inbox and Starred (groups of two or more accounts) | yes (`gI`, `gS`) | yes | |
| Snoozed: all accounts, a group's, and each account's own | yes (`gz`, `gZ`) | yes | Soonest first, each row says when it comes back. Read from Gmail, like Archive |
| Inbox, Drafts, Sent, Starred, Archive, Trash per account | yes | yes | |
| Your own labels | yes | yes | |
| Go to a label by typing | yes (`gl`) | yes (drawer filter) | |
| Fold sections | yes (click, or Enter on the section) | yes | |
| Unread counts | yes | yes | |

## Reading

| Feature | macOS | Android | Notes |
| --- | --- | --- | --- |
| Conversations with folded messages | yes | yes | |
| HTML mail, remote images off until allowed per sender | yes | yes | |
| Tracking parameters removed from links | yes | yes | |
| Tracking pixels dropped, note of what was blocked | yes | yes | |
| Failed-authentication warning | yes | yes | |
| Open or save attachments | yes | yes | |
| Open in Gmail | yes | yes | |
| Unread messages open, the rest fold | yes | yes | |

## Triage

| Feature | macOS | Android | Notes |
| --- | --- | --- | --- |
| Archive, delete, star, mark unread | yes | yes | |
| Move to a label | yes | yes | |
| Snooze: later today (+3 h), tomorrow, this weekend, next week (08:00), or a date | yes (`z`) | yes (button, or the longest swipe right) | The same labels in Gmail (`loft/snoozed/<time>`) on both, so a snooze made on one comes back on either. The choices are the same every day; on a Saturday this weekend is the Sunday, and on a Sunday it is next weekend. In Snoozed, snooze again changes the time, and Move to inbox brings it back now |
| Move to a label with one key | yes (`M` + key, from the config) | exception | The move sheet lists recent labels first; a fixed list would need settings |
| Repeat the last action (archive, delete, move, snooze, star, unread) | yes (`.`) | exception | Swipes are already one gesture |
| Undo | yes | yes | |
| Mark several, mark all from a sender | yes | yes | |
| Flyover: go through the inbox one conversation at a time | exception | yes (button by search) | macOS already moves to the next conversation after every action. Android archives, deletes, moves and snoozes go on to the next one only inside a Flyover, with Skip, and a count at the end |
| Move mail out of Archive and Trash | yes | yes | |

## Writing

| Feature | macOS | Android | Notes |
| --- | --- | --- | --- |
| New mail, reply to everyone, forward | yes | yes | |
| Markdown with preview | yes | yes | Fenced code blocks are shaded in the editor, Preview and the sent mail |
| Attachments | yes | yes | |
| Drafts saved while writing, continued later | yes | yes | |
| Open a mailto link, share into loft | n/a | yes | |

## Search and refresh

| Feature | macOS | Android | Notes |
| --- | --- | --- | --- |
| Gmail search, in one account or all | yes | yes | |
| Refresh on open and on request | yes (`R`) | yes (pull) | |
| Check for mail every minute while open | yes | yes | No setting on Android: exception for how often |
| Errors stay on screen with Retry | yes | yes | |
| Reload the config | yes | n/a | There is no config file on Android |
| Notification for new inbox mail | yes | yes | The check is every minute on macOS, which keeps running with its window closed (Cmd-q quits), and about every 15 minutes on Android, even when closed |
| The account's name in the notification | yes | yes | Only with more than one account |
| Snoozed mail comes back to the inbox, unread, when its time has come, and a notification says so | yes | yes | Whichever loft checks first does it: every minute on macOS (also with the window closed), about every 15 minutes on Android when closed, and every minute while open. It can be late by that much |
| Archive and Delete in the notification | yes | yes | On macOS in the notification's Options menu, which needs Alerts style; on Android, buttons |
