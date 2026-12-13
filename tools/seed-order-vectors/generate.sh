#!/usr/bin/env bash
# generate.sh: write app/src/test/resources/fixtures/seed-order-vectors.json from iOS's own CounterStore at the commit
# in core/PIN (macOS only: it needs swiftc).
#
#     tools/seed-order-vectors/generate.sh <ios-clone>
#
# The iOS files are read with `git show <commit>:<path>`; CounterStore.swift and CounterRules.swift are compiled
# unchanged, with stand-ins (Stubs.swift) for the seed type and the tag, which belongTo(tag:) never reaches, and with
# NUT13's `keysetVersion`, `derivationIndex` and `countersFit` and P2PK's `largestNext`, `lastIndex`, `lastScanned`, `mostReserved`, the reserve pace (`ReservePace`, `carriedDay`, `pace`), `indicesFit`, and since Build 34 the quote keys' `Use`, `account`,
# `quoteAccount` and `quoteConfirmMost` cut out whole. The
# file is not compared byte for byte (a fingerprint holds a file's time): SeedOrderVectorsTest replays every case and
# compares what came of it.
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
ios="${1:?usage: generate.sh <ios-clone>}"
commit="$(sed -n 's/^commit=//p' "$root/core/PIN")"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
git -C "$ios" show "$commit:Foxy/Keychain/CounterStore.swift" > "$work/CounterStore.swift"
git -C "$ios" show "$commit:Foxy/Keychain/CounterRules.swift" > "$work/CounterRules.swift"
git -C "$ios" show "$commit:Foxy/Keychain/NUT13.swift" > "$work/NUT13.full"
git -C "$ios" show "$commit:Foxy/Keychain/P2PK.swift" > "$work/P2PK.full"
cut_func() {   # file, the signature line, through its closing "    }"
  [ "$(grep -cF "$2" "$1")" = 1 ] || { echo "generate: '$2' moved" >&2; exit 1; }
  awk -v sig="$2" 'index($0, sig){f=1} f{print} f&&/^    }$/{exit}' "$1"
}
one_line() { [ "$(grep -cF "$2" "$1")" = 1 ] || { echo "generate: '$2' moved" >&2; exit 1; }; grep -F "$2" "$1"; }
{
  echo "import Foundation"
  echo "enum NUT13 {"
  echo "    final class Seed {}"
  one_line "$work/NUT13.full" "static let lastBip32Counter"
  one_line "$work/NUT13.full" "static let lastHmacCounter"
  cut_func "$work/NUT13.full" "    static func keysetVersion(_ keysetId: String) -> UInt8? {"
  cut_func "$work/NUT13.full" "    static func derivationIndex(_ keysetId: String) -> UInt32? {"
  cut_func "$work/NUT13.full" "    static func countersFit(version: UInt8, start: UInt64, count: Int) -> Bool {"
  echo "}"
  echo "enum P2PK {"
  one_line "$work/P2PK.full" "static let largestNext"
  one_line "$work/P2PK.full" "static let lastIndex"
  one_line "$work/P2PK.full" "static let lastScanned"
  one_line "$work/P2PK.full" "static let mostReserved = "
  # the pace lock keys are reserved at (build 4's CounterStore.p2pkReserve): from reserveBurst through the end of `pace`
  [ "$(grep -c '^    static let reserveBurst' "$work/P2PK.full")" = 1 ] && [ "$(grep -c '^    static func pace(' "$work/P2PK.full")" = 1 ] || { echo "generate: the reserve pace moved" >&2; exit 1; }
  awk '/^    static let reserveBurst/{f=1} f{print} f&&/^    static func pace\(/{g=1} g&&/^    }$/{exit}' "$work/P2PK.full"
  cut_func "$work/P2PK.full" "    static func indicesFit(start: UInt64, count: Int) -> Bool {"
  # the quote keys' index (iOS Build 34, CounterStore.p2pkQuoteReserve/p2pkQuoteConfirm): its use, account and furthest confirm
  one_line "$work/P2PK.full" "static let account: UInt32"
  one_line "$work/P2PK.full" "static let quoteAccount: UInt32"
  one_line "$work/P2PK.full" "static let quoteConfirmMost: UInt64"
  cut_func "$work/P2PK.full" "    enum Use: Equatable {"
  echo "}"
  echo "enum StoreSeedTag { static func tag(_ seed: NUT13.Seed) -> String? { nil } }"
} > "$work/Stubs.swift"
cp "$root/tools/seed-order-vectors/Vectors.swift" "$work/main.swift"
swiftc -O -o "$work/vectors" "$work/main.swift" "$work/CounterStore.swift" "$work/CounterRules.swift" "$work/Stubs.swift"
"$work/vectors" "getfoxy/iOS $commit" "$root/app/src/test/resources/fixtures/seed-order-vectors.json"
