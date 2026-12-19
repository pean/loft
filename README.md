<div align="center">
  <img src="src-tauri/icons/app-icon.png" alt="" width="160">
  <h1>loft</h1>
  <p>
    A small macOS mail client for getting to inbox zero and staying there.<br>
    Four Gmail accounts in one unified inbox, keyboard first, dark only.
  </p>
</div>

> A personal tool. It does what I need and is shared in case it's useful to
> someone else. Expect rough edges.

![The unified inbox with a conversation open](docs/inbox.png)

## What it does

- One unified inbox across your accounts; everything else is per account:
  its inbox, Drafts, Sent and labels.
- Triage from the keyboard: archive, delete, star, read/unread, move to a
  label, bulk marks, and undo for all of it. No confirmation dialogs.
- Gmail-style conversations. HTML mail is sanitised and shown in a frame
  that can't run scripts. `i` turns images off for a sender, and it stays off.
- A Markdown composer with vim keys: new mail, reply to everyone, forward,
  attachments, drafts saved to Gmail.
- Search with Gmail's own syntax (`from:anna has:attachment`).

`?` in the app lists every key. Most actions also have a button.

| | |
| --- | --- |
| ![HTML mail on its light card](docs/html-mail.png) | ![Replying in the Markdown composer](docs/composer.png) |
| HTML mail, sanitised, on a light card | Replying in Markdown, with vim keys |
| ![The composer's preview](docs/preview.png) | ![The ? cheat sheet](docs/shortcuts.png) |
| `Cmd-p` previews what will be sent | `?` lists every key |

The screenshots use made-up mail: `mise run screenshots` retakes them.

## How it works

- [Tauri 2](https://tauri.app): a React + TypeScript window over a small
  Rust core.
- Gmail API only, no IMAP. Polling asks Gmail's history what changed, a
  couple of quota units a minute per account. `R` refreshes now.
- All configuration is one file, `~/.config/loft/config.toml`. There is no
  settings screen. Edit the file and press `Cmd-r` to reload it.
- Sent mail carries your name from Gmail's **Send mail as** setting.

## Your data

loft talks only to Google. Everything it keeps on your Mac:

| What | Where |
| --- | --- |
| OAuth refresh tokens | one Keychain item: service `loft`, account `tokens` |
| Config and OAuth client | `~/.config/loft/` |
| Mail loft has loaded | `~/Library/Caches/io.github.pean.loft/`, a folder per account, readable only by you |
| Image choices, folded sidebar sections | `~/.local/state/loft/` |

The cache holds thread metadata and the bodies of messages you've opened or
loft fetched ahead in the background (never their remote images). Mail
doesn't change, so nothing is fetched twice. Drafts aren't cached. Removing
an account from the config deletes its token and its cache folder. To remove
loft entirely, delete those paths and the Keychain item.

The composer only reads files you pick in the attach dialog.

## Setup

### 1. Google OAuth client (once)

One client serves all your accounts.

1. In console.cloud.google.com, create a project and enable the **Gmail API**.
2. **Google Auth Platform → Get started**: audience **External**.
3. **Audience → Publish app**. In testing mode, tokens expire after 7 days.
4. **Clients → Create client → Desktop app**, then download the JSON.

loft asks for one scope, `gmail.modify`: read, label, draft and send, but
never delete for good. Google counts it as restricted, so your own,
unverified client shows "Google hasn't verified this app" at sign-in. That's
expected for a personal client: choose **Advanced → Go to loft**.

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
as the address in the config, then keeps the token in the Keychain.

`mise run build` makes `loft.app` under
`src-tauri/target/release/bundle/macos/`. The app isn't signed, so macOS
asks once per new build before it lets loft read its Keychain item. Choose
**Always Allow**.

### 4. Android (optional)

`android/` is a native phone app, read-only for now. It needs Android 17
(API 37) and doesn't use the desktop config: you add accounts in the app.

Turn on **USB debugging** in the phone's Developer options and plug it in, or
use **Wireless debugging** with `adb pair` and `adb connect`. Then:

```fish
mise install
mise run android:build   # downloads the Android SDK the first time
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

`adb` is in the SDK's `platform-tools` folder. The SDK is in
`~/.local/share/loft/android-sdk`, or `ANDROID_HOME` if set.

To update, run the last two commands again. Your accounts stay.

Google ties sign-in to the key the app is signed with. In the Google project
from step 1, choose **Clients → Create client → Android**, with package name
`io.github.pean.loft` and the key's SHA-1. You do this once per key, not per
build; each computer has its own debug key. This prints its SHA-1:

```fish
mise exec -- keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android
```

If you pick an account and loft says "No account added", Google doesn't know
the key. Check the SHA-1, and give a new client a few minutes to start working.

Release builds use their own key and need their own Android client.
`mise run android:keystore` makes the key and prints its SHA-1. To build and
install one:

```fish
cd android
set -x LOFT_KEYSTORE ~/.config/loft/loft-release.jks
set -x LOFT_KEYSTORE_PASSWORD (cat ~/.config/loft/loft-release.jks.password)
mise exec -- ./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

A debug build can't update a release build, or the other way round, and `adb`
fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. Uninstall the old one first
with `adb uninstall io.github.pean.loft`, which also removes the accounts you
added in it.

## Development

```fish
mise run test    # typecheck, vitest (UI with a mocked backend), cargo test
mise run lint    # cargo fmt --check, clippy
mise run android:test
mise run android:lint
mise tasks       # everything else
```

CI runs all of it on Linux, since the code doesn't depend on macOS.

## License

[MIT](LICENSE)
