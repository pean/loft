# loft

A terminal home for mail, built around [Rex](https://superlogical.com) blocks.
Several Google accounts in one unified inbox: folders on the left,
conversations in the middle, the rendered conversation (HTML, images) on the
right. Slack and calendar are planned.

> A personal tool. It does what I need and is shared in case it's useful to
> someone else. Expect rough edges.

```
┌──────────────┬──────────────────────────────┬──────────────────────────────┐
│ mail  21:50  │ Inbox                      4 │ Q1 planning: draft…   [Work] │
│              │●  Anna Svensson, Bo  Work 10m│ From: Bo Ek <bo@corp.se>     │
│▌Inbox      2 │   Q1 planning: draft…    (2) │                              │
│ Unread     2 │                              │ Sounds good, one note on …   │
│ Starred      │   GitHub      Personal 2h ago│                              │
│ Snoozed      │   [pean/loft] CI passed    📎 │ ──────────────────────────── │
│ Sent         │                              │ From: Anna Svensson          │
│              │ ★ Mum       Personal Mon 22:42│ Hi all, here's the draft …  │
│ Personal     │   Sunday dinner?             │                              │
│   Inbox    1 │                              │                              │
│ Work         │                              │                              │
│   Inbox    1 │ ? keys                       │                              │
└──────────────┴──────────────────────────────┴──────────────────────────────┘
  loft mail folders     loft mail list                 loft mail reader
```

## How it works

| piece | role |
|---|---|
| [lieer](https://github.com/gauteh/lieer) (`gmi`) | one repository per Google account under `~/.mail`, synced through the Gmail API |
| [notmuch](https://notmuchmail.org) | one database over all of `~/.mail`, so the unified inbox is just `tag:inbox` |
| [chawan](https://chawan.net) | renders HTML mail in the reader, with images via kitty graphics |
| `loft` | the three blocks, triage, compose, send routing, sync, snooze, Rex badges |

- **List** (`loft mail list`): conversations, two lines each: sender, account and date ("10m ago" today, then "Yesterday 18:40", "Mon 09:12", "Dec 2 14:05"), then subject with message count. ● unread, ★ starred, 📎 attachment. Refreshes by itself after syncs.
- **Reader** (`loft mail reader`): the whole conversation (newest 10 messages), rendered by chawan. Inline images work; remote images, CSS and tracking pixels are blocked until you press `i`.
- **Folders** (`loft mail folders`): unified and per-account folders with unread counts. Runs the sync loop and badges the Rex tab with OSC 7501: `done` for new mail, `error` when a sync fails (e.g. an expired token).
- **Writing**: `c`, `r`, `R` open a draft in `$EDITOR` (Neovim) with editable headers. The body is Markdown; pandoc adds an HTML version. `Attach: ~/file.pdf` lines add attachments. Replies are sent from the account the message was sent to; new mail from the current folder's account.
- **Snooze** is loft's own (the Gmail API doesn't expose Gmail's): the conversation leaves the inbox with the tag `snoozed` (synced to Gmail as a label, so you see it on your phone) and comes back, unread, when due. `loft mail snoozed` lists what's waiting.

No dependencies outside the Go standard library. A few things are therefore
simpler than they could be (charsets: UTF-8, Latin-1/9, Windows-1252; remote
blocking is regex-based). See the roadmap.

## Install

```fish
go install github.com/pean/loft/cmd/loft@latest
brew install notmuch chawan pandoc fzf
# lieer needs notmuch's Python bindings, built against Homebrew's notmuch
CFLAGS="-I$(brew --prefix)/include" LDFLAGS="-L$(brew --prefix)/lib" \
    uv tool install lieer --with notmuch2
```

## Setup

### 1. Google OAuth client (once)

lieer's shared OAuth client is gone (`Error 401: deleted_client`), so bring
your own. One client serves all your accounts.

1. In console.cloud.google.com, create a project and enable the **Gmail API**.
   Prefer a personal Gmail account as owner: it outlives any Workspace plan.
2. **Google Auth Platform → Get started**: app name, support email, audience
   **External**. "Internal" covers only accounts in one Workspace domain.
3. **Audience → Publish app**. In testing mode, tokens expire after 7 days.
4. **Clients → Create client → Desktop app**, then download the JSON.

```fish
mkdir -p ~/.mail
mv ~/Downloads/client_secret_*.json ~/.mail/client_secret.json
chmod 600 ~/.mail/client_secret.json
```

### 2. notmuch (once)

```fish
cp contrib/notmuch/config ~/.notmuch-config
```

Replace the placeholders: `path` (the absolute path of `~/.mail`), `name`,
`primary_email` and `other_email` (your other addresses, separated by `;`).
Then create the database. It is empty now, but lieer stops without it:

```fish
notmuch new
```

### 3. Each Google account

Run `gmi` in the account's folder: it reads its config from there.

```fish
mkdir -p ~/.mail/personal; cd ~/.mail/personal
gmi init -c ~/.mail/client_secret.json you@gmail.com
chmod 600 .credentials.gmailieer.json
gmi sync
```

Sign in as that account in the browser. At "Google hasn't verified this app",
choose **Advanced → Go to (app name)**. A Workspace admin may have to trust the
client ID first (admin.google.com → Security → API controls).

The first sync downloads the whole mailbox, attachments included. It needs
about as much disk as the account's Gmail storage (one.google.com/storage).
To keep only recent mail, run `gmi pull --limit 20000` before the first
`gmi sync`: Gmail sends the newest first, and older mail stays in Gmail only.
`gmi pull -r` resumes an interrupted first sync.

### 4. loft

```fish
mkdir -p ~/.config/loft
cp contrib/loft/accounts ~/.config/loft/accounts
```

Replace the example lines: one line per account with its address, its lieer
folder and a label. Then write the folder list:

```fish
loft mail map
```

Run `loft mail map` again each time you add an account.

### 5. Start

In a fresh Rex tab:

```fish
loft layout
```

The tab becomes three blocks: folders, list and reader. The folder block also
syncs every account every 2 minutes (`LOFT_SYNC_INTERVAL`, in seconds). Press
`?` for the keys. Splits start at 25/25/50. Drag them to taste: Rex snapshots
keep the layout.

## Keys

Press `?` in the list or the folder block for the cheat sheet (shown in the
reader), or run `loft keys`. The cheat sheet is generated from
`internal/keys/keys.go`; a test fails if the list handles a key that isn't
in it.

| key | action |
|---|---|
| `j` `k` · `gg` `G` · `Ctrl-d` `Ctrl-u` · `Ctrl-f` `Ctrl-b` | move (moving previews) |
| `Enter` / `l` | open: preview and mark read |
| `Ctrl-e` / `Ctrl-y` | scroll the reader without leaving the list |
| `i` / `B` | load remote images / open in your real browser |
| `a` | archive |
| `d` | delete (Gmail trash) |
| `m` | move to label (fzf; type a new name to create one) |
| `zt` `ze` `zw` `zn` `zl` | snooze: tomorrow 08:00, evening 18:00, weekend, next week, 3 hours |
| `zz` | snooze until… `mon`, `2d`, `18:00`, `24/12`, `2027-01-07 13:00` |
| `U` | undo the last triage (cursor goes back to it) |
| `s` / `u` | star / toggle unread |
| `v` / `Space` | mark; triage acts on all marked |
| `/` · `Esc` | search in the folder (notmuch query) · clear |
| `c` · `r` · `R` | new mail · reply · reply all |
| `?` · `q` | cheat sheet · quit |

Triage (`a` `d` `m` `z…`) acts on the whole conversation, then opens the
next one.

After editing a draft: `y` send, `e` edit again, `h` toggle HTML, `q` quit
and keep the draft (in `~/.local/state/loft/drafts`).

Folder block: `j`/`k`, `g`/`G`, `Enter`/`l` show, `s` sync now, `r` reload, `?`, `q`.

## Not verified yet

Written without access to Rex or a real Gmail account. Check these on first run:

1. `rex send-key` key names like `ctrl+d` (reader scrolling).
2. Two lieer repositories in one notmuch database: tag a message from account B, then run `gmi push --dry-run` in A. It should list nothing.
3. Bcc with `gmi send -t`: lieer needs the `Bcc:` header kept (loft keeps it). Test before relying on it.
4. New labels (`snoozed`, or a new name typed in the move picker): check that `gmi push` creates them in Gmail. If not, create the label once in Gmail.

## Roadmap

- [ ] Own Gmail sync (Gmail API `history.list` → maildir + notmuch), replacing lieer
- [ ] Google OAuth in loft, shared by mail and calendar
- [ ] Calendar block (agenda, invites) with a local cache
- [ ] Forward, drafts list, address completion
- [ ] Rex control API instead of shelling out to the `rex` CLI
- [ ] Slack
- [ ] Proper HTML parsing (`golang.org/x/net/html`) and charsets (`golang.org/x/text`)
- [ ] Homebrew tap

## Development

```fish
make test     # unit tests
make vet      # go vet + gofmt check
make build    # bin/loft
```

## License

MIT
