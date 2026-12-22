<div align="center">
  <img src="src-tauri/icons/app-icon.png" alt="" width="160">
  <h1>loft</h1>
  <p>
    A small Gmail client for keeping nothing in flight.<br>
    All your accounts in one unified inbox, dark only.
  </p>
</div>

> A personal tool, built for my own mail. The source is public so you can read
> it, not as an invitation to use loft. I don't publish builds for anyone else:
> the Mac and Android builds on GitHub are mine, and nobody else can sign in
> with them. Expect rough edges, and no support.
>
> To run it anyway, build it yourself with your own Google project and client.
> See [Setup](#setup).

## Showcase

### macOS

![The unified inbox with a conversation open](docs/inbox.png)

| | |
| --- | --- |
| ![HTML mail on its light card](docs/html-mail.png) | ![Replying in the Markdown composer](docs/composer.png) |
| HTML mail, sanitised, on a light card | Replying in Markdown, with vim keys |
| ![The composer's preview](docs/preview.png) | ![The ? cheat sheet](docs/shortcuts.png) |
| `Cmd-p` previews what will be sent | `?` lists every key |

The screenshots use made-up mail: `mise run screenshots` retakes them.

### Android

| | | | |
| --- | --- | --- | --- |
| ![The design of the unified inbox](docs/android-inbox.png) | ![The design of an open conversation](docs/android-conversation.png) | ![The design of the four swipe actions](docs/android-swipes.png) | ![The mailboxes drawer](docs/android-mailboxes.png) |
| The unified inbox | Reading a conversation | Swipe to archive, move, delete or star | Mailboxes and labels |

The drawer is the app itself; the other pictures are the design. All of them
show made-up mail.

## What it does

Both apps have the same goal: every message landed somewhere, with as little
effort as possible, and nothing left in flight.

- **One inbox.** Mail from all your Gmail accounts in one list, each
  conversation marked with its account.
- **Quick triage.** One key or one gesture per action, and undo instead of
  confirmation dialogs.
- **Gmail underneath.** Labels, stars, drafts and search are Gmail's own, so
  everything matches what you see there.
- **Little to set up.** Add your accounts and go; there is no settings screen.

The macOS app does all of this today, and the Android app nearly all of it.

| App | What it is | |
| --- | --- | --- |
| **macOS** | The full client, keyboard first | [macOS app](#macos-app) |
| **Android** | Triage, mailboxes, search and writing on the phone | [Android app](#android-app) |

Both need the [shared setup](#setup) first. loft talks only to Google.

The full list of features, one column per app, is in
[docs/features.md](docs/features.md). What changed and when is in the
[changelog](CHANGELOG.md).

## Privacy

Privacy is an ambition for loft, on both apps: it shouldn't expose you to
senders, advertisers or anyone else. No telemetry, no phone home, nothing
about you collected. It isn't all there yet.

- **Today:** neither app has analytics or telemetry. The only network traffic
  is to Gmail's API. HTML mail can't run scripts, and remote fonts and
  styles are blocked.
- **Remote images are off.** Nothing is fetched from the internet for a mail
  until you allow images for its sender, and that choice sticks per sender.
- **Trackers are kept out.** Tracking parameters (`utm_*`, `fbclid`, `gclid`
  and the like) are removed from links when you open them. Even when images
  are allowed, tracking pixels (tiny or hidden images, and images from known
  open-tracking hosts) are dropped. The reader says how many it blocked.

## macOS app

### What the macOS app does

- The unified inbox and All starred, and for each account its own inbox,
  Starred, Drafts, Sent, Archive, Trash and labels.
- Triage from the keyboard: archive, delete, star, read/unread, move to a
  label, bulk marks, and undo for all of it. No confirmation dialogs.
- Gmail-style conversations. HTML mail is sanitised and shown in a frame
  that can't run scripts. `i` allows remote images for a sender, and it stays allowed.
- A Markdown composer with vim keys: new mail, reply to everyone, forward,
  attachments, drafts saved to Gmail.
- Search with Gmail's own syntax (`from:anna has:attachment`).

`?` in the app lists every key. Most actions also have a button.

### 1. Add a Google client

In your Google project, choose **Clients → Create client → Desktop app** and
download the JSON. Then:

```fish
mkdir -p ~/.config/loft
mv ~/Downloads/client_secret_*.json ~/.config/loft/client_secret.json
chmod 600 ~/.config/loft/client_secret.json
```

### 2. Write the config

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

### 3. Run it

```fish
mise run dev
```

Each account shows **Sign in** in the sidebar. It opens Google's consent page
in your browser with that address filled in. loft checks that you signed in
as the address in the config, then keeps the token in the Keychain.

`mise run build` makes `loft.app` under
`src-tauri/target/release/bundle/macos/`. The app isn't signed, so macOS
asks once per new build before it lets loft read its Keychain item. Choose
**Always Allow**.

### Install with Homebrew (my builds)

```fish
brew tap pean/loft https://github.com/pean/loft
brew install --cask pean/loft/loft
```

GitHub builds `loft.app` for Apple Silicon and Intel and attaches it to a
release. It still reads `client_secret.json` from your own Google project, so
it only works once you've done the [setup](#setup). It isn't signed with an Apple Developer ID, so the cask clears
macOS's quarantine flag for you; a copy downloaded by hand needs
`xattr -dr com.apple.quarantine /Applications/loft.app`.

loft updates itself: it looks for a new build at launch and asks before it
installs. **loft > Check for Updates…** looks right away.

There are two channels, and they are the same app with the same accounts and
settings, so switching loses nothing. **loft > Beta Channel** switches to the
beta builds and offers the newest right away; untick it to go back to stable.
(`brew upgrade` leaves loft alone: it updates itself.)

- **Stable:** a push to `main` publishes a release (`macos-v0.1.N`) and the
  cask follows it.
- **Beta:** a push to the `beta` branch publishes a pre-release
  (`macos-beta.N`). To test a change, merge its branch into `beta` by hand.
  Whatever lands on `main` is merged into `beta` for you (the `sync-beta`
  workflow, which fails if the merge conflicts).
  The five newest betas are kept.

Obtainium for the phone lists the macOS releases too: in its settings for
loft, set *Filter Release Titles* to `Android`.

Setting this up once: `mise run release:key` makes the key that signs
updates and prints the `gh secret set` and `gh variable set` commands that
give it to GitHub. Keep `~/.config/loft/updater.key`: installed copies only
accept updates signed with it.

`mise run release:cert` makes a free certificate of your own that signs
`loft.app`, and prints the commands that give it to GitHub. Every build then
has the same signer. Keep `signing.p12` and `signing.pass` in
`~/.config/loft`.

macOS still asks once after each update before it lets loft read its tokens
from the Keychain. Choose **Always Allow**, or it asks at every launch. Only
an Apple Developer ID makes that choice last across updates.

### How it works

- [Tauri 2](https://tauri.app): a React + TypeScript window over a small
  Rust core.
- Gmail API only, no IMAP. Polling asks Gmail's history what changed, a
  couple of quota units a minute per account. `R` refreshes now.
- All configuration is one file, `~/.config/loft/config.toml`. There is no
  settings screen. Edit the file and press `Cmd-r` to reload it.
- Sent mail carries your name from Gmail's **Send mail as** setting.

### Your data on the Mac

Everything loft keeps on your Mac:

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

## Android app

A native phone app in `android/`. It needs Android 17 (API 37). It doesn't use
the Mac app's config: you add accounts in the app.

### What the Android app does

Today:

- The unified inbox, or one account's, with unread and starred conversations
  marked. It's kept on the phone, so it shows at once and offline.
- Conversations, with HTML mail, inline images and attachments. The menu opens
  one in Gmail, saves all its attachments, and allows images for a sender.
- Swipes to archive, move, delete or star, with undo, and bulk triage with a
  long press.
- All starred, and each account's Drafts, Sent, Starred, Archive, Trash and
  labels, in a drawer that remembers what you fold.
- Search with Gmail's syntax, in all accounts or one.
- A Markdown composer with a preview: new mail, reply to everyone, forward and
  attachments. It saves to Gmail's Drafts while you write and when you close
  it, and you can continue a draft from Drafts or its conversation. Without a
  connection the draft waits on the phone.
- Refreshes every minute while it's open, and when you pull down.
- Adds accounts with Google's account picker. Rename or remove them in the
  drawer.

### 1. Install it

Turn on **USB debugging** in the phone's Developer options and plug it in, or
use **Wireless debugging** with `adb pair` and `adb connect`. Then:

```fish
mise run android:build   # downloads the Android SDK the first time
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

`adb` is in the SDK's `platform-tools` folder. The SDK is in
`~/.local/share/loft/android-sdk`, or `ANDROID_HOME` if set.

### 2. Add a Google client

Google ties sign-in to the key the app is signed with. In your Google
project, choose **Clients → Create client → Android**, with package name
`io.github.pean.loft` and the key's SHA-1. You do this once per key, not per
build; each computer has its own debug key. This prints its SHA-1:

```fish
mise exec -- keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android
```

If you pick an account and loft says "No account added", Google doesn't know
the key. Check the SHA-1, and give a new client a few minutes to start working.

### 3. Add your accounts

Open loft, tap **Add account**, pick one and give it a short name. Add more
from the mailboxes menu; long-press one there to rename it, put it in a group,
move it or remove it. Type in the menu to find a label.

### Update it

Build and install again. Your accounts stay:

```fish
mise run android:build
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

A debug build can't update a release build, or the other way round, and `adb`
fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. Uninstall the old one first
with `adb uninstall io.github.pean.loft`, which also removes the accounts you
added in it.

### Release builds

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

### Beta and stable on the phone, without a computer

This is how I get my own builds. They are signed with my key, which only my
Google client knows, so they won't sign you in. Build your own to use loft.

GitHub builds the signed APK and attaches it to a release; [Obtainium](https://obtainium.imranr.dev/)
on the phone installs and updates it. Add `https://github.com/pean/loft` in Obtainium.

- **Beta:** a push to the `beta` branch publishes a pre-release
  (`android-v0.1.N-betaN`). To test a pull request, merge its branch into `beta` by
  hand (`git checkout beta && git merge <branch> && git push`). Turn on
  *Include prereleases* for the app in Obtainium to follow it. The five newest
  betas are kept.
- **Stable:** pull requests keep `main` as their base. Once one has been tested
  as a beta, merge it into `main`, which publishes a regular release
  (`android-v0.1.N`). With *Include prereleases* off, Obtainium only sees these.

Both are the same app signed with the same key, so one installs over the
other. Set the repository secrets once with the commands `mise run android:keystore` prints.

### Your data on the phone

loft keeps the inbox, its conversations and your account names in its own
storage on the phone. Attachments you open are kept in its cache. Google Play services handles sign-in, so loft doesn't store tokens.
Removing an account deletes its mail from the phone and gives up loft's access to it.

## Setup

loft has no Google client of its own. To run it you create your own Google
project and clients in it, and only the accounts you add there can sign in.
My builds on GitHub use my project, so they are of no use to anyone else.
You do this once:

1. In console.cloud.google.com, create a project and enable the **Gmail API**.
2. **Google Auth Platform → Get started**: audience **External**.
3. **Audience → Publish app**. In testing mode, tokens expire after 7 days.

Each app then needs its own client in that project: the Mac app a Desktop
client and its `client_secret.json`, the Android app an Android client tied to
the key you sign the APK with. Its section says how.

loft asks for one scope, `gmail.modify`: read, label, draft and send, but
never delete for good. Google counts it as restricted, so your own,
unverified client shows "Google hasn't verified this app" at sign-in. That's
expected for a personal client: choose **Advanced → Go to loft**.

Install [mise](https://mise.jdx.dev), then let it fetch the tools both apps
are built with:

```fish
mise install
```

## Development

```fish
# macOS
mise run test           # typecheck, vitest (UI with a mocked backend), cargo test
mise run lint           # cargo fmt --check, clippy

# Android
mise run android:test   # unit tests
mise run android:lint   # Android lint

mise tasks              # everything else
```

CI runs all of it on Linux, since the code doesn't depend on macOS.

## License

[MIT](LICENSE)
