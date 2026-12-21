#!/usr/bin/env bash
set -euo pipefail

app=${1:?usage: next-version.sh <android|desktop>}
major=$(tr -d '[:space:]' < "$app/MAJOR")
case $major in
  '' | *[!0-9]*) echo "$app/MAJOR must be a whole number, got '$major'" >&2; exit 1 ;;
esac

last=$(git tag -l "$app-v$major.*" | sed "s/^$app-v$major\.//" | grep -E '^[0-9]+$' | sort -n | tail -1 || true)
if [ -z "$last" ]; then
  echo "$major.0"
else
  echo "$major.$((last + 1))"
fi
