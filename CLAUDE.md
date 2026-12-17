# Working on loft

- Commit straight to `main`; no branches or pull requests for now.
- Commit messages follow [Conventional Commits](https://www.conventionalcommits.org/)
  (`feat:`, `fix:`, `docs:`, `refactor:`, `test:`, `chore:`, `ci:`), with
  `Closes #n` in the body when a commit closes an issue.
- Keep `CHANGELOG.md` ([Keep a Changelog](https://keepachangelog.com/en/1.1.0/))
  up to date in the same commit as the change. List what a user of loft
  would notice; leave out refactors, tests and CI. Edit or remove entries
  when later work changes or undoes them. Everything is under
  `[Unreleased]` until there are versions.
- Keys: one key per action, vim's where there is one. New keys go in
  `src/keymap.ts` and the `?` cheat sheet (`src/components/CheatSheet.tsx`).
- Before committing: `mise run test` and `mise run lint` (or `npm test`,
  `npm run typecheck`, and `cargo fmt --check` / `cargo clippy` in
  `src-tauri`).
