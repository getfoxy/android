# The build-2 re-pin (done) and what the next one needs

Android is pinned to iOS **build 2**, main at c5754036 (`core/PIN`, 2026-11-22). The steps below were run on
`catch-up-build2`; what each found:

1. `tools/sync-core.sh c5754036… ~/Desktop/Foxy`, `tools/verify-core.sh`: 31 files (two new card pictures), page hash
   `1361d8c5…677364ea`.
2. Native after the groundwork (`git log --stat 2a3383df..c5754036 -- Foxy/ FoxyTests/ tools/nativetests/`): one commit,
   09536b0b (the card sheet's line once a sheet, "gone not seen" after 6 s, `sessionOpen` as the link whose sheet is up),
   **ported** as `SheetClock.take` and `NfcCardLink.KEPT_MS` (docs/ANDROID-MAPPING.md, "iOS build 2"); `sessionOpen` has
   nothing on Android to match. Every other native commit from 2dd2b216 to c5754036 was ported ahead (the table below).
3. contract.json: `nextPin` off `_cashuIdHeard`; 225 refs moved to c5754036 by git's line mapping from each ref's commit,
   one re-found by its token (`cashuIdPublic`, which now passes `ask`); no action or push added or removed (the page asks
   exactly the contract's actions and defines every push); BRIDGE.md regenerated, its `nextPin` sentence gone. The
   `nextPin` mechanism (lib/refs.js, tools/contract-table.js) stays for the next entry built ahead.
4. Fixtures: `card-gate-flows.json` (recorded again with 3.1's waits), `flashcard-counts-23.json` (the card's own work at
   set-up, the PIN first for SEND > FOXY CARD) and `cashu-id-vectors.json` (its "about" only) copied again;
   `flashcard-transcript-31.json` added; every other copied fixture the same bytes at c5754036 but `native-store.json`,
   which is the native store's later copy (Android's is ahead of iOS main's).
5. `tools/money-vectors`, `tools/tap-vectors` and `tools/seed-order-vectors` run again: only their source line moved.
6. Conformance: `lib/flashcard-card.js` refreshed from iOS's at c5754036 (2.3, 3.0 and 3.1 by `version`); the card flow
   run for each of the three, the load's second sheet ("Tap the card again.") counted, and no mint request while a card
   session is open (the pickup order; a payment with `hold` is the page's one exception); the fake host answers each
   Ecash ID by its index and records `ids`, and a several-IDs flow pushes `_cashuIdHeard`.

The rest of the page's new card flows (NOT ON THE CARD YET with TRY AGAIN and LATER, the simple card's three taps, a
stranger's load with the PIN first, the change pickup between two tills) and the tap animations are page logic that asks
no new bridge action: iOS's own suites run them (tests/flashcard-not-yet-pin.js, flashcard-pickup.js,
flashcard-setup-holds.js); conformance holds the native side they rest on (the card session, the gate, the sheet's
order against the mint).

Left for later: `lib/mint.js`'s `FOXY_MINT_CODES` (iOS's fake mint answering refusals in the new NUT error tables) is
not ported; the refusal suites are page logic iOS runs, and nothing native reads a mint's codes.

## The re-pin before this one (written 2026-11-21, kept)

Android was pinned to iOS main at 2dd2b216. iOS was about to ship **build 2** from `b28/build2` (2a3383df on
2026-11-21), which carries main (b84eb130: card 3.0, b21/seed-claim, mint codes, HISTORY), b22/ecash-ids (several Ecash
IDs) and b23/card-hold-times (SheetClock); b23/review-fixes, b24/tap-animations and b26/first-load-sets add nothing
native beyond SheetClock. Every native (Swift) change from the pin to those branches, from
`git log --stat 2dd2b216..<branch> -- Foxy/ FoxyTests/ tools/nativetests/`, and where Android stands
(branch `catch-up-build2`, 2026-11-21):

| iOS commit | What | Android |
|---|---|---|
| 34c5ee64 | `CardGate.chosen` takes software 3.0 (03 and any minor, `majorThree`), the same 36 instructions; `CardGateVersionTests` | **ported**: `CardGate.MAJOR_THREE`, `CardGateVersionTest`, `CardGateTest`'s two lines, `CardGate30ReplayTest` (the fixtures below), conformance `lib/card-host.js` and `harness.test.js` |
| 1da57312, 2e8f8a00, 0376e4b1 | the counter files' record written ahead (b21/seed-claim, android-2 M2); the sweep's hole rule narrowed; the test hooks in every build | **ported** (1da57312 ahead of the pin, 23c8cbb); 2e8f8a00's narrower hole (no event of this build from the older build's first on) and `FOXY_SEED_SWEEP_SEED` in `SeedOrderSweepTest`; 0376e4b1 is comments and hook placement only (Kotlin has no `#if`) |
| 94ad8e11 | the card sheet's one line in a test build (SheetClock, wired into `NFCCardLink`) | **ported**: `flashcard/SheetClock.kt`, `NfcCardLink(clocked)`, `CardSheet.whenGone`; `SheetClockTest`. Android's moments are in docs/ANDROID-MAPPING.md |
| 29f02f26 | several Ecash IDs: an `index` on every Ecash ID action, `ids` on `cashuIdInboxOpen`, `_cashuIdArrived(body, index)`, `_cashuIdHeard` | **built already** (Android's native side was the model; the contract has `index` and `ids`); `_cashuIdHeard` added to contract.json marked `nextPin` |
| 271896e6, 1761fd6b | the inbox builds REQ keys lazily, CLOSED/NOTICE to its own CLOSE keeps the relay, a filler REQ is no ID heard, wiping | **ported** (b22/id-inbox-lazy, 80ac404, merged) |
| (none) | the tag's address (CardAddress.swift, CardTag.swift) and FieldLog's keep rules | no change since the pin (d7a00a41, 95de5c27, 2cafe445 are in it; Android has `CardAddress.kt`, `RotatingTag.kt`); FieldLog's `[foxy] network:` and `[foxy] app:` kept in every build, which Android had missed, **ported** |

No bridge action is added or removed: the build-2 page (`b28/build2` Web/) asks exactly the contract's actions, and its
one new push is `_cashuIdHeard`.

Fixtures copied ahead of the pin from iOS main b84eb130 (the same bytes on b23 and b28; fixtures/README.md):
`flashcard-transcript-30.json`, `cashucard-vectors-30.json`, `flashcard-counts-23.json`. Not copied:
`flashcard-transcript-keys-30.json` (the simulated card's scalars; nothing native reads it).

### The steps, as written before build 2 was final

1. `tools/sync-core.sh <final 40-char commit> ~/Desktop/Foxy`, then `tools/verify-core.sh`.
2. `git -C ~/Desktop/Foxy log --stat 2a3383df..<final> -- Foxy/ FoxyTests/ tools/nativetests/`: anything native after
   2a3383df is ported first (none was, at the time of writing).
3. contract.json: take `nextPin` off `_cashuIdHeard` and move its two refs to the final lines; move every other ref
   that moved (`FOXY_IOS_REF=~/Desktop/Foxy npm test` in conformance names each one); `node conformance/tools/contract-table.js
   --write`, and in docs/BRIDGE.md drop the sentence about the one `nextPin` entry.
4. `cmp` the three 3.0 fixtures with the final commit's `tests/fixtures` (recopy and rehash in fixtures/README.md if
   they moved); recopy `card-gate-flows.json` if iOS recorded it again.
5. Regenerate `tools/money-vectors` and `tools/tap-vectors`.
6. Conformance for the new page: the card model (`lib/flashcard-card.js`) answers as 3.0 where a flow asks (iOS
   `tests/flashcard-model-30.js`, `version: '3.0'`), the flows' words that moved (`flows-card.test.js`), the several-IDs
   screens (`_cashuIdHeard` is then pushed into a page that defines it), and `lib/mint.js`'s `FOXY_MINT_CODES` (optional).
7. `./gradlew` unit tests, lint, debug build; conformance; a word scan of the diff.

The sections below are the branch-by-branch reading of 2026-11-20, kept for what each needs beyond the page bytes.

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

(Items 1 to 3 and 4's gate half are done ahead of the pin on `catch-up-build2`, above.)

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

- **M2, ported ahead of the pin** (review 2026-11-20 android-2, M2). iOS b21/seed-claim (1da57312, reviewed READY)
  writes the counter files' record ahead of every write of them and a claim's record before its bring-back; Android
  carries it already (`CounterStore.precedeRecordLocked`, `AtomicWrite`'s `beforeRename`, `claimLocked`;
  docs/SEED-ADOPT-ORDER.md), with iOS's `SeedOrderSweepTests` in `SeedOrderSweepTest`. When b21/seed-claim reaches
  main, the re-pin brings its page and docs only: check `git diff <pin>...<main> -- Foxy/Keychain/CounterStore.swift`
  against what was ported from 1da57312, and run the differential again if it moved.
- **Beta reports**: `betaReports` is the contract's stub (`beta: false`), and `window.__foxyLaunch.beta` is false on
  every Android build (web/LaunchFacts.kt; the build refuses `-Pfoxy.beta=true`). A closed-testing build that sends
  reports needs iOS's `Foxy/Debug/BetaReports.swift` ported first (the queue, the notice's "seen", the collector's onion
  set at ae73065e), and only then `BuildConfig.BETA` true with `betaSeen` from that store.
