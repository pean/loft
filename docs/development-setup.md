# Development setup

loft is a personal tool and has no Google client of its own. To run it you
create your own Google project and clients in it, and only the accounts you
allow there can sign in. The builds I publish on GitHub use my project, so
they are of no use to anyone else.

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

Install [mise](https://mise.jdx.dev), then let it fetch the tools both apps
are built with:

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

`mise run build` makes `loft.app` under
`src-tauri/target/release/bundle/macos/`. The app isn't signed, so macOS
asks once per new build before it lets loft read its Keychain item. Choose
**Always Allow**.

### My builds

GitHub builds `loft.app` for Apple Silicon and Intel and attaches it to a
release in my private repo `pean/loft-builds`, so the code is public and the
builds, which carry my Google client, are not. It still reads
`client_secret.json` from your own Google project, so it only works once
you've done the [Google project](#the-google-project) steps. The first
install is by hand, with a read-only token for that repo (see
[Private builds](#private-builds)):

```fish
gh release list -R pean/loft-builds          # pick the newest macos-v0.1.N
gh release download macos-v0.1.N -R pean/loft-builds --pattern '*.dmg' --dir ~/Downloads
```

Open the disk image, drag loft to Applications, and clear macOS's quarantine
flag, since the app isn't signed with an Apple Developer ID:
`xattr -dr com.apple.quarantine /Applications/loft.app`. Then save the
read-only token in `~/.local/state/loft/builds-token`, because loft sends it
when it looks for updates.

loft updates itself: it looks for a new build at launch and asks before it
installs. **loft > Check for Updates…** looks right away.

There are two channels, and they are the same app with the same accounts and
settings, so switching loses nothing. **loft > Beta Channel** switches to the
beta builds and offers the newest right away; untick it to go back to stable.

- **Stable:** a push to `main` publishes a release (`macos-v0.1.N`).
- **Beta:** a push to the `beta` branch publishes a pre-release
  (`macos-beta.N`). To test a change, merge its branch into `beta` by hand.
  Whatever lands on `main` is merged into `beta` for you (the `sync-beta`
  workflow, which fails if the merge conflicts).
  The five newest betas are kept.

Obtainium for the phone lists the macOS releases too: in its settings for
loft, set *Filter Release Titles* to `Android`.

Setting up the update key once: `mise run release:key` makes the key that signs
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

GitHub builds the signed APK and attaches it to a release in my private
repo `pean/loft-builds`; [Obtainium](https://obtainium.imranr.dev/)
on the phone installs and updates it. Add `https://github.com/pean/loft-builds` in Obtainium, with the read-only token
from [Private builds](#private-builds) in its *GitHub Personal Access Token* setting.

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

## Private builds

The code is here, public; the signed builds are not, because they carry my
Google client. Both workflows build here and publish to the private repo
`pean/loft-builds`, which holds nothing but a README and its releases (plus
`macos-stable.json` and `macos-beta.json`, the files loft reads to look for
updates). Set it up once:

1. Create `pean/loft-builds`, private, with a README, so it has a `main`.
2. A fine-grained token for that repo only, with *Contents: read and write*.
   Give it to the workflows: `gh secret set BUILDS_TOKEN -R pean/loft`.
3. A second fine-grained token for that repo only, with *Contents: read-only*.
   Put it in Obtainium (*GitHub Personal Access Token*) and in
   `~/.local/state/loft/builds-token` on the Mac.

Fine-grained tokens expire: when updates stop, renew the tokens. Releases
there point at the commit in `pean/loft` they were built from in their notes.
