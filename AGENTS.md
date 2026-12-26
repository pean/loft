# Working on loft

- Commit straight to `main`; no branches or pull requests for now.
- Commit messages follow [Conventional Commits](https://www.conventionalcommits.org/)
  (`feat:`, `fix:`, `docs:`, `refactor:`, `test:`, `chore:`, `ci:`), with
  `Closes #n` in the body when a commit closes an issue.
- Keep `CHANGELOG.md` ([Keep a Changelog](https://keepachangelog.com/en/1.1.0/))
  up to date in the same commit as the change. List what a user of loft
  would notice; leave out refactors, tests and CI. Until there are versions,
  entries go under the day they land (`## 2026-12-20`, newest first). Edit or
  remove entries from the same day when later work changes or undoes them; on
  a later day, add a new entry instead.
- Feature parity: every client gets every feature. What is built for macOS is
  built for Android, and the other way round. When something doesn't seem to
  make sense on one of them, don't leave it out on your own: raise it with
  Peter, and write down the exception once you've agreed on it.
  Agreed exceptions: Android has no fold-all for the drawer (`zM`/`zR`) and no
  setting for how often it checks for mail; it refreshes on open, every minute
  while open, and on pull. It has no move-to-label key (the move sheet lists
  recent labels first) and no repeat-last-action (`.`; swipes are one gesture).
  macOS has no Flyover (the Android catch-up session): it already moves to the
  next conversation after every action.
- `docs/features.md` lists every feature with a column per client. A change to
  a feature updates its row in the same commit.
- Keys: one key per action, vim's where there is one. New keys go in
  `src/keymap.ts` and the `?` cheat sheet (`src/components/CheatSheet.tsx`).
- Before committing: `mise run test` and `mise run lint` (or `npm test`,
  `npm run typecheck`, and `cargo fmt --check` / `cargo clippy` in
  `src-tauri`).

## The Android app

`android/` is the native Android app (Kotlin, Compose). The plan and screens
are in the project's Claude Doc and Design canvas.

- A change ships in both apps in the same commit. If it can't, because it
  doesn't make sense on one of them or is too big, raise it with Peter; until
  the exception is agreed, its CHANGELOG entry sits only under that app's
  heading and an issue tracks the port.
- `CHANGELOG.md` has macOS and Android headings under each day.
- Before committing Android changes: `mise run android:test`,
  `mise run android:lint` and `mise run android:build` (mise installs JDK 21;
  `android:setup` downloads the Android SDK into `~/.local/share/loft/android-sdk`,
  or `ANDROID_HOME` if set).
- Android pull requests keep `main` as their base. To test one on the phone,
  merge its branch into `dev` by hand: a push to `dev` publishes a
  pre-release. When it has been tested, merge the pull request into `main`,
  which publishes the stable release.
- Phone only, one gesture per action, no settings beyond adding accounts.
