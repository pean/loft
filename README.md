# loft

A small macOS mail client for getting to inbox zero and staying there.
Four Gmail accounts in one unified inbox, keyboard first, dark only.

> A personal tool. It does what I need and is shared in case it's useful to
> someone else. Expect rough edges. The old terminal client lives on the
> [`cli`](https://github.com/pean/loft/tree/cli) branch.

## How it works

- [Tauri 2](https://tauri.app): a React + TypeScript window over a small Rust
  core.
- Gmail API only, no IMAP. Polling asks Gmail's history what changed, a
  couple of quota units a minute per account.
- Mail loft has loaded is kept in `~/Library/Caches/io.github.pean.loft/`,
  one folder per account, readable only by you: thread metadata, and each
  message's body once you've opened it. Sent mail never changes, so nothing
  is fetched twice. Drafts aren't kept. In the background, loft fetches
  inbox conversations you haven't opened yet, one every 3 seconds at most,
  so opening them is instant. That never loads remote images. Removing an account from the config
  deletes its folder.
- All configuration is one file, `~/.config/loft/config.toml`. There is no
  settings screen. Edit the file and press `Cmd-r` to reload it.
- OAuth refresh tokens live in one macOS Keychain item (service `loft`,
  account `tokens`), read once per launch, never in
  the config.
- HTML mail is sanitised and shown in a frame that can't run scripts. With
  images off for a sender, the mail can't load anything from the internet.
  That choice is kept in `~/.local/state/loft/images.json`.
- The composer writes Markdown, with vim keys, and sends it as both plain
  text and HTML. `c` writes a new mail, `r` replies to everyone on From and
  Cc, `f` forwards. Closing it or moving away saves it to Gmail Drafts, with
  no dialogs. Each account has Drafts and Sent under its inbox, and a
  conversation with a draft has a Continue draft button. loft only reads files you pick in the attach dialog.

## Status

Config, sign-in, the unified inbox, triage with undo, labels, the
conversation view, the composer, and search. `/` searches with Gmail's own
syntax (`from:anna has:attachment`), in the account whose inbox is open or in
all of them. Esc goes back. `?` in the app lists
every key.

## Setup

### 1. Google OAuth client (once)

One client serves all your accounts.

1. In console.cloud.google.com, create a project and enable the **Gmail API**.
2. **Google Auth Platform → Get started**: audience **External**.
3. **Audience → Publish app**. In testing mode, tokens expire after 7 days.
4. **Clients → Create client → Desktop app**, then download the JSON.

```fish
mkdir -p ~/.config/loft
mv ~/Downloads/client_secret_*.json ~/.config/loft/client_secret.json
chmod 600 ~/.config/loft/client_secret.json
```

### 2. Config

`~/.config/loft/config.toml` (or the path in `LOFT_CONFIG`):

```toml
[google]
client_secret = "~/.config/loft/client_secret.json"

[[account]]
email = "me@example.com"
group = "Personal"   # sidebar group
name  = "Home"       # shown under the group

[[account]]
email = "me@work.example"
group = "Work"
name  = "Acme"

[sync]
poll_seconds = 60    # at least 15

[label_keys]         # M then the key moves to the label
r = "Receipts"
```

### 3. Run

[mise](https://mise.jdx.dev) installs node and rust and runs the tasks:

```fish
mise install
mise run dev
```

Each account shows **Sign in** in the sidebar. It opens Google's consent page
in your browser with that address filled in. loft checks that you signed in
as the address in the config, then keeps the token in the Keychain. Remove an
account from the config and reload, and its token is deleted.

`mise run build` makes `loft.app` under
`src-tauri/target/release/bundle/macos/`.

## Development

```fish
mise run test    # typecheck, vitest (UI with a mocked backend), cargo test
mise run lint    # cargo fmt --check, clippy
mise tasks       # everything else
```

CI runs all of it on Linux, since the code doesn't depend on macOS.
