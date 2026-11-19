#!/bin/sh
# verify-tor-android.test.sh — verify-tor-android.sh passes the cached
# tor-android files and fails each of them changed by one byte.
# Needs a build to have run once (the files come from the Gradle cache).
#
#   tools/verify-tor-android.test.sh
set -eu

ROOT=$(cd "$(dirname "$0")/.." && pwd)
V=$(sed -n 's/^torAndroid *= *"\([^"]*\)".*/\1/p' "$ROOT/gradle/libs.versions.toml")
CACHE=${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1/info.guardianproject/tor-android/$V
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT INT TERM
fail=0

for ext in aar pom module; do
  f=$(find "$CACHE" -type f -name "tor-android-$V.$ext" | head -n 1)
  [ -n "$f" ] || { echo "verify-tor-android.test: no cached tor-android-$V.$ext (build once first)" >&2; exit 2; }
  cp "$f" "$T/"
done

if "$ROOT/tools/verify-tor-android.sh" --dir "$T" >/dev/null 2>&1; then
  echo "ok   the signed files pass"
else
  echo "FAIL the signed files were refused"; fail=1
fi

for ext in aar pom module; do
  mkdir "$T/$ext"
  cp "$T"/tor-android-"$V".* "$T/$ext/"
  # one byte appended: what a changed file on the mirror would be
  printf 'x' >> "$T/$ext/tor-android-$V.$ext"
  if "$ROOT/tools/verify-tor-android.sh" --dir "$T/$ext" >/dev/null 2>&1; then
    echo "FAIL a changed .$ext passed"; fail=1
  else
    echo "ok   a changed .$ext is refused"
  fi
done

exit $fail
