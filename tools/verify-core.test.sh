#!/bin/sh
# verify-core.test.sh — verify-core.sh passes the pinned core/ and fails a PIN
# that names another repository or another folder (FOXY-MED-100): the commit
# and the page hash already fix the bytes, and CI fetches from PIN's repo=, so
# it is held to Foxy's own iOS repository too. Offline: copies of core/ only.
#
#   tools/verify-core.test.sh
set -eu

ROOT=$(cd "$(dirname "$0")/.." && pwd)
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT INT TERM
fail=0

tree() { # a copy of the script and core/, with PIN's line $1 made $2
  rm -rf "$T/r"
  mkdir -p "$T/r/tools"
  cp "$ROOT/tools/verify-core.sh" "$T/r/tools/"
  cp -R "$ROOT/core" "$T/r/core"
  if [ -n "${1:-}" ]; then
    sed "s|^$1=.*|$1=$2|" "$ROOT/core/PIN" > "$T/r/core/PIN"
  fi
}

expect() { # expect pass|fail <what>
  if sh "$T/r/tools/verify-core.sh" >/dev/null 2>&1; then got=pass; else got=fail; fi
  if [ "$got" = "$1" ]; then echo "ok   $2"; else echo "FAIL $2 (expected $1, got $got)"; fail=1; fi
}

tree
expect pass "the pinned core/"
tree repo https://github.com/someone-else/iOS.git
expect fail "a PIN naming another repository"
tree repo http://github.com/getfoxy/iOS.git
expect fail "a PIN naming Foxy's repository over plain http"
tree path Web/../Foxy
expect fail "a PIN naming another folder"

exit $fail
