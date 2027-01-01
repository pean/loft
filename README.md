<div align="center">
  <img src="src-tauri/icons/app-icon.png" alt="" width="160">
  <h1>loft</h1>
  <p>
    A small Gmail client for keeping nothing in flight.<br>
    All your accounts in one unified inbox, dark only.
  </p>
</div>

> A personal tool, built for my own mail. The source is public so you can read
> it, not as an invitation to use loft. There are no downloads, expect rough
> edges, and no support.
>
> To run it anyway, build it yourself with your own Google project and client.
> See [Using loft](#using-loft).

## Showcase

### macOS

![The unified inbox with a conversation open](docs/inbox.png)

| | |
| --- | --- |
| ![HTML mail on its light card](docs/html-mail.png) | ![Replying in the Markdown composer](docs/composer.png) |
| HTML mail, sanitised, on a light card | Replying in Markdown, with vim keys |
| ![The composer's preview](docs/preview.png) | ![The ? cheat sheet](docs/shortcuts.png) |
| `Cmd-p` previews what will be sent | `?` lists every key |
| ![The empty inbox: loft's bird over a skyline](docs/empty-inbox.png) | |
| An empty inbox: nothing in flight | |

The screenshots use made-up mail: `mise run screenshots` retakes them.

### Android

| | | | | |
| --- | --- | --- | --- | --- |
| ![The unified inbox](docs/android-inbox.png) | ![An open conversation](docs/android-conversation.png) | ![Swiping a conversation to snooze it](docs/android-swipes.png) | ![The mailboxes drawer](docs/android-mailboxes.png) | ![The empty inbox: loft's bird over a skyline](docs/android-empty-inbox.png) |
| The unified inbox | Reading a conversation | Swipe to archive, move, snooze, delete or star | Mailboxes and labels | An empty inbox |

These are the app itself, taken from its tests with made-up mail. The empty
inbox is a screenshot from a phone.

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

loft talks only to Google.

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

- The unified inbox, All starred and All snoozed, the same for each group of accounts,
  and for each account its own inbox, Starred, Snoozed, Drafts, Sent, Archive, Trash and labels.
- Triage from the keyboard: archive, delete, star, snooze, read/unread, move to a
  label, bulk marks, and undo for all of it. No confirmation dialogs.
- Gmail-style conversations. HTML mail is sanitised and shown in a frame
  that can't run scripts. `i` allows remote images for a sender, and it stays allowed.
- A Markdown composer with vim keys: new mail, reply to everyone, forward,
  attachments, drafts saved to Gmail.
- Search with Gmail's own syntax (`from:anna has:attachment`).

`?` in the app lists every key. Most actions also have a button.

### How it works

- [Tauri 2](https://tauri.app): a React + TypeScript window over a small
  Rust core.
- Gmail API only, no IMAP. Polling asks Gmail's history what changed, a
  couple of quota units a minute per account. `R` refreshes now. Closing the
  window leaves loft running, so it can notify you of new inbox mail; `Cmd-q`
  quits.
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
- Swipes to archive, move, delete, star or snooze, with undo, and bulk triage with a
  long press.
- All starred and All snoozed, the same for each group of accounts, and each account's Drafts, Sent, Starred, Snoozed, Archive, Trash and
  labels, in a drawer that remembers what you fold.
- Search with Gmail's syntax, in all accounts or one.
- A Markdown composer with a preview: new mail, reply to everyone, forward and
  attachments. It saves to Gmail's Drafts while you write and when you close
  it, and you can continue a draft from Drafts or its conversation. Without a
  connection the draft waits on the phone.
- Refreshes every minute while it's open, and when you pull down. About every
  15 minutes, even when closed, it checks for new inbox mail and notifies you.
- Adds accounts with Google's account picker. Rename or remove them in the
  drawer.

### Your data on the phone

loft keeps the inbox, its conversations and your account names in its own
storage on the phone. Attachments you open are kept in its cache. Google Play services handles sign-in, so loft doesn't store tokens.
Removing an account deletes its mail from the phone and gives up loft's access to it.

## Using loft

There is no download. You build loft yourself, from your own Google project,
and only the accounts you allow there can sign in. All of it is in
[docs/development-setup.md](docs/development-setup.md):

1. [Make the Google project](docs/development-setup.md#the-google-project)
   and its clients (once).
2. [macOS](docs/development-setup.md#macos-app): write a config with your
   accounts, then `mise run build` and copy `loft.app` to Applications.
3. [Android](docs/development-setup.md#android-app): `mise run android:build`
   and `adb install` it on the phone.

If you also want builds that update themselves, see
[docs/releases.md](docs/releases.md).

## Development

[docs/development-setup.md](docs/development-setup.md#developing) has the
tools, how to run each app from source and what CI checks. The rules for
changes (commits, changelog, both apps in step) are in [AGENTS.md](AGENTS.md).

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
