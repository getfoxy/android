#!/bin/sh
# verify-tor-android.test.sh — verify-tor-android.sh passes the cached
# tor-android files and fails each of them changed by one byte; fails a
# signature file that holds a bad signature beside the good one (gpgv exits 1
# there, though it says VALIDSIG for the good one); and fails an .aar or
# .module with no SHA-256 in verification-metadata.xml.
# Needs a build to have run once (the files come from the Gradle cache).
# No network: every case is made here from the files kept in the repository.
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

SIGS=$ROOT/gradle/signatures/tor-android/$V

# one byte of file $1 at offset $2 changed (to the next value)
flip() {
  b=$(od -An -tu1 -j "$2" -N1 "$1" | tr -d ' ')
  printf "$(printf '\\%03o' $(( (b + 1) % 256 )))" | dd of="$1" bs=1 seek="$2" conv=notrunc 2>/dev/null
}

for ext in aar pom module; do
  d=$T/twice-$ext
  mkdir "$d"
  cp "$SIGS"/*.asc "$d/"
  # the good signature, then a copy of it with one byte of its signature changed: GOODSIG, VALIDSIG, then BADSIG
  GNUPGHOME=$T/gnupg-$ext; export GNUPGHOME; mkdir -m 700 "$GNUPGHOME"
  gpg --batch --dearmor -o "$d/good.sig" < "$SIGS/tor-android-$V.$ext.asc"
  cp "$d/good.sig" "$d/bad.sig"
  flip "$d/bad.sig" $(( $(wc -c < "$d/bad.sig") - 5 ))
  cat "$d/good.sig" "$d/bad.sig" > "$d/tor-android-$V.$ext.asc"
  rm "$d/good.sig" "$d/bad.sig"
  if "$ROOT/tools/verify-tor-android.sh" --dir "$T" --sigs "$d" >/dev/null 2>&1; then
    echo "FAIL a .$ext signature file with a bad signature beside the good one passed"; fail=1
  else
    echo "ok   a .$ext signature file with a bad signature beside the good one is refused"
  fi
done

for ext in aar module; do
  m=$T/metadata-no-$ext.xml
  # the artifact's entry left out of tor-android's component
  awk -v n="tor-android-$V.$ext" '
    /<component group="info.guardianproject" name="tor-android"/ {c=1}
    c && index($0, "<artifact name=\"" n "\"") {skip=1}
    skip { if ($0 ~ /<\/artifact>/) skip=0; next }
    /<\/component>/ {c=0}
    {print}
  ' "$ROOT/gradle/verification-metadata.xml" > "$m"
  if grep -q "tor-android-$V.$ext" "$m"; then echo "FAIL the test could not leave the .$ext entry out"; fail=1; continue; fi
  if "$ROOT/tools/verify-tor-android.sh" --dir "$T" --metadata "$m" >/dev/null 2>&1; then
    echo "FAIL a .$ext with no sha256 in verification-metadata.xml passed"; fail=1
  else
    echo "ok   a .$ext with no sha256 in verification-metadata.xml is refused"
  fi
done

exit $fail
