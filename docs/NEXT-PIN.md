# What the next re-pin needs natively

Android is pinned to iOS main at 2dd2b216 (`core/PIN`). iOS main has since moved to c32cffca (six commits: the small cut
of b20/appbugs merged at aa620c3c, and the Privacy text on beta reports), none of them native: `git diff 2dd2b216 c32cffca
-- Foxy FoxyTests tests/fixtures` is empty. Three iOS branches are under review and will reach main after it; each comes
to Android with a later re-pin (`tools/sync-core.sh <sha> ~/Desktop/Foxy`, the line references moved,
`tools/money-vectors` and `tools/tap-vectors` regenerated, `tools/verify-core.sh`). What each needs beyond the page
bytes, read from `git diff main...<branch> -- Foxy FoxyTests tests/fixtures`, checked again against main c32cffca on
2026-11-20 (after the review of 2026-11-20, android-2, I1):

## b21/mint-codes (122cc3b2): nothing native

One reading of a mint's refusal in either NUT error table (`mintSaid`), the five numbers whose meaning changed read by
their words, Nutshell's 11000 and every 5xx never final. **No Swift file changes**, and none is needed here: Android has
no native reader of a mint's answers. `mintRequest` hands the page `"<status>\n<body>"` exactly as the mint sent it
(bridge/NetBridge.kt `send`); the only decision native makes on its own is the transport's (a retry on another circuit
when Tor's connection failed, `MintCircuit`), never on a code or words. With the pin:

- `conformance/lib/mint.js` answers refusals in the old numbering only. iOS's fake mint gained `FOXY_MINT_CODES`
  (nutshell, cdk, nutshell-old, cdk-old); port that switch if the conformance flows are to replay the page's refusal
  suites under the new tables (optional: they are page logic, run by iOS's own suites).

## b20/card-3.0-on-main (59a47ab2): the card gate, and the 2.3 money fixes

Software 3.0 of the card program (D205), and two money fixes for 2.3 cards (e58ff969, 426d2e84: a payment the card may
have signed is let go only on one of its nothing-burned words with its pieces read unspent; a signature this phone
never saw is asked for by its payment's digest), and since 67eb9a6d the review's items 7, 9, 10 and 11 (a card's claims
asked as the money in them needs, a 3.0 card refused room for its paid list read and emptied by its owner, a payment the
card would refuse to make change in begun again with the change made here). The money fixes are page-only: the native
diff at 59a47ab2 is the one at 67eb9a6d. Native:

1. **`CardGate.chosen`** (flashcard/CardGate.kt) takes major `03` with any minor beside `02` with a minor of
   `LEAST_MINOR` or more: `(b0 == 0x02 && b1 >= 0x03) || b0 == 0x03`, still four bytes ending 9000. Add
   `MAJOR_THREE = 0x03`. The instruction list stays the same thirty-six (3.0 changed answers, not instructions):
   REFRESH 53, LOAD_CHANGE 27, KEYSET_KEYS 38 in; 1B, 50, 52, 54, 20, 12 out.
2. **Tests**: port `FoxyTests/CardGateVersionTests.swift` (chosen: 0203, 0204, 02ff, 0300, 0301, 03ff yes; 0200, 0202,
   0117, 0400, ff00, 0000, 9000, 0300, 03006a82, 030090, 0300900000, 6a82, 6d00 no; the 3.0 opener never chosen; every
   instruction allowed alike for 3.0 and 2.3) and the two lines changed in `CardGateTests.swift`.
3. **Fixtures**, copied with the pin into `app/src/test/resources/fixtures` and named in its README:
   `cashucard-vectors-30.json`, `flashcard-transcript-30.json`, `flashcard-transcript-keys-30.json`,
   `flashcard-counts-23.json`. Replay the 3.0 transcript's commands through `CardGate.allows`/`chosen` (every command
   the 3.0 applet was sent is one the gate carries) and the vectors where they touch native code (the owner's c,
   `CardOwnerC`, and the owner key's proofs, `CardOwner`), as iOS does.
4. **Conformance**: `conformance/lib/card-gate.js` and `lib/card-host.js` take `03 xx 9000` as chosen; the card model
   (`lib/flashcard-card.js`) answers as 3.0 where a flow asks (iOS's `version: '3.0'` / `FOXY_CARD_VERSION`), and
   `card-gate-flows.json` is recopied if iOS records it again.
5. `CardOwnerGate` (the owner key's rule) reads GET_INFO answers by length (42, 43, 51, 55, 57 bytes) and GET_CARD's
   record: check the 3.0 transcript's answers against those lengths before the re-pin; iOS changed no Swift there, so
   a 3.0 card's answers are expected to read the same.

## b20/appbugs (8c1be499): nothing native

Its small cut (SECURE FOXY offered on any money and never put over a chosen protection; a card typed in dollars told in
its own currency) is on main at aa620c3c. The rest, still on the branch: a card's piece the mint will not take ends only
on "spent", RESTORE LOST CARD, the card screens' words. **No Swift file changes** against main: page-only, and nothing
native here. With the pin, the conformance flows that read the card's screens (`flows-card.test.js`) may need their
expected words moved.

## Also waiting

- **M2, to port from iOS** (review 2026-11-20 android-2, M2; a scheme-level change being made on iOS first, the same
  hole on both). A counter CROSS in a four-event sample, after a downgrade: `adopt@7 > oldAdopt > res@5 (cut at the
  record's write) > oldAdopt@1` leaves seed B counting on from A's numbers (Local/reports/redteam-2026-11-20/android-2
  `trace-cross.log`). It needs two older-build events after one of this build's. In `CounterStore.kt`, the
  "moved since" evidence (`movedSinceLocked`) counts a set-aside tagged with the record's own tag; the fix named by the
  review is that it must not, or that the record is written before the brought-back files. Port exactly what iOS's
  `CounterStore.swift` and `docs/SEED-ADOPT-ORDER.md` settle on, with its tests, and add the four-event random sample
  (the review's `SweepVariantTest.aRandomSampleOfFourEventsCutAnywhere`) to `SeedOrderSweepTest`, awake and asleep:
  zero CROSS, zero BRICK. Not done here, so the two platforms stay one scheme.

- **Beta reports**: `betaReports` is the contract's stub (`beta: false`), and `window.__foxyLaunch.beta` is false on
  every Android build (web/LaunchFacts.kt; the build refuses `-Pfoxy.beta=true`). A closed-testing build that sends
  reports needs iOS's `Foxy/Debug/BetaReports.swift` ported first (the queue, the notice's "seen", the collector's onion
  set at ae73065e), and only then `BuildConfig.BETA` true with `betaSeen` from that store.
