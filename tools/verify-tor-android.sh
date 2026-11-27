#!/bin/sh
# verify-tor-android.sh — fail unless the tor-android AAR, .pom and .module the
# build uses carry Guardian Project's OpenPGP signature, made by the pinned key.
#
#     tools/verify-tor-android.sh              # the files in the Gradle cache (what the build used)
#     tools/verify-tor-android.sh --dir <dir>  # tor-android-<version>.{aar,pom,module} in <dir>
#     tools/verify-tor-android.sh --fetch      # on a version bump: fetch the new .asc files from
#                                              # Maven Central into gradle/signatures/, then check
#     --sigs <dir>, --metadata <file>          # another signatures folder or verification-metadata.xml
#                                              # (the test's doctored copies)
#
# The version is the `torAndroid` pin in gradle/libs.versions.toml. The
# signatures are kept in gradle/signatures/tor-android/<version>/ (as Maven
# Central publishes them), the key in gradle/signatures/guardianproject-<fpr>.asc.
#
# The key: Nathan Freitas, "Nathan of Guardian <nathan@guardianproject.info>",
#   BBE2 0FD6 DA48 A3DD 4CC7  DF41 A801 183E 69B3 7AA9 (rsa4096, 2012-06-13),
# listed under "People signing official releases" on
# https://guardianproject.info/signing-keys/ (read 2026-11-19), and fetched by
# that fingerprint from https://keys.openpgp.org (the server that page links).
# A new signer is a new key to check by hand against that page, never a reason
# to drop this check.
#
# It fails when: a signature file is missing; gpgv does not exit 0 on it (a
# second, bad signature beside a good one included); it has no GOODSIG by the
# pinned key's id and VALIDSIG naming the pinned fingerprint, or any signature
# by another key, bad, expired or revoked; the key file is not the pinned
# fingerprint; the .aar or .module has no SHA-256 in
# gradle/verification-metadata.xml; or a file's SHA-256 differs from it (so the
# hashes Gradle checks every build are the hashes of signed files). The .pom has
# none there: the build reads the .module.
set -eu

ROOT=$(cd "$(dirname "$0")/.." && pwd)
FPR=BBE20FD6DA48A3DD4CC7DF41A801183E69B37AA9
KEY=$ROOT/gradle/signatures/guardianproject-$FPR.asc
CENTRAL=https://repo1.maven.org/maven2/info/guardianproject/tor-android

VERSION=$(sed -n 's/^torAndroid *= *"\([^"]*\)".*/\1/p' "$ROOT/gradle/libs.versions.toml")
[ -n "$VERSION" ] || { echo "verify-tor-android: FAIL no torAndroid pin in gradle/libs.versions.toml" >&2; exit 1; }
SIGS=$ROOT/gradle/signatures/tor-android/$VERSION
META=$ROOT/gradle/verification-metadata.xml

DIR=""
FETCH=0
while [ $# -gt 0 ]; do
  case "$1" in
    --dir) DIR=$2; shift 2 ;;
    --fetch) FETCH=1; shift ;;
    --sigs) SIGS=$2; shift 2 ;;
    --metadata) META=$2; shift 2 ;;
    *) echo "usage: $0 [--dir <dir>] [--fetch]" >&2; exit 2 ;;
  esac
done

command -v gpg >/dev/null 2>&1 || { echo "verify-tor-android: FAIL gpg is not installed" >&2; exit 1; }
command -v gpgv >/dev/null 2>&1 || { echo "verify-tor-android: FAIL gpgv is not installed" >&2; exit 1; }
if command -v sha256sum >/dev/null 2>&1; then SHA="sha256sum"; else SHA="shasum -a 256"; fi

W=$(mktemp -d)
trap 'rm -rf "$W"' EXIT INT TERM
GNUPGHOME=$W/gnupg
export GNUPGHOME
mkdir -m 700 "$GNUPGHOME"

fail=0
bad() { echo "verify-tor-android: FAIL $*" >&2; fail=1; }

if [ "$FETCH" = 1 ]; then
  mkdir -p "$SIGS"
  for ext in aar pom module; do
    curl -sSf -o "$SIGS/tor-android-$VERSION.$ext.asc" "$CENTRAL/$VERSION/tor-android-$VERSION.$ext.asc" \
      || bad "could not fetch tor-android-$VERSION.$ext.asc from Maven Central"
  done
  [ "$fail" = 0 ] || exit 1
fi

# the key file holds the pinned key and nothing else
[ -f "$KEY" ] || { echo "verify-tor-android: FAIL $KEY missing" >&2; exit 1; }
fprs=$(gpg --batch --with-colons --show-keys "$KEY" 2>/dev/null | awk -F: '$1=="pub"{p=1;next} $1=="fpr"&&p{print $10;p=0}')
[ "$fprs" = "$FPR" ] || { echo "verify-tor-android: FAIL the key file is not exactly the pinned key ($fprs)" >&2; exit 1; }
gpg --batch --dearmor -o "$W/key.gpg" "$KEY"

# where the artifacts are: --dir, else the Gradle cache
find_file() {
  if [ -n "$DIR" ]; then
    [ -f "$DIR/$1" ] && echo "$DIR/$1"
  else
    find "${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1/info.guardianproject/tor-android/$VERSION" \
      -type f -name "$1" 2>/dev/null | head -n 1
  fi
}

for ext in aar pom module; do
  name=tor-android-$VERSION.$ext
  file=$(find_file "$name")
  if [ -z "$file" ]; then bad "$name not found (run a build first, or pass --dir)"; continue; fi
  sig=$SIGS/$name.asc
  if [ ! -f "$sig" ]; then bad "$sig missing (run with --fetch after a version bump)"; continue; fi
  # gpgv's own answer first: a good signature beside a bad one is still a refusal (exit 1)
  if status=$(gpgv --status-fd 1 --keyring "$W/key.gpg" "$sig" "$file" 2>/dev/null); then rc=0; else rc=$?; fi
  if [ "$rc" != 0 ]; then
    bad "$name: gpgv refused $sig (exit $rc)"
    continue
  fi
  # GOODSIG <long key id> and VALIDSIG <signing key fpr> ... <primary key fpr>, both the pinned key's (it signs with its
  # primary), and no signature of any other kind or by any other key
  if printf '%s\n' "$status" | awk -v f="$FPR" -v k="${FPR#????????????????????????}" '
    $1 != "[GNUPG:]" { next }
    $2 == "GOODSIG" { if ($3 == k) good++; else other++ }
    $2 == "VALIDSIG" { if ($3 == f || $NF == f) valid++; else other++ }
    $2 == "BADSIG" || $2 == "ERRSIG" || $2 == "EXPSIG" || $2 == "EXPKEYSIG" || $2 == "REVKEYSIG" { other++ }
    END { exit !(good > 0 && valid > 0 && other == 0) }'; then
    :
  else
    bad "$name: no good and valid signature by $FPR alone"
    continue
  fi
  got=$($SHA < "$file" | cut -c1-64)
  want=$(awk -v n="$name" '
    /<component group="info.guardianproject" name="tor-android"/ {c=1}
    c && index($0, "<artifact name=\"" n "\"") {a=1}
    c && a && /<sha256 / {sub(/.*value="/, ""); sub(/".*/, ""); print; exit}
    /<\/component>/ {c=0; a=0}
  ' "$META")
  # the .aar and .module are what the build reads: each must have the hash Gradle checks
  if [ -z "$want" ] && [ "$ext" != pom ]; then
    bad "$name: signed, but verification-metadata.xml has no sha256 for it"
    continue
  fi
  if [ -n "$want" ] && [ "$got" != "$want" ]; then
    bad "$name: signed, but sha256 $got is not verification-metadata.xml's $want"
    continue
  fi
  echo "verify-tor-android: ok $name (signed by $FPR${want:+, sha256 matches verification-metadata.xml})"
done

[ "$fail" = 0 ] || exit 1
echo "verify-tor-android: tor-android $VERSION is Guardian Project's signed release"
