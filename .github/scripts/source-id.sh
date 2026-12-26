#!/bin/sh
# One id for everything an app is built from, at a commit: the release workflows compare dev's with main's.
#   source-id.sh <commit> <macos|android>
set -eu
case "$2" in
  macos) paths="src src-tauri index.html package.json package-lock.json vite.config.ts tsconfig.json .github/workflows/macos-release.yml" ;;
  android) paths="android .github/workflows/android-release.yml" ;;
  *) echo "unknown app: $2" >&2; exit 1 ;;
esac
tree=$(git ls-tree "$1" -- $paths)
printf '%s\n' "$tree" | git hash-object --stdin
