# Test fixtures from the iOS app

Copied unchanged from getfoxy/iOS at `5581c963dd29b28ebec547473ada532873d49a77`,
`tests/fixtures/`; the same bytes at `ca41d6c9d25e306dc553a4861b3e0c4d5cd17fc8`,
the commit in `core/PIN` (`d0deb8bb`, iOS build 4: the same bytes, but for the two files whose rows say so; and at
`34b338a6681d0ee9dee97a2e5243cc33d2fcc806` and `e35eacf7f9941f9a00b611d0a580d08d6defb426` before it), except where a row names its own commit:

| File | What | Made by (in the iOS repo) |
|---|---|---|
| `nut13-vectors.json` | the NUT-13 spec's vectors (cashubtc/nuts tests/13-tests.md) | by hand from the spec |
| `nut13-cross.json` | the bundled cashu-ts's own secrets and blinding factors for random mnemonics, both keyset versions, counters at the edges | `tools/gen-nut13-cross.js` |
| `card-owner-vectors.json` (sha256 `597b0256…0034923cb22`, copied at `ca41d6c9d25e306dc553a4861b3e0c4d5cd17fc8`) | a Cashu Card's owner key for three seeds and cards (scalar, public key, under "CashuCard/owner"), a signature by it for each of the seven labels, and the reduction mod P-256's n at its edges, all worked out with Node's own crypto | `tools/gen-card-owner-vectors.js` |
| `animated-qr.json` (sha256 `2e281d15…fe752c9`) | animated QR frames (UR `ur:bytes`, fountain-coded) for six tokens, the fragments 289 mixed frames hold, and two CRC-32s, all made by `@gandlaf21/bc-ur` 1.1.12, the library cashu.me draws its animated codes with | `tests/fixtures/animated-qr-generate.js` |
| `card-gate-flows.json` (sha256 `eb2d3052…84dd`, copied at `ab276d8b`, iOS Build 31, recorded again with a card's record kept at GET_INFO (iOS 54796586). Before it, `117bd2b8…ec5a`, copied at `d0deb8bb`, iOS build 4, recorded with the phone's nonce (a step `nonce`, before each tap's AUTH) and the card's real proof over it. Before it, `a8965068…6a34240`, copied at `b377babd`, iOS build 3 (`b30/final`), recorded again by iOS 8e70e8d6 and 0816f78b with 3.1 cards: a step `ownerKey` (this phone's owner key for a card, as cardOwnerKey answered it) before each claim, and the attack flows at a rate of 9,700. Before it, `d5aaad7f…514c1844`, copied at `c5754036bc483bb23bf737cb0e74062ae6a1aca0`, build 2, recorded again with card software 3.1's waits and the pickup order, iOS ccce61fc) | the page's own card taps (a Cashu Card of 2.3 since Build 27), step by step: every yes the page asked for (`cardOwnerApprove`), every card session, the card's answers the owner key's rule reads (its key, its limits, its record, the owner's grant) and every owner's signature asked, with whether iOS's rule signs it; thirteen flows (WITHDRAW, RENEW, SWAP, RESET, TRANSFER and the rest, and ATTACKS) | the node suites run with `FOXY_GATE_RECORD` (`tests/flashcard-gate.js`), the rule's model in `tests/harness.js` (`cardGate`) held to the Swift by `FoxyTests/CardGateReplayTests.swift` |
| `card-rate-vectors.json` (sha256 `7db2452b…bfec98892430f`, the same bytes as iOS build 3 at `b377babd` (`b30/final`); first copied from iOS build 3's working tree, b30/postfix-native at 59903a56 before it was committed, for AND-H10: recorded with pegs that hold the card's figures as the keeper's, `held`. Before it, copied at `691082903a9bee6b25d14a5ec2750633d5325be4`, build 2.1, recorded by iOS 64b732e3; first copied at f54e2b2a, b19/rate10) | the card rate rule's cases ("10% everywhere", 2026-11-19, 10% of the price either way): 23,230 set-limits under every mix of what the card said, the yeses, a lift kept, the pegs and the rate agreed, with how the owner key signs each (a lift, unasked, a put-back, a yes, or not at all); six cases of whether a card's own rate is taken as agreed with the pegs this full; twenty-four of what a SET_LIMIT_PIN and a RESET_CARD answered 9000 may do (half with a peg already kept for the card); and seven yeses refused | `node tests/flashcard-rate-ten.js --record`, from the page's model; replayed by `NUT13Tests` on iOS and `CardRateVectorsTest` here |
| `nip44.vectors.json` (sha256 `269ed0f6…3ce25040`, copied at `8df0bb19992cceda44d04e947bce211e1415975e`) | the NIP-44 reference vectors (paulmillr/nip44 `nip44.vectors.json`, the file and hash NIP-44 itself names): conversation keys, message keys, padding, encrypt/decrypt and the long messages, valid and invalid | paulmillr/nip44's own file, unchanged (its sha256 is the one NIP-44 names) |

`qr-claim-note.json` (sha256 `e2c51678…3053337c`) is iOS's `tests/fixtures/qr-claim/note.json` at `ab276d8b` (Build 31):
a printed-code note's worked example (the day's box, its secret b, the inner layer P, and note Q's event with its work
commitment, work hash and work bits). `QrBoxTest` holds the Kotlin stamp to it, as `FoxyTests/QrBoxTests.swift` does.

Five more from iOS's `tests/fixtures/` at `9c904b80` (Build 34; the same bytes at `fe25a351`, the final Build 34, at `d149cb04`, Build 34 with the second outside audit's fixes, and at `803dbb05`, Build 34 with the third outside audit's fixes, the commit in `core/PIN`), copied unchanged for the phases
of the Build 34 catch-up that will read them (docs/NEXT-PIN.md); no test reads them yet:
`foxy-seal-v1.json` (sha256 `645742e4…567c8a88`), FoxySeal v1's seals and refusals (test keys only), and
`help-team-vectors.json` (sha256 `3c4b0627…54673423`), the team's signed answers and their refusals, which
`FoxyTests/HelpTeamTests.swift` holds FoxySeal.swift and HelpTeam.swift to; `problem-vectors.json` (sha256
`f974e19c…96b3b7bc`), report bodies ProblemReports.check takes or refuses; `reply-plain-vectors.json` (sha256
`39104098…36cbae20`), a team reply's text made plain (all four for REPORT A PROBLEM, P3); and `something-new-next.json`
(sha256 `b130d429…41a70ea1`), the page's `next` for an Ecash ID listen (cashuIdInboxOpen, SOMETHING NEW, P4).

`cashu-id-vectors.json` (sha256 `2046537e…43c8fde7`) is copied unchanged from iOS's `tests/fixtures/` at the commit in
`core/PIN` (7df1ac05, build 3, the same bytes as at b377babd, the same bytes as at 69108290, the same bytes as at c5754036; only its "about" changed since the Ecash ID build's copy): NUT-28's own vectors (cashubtc/nuts tests/28-tests.md) and
Foxy's, worked out by the iOS harness's BigInt arithmetic, which shares no code
with libsecp256k1: the ID, delivery, paying and recovery keys of one phrase,
several IDs' keys and strings, a one-time key both ways, the payer's tag, a
payment's base, and the drop and ANY WALLET keys. `CashuIDTest` holds the
Kotlin to every one, as `FoxyTests/CashuIDTests.swift` does.

Two more from the iOS tree at `ca41d6c9d25e306dc553a4861b3e0c4d5cd17fc8` (Build 27), copied unchanged:
`cashucard-owner-c.json` (sha256 `ca365a3e…6e89d5`), the card program's own vector for the card's c from
the owner's words (s, the envelope sealed to the PIN key, its check, c at n = 1), held by `CardOwnerCTest`; and
`cashucard-owner-proofs.json` (sha256 `f91bb22a…59ac9`), the Cashu Card's twenty proofs its applet accepted, held by
`CardOwnerTest`.

One file from the card's own repository (Foxy's 1.x card, kept for its history; no test reads it since Build 27), getfoxy/card at
`88840aaea8b2c55ac1b6588d82818dfd2326008e`, `spec/vectors/owner.json`, copied
unchanged as `card-owner-proofs.json` (sha256 `bfbac2d9…9db099fc`): an owner
key and nine proofs the card's applet accepted (written by
`applet/src/test/java/me/flashapp/cashu/CashuAppletTest.java`
`testWriteOwnerVectors`), one for each label the card verifies, `lock` and
`tag` among them.

`NUT13Test` checks the Kotlin derivation against both NUT-13 files, as
`FoxyTests/NUT13Tests.swift` does. `AnimatedQRReaderTest` checks the Kotlin
reader against `animated-qr.json`, as `FoxyTests/AnimatedQRTests.swift` does,
and the instrumented `QrDecodeTest` draws its frames as QR codes and reads them
back through zxing-cpp, the decoder the camera uses.

`CardOwnerGateTest` replays `card-gate-flows.json` through the Kotlin rule
(bridge/CardOwnerGate.kt), as `FoxyTests/CardGateReplayTests.swift` replays it
through the Swift: every signature allowed or refused as on iOS.

`NostrCryptoTest` replays `nip44.vectors.json` byte for byte, as
`FoxyTests/NostrCryptoTests.swift` does, and its three long messages too, and
checks the file's sha256 is the one NIP-44 names.

`CardOwnerTest` and `SeedActionsTest` check the owner key and its
signatures against `card-owner-vectors.json`, as `FoxyTests/NUT13Tests.swift`
and `FoxyTests/SeedActionsTests.swift` do, and against `card-owner-proofs.json`:
the message the phone signs is the one the card verified, and `lock` and `tag`
are labels the phone refuses.

One file made from the iOS code itself rather than copied:
`tap-vectors.json`, written by `tools/tap-vectors/generate.sh` from
getfoxy/iOS's `Foxy/Bluetooth/TapCrypto.swift`, `TapSession.swift` and
`TapProtocol.swift` at the commit in `core/PIN` (read with `git show`, compiled
with `swiftc` against CryptoKit on macOS). `FoxyTests/TapCryptoTests.swift` and
`TapSessionTests.swift` run on random keys and carry no fixed bytes, so the
generator seeds the session's private key and nonce (one mechanical change to
`TapSession.swift`, made and checked by the script) and writes down what the
iOS code does: the derived doors, X25519 (RFC 7748's vector, and the
small-order points CryptoKit refuses), the commitment, the transcript at
versions 2 to 4, the keys and the code, sealing, padding, the first version's
code, and five whole conversations with every frame each side wrote and every
answer each side gave (above 8 KB a frame is pinned by its length and
SHA-256). `TapVectorsTest` replays all of it byte for byte;
`tools/tap-vectors/generate.sh <ios-clone> --check` says whether the file is
still what the iOS code writes.

`money-vectors.json`, written by `tools/money-vectors/generate.sh` from
getfoxy/iOS's own `Foxy/Keychain/CounterRules.swift`, the `RestoreWindow` enum of
`SeedCandidates.swift` and NUT13.swift's `keysetVersion` and `derivationIndex`
at the commit in `core/PIN` (7df1ac05, build 3, the same bytes as at b377babd, the same bytes as at 69108290, build 2.1: none of the three changed since 2dd2b216, b19/money's rules and the tie rule
iOS took from Android in 46263506), unchanged, compiled with a driver of
Android's (`tools/money-vectors/Vectors.swift`) over one fixed pseudorandom
stream: 301 cases of the page's counters merged by slot and capped
(`countersBySlot`), 400 of what seedAdopt raises the counters and the reach to
(`adoptedCounters`, with and without the page's proved counters) and 1,500 of
the saved seed's and typed words' restore windows at next = max(counter, reach).
`MoneyVectorsTest` replays them; `generate.sh <ios-clone> --check` says whether
the file is still what the iOS code writes. iOS keeps a copy of this file as its own
`tests/fixtures/money-vectors.json` and replays it in `FoxyTests/MoneyVectorsTests.swift`.

`money-ties.json` (sha256 `7831cc2f…6076ce46`) is copied unchanged from iOS's `tests/fixtures/` at the commit in
`core/PIN` (written by its `tools/gen-money-ties.js`): `countersBySlot` where two ids of one slot tie, by Android's
rule (the smaller id is kept; at the 256 cap the highest values, then the smaller ids), which iOS took in 46263506.
`MoneyVectorsTest` replays every case, repeats the 256-cap tie 200 times with the pairs in either order, and holds
`raiseReach` at its cap to the smaller id, as `FoxyTests/MoneyVectorsTests.swift` does.

`native-store.json` (at iOS build 4 d0deb8bb its `free` list is the same as iOS's, 22 actions; the file has Android's own modes and steps on top of iOS's launch cases; sha256 `6b25437c…cd76f37d`; the two NAME CARD free actions of iOS build 3 at b377babd added) comes from the iOS tree with
the native store work (`tests/fixtures/native-store.json`, not yet at a commit
`core/PIN` names), copied unchanged: the page's free actions, and every launch
decision of the native store as what was found and the plan made of it.
`StoreStagesTest` holds `webstore/StoreStages.kt` to every launch case, as
`FoxyTests/StoreStagesTests.swift` does, and `StoreGateTest` holds
`webstore/StoreGate.kt` to every gate case, as `FoxyTests/StoreGateTests.swift`
does.

`store-page.json` is Android's own: one page load of a page that uses the
native store, in mode 2. Its `posted` messages are what iOS's `Web/foxy-store.js`
(after the pinned commit) posts through Android's shim for its `pageScript`,
recorded once; `conformance/test/store-page.test.js` checks the real
`foxy-store.js` still posts exactly them and that the pushes in it do in the
page what they say, and `StorePageTest` checks the bridge fed those messages
emits exactly those pushes and that `StoreScript` makes exactly its `storeJs`.

`native-rules.json` (sha256 `a5259085…a660b0f4`) is copied unchanged from iOS's `tests/fixtures/` at the commit in
`core/PIN`: the rules the page and native share. Android reads its `adoptBeforeWrite`, seedAdopt's refusals known to
come before the vault's write, word for word, which the page alone takes as "nothing replaced" (iOS round 3, H1-bis):
`SeedAdoptOrderTest` holds `SeedActions.ADOPT_REFUSED_BEFORE_WRITE` to it in order, as `FoxyTests/NativeRulesTests.swift`
holds the Swift.

`keychain-not-written.json` is Android's own: seedAdopt's refusal when the vault would not answer before its write, one
per reason `SeedVault` gives a read that failed. `KeychainNothingWrittenTest` takes the reasons from `SeedVault.kt` and
holds the file to what the vault says now and each answer to the page's own `KEYCHAIN_DID_NOT_ANSWER` rule, read from
the pinned page; `conformance/test/seed-adopt.test.js` plays each against the page, which must tell the person the words
were not saved and mark nothing (review 2026-11-20 android-2, L1).

`seed-order-vectors.json`, written by `tools/seed-order-vectors/generate.sh` from getfoxy/iOS's own
`Foxy/Keychain/CounterStore.swift` and `CounterRules.swift` at the commit in `core/PIN`, compiled unchanged with stand-ins
for what `belongTo(tag:)` never reaches: 976 folders (a record of each kind naming some of the files, those files set
aside untagged before, at and far past the record's time, tagged or `unknown`, other set-asides, files written again
after the record, a reach) and what iOS's `belongTo` came to with each (refusal, counter, index, reach, the record's tag,
the names). `SeedOrderVectorsTest` builds each folder again and holds Android's `belongTo` to the same. Not compared byte
for byte: a fingerprint holds a file's time, so generate.sh is run again at a re-pin rather than checked.

Three from the iOS tree at `b84eb1307ded974f80df1b5df69cc43dc145a98a` (main, card software 3.0), copied unchanged ahead of
the build-2 re-pin (the first two the same bytes at c5754036, the third copied again there), and held by
`CardGate30ReplayTest`: `flashcard-transcript-30.json` (sha256 `7862a7bd…065560aebb1aa`, copied again at build 2.1's pin 69108290,
where iOS f0bfc7b2 recorded it from Island Bitcoin's 3.0, chip-3.0-ib with D228: byte 55 of GET_INFO P1 = 4 is F7, the wait on
every payment clear), the 3.0 applet's own recording (first the card repository's merge-3.0 bbd283c `spec/vectors/transcript.json`); `cashucard-vectors-30.json` (sha256
`14d5e344…2a58dd66`), the card libraries' 832 shared vectors for 3.0 (the exchanges a receiver sends or reads, and the
rotating tag's three addresses); and `flashcard-counts-23.json` (sha256 `89eb2578…`, copied again at `d0deb8bb`, iOS build 4: one more byte of the set-up's counts; before it `eaec3471…97ffc1a3`, copied at the build-2 pin c5754036, after the card's
own work at set-up and the PIN first for SEND > FOXY CARD), what the page says to a
2.3 card in its common flows, command by command (iOS `tests/flashcard-counts.js`).

`flashcard-transcript-31.json` (sha256 `dc2c139f…a0a7dd78f60f6b`) is copied unchanged from iOS's `tests/fixtures/` at the commit
in `core/PIN` (7df1ac05, build 3, the same bytes as at b377babd, the same bytes as at 69108290, build 2.1; recorded again by iOS f0bfc7b2 from card-3.1-on-ib, 3.1 merged onto D228, GET_INFO's byte 55
F7): the 3.1 applet's own recording (first the card repository's wait-per-second branch
`spec/vectors/transcript.json`, 855 exchanges), which `CardGate30ReplayTest` replays as it does 3.0's: the answer 03 01
chosen, every command one the gate carries but the card repository's own test commands, every GET_INFO one of the
lengths the owner key's rule reads.

`delivery-bodies.json` (sha256 `60cf65bf…26cf82dd`) is copied unchanged from iOS's `tests/fixtures/` at b377babd (build 3, made by
b8fa6955): every `onionPost` and `nostrSend` body the page sent in the node suites (tests/harness.js, `FOXY_DELIVERY_CAPTURE`).
`DeliveryRulesTest` sends every one through the delivery rules, as `FoxyTests/DeliveryRulesTests.swift` does.
