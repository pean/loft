# Releases

How my own builds are made and shipped. Nothing here is needed to run loft
from source: see [development-setup.md](development-setup.md) for that.

The code is public in `pean/loft`. The signed builds are not, because they
carry my Google client: both apps are built here and published as releases in
the private repo `pean/loft-builds`, which holds nothing else but a README
and two small update feeds for the Mac app.

## The flow

1. A push to `main` builds the **stable** channel, a push to `beta` the
   **beta** channel (a pre-release). Whatever lands on `main` is merged into
   `beta` for you (`sync-beta`, which fails if the merge conflicts). To test a
   pull request, merge its branch into `beta` by hand.
2. The workflows (`macos-release`, `android-release`) build and sign, then
   publish with `gh release create -R pean/loft-builds`. The release notes
   link to the commit in `loft` they were built from. The five newest betas
   of each app are kept; stable releases stay.
3. The apps update themselves: loft on the Mac, Obtainium on the phone.
   Stable is the default on both; beta is **loft > Beta Channel**, and
   *Include prereleases* in Obtainium.

| | tag | file |
|---|---|---|
| Mac stable | `macos-v0.1.N` | `.dmg`, `.app.tar.gz` |
| Mac beta | `macos-beta.N` | the same |
| Android stable | `android-v0.1.N` | `.apk` |
| Android beta | `android-v0.1.N-betaN` | `.apk` |

The Mac app looks for updates in `macos-stable.json` or `macos-beta.json` in
`loft-builds`, which each Mac build rewrites. The file points at the release's
download through GitHub's API, since a private repo's files need a token.

## Secrets and tokens

In `pean/loft` (Settings, Secrets and variables, or `gh secret set`):

| name | what it is | made by |
|---|---|---|
| `BUILDS_TOKEN` | fine-grained token, only `loft-builds`, Contents read and write | by hand |
| `LOFT_GOOGLE_CLIENT` | the Mac client's `client_secret.json`, built into the app | `gh secret set LOFT_GOOGLE_CLIENT < ~/.config/loft/client_secret.json` |
| `TAURI_SIGNING_PRIVATE_KEY`, variable `LOFT_UPDATER_PUBKEY` | signs Mac updates | `mise run release:key` |
| `LOFT_CERT_P12_BASE64`, `LOFT_CERT_PASSWORD` | the certificate that signs `loft.app` | `mise run release:cert` |
| `LOFT_KEYSTORE_BASE64`, `LOFT_KEYSTORE_PASSWORD` | signs the APK | `mise run android:keystore` |

On the devices, one more token, read-only, fine-grained, only `loft-builds`,
Contents read-only:

- Obtainium: the app's *GitHub Personal Access Token* setting, with source
  `https://github.com/pean/loft-builds`. On the same app, *Filter Release
  Titles* `Android` hides the Mac releases.
- Mac: the file `~/.local/state/loft/builds-token`. loft sends it when it
  looks for updates.

Fine-grained tokens expire. When updates stop, renew them.

Keep these safe, because losing them strands installed copies: `updater.key`
(Mac updates), the keystore and its password (Android updates), and
`signing.p12` with `signing.pass` (so macOS sees every build as the same
app). They live in `~/.config/loft`.

## First install

Mac, by hand, because the installed app only knows how to update:

```fish
gh release list -R pean/loft-builds          # pick the newest macos-v0.1.N
gh release download macos-v0.1.N -R pean/loft-builds --pattern '*.dmg' --dir ~/Downloads
xattr -dr com.apple.quarantine /Applications/loft.app   # after dragging it to Applications
```

Then save the read-only token as above. The app isn't signed with an Apple
Developer ID, so macOS asks before it opens it, and once after each update
before it lets loft read its tokens from the Keychain: choose **Always
Allow**.

Android: add the repo in Obtainium. Builds install over each other, beta
and stable, because they share a key and `versionCode` is the run number.

## Staying signed in

While the Google project is in *Testing*, Google ends each sign-in after 7
days. **Audience → Publish app** (In production) ends that. loft is then
unverified: Google warns at sign-in, and stops at 100 users.

Do it last, in this order:

1. Both apps update from `loft-builds`.
2. Delete the old public releases in `pean/loft`: their APKs are signed with
   the key my client accepts, so once the app is published, anyone who has
   one could sign in and use up the 100 users. Copies already downloaded
   can't be recalled, which is a small risk to accept.
3. Publish the app. Sign in once more on each device.

After that the client only ships in the private builds.
