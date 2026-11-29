#!/usr/bin/env bash
# generate.sh: write app/src/test/resources/fixtures/money-vectors.json from the
# iOS restore-window code at the commit in core/PIN (macOS only: it needs swiftc).
#
#     tools/money-vectors/generate.sh <ios-clone>           write the file
#     tools/money-vectors/generate.sh <ios-clone> --check   fail if the file differs
#
# The iOS files are read with `git show <commit>:<path>`, so the clone's working
# tree is never touched. Nothing in them is changed: CounterRules.swift whole, the
# `enum RestoreWindow { … }` block of SeedCandidates.swift, and NUT13.swift's
# `keysetVersion` and `derivationIndex`, each cut out whole and checked to be there
# exactly once.
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
ios="${1:?usage: generate.sh <ios-clone> [--check]}"
mode="${2:-write}"
commit="$(sed -n 's/^commit=//p' "$root/core/PIN")"
fixture="$root/app/src/test/resources/fixtures/money-vectors.json"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

git -C "$ios" show "$commit:Foxy/Keychain/CounterRules.swift" > "$work/CounterRules.swift"
git -C "$ios" show "$commit:Foxy/Keychain/SeedCandidates.swift" > "$work/SeedCandidates.full"
git -C "$ios" show "$commit:Foxy/Keychain/NUT13.swift" > "$work/NUT13.full"

[ "$(grep -c '^enum RestoreWindow {$' "$work/SeedCandidates.full")" = 1 ] || { echo "generate: RestoreWindow moved" >&2; exit 1; }
{ echo "import Foundation"; awk '/^enum RestoreWindow \{$/{f=1} f{print} f&&/^}$/{exit}' "$work/SeedCandidates.full"; } > "$work/RestoreWindow.swift"

cut_func() {   # the function whose signature line is $1, through its closing "    }"
  [ "$(grep -cF "$1" "$work/NUT13.full")" = 1 ] || { echo "generate: '$1' moved" >&2; exit 1; }
  awk -v sig="$1" 'index($0, sig){f=1} f{print} f&&/^    }$/{exit}' "$work/NUT13.full"
}
{
  echo "import Foundation"
  echo "enum NUT13 {"
  cut_func "    static func keysetVersion(_ keysetId: String) -> UInt8? {"
  cut_func "    static func derivationIndex(_ keysetId: String) -> UInt32? {"
  echo "}"
} > "$work/NUT13.swift"

cp "$root/tools/money-vectors/Vectors.swift" "$work/main.swift"
swiftc -O -o "$work/vectors" "$work/main.swift" "$work/CounterRules.swift" "$work/RestoreWindow.swift" "$work/NUT13.swift"
"$work/vectors" "getfoxy/iOS $commit" "$work/money-vectors.json"

if [ "$mode" = "--check" ]; then
  cmp -s "$work/money-vectors.json" "$fixture" || { echo "generate: $fixture is not what the iOS code writes" >&2; exit 1; }
  echo "generate: $fixture matches getfoxy/iOS $commit"
else
  cp "$work/money-vectors.json" "$fixture"
  echo "generate: wrote $fixture from getfoxy/iOS $commit"
fi
