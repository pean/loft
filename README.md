# loft

A terminal home for mail, built around [Rex](https://superlogical.com) blocks.
Several Google accounts in one unified inbox: folders on the left, the message
list in the middle, the rendered message (HTML, images) on the right.
Slack and calendar are planned.

> A personal tool. It does what I need and is shared in case it's useful to
> someone else. Expect rough edges.

```
┌──────────────┬──────────────────────┬─────────────────────────────────┐
│ loft folders │ aerc (message list)  │ loft reader (chawan)            │
│              │                      │                                 │
│▌Inbox     12 │ ▸ pers  Shop  Ränta… │ Ränta & nyheter      [Personal] │
│ Unread    12 │   work  Anna  Q1 pl… │ From: Shop <news@…>             │
│ Starred      │   pers  Mum   Sunda… │                                 │
│ Sent         │                      │ Hej Peter …   [inline image]    │
│              │                      │                                 │
│ Personal     │                      │ Attachments: faktura.pdf        │
│   Inbox   9  │                      │                                 │
│ Work         │                      │                                 │
│   Inbox   3  │                      │                                 │
└──────────────┴──────────────────────┴─────────────────────────────────┘
```

## How it works

| piece | role |
|---|---|
| [lieer](https://github.com/gauteh/lieer) (`gmi`) | one repository per Google account under `~/.mail`, synced through the Gmail API |
| [notmuch](https://notmuchmail.org) | one database over all of `~/.mail`, so the unified inbox is just `tag:inbox` |
| [aerc](https://aerc-mail.org) | the message list: one notmuch account, per-account folders as query-map entries |
| [chawan](https://chawan.net) | renders HTML mail in the terminal, with images via kitty graphics |
| `loft` | the glue: folder block, reader block, rendering, send routing, sync, Rex badges |

- **`loft mail view`** renders the selected message to HTML. Inline `cid:` images and attachments become local files. Remote images, CSS and tracking pixels are blocked unless you press `R`.
- **`loft mail reader`** owns a chawan process and swaps the message when a new one is handed over.
- **`loft mail folders`** lists folders with unread counts and switches aerc via its IPC (`aerc :cf …`). It also runs the sync loop, so the Rex tab is badged with OSC 7501: `done` for new mail, `error` when a sync fails (e.g. an expired token).
- **`loft mail send`** is aerc's `outgoing`. It routes by `From:` to the right account's `gmi send -t`, and refuses unknown senders.

No dependencies outside the Go standard library. That means a few things are simpler than they could be (charsets: UTF-8, Latin-1/9, Windows-1252; remote blocking is regex-based). See the roadmap.

## Install

```fish
go install github.com/pean/loft/cmd/loft@latest
brew install aerc notmuch chawan pandoc
uv tool install lieer --with notmuch2     # lieer needs notmuch's Python bindings
```

## Setup

```fish
mkdir -p ~/.config/loft
cp contrib/loft/accounts ~/.config/loft/accounts     # list your accounts
cp contrib/notmuch/config ~/.notmuch-config          # edit paths/addresses

# per Google account
mkdir -p ~/.mail/personal; cd ~/.mail/personal
gmi init you@gmail.com && gmi sync

loft mail map                                        # aerc query-map from the accounts file
# merge contrib/aerc/*.conf into ~/.config/aerc/
loft layout                                          # in a fresh Rex tab
```

Workspace (company) accounts often block lieer's shared OAuth client. Create
your own "Desktop app" OAuth client in Google Cloud (Gmail API enabled) and run
`gmi auth -c client_secret.json`.

Splits start at 25/25/50. Drag them to taste: Rex snapshots keep the layout.

## Keys

Message list (aerc, see `contrib/aerc/binds.conf`):

| key | action |
|---|---|
| `j` / `k` | next / previous, preview in reader |
| `Enter` | preview and mark read |
| `R` / `B` | reload with remote images / open in real browser |
| `a` `d` `s` `u` | archive, trash, star, toggle unread |
| `Ctrl-d` / `Ctrl-u` | scroll the reader without moving focus |
| `M` (review) | add an HTML part from your Markdown |

Folder block: `j`/`k`, `Enter`/`l` open, `s` sync now, `r` reload the map, `q` quit.

## Not verified yet

Written without access to Rex or aerc. Check these on first run:

1. `rex split --json` output: `internal/rex` looks for `block_id`, `block.id`, or `id`.
2. `rex send` and `rex send-key` syntax, including key names like `ctrl+d`.
3. `aerc :cf <folder>` from another block switches the running aerc.
4. `column-acct` uses aerc's `switch`/`case` template functions on `.Filename`.
5. Two lieer repositories in one notmuch database: tag a message from account B, then run `gmi push --dry-run` in A. It should list nothing.
6. Bcc with `gmi send -t`: lieer needs the `Bcc:` header kept. Test before relying on it.

## Roadmap

- [ ] Own Gmail sync (Gmail API `history.list` → maildir + notmuch), replacing lieer
- [ ] Google OAuth in loft, shared by mail and calendar
- [ ] Calendar block (agenda, invites) with a local cache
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
