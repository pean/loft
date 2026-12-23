# Development setup

loft is a personal tool and has no Google client of its own. To run it you
create your own Google project and clients in it, and only the accounts you
allow there can sign in. There are no downloads: you build it yourself.
[releases.md](releases.md) is for those who also want builds that update
themselves.

## The Google project

You do this once:

1. In console.cloud.google.com, create a project and enable the **Gmail API**.
2. **Google Auth Platform → Get started**: audience **External**.
3. **Audience → Test users**: add the accounts you will use. While the app is
   in *Testing*, only they can sign in, and Google ends the sign-in after 7
   days, so each account has to sign in again every week. **Publish app**
   ends that weekly expiry but also switches the test-user list off: anyone with a Google
   account can then sign in, up to 100 new users until Google has verified
   the app. For your own use, staying in Testing is the safer choice.

Each app then needs its own client in that project: the Mac app a Desktop
client and its `client_secret.json`, the Android app an Android client tied to
the key you sign the APK with. Its section says how.

loft asks for one scope, `gmail.modify`: read, label, draft and send, but
never delete for good. Google counts it as restricted, so your own,
unverified client shows "Google hasn't verified this app" at sign-in. That's
expected for a personal client: choose **Advanced → Go to loft**.

Install [mise](https://mise.jdx.dev) (macOS needs the Xcode command line
tools too: `xcode-select --install`), then let it fetch the tools both apps
are built with (Node, Rust and a JDK):

```fish
mise install
```

## macOS app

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

### 4. Install it to use it

`mise run dev` is for working on loft. To use it, build the app and copy it
to Applications:

```fish
mise run build
cp -R src-tauri/target/release/bundle/macos/loft.app /Applications/
```

The app isn't signed, so macOS asks once per new build before it lets loft
read its Keychain item. Choose **Always Allow**. To update, pull, build and
copy again. A build like this has no self-update; see
[releases.md](releases.md) for builds that do.

## Android app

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

## Developing

What you do on top of the above to change loft.

```fish
mise run dev            # macOS app with hot reload
mise run test           # typecheck, vitest (UI, mocked backend), cargo test
mise run lint           # cargo fmt --check, clippy

mise run android:build  # debug APK
mise run android:test   # unit tests
mise run android:lint   # Android lint

mise tasks              # everything else, such as `mise run screenshots`
```

CI (`.github/workflows/ci.yml`) runs the tests and lint for both apps on
Linux, so run the same before you commit. A change ships in both apps, and
keeps `CHANGELOG.md`, `docs/features.md` and the `?` cheat sheet current: the
rules are in [AGENTS.md](../AGENTS.md). New keys go in `src/keymap.ts`.

The Mac app is Tauri: the UI is React and TypeScript in `src/`, the Gmail and
Keychain code is Rust in `src-tauri/`. The Android app is Kotlin and Compose
in `android/`. `mise run screenshots` retakes the README screenshots from
made-up mail and needs Playwright with Chromium.

Release builds, tokens and the beta channel are in [releases.md](releases.md).
