# Releases

Publishing your own builds that update themselves. This is optional: to just
run loft, [build it from source](development-setup.md). It is more setup, and
you look after the keys and tokens yourself.

The code can stay public while the builds stay private, which matters because
they carry your Google client: GitHub Actions builds both apps in your copy
of this repo and publishes them as releases in a second, **private** repo of
yours. Below, `<you>/loft` is your copy and `<you>/loft-builds` the private
one.

## Set it up

1. Fork or copy this repo, and enable Actions in it.
2. Create the private `<you>/loft-builds` with a README, so it has a `main`.
3. `gh variable set LOFT_BUILDS_REPO -R <you>/loft --body <you>/loft-builds`
4. Make the Google project and clients
   ([how](development-setup.md#the-google-project)). The Android client needs
   the SHA-1 of your release key (`mise run android:keystore`).
5. Add the secrets and tokens [below](#secrets-and-tokens).
6. Push to `main`, then do the [first install](#first-install).

## The flow

1. A push to `main` builds the **stable** channel, a push to `dev` the
   **dev** channel (a pre-release). Whatever lands on `main` is merged into
   `dev` for you (`sync-dev`, which fails if the merge conflicts). To test a
   pull request, merge its branch into `dev` by hand. When an app's
   source on `dev` is the same as on `main`, no dev build is made for it: the
   dev channel gets the stable build.
2. The workflows (`macos-release`, `android-release`) build and sign, then
   publish with `gh release create -R <you>/loft-builds`. The release notes
   link to the commit they were built from. The five newest dev builds
   of each app are kept; stable releases stay.
3. The apps update themselves: loft on the Mac, Obtainium on the phone.
   Stable is the default on both; dev is **loft > Dev Channel**, and
   *Include prereleases* in Obtainium.

| | tag | file |
|---|---|---|
| Mac stable | `macos-v0.1.N` | `.dmg`, `.app.tar.gz` |
| Mac dev | `macos-dev.N` | the same |
| Android stable | `android-v0.1.N` | `.apk` |
| Android dev | `android-v0.1.N-devN` | `.apk` |

The Mac app looks for updates in `macos-stable.json` or `macos-dev.json` in
`loft-builds`, which each Mac build rewrites. The file points at the release's
download through GitHub's API, since a private repo's files need a token.

## Secrets and tokens

In `<you>/loft`, as **Actions** secrets (Settings, Secrets and variables,
Actions, or `gh secret set`). Dependabot and Codespaces secrets don't reach
the workflows: a release step that fails with "set the GH_TOKEN environment
variable" means `BUILDS_TOKEN` is missing.

| name | what it is | made by |
|---|---|---|
| `BUILDS_TOKEN` | fine-grained token, only `loft-builds`, Contents read and write | by hand |
| `LOFT_GOOGLE_CLIENT` | the Mac client's `client_secret.json`, built into the app | `gh secret set LOFT_GOOGLE_CLIENT < ~/.config/loft/client_secret.json` |
| `TAURI_SIGNING_PRIVATE_KEY`, variable `LOFT_UPDATER_PUBKEY` | signs Mac updates | `mise run release:key` |
| `LOFT_CERT_P12_BASE64`, `LOFT_CERT_PASSWORD` | the certificate that signs `loft.app` | `mise run release:cert` |
| `LOFT_KEYSTORE_BASE64`, `LOFT_KEYSTORE_PASSWORD` | signs the APK | `mise run android:keystore` |

On the devices, one more token, read-only, fine-grained, only `loft-builds`,
Contents read-only:

- Obtainium: *GitHub Personal Access Token* in Obtainium's own Settings
  tab, under GitHub (not on the app's form). Then add the app with source
  `https://github.com/<you>/loft-builds`; on its form, *Filter Release
  Titles* `Android` hides the Mac releases.
- Mac: the file `~/.local/state/loft/builds-token`. loft sends it when it
  looks for updates. With the token on the clipboard, this keeps it out of
  the shell history:

  ```sh
  mkdir -p ~/.local/state/loft && pbpaste | tr -d '[:space:]' > ~/.local/state/loft/builds-token && chmod 600 ~/.local/state/loft/builds-token
  ```

Fine-grained tokens expire. When updates stop, renew them.

Keep these safe, because losing them strands installed copies: `updater.key`
(Mac updates), the keystore and its password (Android updates), and
`signing.p12` with `signing.pass` (so macOS sees every build as the same
app). They live in `~/.config/loft`.

## First install

Mac, by hand, because the installed app only knows how to update:

```fish
gh release list -R <you>/loft-builds          # pick the newest macos-v0.1.N
gh release download macos-v0.1.N -R <you>/loft-builds --pattern '*.dmg' --dir ~/Downloads
xattr -dr com.apple.quarantine /Applications/loft.app   # after dragging it to Applications
```

Then save the read-only token as above. The app isn't signed with an Apple
Developer ID, so macOS asks before it opens it, and once after each update
before it lets loft read its tokens from the Keychain: choose **Always
Allow**.

Android: add the repo in Obtainium. Builds install over each other, dev
and stable, because they share a key and `versionCode` is the run number.

## Staying signed in

While the Google project is in *Testing*, Google ends each sign-in after 7
days. **Audience → Publish app** (In production) ends that: loft is then
unverified, so Google warns at sign-in, and it stops at 100 users.

Only do that once no public build can use the project. An Android build is
accepted by any project that has a client for the package
`io.github.pean.loft` and the SHA-1 of the key it is signed with. So a
project that is published must have its own Android signing key (not one a
public APK was signed with), and the Mac client must only be built into the
private builds. Anything signed with an older key stops working when the old
project is deleted.

Publishing needs, in **Branding**, a privacy policy and terms of service:
`https://github.com/<you>/loft/blob/main/docs/privacy.md` and
`docs/terms.md`. Leave out the logo: a logo has to be verified before it
shows. Google then says the app needs verification. Don't submit it: for
`gmail.modify` that means a paid security assessment. Unverified, the app
stays *In production*, with the warning at sign-in and the 100-user cap.
Sign in again on each device once it is published: sign-ins made in
*Testing* still expire after 7 days.
