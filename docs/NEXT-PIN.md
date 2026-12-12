# The Build 34 catch-up (android-b34): the re-pin, and what each iOS change needs

Target: iOS **Build 34** with the third outside audit's fixes, `b34/merge5` at **803dbb05**
(`803dbb059adec32b0b0a8f109eb99f60ba493542`; its Web/ is f4c11671's), local only when this pin was taken: it is not on
getfoxy/iOS yet, so CI (which fetches the pinned commit) cannot pass until it is pushed there. Before it, Android was pinned to
Build 34 after the second outside audit, **d149cb04** (ab34/r3-repin), to the final Build 34 before that audit, **fe25a351**
(ab34/repin2), to an earlier Build 34, **9c904b80** (ab34/repin), and before that to the released Build 31, **101c8577**.
The plan is Local/reports/android/PLAN-catchup-b34.md (phases P1 re-pin, P2a harden, P2b quote keys, P2c one price, P2d
small, then, after its appendix, repin2, P3 REPORT A PROBLEM, P4 SOMETHING NEW, native ops).

Status: **done** (here, with its test), **had** (Android had it, or the page brings it), **LATER (Pn)** (not built yet;
the phase of the plan that builds it), **n/a** (nothing on Android matches).

## The re-pin to 803dbb05 (Build 34 after outside audit #3; repin5, ab34/r3-repin5)

- `tools/sync-core.sh 803dbb059adec32b0b0a8f109eb99f60ba493542 <ios clone>`, `tools/verify-core.sh`: 66 files, page hash
  `ff1958c5…b1213d` (`a0848c9e…f409e6aa57` at d149cb04). 37 files changed: foxy-legal.js, foxy-wallet.js, index.html and the
  34 language packs (one line each: SOMETHING NEW's shorter note). core/PIN's `repo=` set back to the https address by hand.
- contract.json: refs moved by git's line mapping (`git diff -U0 d149cb04 803dbb05`, each token checked on its new line):
  363 moved, 372 unchanged, none lost. Eleven sit on changed lines and still hold their token: five on index.html's line 401
  (the page's one line), `inboxOpen`'s NostrInbox range and `inboxClose`'s TorService range, and four ranges that grew around
  inserted lines (LogRedaction `secrets`, `presentScanner`, `startPreview`, OnionPost `Failure`); each end checked by hand
  (review of repin5). `inboxOpen`'s range keeps the shape it had at d149cb04 (from a doc comment to inside `took`). 735 refs, every one checked with FOXY_IOS_REF against 803dbb05. No new op, push or
  global: still 112 actions, 41 pushes and reads, 18 globals and scripts, 173 entries. docs/BRIDGE.md's table made again
  (`contract-table.js --write`), its pin sentence by hand. The fake host needed nothing new.
- Fixtures: none Android copies changed at iOS (`tests/fixtures` is the same at both). Money, tap and seed-order vectors
  made again (only their source line moved). app/art/NOTICE.md and the fixtures README name the new pin (no art changed).
- **The privacy text and SOMETHING NEW's note are platform-aware now** (iOS cb18bc73, a48b96f8): foxy-legal.js `noDiagnostics`
  leaves out every block naming SHARE DIAGNOSTICS, and 26x-something-new.js `newRow` drops "Apple and our server only learn
  that this is on.", where the phone says `window.FoxyPlatform` "android", or says none and its user agent holds "Android".
  **Android sets no FoxyPlatform** (web/LaunchFacts.kt sets only `__foxyLaunch`) and leaves the WebView's own user agent
  ("Mozilla/5.0 (Linux; Android …; wv) …"), so the page knows by the user agent, as 26f-flashcard.js `fcSheetWaitMs` has
  known since Build 32. Nothing added: a FoxyPlatform global would be a contract entry with no iOS ref and change nothing a
  phone shows. WebHostTest `theWebViewKeepsItsOwnUserAgentSoThePageKnowsItIsOnAndroid` holds both (no `userAgentString` set,
  no `FoxyPlatform` anywhere in the sources). conformance/test/flows-platform-text.test.js plays the page under an Android
  WebView's user agent (`page.js` `ANDROID_UA`, the new `userAgent` option of page.js and session.js): the privacy text has
  no "Diagnostics from the app" and no SHARE DIAGNOSTICS (the chat's opt-out and REPORT A PROBLEM still there), SOMETHING
  NEW's note is the short line (all 34 packs carry it), and the menu has no diagnostics rows (the stub's `beta: false`); under
  jsdom's own user agent (iOS) every block is shown, and FoxyPlatform "ios" wins over an Android user agent. The Android
  cases fail on the d149cb04 page ("no opt-out by a row Android does not have").
- **PagePasteGuard is iOS's again byte for byte.** iOS took Android's numbered-entity lines (bc606d5f, 98e7c98b): iOS's
  `script` at 803dbb05, its ten interpolations written @LIST@ … @LABEL@ and Swift's escapes read, hashes to
  `70f522ae…a69b32`, the SHA PagePasteGuardTest pins. The test and PagePasteGuard.kt now name it iOS's at 803dbb05.
- **Native port: a log line read as it shows** (iOS 3a4b785b, LogRedaction.swift `plainForm`): `FieldLog.plainForm` (NFKC,
  then every `\p{Cf}` character out; an ASCII line returned as it is) runs before the phrase and key rules, so a phrase with
  a zero-width space in each word, a fullwidth phrase, or an nsec with U+200B, U+2060, a tag character or U+FEFF after its
  `nsec1` is taken out. On the log's own thread (`take`), never on launch, pay or receive. OutsideAudit3ScrubTest
  `ios3a4b785b_*` (three fail at 845d478: the line kept whole; `anOrdinaryLineStaysAsItIs` holds the fast path).

- Checks at 3f4ad52 (JDK 17, `--max-workers=2`, no emulator: nothing here is on launch, pay or receive; the log's fold runs on
  its own thread): verify-core OK (66 files, `ff1958c5…b1213d`); conformance `npm test` with FOXY_IOS_REF 236 tests, 234
  passed, 2 skipped (jsdom), 0 failed, coverage passed; `contract-table.js --check` OK; Gradle `testDebugUnitTest lintDebug
  assembleDebug assembleDebugAndroidTest` green (2,625 unit tests, 9 skipped, 0 failed); tools/*.test.sh and *.test.js ok.

### Text on the page that is false on Android, at 803dbb05

Fixed by the page itself (above):
- foxy-legal.js:82, the diagnostics sentence ("Diagnostics from the app (TestFlight and App Store, …) … Each report also
  carries the Foxy build, iOS version, phone model … Turn diagnostics off with SHARE DIAGNOSTICS in the menu."): not shown.
- foxy-legal.js:96, "In the app, open the menu and turn off SHARE DIAGNOSTICS.": not shown.
- SOMETHING NEW's note, "… Apple and our server only learn that this is on.": the short line on Android.

Still false on Android (iOS's words; core/web is not edited here):
- foxy-legal.js:86, a problem report holds "the Foxy build, iOS version and phone model" (Android's says "other" for all
  three: ProblemFacts.info).
- foxy-legal.js:113, "The app's full privacy policy is here (github.com/getfoxy/iOS/blob/main/docs/PRIVACY.md)": Android's
  is getfoxy/android's docs/PRIVACY.md.
- SOMETHING NEW's short note, "Foxy checks your mints every 6 hours": true while Foxy's page is alive in the background; a
  check with no page alive (D2) looks only at the Ecash ID's relay, not the mints.
- foxy-legal.js:106, "We can't find chat questions or diagnostics that came from you": true, but the last mention of
  diagnostics on Android (review of repin5).
- "Face ID" in the PIN and till words (build/app/10-pin.js, 26m-till.js; 37 times in index.html): Android shows its own
  screen-lock prompt.
- Under "While Foxy is in beta", "We collect a little to make Foxy better:" now heads only the chat's questions on Android:
  true, if thin.

### Every native iOS change from d149cb04 to 803dbb05, and where Android stands

Read from `git diff d149cb04 803dbb05 -- Foxy/` (16 Swift files). Most are iOS taking Android's outside audit #3 fixes.

| iOS | What | Android |
|---|---|---|
| SomethingNew.swift `lookReqs(k, day:, tag:)` (cfce07c8, IOS-H1) | the look's REQs only under the seed they were kept under | **had** (r3-new, AND-H4: `lookAsks` in IOS-H1's fixed form) |
| SomethingNewRules `pageLooks`, SomethingNewWake (9044dd7b, IOS-M2) | the page's look starts only while it is kept quiet and Foxy away | **had** (r3-new, AND-H6: `ready` ends the run when `quietPage` was let go by `cameToFrontDuringRun`) |
| TorService.swift CLOSECIRCUIT waits (9a91fac9, IOS-M1) | SETCONF, DEL_ONION, SETEVENTS, SIGNAL wait for CLOSECIRCUITs out | **n/a by design** (Tor.kt's one worker, jtorctl reads answers in order; as at d149cb04) |
| OnionSpacing `reportClaim` with the clock set back (64ee9b2f) | a batch "from the future" within 2 min waits | **had**, stricter: Android waits whatever the gap (M11); iOS waits only within 2 min |
| ProblemReports/HelpTeam `repeatsAKey` (64ee9b2f, the M1 mirror) | a report or answer naming a key twice is refused | **had**: ReportJson refuses a key named twice, at any depth (review M1 of P3) |
| FoxyBridge `pageBackground` → `endReplyWatch(nil)`; a watch's lookup and an answer only in front; answer claimed after its proof of work (64ee9b2f) | put away ends every watch; nothing posts from the background | **had** (r3-problem, AND-H3: `closeAll` from `letGo`, `host.inFront()` right before the post) |
| OnionPost `nothingReached`, OnionSpacing `giveBack` (bb7db2f1) | a claim given back when Tor did not take the post | **had** (r3-problem, M11) |
| ProblemReports `invisible` + `\p{Cf}`, 26x-help-chat.js `hcRefuse` (bb7db2f1) | every format character out before the secret check | **had** (review of r3-problem, L-2); the page part comes with the pin |
| NostrInbox `NostrEvent.verified(wrap)` (7f885fcf) | a wrap told read only once its signature checks | **had** (r3-new, AND-H5; IdInbox `wrapRead`) |
| Route.swift redirect scheme, port, userinfo (06dfee9e) | | **had** (r3-problem, M11: `Route.redirectProblem`) |
| PagePasteGuard.swift numbered entity (bc606d5f, 98e7c98b) | | **had**; the template is iOS's byte for byte again (above) |
| LogRedaction ncryptsec1, xprv and WIF shapes (3a4b785b) | | **had** (FieldLog `secrets`; WIF by its checksum, stricter than iOS's shape) |
| LogRedaction `plainForm` (3a4b785b) | a log line read in NFKC, format characters out, before redaction | **done here** (above) |
| CounterStore `p2pkQuoteUnreadable` (c7827b0b, e13ccb4d) | an unreadable quote index hands out no quote key, kept as written | **had** (r3-keys, M3) |
| FoxyBridge seed change → `cardApprovals.removeAll()`, `cardSeen` reset (2e8dd444) | | **had** (r3-keys, M2: CardOwnerGate) |
| FoxyBridge `presentScanner` and the camera pane refused in the background (2e8dd444) | | **had** (r3-ui, M8: WebHost's pane and scan, PlatformBridge) |
| SeedStore protection recorded after the protected copy is in (782062cc) | | **had** (r3-keys, M4) |
| FieldLog last-run record: tap and payment lines scrubbed outside Debug, read back on the log's queue, old rows cleaned (f4c11671) | | **had** (r3-lastrun): the same shapes and rules (`forLastRun`). Differences: iOS keeps "[foxy] pay steps:" and "[foxy] a request was paid" in every build, scrubbed; Android keeps them only in a debug build, whole (so never in a release) |

iOS's last-run rules Android lacks: none. One iOS gap the comparison shows: on TestFlight (not Debug, not the App Store) iOS
keeps `keepInTesting`'s lines ("[foxy] card", "[foxy] net:", keychain, seed) in the last-run record, and `lastRunScrubbed`
does not name them, so a card line's amount or a request's mint host may be kept whole there (by design for testers, but
not what the record's header promises); Android has no such channel
(`testing` is a debug build only, which keeps every line whole by design). Gaps iOS still shares from r3-problem: WIF in
ProblemReports `never`, and WebTransport in `noWebRTC`.

## The re-pin to d149cb04 (Build 34 after outside audit #2; r3-repin, ab34/r3-repin)

- `tools/sync-core.sh d149cb047bbb41f5ca7f781cb99a12ea0f932855 <ios clone>`, `tools/verify-core.sh`: 66 files, page hash
  `a0848c9e…f409e6aa57` (`bf3269c6…5eefea` at fe25a351). 39 files changed: foxy-wallet.js, index.html, foxy-tor-gate.js,
  foxy-legal.js, foxy-i18n.js and the 34 language packs. core/PIN's `repo=` set back to the https address by hand (the
  clone's remote is ssh).
- contract.json: refs moved by git's line mapping (`git diff -U0 fe25a351 d149cb04`, each token checked on its new line):
  360 moved, 363 unchanged, 8 found again by their token (five on index.html's line 401, which changed and still holds
  them; `somethingNew`'s `handle` and `inboxOpen`/`inboxClose`'s TorService ranges, whose ends were set by hand to the
  same functions), and `betaReports`' `case "tester"` ref removed (iOS took the case away). 735 refs, every one checked with
  FOXY_IOS_REF against d149cb04. Now 112 actions, 41 pushes and reads, 18 globals and scripts, 173 entries.
- New in the contract:
  - `somethingNew` op `lookDrop` (iOS 33c8587e, outside audit #2 H10): the page posts it as MY ECASH ID shows a new ID or a
    listed one again, only while the switch is on, never waited for (`newLookDrop`). iOS answers "ok" on or off and drops the
    kept look's next-day REQs (`lookNextDropped`). **Android: answered "ok" as iOS does, and (ab34/r3-new, outside audit #3
    AND-H7) the next day's REQs dropped too.** SomethingNewTest `lookDropIsAnsweredOkAndDropsTheNextDaysReqs`.
  - the push `_newLookEnd` (iOS 33c8587e, OPEN-H9 b, SomethingNewWake `cameToFrontDuringRun`): Foxy came to the front
    during the wake, the page's quiet time ends at once. Phase **P3 (ab34/r3-new, AND-H6)**: SomethingNewWake
    `cameToFrontDuringRun` pushes it (below).
  - `betaReports`: TESTER CODE and PAIR CODE are gone (iOS a8249ffd, 9054a6e3): no `code`, and the state has no `tester`,
    `pair`, `testerDays`, `pairDays` or `keepDays`. Android's stub answers the state of a build that keeps none
    (`{"beta":false,"on":false,"seen":false,"count":0,"addressed":false,"envelope":"","waiting":[]}`), so the page shows no
    SHARE DIAGNOSTICS row, DIAGNOSTICS screen or first-launch diagnostics paragraph (D5).
  - `price`: the page names only "flash" now (iOS 9ada0268): the round is judged against the market walk's own answer, so
    mempool and Kraken are not asked a second time; both hosts still serve all three.
- The fake host (conformance/lib/host.js) answers `somethingNew` `lookDrop` "ok" on or off and counts it (`host.lookDrops`).
  conformance/test/flows-look-drop.test.js plays it on the iOS host and on P3 (Android): MY ECASH ID posts lookDrop for a new
  ID and for one shown again while on, nothing while off (fails before host.js: "unknown op"); and `_newLookEnd` pushed during
  a run ends `_newLooking()` at once on the iOS host while the run still answers.
- flows-one-price.test.js: the two "Flash's figure is the one shown" flows asked for two market answers (the walk's and the
  round's own mempool/Kraken); at d149cb04 the walk's one is the check, so they now hold that only "flash" is asked by name.
- Native port (parity, not in outside audit #3): the price walk follows no redirect (iOS 9ada0268, FoxyBridge.swift
  `PriceWalk`, `redirects: false`). NetBridge `PriceWalk` sends `followRedirects = false`; NetBridgeTest
  `thePriceWalkFollowsNoRedirect` (fails at 4fd3538).
- Fixtures: none Android copies changed at iOS. Money, tap and seed-order vectors made again (only their source line moved).
  app/art/NOTICE.md and the fixtures README name the new pin (no art changed).
- docs/BRIDGE.md's table made again (`contract-table.js --write`), its counts paragraph by hand.

### Text on the page that is false on Android at d149cb04

core/web is a byte copy of iOS's Web/, so none of this is edited here: iOS needs a platform-aware wording first.
- **core/web/foxy-legal.js:82** (the in-app Privacy text the page shows with `legalShow`; iOS 9054a6e3): "Diagnostics from the app
  (TestFlight and App Store, on after a notice at first launch): how long steps take and whether they worked, …" and, at its
  end, "Turn diagnostics off with SHARE DIAGNOSTICS in the menu." Android keeps and sends no diagnostics (D5), shows no
  first-launch notice for them and has no SHARE DIAGNOSTICS row. (At fe25a351 it said "From beta builds of the app
  (TestFlight only)", which did not name Android but did not claim it either.)
- **core/web/foxy-legal.js:96** (under "You can opt out at any time"): "In the app, open the menu and turn off SHARE
  DIAGNOSTICS." No such row on Android.
- Already in the text before this pin, also not true of Android: foxy-legal.js:82 "Each report also carries the Foxy build,
  iOS version, phone model, …"; foxy-legal.js:86 (a problem report holds) "the Foxy build, iOS version and phone model"
  (Android's report says "other" for all three: ProblemFacts.info); foxy-legal.js:113 "The app's full privacy policy is here
  (github.com/getfoxy/iOS/blob/main/docs/PRIVACY.md)".
- Also older than this pin (review of r3-repin): SOMETHING NEW's switch note (iOS build/app/26x-something-new.js:17, in
  index.html) "Foxy checks your mints every 6 hours … Apple and our server only learn that this is on.": Android has no push
  and no server (D8), and a check with no page alive looks only at the Ecash ID's relay, not the mints. "Face ID" in the PIN and
  till words (build/app/10-pin.js, 26m-till.js) is iOS's name where Android shows its own screen-lock prompt.
- Not false on Android: the first-launch paragraph (foxy-tor-gate.js:2060, "Foxy sends us diagnostics … Share diagnostics")
  and the SHARE DIAGNOSTICS / DIAGNOSTICS rows and screen (index.html) show only where `betaReports` answers `beta: true`;
  Android's stub answers false. foxy-legal.js:106 ("We can't find chat questions or diagnostics that came from you") is true.

### Every native iOS change from fe25a351 to d149cb04, and where Android stands

Read from `git diff fe25a351 d149cb04 -- Foxy/` (15 Swift files). The page calls one new op (`somethingNew` `lookDrop`) and
native pushes one new global (`_newLookEnd`). Owners for outside audit #3 (VERIFY-FIX-r3-android.md): **r3-new** (AND-H4 to
H7, M6, M10's SOMETHING NEW parts), **r3-problem** (AND-H3, M1, M11, the network and REPORT A PROBLEM LOWs), **r3-keys**
(AND-H1, H2, M2 to M4, zeroising, API 29), **r3-ui** (M7 to M9, M10's tap parts, the UI LOWs); AND-H8 (docs/PRIVACY.md) is
the FOXY writer's.

| iOS | What | Android |
|---|---|---|
| SomethingNew.swift `handle` "lookDrop", SomethingNewRules.swift `lookNextDropped` (33c8587e, H10) | a new Ecash ID shown drops the next day's REQs | **done (r3-new, AND-H7)**: `lookDrop` → `lookNextDropped` |
| SomethingNewWake.swift `cameToFrontDuringRun`, FoxyBridge.swift `torResumed` → it, `_newLookEnd` (OPEN-H9 b) | Foxy at the front during a run gets its route back at once | **done (r3-new, AND-H6)**: FoxyApplication's activity start → `cameToFrontDuringRun`; `_newLookEnd` P3 |
| SomethingNewWake.swift `endNow(then:)`, `endRun` with a `then`, SomethingNewRules `parkWaitMost`/`parkWait`; FoxyApp.swift expiration completes the task after the park, `success: false` once expired (d5ef2319, e70616a6, b0a09ee9) | an early end finishes only once Tor has parked, bounded | **done (r3-new, AND-H6)**: `endNow` after the park (1.5 s, the deadline); onStopJob calls `endRun` at once |
| SomethingNewWake.swift `bringUpTor` after OrbotLink's answer (OPEN-H9 c) | Tor not started into Orbot's tunnel | **n/a**: Android has no Orbot link (Orbot "none", TorMachine) |
| SomethingNew.swift `seedTag`/`seedIs`, SomethingNewRules `Kept.seed`, `underSeed`, `lookReqs(_:day:tag:)`; FoxyWebView.swift StoreSeedTag sink → `seedIs`; FoxyBridge+CashuID.swift `cashuIdPlanHash(seed:)` (OPEN-H5, review R2) | what the look kept goes with a seed change; the plan hash names the seed | **done (r3-new, AND-H4)**, `lookAsks` in IOS-H1's fixed form |
| NostrEvent.swift `wrapFor`, NewPeek.swift `keysOf`/`wrapAsked` (M11) | a wrap counts only when p-tagged to the REQ's keys with its own id and signature | **done (r3-new, AND-H5)**; IdInbox's `wrapRead` checks the signature too (beyond iOS) |
| SomethingNew.swift push file (`withPush`, SomethingNewRules `Push`/`PushFile`/`pushMoved`), SomethingNewRules `relayAddress` (M12, bb67b4df) | iOS's push token and relay ledger out of backed-up storage; the relay's onion address | **n/a**: no push and no token on Android (D8) |
| FoxyBridge+Problem.swift `replyInFlight` by request id, `endReplyWatch`; FoxyBridge.swift `pageGone` → `endReplyWatch(nil)`; ProblemReports.swift `ReplyWatches.endAll` (dd1cdc61, NEW-H3, Medium #5a) | a reloaded or gone page ends every reply watch | **LATER (r3-problem, AND-H3)** |
| FoxyBridge+Problem.swift `replyClaim` right before the post (Medium #5b) | spacing claimed only once the lookup goes | **LATER (r3-problem, M11)** |
| ProblemReports.swift `invisible`, `holdsNever` on NFKC text (ad68611d, M1-M3) | the secret check reads text as a person sees it | **LATER (r3-problem, M11)** |
| ProblemReports.swift OnionSpacing `betaUnplanned`, `betaTried` → Bool (NEW-H1, H7); BetaReportsApp.swift `keepsReports`, plans only where it could send, `pageState` without codes; BetaReports.swift codes retired (a8249ffd, 717df6c2, 9054a6e3) | diagnostics on every iOS build; TESTER/PAIR CODE gone | **n/a** while beta reports stay stubbed (D5); the stub's state follows the new shape (above) |
| FoxySeal.swift HKDF-Expand counter an Int (81ff3977) | lengths 8,129 to 8,160 no longer trap | **had**: FoxySeal.kt `expand` counts with an Int (`i.toByte()` per block) |
| TorService.swift `control(counted:)`, `controlWaiting`, `closeCircuits` waits and not while parked, `closeCircuitClaims`, `addOnionClaims`, `isCircuitAnswer` (648bdc84, NEW-H2) | a CLOSECIRCUIT never takes another command's answer | **n/a by design**: Android's control commands run one at a time on Tor.kt's one worker and jtorctl reads each answer in order, so no answer can be taken by another command. (A CLOSECIRCUIT may go while parked: local to Tor, nothing on the network.) r3-problem checks closeCircuits' input shapes (LOW) |
| FoxyBridge.swift `PriceWalk` `redirects: false` (9ada0268) | the price walk follows no redirect | **done here**: NetBridge PriceWalk `followRedirects = false` (NetBridgeTest `thePriceWalkFollowsNoRedirect`) |
| FoxyBridge.swift `handleBetaReports` without "tester"/"pair"/"pairMake" | | **n/a** (D5); contract updated |

## The re-pin to the final Build 34 (repin2, ab34/repin2)

- `tools/sync-core.sh fe25a351f7ebb05e3ccda19a8e5a938897f22370 <ios clone>`, `tools/verify-core.sh`: 66 files, page hash
  `bf3269c6…5eefea` (`19d0a12f…49f92` at 9c904b80). 39 files changed: foxy-wallet.js, index.html, foxy-i18n.js and the
  34 language packs. The clone's remote is ssh, so core/PIN's `repo=` was set back to the https address by hand.
- contract.json: 225 refs moved by git's line mapping (`git diff -U0 9c904b80 fe25a351`, each token checked on its new
  line, and a ref with no token only where its text is unchanged), 10 found by their token (three `problemReport` call
  sites and `seedWipe`'s, whose lines the page rewrote, each checked by hand to be the same call; six whose span holds a
  changed line but whose place did not move), 492 unchanged, none lost: 727 refs, every one checked with FOXY_IOS_REF.
  Still 112 actions, 40 pushes, 18 globals and scripts, 172 entries.
- `problemReport` (LATER at repin2, served since P3): the new op `replyEnd` `{watch}` and `reply`'s `watch` (16 lowercase hex) in its
  schema and behaviour; the new answers it may give (`Not sent: the screen's watch stopped.`, `Not yet: <n> s`, `Foxy was
  put away before the report went. Nothing was sent.`, `It could not be reached in time. Nothing was sent.`) in its
  errors; the page's waits (send 100 s, PROBLEM_SEND_WAIT_MS; answer 120 s; replyEnd 10 s). Android's stub answers
  `replyEnd` as every other op ("Reports cannot be sent from this build."; iOS answers "ok" on every build): the page fires
  it as a case screen goes and catches the error (`problemReplyWatchEnd`), and with no watch ever begun on Android there is
  no circuit to close. conformance/test/flows-reply-watch.test.js plays it on Android's host.
- The fake host answers `reply` with a `watch` and `replyEnd` as FoxyBridge+Problem.swift and ProblemReports.swift
  `ReplyWatches` do at fe25a351: one case per watch on one circuit `reply-w-<watch>`, another case, an ended watch, a
  name of another shape or a card sheet up "Not sent: the screen's watch stopped.", `replyEnd` "ok" and the circuit closed
  for a watch that began (flows-reply-watch.test.js; fails before host.js's change: "Unknown problemReport step."). Money
  moving over Tor (iOS's `moneyOutOverTor`) is not modelled: the fake host has no such state.
- One price at every mint (iOS 528a200e and the commits with it, page side): `priceSource()` is now "flash" at any mint
  (`EVERY_MINT`). flows-one-price.test.js plays both of its flows again at a mint that is not Forge (both fail on the
  9c904b80 page: no source there). Nothing native: iOS's native change is comments only (PriceRules.swift, FoxyBridge.swift
  `priceOne`'s note), and NetBridge `priceOne` serves `source` the same whatever the mint.
- Flash on the open connection after CONTINUE WITHOUT TOR (keeper 2026-12-11, relayed by the lead; as iOS): NetBridge
  `priceOne` asks Flash on the route every price takes, no longer `torOnly`: Tor whenever Tor is up (Route.start picks Tor
  first), the open connection only while Route.unprotected (the person's yes in the native dialog, this session, cleared
  when Tor connects), and refused with nothing sent while Tor is merely not up yet. The same fixed request (POST, one
  Content-Type, no redirect, no cookies) and the same PriceRules.flash checks. NetBridgeTest
  `flashsPriceGoesOnTheOpenConnectionOnceThePersonChoseToContinueWithoutTor` (fails at 1e73f12: refused),
  `flashsPriceIsRefusedWithNoTorAndNoChoiceToContinueWithoutIt`, and the Tor case's route checked; conformance
  flows-one-price's "Tor off" cases turned round (Flash's figure shown once checked, at Forge and at another mint; fail at
  1e73f12's host) and two new ones with Tor not up and no choice (no price asked). contract.json, BRIDGE.md and
  docs/PRIVACY.md say so.
- Fixtures: none Android copies changed at iOS; the five copied at 9c904b80 are the same bytes at fe25a351. Money, tap and
  seed-order vectors made again: only their source line moved. app/art/NOTICE.md names the new pin (no art changed).
- docs/BRIDGE.md's table made again (`contract-table.js --write`), its counts paragraph by hand.
- Checks at f7942a8, and again after the open-connection change: verify-core OK; conformance 219 (then 221) tests (217, then 219 pass; the 2 jsdom skips as before) and coverage; contract-table
  --check; Gradle testDebugUnitTest (2,374, then 2,375 tests, 9 skipped, none failed), lintDebug, assembleDebug, assembleDebugAndroidTest
  (JDK 17).

### Every native iOS change from 9c904b80 to fe25a351, and where Android stands

Read from `git diff 9c904b80 fe25a351 -- Foxy/` (19 Swift files). None adds a bridge action, push or global.

| iOS | What | Android |
|---|---|---|
| FoxyBridge+Problem.swift `reply` `watch`, `replyEnd`; ProblemReports.swift `ReplyWatches`; OnionPost.swift `Handle.stop()`; TorService.swift `closeCircuits(login:)`, TorReturn.swift `circuitIDs` | a case screen's watch: one circuit bound to one case, not posted while money moves or a card sheet is up, the lookup in flight stopped and its circuits closed at `replyEnd` | **done (P3, ab34/p3-help)**: ProblemBridge `reply` `watch` and `replyEnd`, ReplyWatches, OnionPost.Handle `stop`, Tor.closeCircuits (TorMachine reads GETINFO circuit-status, TorReturn.circuitIDs, CLOSECIRCUIT through jtorctl); `mayPost` with FoxyBridge.moneyInFlight (a swap, melt, mint, restore or payment over Tor not yet answered) and the card session (CardBridge.open) as iOS's `moneyOutOverTor` and `CardReader.sessionOpen`. ProblemReportsTest, ProblemBridgeTest, TorCircuitIdsTest, TorMachineTest, B4ConnOnionPostTest; on the emulator, a watch's lookups shared one rendezvous and replyEnd closed its circuit |
| ProblemReports.swift `reportClaim`, `betaWait`, `reportNotYet`, `reportAway`, `check` off the main thread, `holdsNever`/`neverIn`, `replyLookup` from a random start | report spacing and the secret check | **done (P3)**: ProblemReports.kt, OnionSpacing, ProblemBridge (`check` on a worker thread; `reportAway` is the host's foreground check, WebHost.inFront). Beta reports stay stubbed (D5), so no batch is ever noted and `reportClaim`/`replyClaim` always go; the rules are whole. ProblemReportsTest (iOS's tests and the collector's problem-vectors.json) |
| HelpTeam.swift pinned keys (D6), `isOne`/`isBool`, plain reply dropped once keys are pinned, `answerNotReached` | the team's signed messages | **done (P3)**: HelpTeam.kt with iOS's pinned keys (D6), Ed25519 by Tink (Ed25519Verify). HelpTeamTest (help-team-vectors.json, reply-plain-vectors.json: the phone hands the words over untouched, the page shapes them) |
| FoxySeal.swift keyId 32 bytes only, HKDF-Expand at most 8160, constant-time commit compare | seal | **done (P3)**: FoxySeal.kt, X25519 by Tink, HMAC/AES-GCM by the platform; every vector of foxy-seal-v1.json sealed again byte for byte from its fixed randomness and opened (FoxySealTest) |
| BetaReports.swift / BetaReportsApp.swift `recent` none while off, spacing noted only as a batch leaves | beta | **n/a** while beta reports stay stubbed (D5) |
| SomethingNewRules.swift `planHash`/`lookStale`/`Look.plan,next`, FoxyBridge+CashuID.swift `planSeen`, FoxyBridge.swift `cashuIdLookNext.plan`; SomethingNewWake.swift `endNow`, the wait for the putting-away, `deadlinePark`, `wakeSendsBeta`; FoxyWebView.swift `putAwayWorking`/`putAways`; FoxyApp.swift background only, expiration ends the run | SOMETHING NEW's run | **done (P4, ab34/p4-new)**: SomethingNewRules (planHash, lookStale, Look.plan/next, start, lookNeeds, deadlinePark, wakeSendsBeta, stepWait), CashuIdBridge planSeen/planHash and the next day's plan hash, SomethingNewWake endNow (parks Tor at the deadline unless money is out or a newer putting-away), PutAway putAwayWorking/putAways (and its hold and park never under a run), the job only with no activity started (notify/Foreground, L4), onStopJob ends the run (R4). The beta batch never goes (D5) |
| SomethingNew.swift `walletDeleted`/`turnOff` drop the push token | | **done (P4)**: no push and no token on Android (D8): the hooks kept, `turnOff` wipes the kept file and cancels the job, `walletDeleted` turns it off from seedWipe |
| NostrInbox.swift `onWrapRead` only for a wrap whose id is its own hash | kept wraps | **done (P4)**: IdInbox.onWrapRead (SomethingNewRulesTest `aWrapIsMarkedReadOnlyWhenItIsTheEventItsIdNames`) |
| SeedActions.swift `seedMigrate` tells `seedChanged` | the store's seed tag at once after an old install's words move | **had**: SeedActions.migrate already calls `changed(env, words)` after the write (SeedActions.kt, `migrate`), as iOS now does (review of repin2) |
| PriceRules.swift, FoxyBridge.swift `priceOne`: comments only | Flash's price at every mint (page side) | **n/a** (nothing native; checked above) |

Native-ops (the plan's last phase, ab34/native-ops): every row above is done, had or n/a after P3 and P4; nothing of
9c904b80..fe25a351's native diff is left for Android to build. What stays LATER is the Build 31 carry-over below (speed and
reliability: warm slots, RelayHealth, today's REQs first, the payer's quick writes) and `reminder` and the till's four (D7).

## Outside audit #3: REPORT A PROBLEM, the secret checks and the network LOWs (ab34/r3-problem)

From the outside audit #3, Part B (Local/reports/build34/OUTSIDE-AUDIT-R3-2026-12-12.md) and its verification
(VERIFY-FIX-r3-android.md). Every test named fails at 4fd3538.

- **AND-H3** (iOS dd1cdc61, and beyond it): `ProblemBridge.closeAll` from `FoxyBridge.letGo` (the page told each lookup
  ended), `pageGone` and `pageStarted`: every watch ends (`ReplyWatches.endAll`), its lookups in flight stopped and its
  circuits closed. Lookups in flight are kept by request id, so two of one watch are both stopped and each answer clears
  only its own. `reply` and `answer` post only while `host.inFront()`, asked right before the post (iOS does not yet).
  OutsideAudit3ProblemTest (h3_*).
- **M1**: `FoxySeal.i2osp` gives 0 for a shift of 32 or more (Int.ushr took it mod 32). OutsideAudit3ScrubTest.m1_*.
- **M11**: `ProblemReports.holdsNever` reads the text also as a person sees it, NFKC with iOS's invisible characters out
  (iOS ad68611d), and knows a WIF key (`FieldLog.WIF`; not 64 hex: a report's own `rk` is 64 hex); FieldLog takes out
  `ncryptsec1`, `[xyztuv]prv` and WIF; `replyClaim`/`reportClaim` are claimed only right before the post, after the watch's
  check, the proof of work and the in-front check, and given back (`OnionSpacing.giveBack`) when Tor did not take the post;
  `reportClaim` waits when the clock went back past a batch; `Route.redirectProblem` refuses another scheme, another port
  and a user or password; PagePasteGuard's `entity` reads a numbered entity with no ';' as HTML does (`&#97bandon`). That
  last one broke the byte-for-byte match with iOS's PagePasteGuard.swift: the pinned SHA in PagePasteGuardTest is now
  `70f522ae…a69b32`, and iOS took the same change (98e7c98b): at 803dbb05 the pin is iOS's again. OutsideAudit3ScrubTest,
  OutsideAudit3NetworkTest, OutsideAudit3ProblemTest.m11_*, conformance paste-guard.test.js (the numbered entity).
- **LOWs**: `TorMachine.closeCircuits` only for `reply-w-<16 hex>` and circuit ids of digits
  (TorMachineTest.onlyAWatchsLoginIsClosed); `ClearAddress.isPublic` IPv6 only in 2000::/3, not Teredo or 2001:db8::/32
  (OutsideAudit3NetworkTest.low_*); `facts` answered only where the build may send (maySend is true on every build today, so
  this has no failing test); the answer's check on the worker (OutsideAudit3ProblemTest.low_theAnswerIsCheckedOnTheWorker;
  about 19 ms for a 64 KB answer on a Mac); WebTransport's names removed with WebRTC's (ScriptsTest.webTransportIsRemovedToo,
  nowebrtc-harness.js); docs: SECURITY-INVARIANTS S32 (42 instructions, the 11 batch instructions), S36, the new S40
  (REPORT A PROBLEM), BRIDGE.md (`problemReport`, `cardSend`, `cardSendMany`). docs/PRIVACY.md is the FOXY writer's.
- **iOS has the same gaps**: the in-front check before a lookup's and an answer's post; ending the watches when the app is
  put away (`closeForBackground`); the claim given back when Tor did not take the post; `reportClaim` with the clock gone
  back; WIF in `never`; LogRedaction's ncryptsec1, xprv and WIF; `Route.redirects` (scheme, port, userinfo); the paste
  guard's numbered entity with no ';'; the answer's check off the main queue; WebTransport in `noWebRTC`. (The IPv6
  ranges and closeCircuits' shapes are Android's own: iOS's open connection has no address list, and its login is fixed.)
- **Review of r3-problem (MERGE AFTER FIXES)**: M-1, the WIF rule had refused about 1 in 840 payment hashes (hex between
  zeros has a WIF's shape): a WIF is now refused only where it is one (`FieldLog.isWif`: Base58Check, the double SHA-256
  checksum, version 0x80 or 0xEF, a 32-byte key or 33 ending 0x01), in the report check and the field log; L-1, the field
  log takes a WIF out last, after long hex, so no part of a hash is left; L-2, every format character (`\p{Cf}`: tag
  characters, U+FFF9-FFFB, U+1BCA0-3) is taken out with the invisible list before the secret check. **iOS's
  `ProblemReports.invisible` and the page's `hcRefuse` should take out `\p{Cf}` the same way.** OutsideAudit3ScrubTest
  review* (each fails at 1c9a8ae but `reviewM1_realWifsOfEveryKindAreRefused`, which guards the refusal kept).
- Checks at the branch's head: `testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest` green (2,537 unit tests,
  9 skipped, 0 failed); conformance `npm test` 219 passed, 8 skipped, 0 failed; `contract-table.js --check` and
  `tools/verify-core.sh` (66 files, page hash `bf3269c6…5eefea`) OK. No emulator run: nothing here is on launch, pay or
  receive.

## SOMETHING NEW (P4, ab34/p4-new)

iOS Build 34's SOMETHING NEW (docs/NOTIFICATIONS.md and Foxy/Notify at fe25a351) with the keeper's Android decisions D1 to
D5 (2026-12-11): `notify/` SomethingNewRules (the rules, iOS's line for line but the relay's), SomethingNew (the switch,
the kept file, the told hashes, the look's REQs, the wraps read and kept), SomethingNewWake (the run), NewPeek and
CashuIdPeek (the look with no seed), SomethingNewAndroid (SharedPreferences, noBackupFilesDir/SomethingNew/kept.json, the
notification, JobScheduler, SomethingNewJob) and NewRun (the page's run read back); IdInbox `onWrapRead` (M11), `takeKept`,
`stableReqs`; CashuIdBridge `next`, `planSeen`, `keepLook`; PlatformBridge `somethingNew`; WebHost `newPage`; PutAway
`putAwayWorking`/`putAways`; NetBridge/FoxyBridge quiet while the run looks; SeedBridge `seedWipe` → `walletDeleted`.

How it differs from iOS, and why:
- **The wake** (D1, D8): JobScheduler's periodic job, about every 6 hours (flex 1 h), any network, persisted across a
  reboot (RECEIVE_BOOT_COMPLETED) only while the switch is on; no relay, no push, no token, no registration (iOS's /r, /u,
  ledger and BGAppRefreshTask are not ported). The job is looked at off the main thread at each launch (scheduled if on
  and missing, cancelled if off and there).
- **No live page** (D2): a process started cold for the job, or one whose activity is gone, never starts a WebView: only
  the Ecash ID's seedless look runs (iOS's `.peek` plan). With the activity alive and stopped: the page's own
  `newBackground` (prepared collect, then the look) beside the peek, as iOS. Android's WebView has no callAsyncJavaScript:
  the call is started under a ticket of the run's own and its answer read back every 250 ms from `window.__foxyNewRun`.
- **The one ask** (D3): Android 13+'s POST_NOTIFICATIONS question on the first home screen; "skip" (no question, off
  until the switch) on Android 12 and older or where it is granted; "refused" where Android says no. OPEN SETTINGS within
  ten minutes of a SOMETHING NEW refusal opens the app's notification settings (the page sends `openSettings` with no
  argument; any other OPEN SETTINGS still opens the app's page). Never the battery-optimisation question (D4).
- **"Background"** (L4): no activity of Foxy's started (notify/Foreground, from FoxyApplication's lifecycle callbacks; a paused activity under a permission dialog or the share sheet is still on screen, review M1) and no screen-lock confirmation of Foxy's own up; the job finds Foxy in front: nothing.
  JobScheduler's onStopJob is iOS's expiration (R4): the run ends, Tor parked by the deadline's rule.
- **The notification**: its own channel, `something_new`, named with the page's own word for the switch in each language
  ("SOMETHING NEW", a new native string in 35 packs, taken from the page's foxy-i18n packs); "You have something new in
  Foxy" (FoxyLang), titled Foxy, no amount, private on the lock screen, one at a time (a fixed id), tapping opens Foxy.
- **Beta** (D5): no batch in the run; `wakeSendsBeta` ported for its rule only. `betaStep` `notify.check` not noted.
- `somethingNew` with an unknown op answers the error alone (text null, "unknown op"); iOS answers "" beside it. The page
  rejects on the error either way.
- `reminder` stays stubbed (D7): it is a local notification fifteen days after Foxy was last in front, rescheduled at every
  return and every put-away; JobScheduler's periodic job is not that clock, and an exact 15-day alarm (AlarmManager) is
  its own piece of work, not shared.

Tests (each fails at 31e766e, where none of it exists): SomethingNewRulesTest 18 (iOS SomethingNewRulesTests,
AuditPrivacyNotifyTests H7/H9/R2/H10/M11, WakeCollectTests), SomethingNewTest 10 (SomethingNewTests, D3's skip, OPEN
SETTINGS), SomethingNewWakeTest 12 (off, peek only, page and look, once per finding, Tor 15 s, deadline and money, newer
putting-away, the wait for the putting-away, onStopJob, in front at the end, one run at a time), CashuIdPeekTest 8
(CashuIDPeekTests with the page's fixture, NewPeek on a stand-in relay), CashuIdBridgeTest +2, BridgeContractTest,
ManifestTest, FoxyLangTest; conformance flows-something-new.test.js (4) and flows-p3's count.

On the emulator (foxy1, API 36, fake sats at testnut only):
- The first home screen showed Android's "Allow Foxy to send you notifications?" once (after PROCEED and the currency
  choice); ALLOW turned SOMETHING NEW on and scheduled the job (PERIODIC 6h flex 1h, PERSISTED, NET). Never asked again.
- Forced job (`cmd jobscheduler run -f`) with the page alive and Foxy put away: Tor back in 1.8 to 2.5 s, the page looked,
  Tor parked again, about 3 s in all.
- Forced job with the process killed: a process started cold, no WebView renderer started, Tor in 3.5 to 4.1 s, the
  Ecash ID's seedless look (one REQ at one relay, ended) in 9 s, Tor parked. Found and fixed here: Tor asked before its
  start had run answered "no Tor" at once and was left on the network (SomethingNewAndroid `bringUpTor`).
- One finding (a testnut invoice paid, seen by the page's look): one notification, "You have something new in Foxy", on
  `something_new`; the next three runs "nothing new to tell". Tapping it opened Foxy.
- A prepared paid invoice collected by the wake with a live page: 34 fake sats, "a paid invoice was collected in the
  background", told once, and the open said RECEIVED ₿34. (testnut's quotes end 600 s after they are made, under the
  page's PREP_LEAST_LEFT_S of 600 s, so the page never prepares one there; the invoice was made under a page clock set
  back five minutes from the debugger, for this run only. iOS's rule, unchanged.)
- Doze (deep idle forced, screen off): the job waits even when forced (WAIT:DEV_NOT_DOZING) and ran at the next
  maintenance window, Tor in 2 s. Standby bucket RARE: ran; RESTRICTED: held until the bucket changed, then ran.
- Foxy brought to the front mid-run: the run finished, Tor left up, the page told the route ("up"), `_newLooking` false.
- Off: the job and the kept file gone; on again: the job back. Reboot: the job still there, Foxy not started at boot.
- Launch (am start -W, cold, 14 each, interleaved): base 31e766e median 962 ms, this branch 964 ms: no change.

Checks at b622507 (JDK 17): verify-core OK (66 files, page hash bf3269c6…5eefea); conformance 224 tests (216 pass, 8
skipped) and coverage; contract-table --check; Gradle testDebugUnitTest 2,425 tests (9 skipped, none failed), lintDebug,
assembleDebug, assembleDebugAndroidTest; check-no-network and its test; leak-check, fake-invoice, real-money (28).

Review (MERGE AFTER FIXES), fixed here: M1 "background" is no activity of Foxy's started (notify/Foreground), not none
resumed: on the emulator, with the system's share chooser over Foxy (Foxy paused, still on screen), the forced job said
"the job came with Foxy in front; nothing to do" (ForegroundTest). M2 the page up at the run's end is told the route, not
the one the run began with (SomethingNewWakeTest). L1 WebHost's lint suppression back on create(). L2 kept-file writes
look at the switch again under its lock (SomethingNewTest). L3 a wrap already read is never kept (SomethingNewRulesTest).
L4 a full kept file (455,065 bytes) cost the main thread, per call on the emulator (median, worst of ten;
SomethingNewKeptSpeedTest): planSeen 10.3 (29.5) ms, heldNow 10.0 (21.3), dropHeld 65.6 (81.6), keepLook 28.2 (50.2); all
four now run on SomethingNew's own thread, the main thread only posts (CashuIdBridgeTest).

Only a real phone proves: Android's real Doze and App Standby cadence over days (the job may run far less often than six
hours on a phone left still, and not at all in the RESTRICTED bucket, which Android puts rarely opened apps in and which
the person can choose in battery settings; D4 asks nothing), OEM task killers and "battery savers" that cancel jobs or
kill the process (some vendors stop a swiped-away app's jobs), the notification on the lock screen and its privacy
setting, the permission dialog on a vendor's Android 13+ skin, and what a real network handover does to Tor in the run.

## SOMETHING NEW: the notification question never costs a launch (ab34/notify-ask)

The keeper's rule (2026-12-12): a cold launch never pays for the notification question; Foxy asks only where iOS asks;
a question dismissed or left unanswered is not asked again at the next launch, only at the next step that needs it.

Where iOS asks (fe25a351: SomethingNew.swift `turnOn`, build/wallet/08s-something-new.js `newFirstAsk`/`newTurnOn`,
build/app/26x-something-new.js `newMaybeAsk`/`newToggle`, docs/NOTIFICATIONS.md), and Android before and after:

| iOS's moment | Android before | Android now |
|---|---|---|
| The first home screen, once, past PROCEED and the lock, nothing else in front (`newFirstAsk`, op `first`; the page marks it asked before it asks) | the same page call; POST_NOTIFICATIONS through MainActivity's launcher | unchanged |
| The switch turned on, when never answered (`newTurnOn`, op `on`) | the same | unchanged |
| Never at launch, never by itself again | **broken**: the question left up stayed in Foxy's task. After a Force stop or a crash under it the task kept it as its base, and every later cold launch started on top of it, about 100 ms slower, for as long as the task lasted. Brought back from Recents after the process was killed in the background, the question came back on screen | the task is cleaned at once (QuestionLeft, below) |

How Android keeps it (foxy1, API 36, seen in `dumpsys activity`): `requestPermissions` starts the permission controller's
GrantPermissionsActivity for a result, in Foxy's task over MainActivity. Left up as Foxy goes:
- Force stop or a crash: Foxy's activity is removed, the question is not. The task stays (hidden in Recents) with
  GrantPermissionsActivity as its base, and the next launch of MainActivity (singleTask, found by its realActivity) goes on
  top of it: the starting window is the question's (no icon), and TotalTime 1,040 against 906 with the permission granted.
  The page does not ask again (it marked the ask), so nothing is seen: only the cost, every launch. This is what the
  tester measured (the measuring script force-stops Foxy, with the question up after the first run).
- The process killed in the background (`am kill`), then Foxy's icon: singleTask brings the task back cleared down to
  MainActivity, the question finished unanswered, 871 ms. Nothing to fix.
- The same, then Foxy from Recents: the system restores the question over the restored MainActivity, on screen again.

The fix (notify/QuestionLeft.kt, MainActivity.onCreate, after FLAG_SECURE and before any page work):
- MainActivity not its task's root (`isTaskRoot`, one call to the system): something was left under it. It starts itself
  again with FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TASK (the intent kept, a card tap's extra included) and finishes,
  once per launch (the `foxy.question.cleaned` extra stops a loop). That one launch costs what a launch on the left task
  cost; every one after is clean.
- Restored with the question up (saved in onSaveInstanceState while the notification ask is waiting): MainActivity starts
  itself with FLAG_ACTIVITY_CLEAR_TOP | FLAG_ACTIVITY_SINGLE_TOP, which finishes the question over it. Its page is gone
  with the process, so the answer had nowhere to go anyway.
- The notification launcher is RequestMultiplePermissions: an empty result (cancelled, the question finished under the
  person) is unanswered, logged, and a no for whoever was waiting.

The rule for an unanswered (or dismissed) question, as iOS: the page's one ask by itself is spent (the page marks it asked
before it asks, iOS and Android alike), so Foxy never asks again by itself; Android keeps POST_NOTIFICATIONS undecided (an
unanswered question is not a refusal), so the next step that needs it, the switch turned on, asks it again. iOS's
.notDetermined after a sheet that was never answered does the same. The native answer stays "refused" (the page reads
anything but "ok" as off): changing it would change the page's contract, which is iOS's.

Tests (fail at 12e3807): QuestionLeftTest 5 (the rule's three cases, the empty result, and MainActivity asking the rule
before the page is made: fails with QuestionLeft present and MainActivity not changed); SomethingNewTest +1 (an unanswered
first ask turns nothing on and asks nothing by itself; the switch asks again; passes at 12e3807 too: it pins the rule,
which was already Android's).

Emulator check (a scratchpad script, `ask-check.sh`: fresh install, first run, the question left up; A: Force stop under
it, three cold launches, the task's base and the screen looked at; B: put away, process killed, back from Recents):
- 12e3807: A the task's base stays GrantPermissionsActivity on all three launches (971, 964, 961 ms); B the question is on
  screen again. FAIL.
- this branch: A the base is MainActivity from the first launch on (995, 921, 946 ms); B no question. PASS.

Launch (`am start -W` TotalTime, cold, foxy1, debug, fresh install per round, warning passed, wallet made, one discarded
launch, 3 rounds of 3, interleaved; the Mac under load from the iOS full check, load about 8 to 13):

| build, question | launch 1 after the question was left | launches 2 and 3: median |
|---|---|---|
| 12e3807, left up (Force stop under it) | 917 to 1,017 | 977 |
| this branch, left up | 1,007 to 1,038 (the one clean-up) | 917 |
| this branch, granted before the first launch | | 918 |

The added check on an ordinary launch (permission granted before the first launch, no question ever up; same protocol,
3 rounds of 3): 12e3807 median 899 (p90 924), this branch 889 (p90 920): nothing slower. Before, in the same protocol,
12e3807 left up 1,040 against granted 906 (3 rounds of 3), the tester's 1,007 against 906. The emulator's system server
fell over once under the load mid-run (`Can't find service: package`); it was cold-booted and that run done again.
Back from the launcher with the process alive and the question up: Foxy in front, the question gone, "the notification
question went unanswered" logged (singleTask clears it; no change, the log is new).

Checks (JDK 17): verify-core OK (66 files, page hash bf3269c6…5eefea); conformance 225 tests (217 pass, 8 skipped);
contract-table --check; Gradle testDebugUnitTest 2,489 tests (9 skipped, none failed), lintDebug, assembleDebug,
assembleDebugAndroidTest. MainActivity's onCreate changed, so the instrumented suite was run too (foxy1, fresh install):
53 passed, 0 failed, 7 skipped by design, as at 12e3807.

Only a real phone proves: that a vendor's permission controller is the same activity in the caller's task (some skins
may differ), what a launcher that is not Quickstep sends (FLAG_ACTIVITY_RESET_TASK_IF_NEEDED and singleTask give the same
clearing), and the Recents case on a phone whose memory killer, not `am kill`, ends the process.

## Every question left open, not only the notification one (ab34/ask-left)

QuestionLeft (ab34/notify-ask) now covers each of Foxy's system questions. Foxy asks three, all from MainActivity's own
launchers, each in Foxy's task over MainActivity: the camera (WebHost `scan` and the live pane's `previewShow`), the
notifications (SOMETHING NEW), and Bluetooth (BLUETOOTH_ADVERTISE, _CONNECT, _SCAN: APPROVE on Foxy's own question, the
receive screen's TAP, home's listen). No other runtime permission is asked (NFC, biometrics and the rest are install-time).
ScannerActivity and the seed screens ask nothing; CardTapActivity asks nothing and finishes in onCreate, and the page it
starts is MainActivity, so its launches are covered by the same rule.

Seen on foxy1 (API 36), each question put up and left (a scratchpad script, `askleft/check.sh`: A, Force stop under it,
then a card tap's start through CardTapActivity and two cold launches; B, put away, `am kill`, back from Recents):

| question | before (fa7fd57) | now |
|---|---|---|
| camera | A: clean already (the restart in a clean task was never notification-only); B: **the question back on screen** | A clean; B closed, logged "a question (camera) came back from Recents" |
| Bluetooth | A: the task cleaned, but **home's listen put the question up again at every launch** (the APPROVE had been kept, the system's answer never came); B: **the question back on screen** | A no question, "not put again by a listen"; B closed. The receive screen's TAP asks it again |
| notifications | fixed by ab34/notify-ask | the same (re-run: PASS) |
| a card tap's launch (CardTapActivity, LAUNCHED) onto a left question | cleaned, the card's address delivered to the page | the same |

What changed:
- onSaveInstanceState saves OPEN while any of the three is waiting (and which, WHICH, for the log); CLEAR_ABOVE closes it.
- All three launchers are RequestMultiplePermissions: an empty result is unanswered (QuestionLeft.answer), logged, never a
  refusal. The camera's unanswered answer cancels the scan ("Cancelled.", QuestionLeft.cameraRefusal), not "Camera access
  is off": the scanner and the live pane never open the camera without the permission either way.
- One question on screen at a time (QuestionLeft.OneAtATime, review M2): a request made while another question is up comes
  back from Android at once and empty, which read as unanswered though nobody saw it (foxy1, the first home screen's
  notification question up and APPROVE's Bluetooth ask: "the bluetooth question went unanswered" and the page told
  `denied` at once). Now the second waits and is put when the first is answered.
- Bluetooth is asked only by a person's step (review M1): APPROVE on Foxy's own question and the receive screen's TAP (a
  fresh receiver from the page; over `denied` the page stops and starts one). What starts by itself never asks, whatever
  the reason the permissions are missing (never answered, unused-app auto-revoke, a revoke in Settings, an older build
  whose APPROVE asked only the receiver's): home's listen (TapPayer) says `denied` and looks again when APPROVE or TAP
  brings a grant (TapPayer.lookAgain); a receiver made again when Foxy is back (TapBridge.back, TapReceiver.byItself) says
  `denied`. Tap never starts without Bluetooth. TapBluetooth.askScan went with it; nothing records which question went
  unanswered any more (the first round's per-question record had no reader left), the log says it.
- iOS (fe25a351): the page starts nothing Bluetooth until Foxy's own question is answered, but after that its home listen
  (TapLink.swift TapPayer.start) makes a CBCentralManager whatever iOS's own authorization is, so a question left
  `.notDetermined` (APPROVE, then Foxy gone with iOS's alert up) is put again by iOS at the next listen, a launch included.
  Android does not, by the keeper's rule: this is a deliberate difference, not a port gap.

Tests: QuestionLeftTest +4 (each question saved and closed; one question at a time, the notification-and-Bluetooth case;
the camera's unanswered answer; a source check that every launcher reads empty as unanswered, goes through OneAtATime and
is saved); the restart's forwarding, loop guard and return were already held (nit 1 of notify-ask). BluetoothLeftTest 5:
home's listen never asks, at launch or on the way back; nor with only the payer's permissions missing; the receive screen's
TAP asks and the listen goes on; APPROVE the same; a receiver made again by itself does not ask, the press after does.
TapPayerTest's "asked once" test turned round (a listen never asks; a refusal is denied with no dialog; a grant is looked
at). With OneAtATime and TapPayer's change in place and MainActivity, TapReceiver and TapBridge at the branch's first
round, 4 fail; the first round's own test asserted that a listen asks (the reviewer's M1).

Launch: nothing added on the launch path. Cold launches seen in the
check (TotalTime, foxy1, load about 3 to 5): before, camera 923/869, Bluetooth 976/985 with the question back; now
camera 899/897, Bluetooth 854/897, notifications 876/914. Not a timing protocol, only the check's own launches.

Checks (JDK 17): verify-core OK (66 files, page hash bf3269c6…5eefea); conformance 225 tests (217 pass, 8 skipped; the
worktree has no node_modules, run with the main checkout's on NODE_PATH); contract-table --check; Gradle testDebugUnitTest
2,498 tests (9 skipped, none failed), lintDebug, assembleDebug, assembleDebugAndroidTest. Instrumented suite (foxy1, fresh
install): 60 tests, 53 passed, 0 failed, 7 skipped by design, as at fa7fd57.

After the review fixes (foxy1, the same script and `askleft/two.sh`, the notification question up and APPROVE's Bluetooth
ask at once): before, "the bluetooth question went unanswered" and `denied` at once with no Bluetooth question ever seen;
now nothing comes back while the notification question is up, and the Bluetooth question goes up once it is closed.
check.sh: camera and Bluetooth PASS again (launches 880 to 917 ms). Checks again: unit 2,498 (9 skipped, none failed),
lint, assemble, conformance 225 (217 pass, 8 skipped), contract-table; instrumented 60 (53 passed, 7 skipped, 0 failed).

Only a real phone proves the vendor's permission controller behaves the same, as for notify-ask.

## The instrumented suite and launch speed (ab34/instr)

The reviewer's `connectedDebugAndroidTest` on foxy1 (API 36) hung, and BluetoothApproveTest failed twice. Run again at
352c0c4 (the Build 31 page, before android-b34) and at b2b2100, each on a clean app (uninstalled first; the first on a
fresh `-wipe-data -no-snapshot` boot):

- Fresh install, both commits alike: no hang, 59/60 tests, 7 failed, 7 skipped. The same 7 at both: BluetoothApproveTest
  (2), CardOwnerOnDeviceTest, KeystoreTest's secure-hardware case, TorRouteTest (3). All old, all the tests' own.
- A wallet on file and the warning passed (as on the reviewer's emulator): CameraUnbindTest hangs for good at 352c0c4 and
  at b2b2100 alike. Home's endless snow keeps the WebView drawing, so the main thread is never idle and every idle wait of
  androidx.test (`onActivity`, `moveToState`, `close`) waits forever. Old, and only with a wallet on file.

Fixed in the tests, nothing of the app changed:
- `InstrumentedRun` (androidTest, the runner's `listener` in app/build.gradle.kts): a document-start script of the
  tests' own on MainActivity's WebView sends every CSS animation and transition to its end at once, and POST_NOTIFICATIONS
  is granted for the run (the first home screen's SOMETHING NEW question otherwise pauses the activity under a test).
- BluetoothApproveTest, TorRouteTest, OwnPromptTest post through `FoxyStore.post` (a gated action without the page's last
  batch is refused by StoreGate); BluetoothApproveTest reads `foxy.bt.asked` from FoxyStore, not WebKit's localStorage,
  puts the question up with `FoxyGate.askBluetooth` (it no longer follows the warning) and grants BLUETOOTH_SCAN too;
  TorRouteTest counts t1 from no request out (the page's own request ending as t1 began hid it).
- CardOwnerOnDeviceTest holds card-owner-vectors.json's `CashuCard/owner` keys (the phone was right; the test kept the
  older `FoxyCard/owner` ones). KeystoreTest leaves the key's security level to phones (the emulator's is software).

After (b2b2100 plus these): 53 passed, 0 failed, 7 skipped, both fresh and with a wallet on file (167 s and 186 s). The
skips are by design: DeviceExitTest (needs `-e`), KeystoreTest's locked-phone case, OwnPromptTest (API 28-29 with a PIN),
SeedProtectTest (2). `close()` still waits about 45 s once in CameraUnbindTest (androidx.test's empty activity on API 36).

Launch (`am start -W` TotalTime, cold, foxy1, debug builds, each fresh-installed per round, warning passed, wallet made
at BITCOIN, one discarded launch, 5 rounds of 3, interleaved; the Mac was not idle, load about 11 from other work):

| build | question open: median | p90 | question answered: median | p90 |
|---|---|---|---|---|
| 352c0c4 (Build 31 page) | 849 | 878 | 860 | 880 |
| a272e23 (before the fe25a351 re-pin) | 898 | 942 | 901 | 967 |
| b2b2100 | 1014 | 1047 | 919 | 954 |

"Question open": SOMETHING NEW's POST_NOTIFICATIONS question (P4) is never answered, so its dialog is up in Foxy's task
on some launches and the next cold launch brings the task back with it. Bisected (31e766e 906, 81943a8 902, 10bd2b3
1007) it is all P4's, and it goes away with SOMETHING NEW's process-start work removed (917) but not with `settleJob`
alone removed (1003). "Question answered" (POST_NOTIFICATIONS granted before the first launch, every build alike): b2b2100
is within noise of a272e23. The older step from 352c0c4 to a272e23 (about 40 ms, seen in three runs) is spread over
quote-keys and P2 (ded51cf 863, a1302b9 889, a272e23 904), none of it above noise alone.

## The re-pin to 9c904b80 (P1, ab34/repin)

- `tools/sync-core.sh 9c904b806a2c2cb42a1cac61505ab82c6144a297 <ios clone>`, `tools/verify-core.sh`: 66 files, page hash
  `19d0a12f…49f92` (`c9ae50ab…bbf3` at 101c8577).
- contract.json: 482 refs moved by git's line mapping (`git diff -U0`, each token checked on its new line), 1 found by its
  token (`betaReports`' page line), 206 unchanged, none lost. 112 actions (+ `problemReport`, `somethingNew`), 40 pushes
  (+ `_newCircuits`, `newBackground`), 18 globals and scripts (+ `__foxyPageLoad`), 172 entries. New fields: `price`
  `source`, `mintRequest` `notMint`, `cashuIdInboxOpen` `next`, `p2pkReserve`/`p2pkPubkeys`/`p2pkKey` `use`,
  `betaReports` `code` (and its answer's tester and pairing codes). docs/BRIDGE.md's table made again, its counts paragraph
  by hand.
- Fixtures: no fixture Android copied changed at iOS; five new ones copied unchanged for P3 and P4 (`foxy-seal-v1.json`,
  `help-team-vectors.json`, `problem-vectors.json`, `reply-plain-vectors.json`, `something-new-next.json`; no test reads
  them yet). Money, tap and seed-order vectors made again: only their source line moved.
  `tools/seed-order-vectors/generate.sh` now also cuts P2PK's `Use`, `account`, `quoteAccount` and `quoteConfirmMost`
  (iOS's CounterStore.swift names them since Build 33's quote keys).
- The fake host (`conformance/lib/host.js`) answers `problemReport` (info, facts; a send, reply or answer as an onion nobody
  publishes), `somethingNew` (as SomethingNew.handle, by o.notifications) and `price` with `source`, as iOS does.

## Quote keys (P2b, ab34/quote-keys)

iOS Build 33's NUT-20 quote keys (26ff83e0, 500870ca), ported from 9c904b80:

- `P2PK.Use` LOCK / QUOTE; the quote path m/129373'/30'/0'/0'/i; `QUOTE_ACCOUNT` 30, `QUOTE_CONFIRM_MOST` 100,000,
  `quoteScanFits`; `pubkeysReply`/`keyReply` add `,"use":"quote"` for a quote key and nothing for a lock key (byte for
  byte as before). Vectors: iOS P2PKTests' eight, plus the page's own m/…/30'/0'/0'/20000 of receive-keys.js.
- CounterStore: `"quote"` beside `next` in foxy-p2pk.json (absent: the lock keys' `next` stands for it; one this build
  cannot read is none). `p2pkQuoteReserve` (at most 64 a call, no pace, no daily most, no 20,000; refused past 2^31 − 1
  as "past the last quote key"), `p2pkQuoteConfirm` (only inside a quote walk served this process, by at most 100,000
  outside a restore the person started, never past the last index, never lowered, takes nothing from the lock keys'
  pace), its own served end (cleared with the lock keys' at every seed change and settle to another tag). Set aside and
  brought back with the lock index (`copyIndexLocked` and `bringBackLocked` as iOS). Android keeps the lock keys' day
  count in the same file (`day`, `dayReserved`, review R4); every write keeps both that and `"quote"`.
- SeedActions `p2pkReserve`/`p2pkPubkeys`/`p2pkKey` take `use`; SeedBridge reads `use` first (`p2pkUseCheck`: absent,
  null or "lock", "quote", else "bad request") and a quote walk is checked by `p2pkQuotePubkeysCheck` (no 20,000).
- tools/seed-order-vectors/Vectors.swift writes a quote index into the case folders (50 here, 70 set aside) and records
  `p2pkQuoteNext` after belongTo; the 976 cases regenerated from iOS at the pin, nothing else in them changed, and
  SeedOrderVectorsTest replays the quote index too.
- conformance: the fake host answers `use` as Android does (its own index and key labels, `"use":"quote"`, a bad `use`
  refused), the fake mint can say NUT-20 (`nut20`) and shows its quotes; flows-quote-keys.test.js runs the page's
  primeQuoteKeys, an invoice locked to a quote key, and claimQuoteFromWords after the record, the history hint, the pool
  and both indexes are gone. contract.json: the three actions' replies may carry `use`; behaviour says Android serves it.
- Emulator, 2026-12-11 (foxy1, API 36, read-only, debug build of 7656547; testnut.cashu.space, fake sats): primeQuoteKeys
  answered quote keys 8 to 11 (the lock keys' next, 8, left alone; foxy-p2pk.json `{"next":8,"quote":12,…}`); an invoice of
  100 locked to quote key 9; `pm clear`; the same twelve words typed on RESTORE A WALLET and adopted (the scan kept 64
  fake sats); `claimQuoteFromWords` walked the quote path, found key 9 and testnut took its NUT-20 signature: claimed 100.
  The new seed's file after: `{"next":0,"quote":10}`.

## Hardening, one price, small items (P2a, P2c, P2d, ab34/p2)

Stacked on ab34/quote-keys (3bb1869). Each row below marked "(P2a, ab34/p2)" or "(P2c, ab34/p2)" says what was done and
its test; each test fails before its fix.

- First, the reviewer's note on P2b: conformance flows-quote-keys.test.js read the lock index before and after while the
  connect's background lock-pool top-up (and the quote keys after it) could land between, so under load (eight copies at
  once) two of eight runs failed with nothing wrong. Both cases now wait for primeLocks and primeQuoteKeys and for neither
  index to move for a second (`settled`); the refusal case also checks no reservation was answered meanwhile. Ten copies
  at once: ten passes.
- P2a: the paste guard and the phrase check (M8, M12, L8, LOW-1), card viewing keys (L9), MintPush (L10) done; the tap
  stall (L12) and the control link (H10) n/a, with why; the Ecash ID heard-day (H13, LOW-4, LOW-5) page only.
- P2c: the price action's `source` (Flash, mempool, Kraken) done, Tor only for Flash (until repin2: since then on the
  open connection too after CONTINUE WITHOUT TOR, as iOS).
- Emulator, 2026-12-11 (foxy1, API 36, read-only, no snapshot; debug build of 52d8c18; AOSP LatinIME the keyboard; nothing
  paid): Tor up, the page at Forge asked Flash itself: `[foxy] price 46659.199218999995 from flash in 1.5s` over Tor,
  verdict "ok" against Kraken's 46,664 and mempool's onion's 46,666, and the headline shown as Flash's. The paste guard in
  the app's own WebView (Chrome 133): all 43 hidden cases of lib/paste-guard.js stopped and the 11 fine ones heard by the
  page, as paste events with their clipboard data. With a phrase on the clipboard and LatinIME up on a page field, the Paste
  key (279) and Ctrl+V put nothing in and the page heard no paste (the native doors, QuietKeyboardWebView); typing
  through LatinIME still went in. (A keyboard's clipboard strip, PhraseInput.Guarded's commitText check, was not reached:
  LatinIME has none.)
- P2d, confirmed as P1 left them: SEND ALL's lock reason "Send everything" (PlatformRules.BIOMETRIC_REASONS, FoxyLang, 35
  packs), `mintRequest` `notMint` (in the contract's schema, ignored: no beta reports), and the scanner's title. The page's
  FIND LOST MONEY scanner asks `scan` with "Scan what they sent", which neither iOS's `scannerPrompts` nor Android's
  SCANNER_PROMPTS lists, so that scanner opens with no title on both platforms (an iOS-side omission, copied as is; the
  string is translated in all 35 packs, ready for when iOS lists it). Nothing else left for P2d.

## Every native iOS change from 101c8577 to 9c904b80, and where Android stands

Read from `git diff 101c8577 9c904b80 -- Foxy/` (62 files, 28 of them Swift).

### Bridge actions, pushes and globals (the page calls these)

| iOS | What | Android |
|---|---|---|
| FoxyBridge+Problem.swift `problemReport` (new; Builds 33, 34) | REPORT A PROBLEM: `info`, `facts`, `send` (/p), `reply` (/q), `answer` (/a) to the beta collector's onion over Tor; ProblemReports, FoxySeal v1, HelpTeam (Ed25519, 6,042 B) | **done (P3, ab34/p3-help)**: ProblemBridge serves every op; contract.json phase P3, its stub kept for a P1 or P2 host; BRIDGE.md regenerated. `info`: "other" for `build`, `ios` and `phone` (review M2: see "You should know"). `facts`: the same three, then Android's own equivalents (dp, density, Display size changed, font scale, Battery Saver, thermal status in iOS's four words, Data Saver, NetworkKind, `gen` "unknown" on cellular: no phone permission), no free storage, beta `[]` (D5). Destination: iOS's beta onion, path /p, /q, /a; a Debug build only may name a test collector with -Pfoxy.problemTestOnion (D9). Proved on the emulator (foxy1, API 36) against FoxyBeta's collector (b34-audit) run on the Mac behind a fresh onion: report stored (sealed, 4,334 B), a watch's lookup (plain reply dropped, H6; a planted unsigned message said forged), replyEnd (ok; a lookup in flight stopped; the circuit closed), an answer kept sealed (204) |
| FoxyBridge.swift `somethingNew` (new), Notify/SomethingNew*.swift, NewPeek.swift, CashuIDPeek.swift, FoxyApp.swift (BGTaskScheduler, push token) | SOMETHING NEW: the switch, the first home screen's one ask, a 6-hourly look over Tor, "You have something new in Foxy" | **done (P4, ab34/p4-new)**: notify/ (SomethingNew, SomethingNewRules, SomethingNewWake, NewPeek, CashuIdPeek, SomethingNewAndroid, NewRun), PlatformBridge `somethingNew`; JobScheduler's periodic job in place of the push and BGTaskScheduler (D1, D8); see "SOMETHING NEW (P4)" above |
| FoxyBridge.swift `TorService.newCircuits` → push `_newCircuits` (M3) | Tor took NEWNYM: the page lets its spare go | **done**: TorMachine `onNewnym` (NEWNYM only, not a network move) → Tor.newCircuits → FoxyBridge.pushNewCircuits (TorResilienceTest, BridgeContractTest) |
| SomethingNewWake.swift `newBackground` (evaluated) | the background run inside a loaded page | **done (P4)**: WebHost.newPage, only where the activity is alive and its page loaded (D2); started under a ticket and read back (notify/NewRun.kt: Android's WebView has no callAsyncJavaScript) |
| FoxyWebView.swift `__foxyPageLoad` (Build 32) | which load of the page this is, for the beta reports | **n/a** while Android has no beta reports (LATER global; the page reads undefined as a first load) |
| FoxyBridge.swift `price` `source` (Build 34), PriceRules.swift `flash` | one source by name: Flash's GraphQL as "<usd> <seconds>", or mempool's or Kraken's alone | **done (P2c, ab34/p2)**: NetBridge `priceOne` and PriceRules.flash, iOS's rules case for case (USD, base / 10^offset, offset 0 to 20, whole numbers, 5,000 to 1,000,000 dollars, `errors` refused; handed over as plain decimals and whole seconds, as the page's `flashText` reads them). Flash's request: the fixed GraphQL POST to api.flashapp.me/graphql, its one Content-Type, no redirect followed, no cookies (Route's client keeps none), on SHARED_CIRCUIT (iOS's unlabelled session, which iOS's Route.start with no circuit rides). (At ab34/p2 Tor only, unlike iOS; since repin2, keeper 2026-12-11, as iOS: the open connection too once the person chose CONTINUE WITHOUT TOR.) mempool/kraken: the walk's source alone, 8/20 s and 10/25 s onion, 11/26 s in all. Any other name "No such price source."; a source that is not text is no source (the walk), as iOS reads it. PriceRulesTest (ParsersTests' two), NetBridgeTest (four), conformance flows-one-price.test.js (the page at Forge shows Flash's figure; with Tor off, the market's). contract.json and BRIDGE.md say so |
| NativeSeedBridge.swift `p2pkUseCheck`, P2PK.swift `Use`, CounterStore.swift quote index, SeedActions.swift (Build 33) | a mint quote's NUT-20 key from the words, m/129373'/30'/0'/0'/i, its own index (no pace, no 20,000), `use: "quote"` in the answer | **done (P2b, ab34/quote-keys)**: P2PK.Use (account 30'), CounterStore's `"quote"` (p2pkQuoteNext/Reserve/Confirm, noteQuoteServed; set aside and brought back with the lock index, the day's count kept beside it), SeedActions and SeedBridge (`p2pkUseCheck`, `p2pkQuotePubkeysCheck`). iOS's vectors byte for byte, and its belongTo table with a quote index (seed-order vectors). P2PKTest, CounterStoreTest, SeedActionsTest, SeedBridgeTest, SeedAdoptOrderTest, SeedOrderVectorsTest; conformance flows-quote-keys.test.js |
| FoxyBridge+CashuID.swift `cashuIdInboxOpen` `next`, `cashuIdWanted`, `cashuIdLookNext`; NostrInbox `onWrapRead`, `stableREQs`, `takeKept` | the next day's REQs kept for SOMETHING NEW's look; kept wraps opened first at the open | **done (P4)**: CashuIdBridge nextPlan/lookReqs/sentToday (IdInbox.stableReqs), onWrapRead, takeKept at the open (CashuIdPeekTest, CashuIdBridgeTest) |
| FoxyBridge.swift `mintRequest` `notMint` (Build 32) | no mint's question: left out of the beta reports' mint steps | **n/a**: ignored (no beta reports) |
| FoxyBridge.swift `betaStep` "queued" (Build 32), `betaReports` tester/pair/pairMake (Build 33), BetaReports*.swift | the beta reports' queue off the main thread, tester and pairing codes | **done** as stubs: "queued", and the off-beta state with the new fields (D5: beta reports stay stubbed) |
| FoxyBridge.swift `biometricReasons` + "Send everything" | SEND ALL asks the lock before it sends | **done**: PlatformRules.BIOMETRIC_REASONS, FoxyLang `bio_send_everything` in 35 packs |
| Localizable.strings ×34: "Scan what they sent", "Send everything", "You have something new in Foxy" | | **done**: 177 keys (FoxyLangTest). "Scan what they sent" is translated but not shown: iOS's `scannerPrompts` still lists only two prompts, so FIND LOST MONEY's scanner has a blank title on both platforms (copied as is) |
| NativeSeedBridge.swift `seedWipe` → SomethingNew.walletDeleted | DELETE ALL DATA turns SOMETHING NEW off | **done (P4)**: SeedBridge.seedWipe, after the wipe answered (SomethingNewTest) |
| FoxyBridge.swift `quietPage`, `routeToPageAfterRun` | no `_privacy` while the background run looks | **done (P4)**: NetBridge.pushPrivacy and tellPageTheRoute, FoxyBridge.torChanged (no warm onion either), routeToPageAfterRun |

### Build 32 and 33 outside-review fixes in native code

| iOS | What | Android |
|---|---|---|
| SeedPhraseShape.swift, PagePasteGuard.swift (M8, M12, L8, LOW-1) | the phrase check and the page guard read through NFKC, the ignorable code points and the controls (4,236, as ranges), numbered labels and rich text; fullwidth nsec refused | **done (P2a, ab34/p2)**: SeedPhraseShape.kt (`cleaned`, `FORMAT_IGNORED_RANGES`, `NOSTR_KEY_IGNORED_RANGES`, `LABEL_LONGEST`; the clipboard read, the keyboard's text and the page guard all read through it) and PagePasteGuard.kt's TEMPLATE, iOS's script at 9c904b80 byte for byte (SHA-256 pinned). SeedPhraseShapeTest (iOS's four new tests), PagePasteGuardTest, conformance paste-guard.test.js (iOS paste-prompt.js's 43 hidden and 11 fine cases; 38 of the hidden got through the old template) and paste-guard-chromium.test.js (the same in a real Chromium, and real drops). Chromium against WebKit: an `<input>`/`<textarea>` in Chromium takes a paste's or drop's plain text only, never text made from its rich text (WebKit makes text of it), so rich text reaches only a contenteditable (the page has none) or a listener reading the event's data; the guard reads it for every paste and drop all the same. Known limit on both platforms: an abruptly closed comment (`<!-->`, `<!--->`) ends there for both engines but the guard's reading skips to the next `-->`, so rich text with one after every word hides every other word from the guard (proved in Chromium; not fixed here, the template stays iOS's) |
| FoxyWebView.swift `attachShadow` (M7) | a function is a dictionary to WebIDL too; `clonable: false` always | **done**: Scripts.kt `noFrames` line for line (NoFramesGuardTest reads iOS's script; conformance no-frames' clonable case now also tries a function) |
| SeedActions.swift `forgetCardViews` (H14, L9) | card viewing keys go with the seed, also at an adoption the keychain would not answer for and at a create with no seed | had for a wipe and a replace (FoxyServices `seedChanged` wipes CardViewKeys); the two L9 edges **done (P2a, ab34/p2)**: SeedEnvironment `forgetCardViews` (FoxyServices: wipeCardViewKeys), called at an adoption the vault would not answer for (UNKNOWN_OUTCOME) and at a create that finds no seed, before anything can refuse. SeedAdoptOrderTest `cardViewsGoOnAnUnknownAdoptionAndAtACreateWithNoSeed` (fails at 3bb1869) |
| MintPush.swift `refused` (L10) | `"error": null` is no refusal | **done (P2a, ab34/p2)**: MintPush.refused reads `"error": null` as no error (a `method` named, even as null, is still a notification, as iOS reads it); the socket is kept. MintPushTest (its old "a key named is a key, even as null" case turned round, as iOS's was), MintPushesTest `anAnswerWithErrorNullKeepsTheSocket` (both fail at 3bb1869) |
| TapProtocol.swift `resetCounts` (L12) | a new payment's stall and misses start from nothing | **n/a**: Android has no write pump (its quick writes are still LATER, above): the payer writes every piece acknowledged through its link's own TapGattQueue, made new with each connection (AndroidTapCentral `Link`), so no stall or miss count outlives a payment. When the quick writes are ported, `resetCounts` comes with them whole |
| TorService.swift `watchCircuits` weak link (H10) | a replaced control link was kept alive by its own observer | **n/a** (looked at, nothing changed): the iOS bug was a reference-counting cycle Foxy made (link → its observers → a `then` → link) and a socket nobody closed. On Android the link is tor-android's own `TorControlConnection` (TorService `torControlConnection`, one per service); Foxy's one RawEventListener per link captures the ServiceDaemon, its `gen` and the main handler, never the link, and drops every event of an old `gen`; JtorctlControl holds the link until `close()` and is let go with it (TorMachine `relaunch`). The JVM collects cycles, so what keeps a link alive is only jtorctl's ControlParseThread, which ends when Tor closes the socket (`react()` reads end-of-file, wakes the waiters and throws). A relaunch unbinds the service (TorService.onDestroy: shutdownTor), so the old link goes with its daemon; only a wedged daemon that never exits keeps its parse thread and socket, which nothing of Foxy's prolongs |
| H13, LOW-4, LOW-5 (Ecash ID heard-day, inbox wake) | the heard-day waits for a clean drain, for every drain, and a wait that ran out with no route waits again | had: page only, brought by the pin (checked: iOS 229826e2 and 977bbd8f change no native file for them; their only native files are H14's SeedActions.swift and the paste guard's) |
| TorService.swift `setUpNudges`, Route.swift `lowData` | beta reports' counts | n/a (no beta reports) |
| FoxyWebView.swift `launchFacts` reads `notice` | launch speed on iOS | n/a (Android's LaunchFacts reads no queue) |

### Carried from the Build 31 catch-up (still LATER)

The spare's warm slots (speed), Nostr RelayHealth and Tor's timed nudge (reliability), today's REQs first and kept open
(speed), the Android payer's quick writes (needs a two-phone test), `reminder` and the till's four (stubs).

## You should know

- **SOMETHING NEW's first ask** is served since P4: the first home screen asks Android's question once. A phone that ran a
  build of this pin from before P4 (none was shipped) spent its one ask against the stub, and turns it on in SETTINGS.
- **REPORT A PROBLEM works on Android since P3** (ab34/p3-help), over Tor only, to iOS's collector. Its app line says
  `build`, `ios` and `phone` "other" (review M2, the recommended default): the page and the collector know only iOS's shapes
  (`build` 1 to 6 digits or "other", `ios` 1 or 2 digits or "other", `phone` an iPhone's model, "simulator" or "other"), so
  Android's versionCode (3) would read as an iOS build number, its version (16) as iOS 16 and the emulator as iOS's
  simulator. No value either allows says Android. The team sees an Android report as one whose phone, system and build
  are unknown (its `page` and `lang` still go). A `platform` field (page, collector and iOS) is the keeper's to choose.
- **A key named twice** in a report, an answer or the collector's reply is refused whole on Android (review M1): Apple's
  JSONSerialization keeps the first copy; whatever iOS does, Android never checks one copy and sends the other.
- **Flash's price after CONTINUE WITHOUT TOR**: decided (keeper 2026-12-11): Android now asks Flash on the open connection
  then, as iOS does (repin2). Never while Tor is up or merely still starting.
- **The paste guard's reading of a comment closed as `<!-->`** (both platforms, the template is iOS's): rich text with one
  after every word hides every other word from the guard while Chromium (and, by the HTML standard, WebKit) shows them all.
  Proved in a real Chromium (paste-guard-chromium.test.js's diagnostic). The page has no contenteditable and reads no
  clipboard data, so only a script reading a paste event's rich text could get it; for iOS to fix first, then copy.


Target: iOS **Build 31**, `b31/final-merge` at **ab276d8b** (Build 30's twelve branches, mint racing, the printed-QR phone
work, and their fixes). The page is pinned at the released Build 31, **101c8577**: after ab276d8b it changed only the page (the race's no-answer error became a catalog string, 97264a4d) and `project.yml`; no native file changed.

# Before: the Build 31 catch-up (android-b31)

## Every native iOS change from 2cb3fd1d to ab276d8b, and where Android stands

Read from `git diff 2cb3fd1d ab276d8b -- Foxy/` (31 Swift files). Status is Android's on `android-b31`: **done** (ported
here, with its test), **had** (Android had it before this branch), **LATER** (not built yet, with the reason), or
**n/a** (nothing on Android matches).

### New and changed bridge actions and pushes (the page calls these)

| iOS | What | Android |
|---|---|---|
| FoxyBridge+QrBox.swift `qrBoxAsk` (new) | a 3.3 card's daily mailbox: one box on one fresh circuit, the four `QrBox.relays` at once, raw kind-1059 events back, per-relay share of `most`, 20 s patience, cut 3 s after the second relay ends | **done**: QrBoxBridge, nostr/QrBox.kt (QrBoxTest) |
| FoxyBridge+QrBox.swift `qrNotePost` (new) | a note about money sent to a card's printed code: NIP-44 wrap to the box from a throwaway key, `work` tag (20 bits of SHA-256(c ‖ u64 n)), signed, posted to the four relays, answered at two | **done**: QrBoxBridge, nostr/QrBox.kt `QrNote`, ground on its own thread, counted in money in flight (QrBoxTest, the shared vectors' work) |
| CardViewKeys.swift `cardViewKey` (new) | a card's viewing key v kept/read/wiped beside its V, in the keychain like c; never in the page's store | **done**: bridge/CardViewKeys.kt, sealed files under their own Keystore key, **wiped with the seed** (FoxyServices `seedChanged`; iOS wipes them only on a reinstall, see below) (CardViewKeysTest) |
| FoxyBridge.swift `mintRequest` `warm: "twin"` | a second warm slot (WarmSlots): a card payment's swap raced on the spare and the twin | **LATER**: Android has never kept the spare's connection (ROUTE.md); `warm` of either kind is only a circuit label there, which is all the race needs (each ask rides its own circuit). Speed only |
| FoxyBridge.swift `mintRequest` `clock: true` | the answer's first line is "<status> <unix seconds>" from the mint's `Date` header (the printed-QR payer dates by the mint's clock) | **done**: NetBridge `clock`, RouteAnswer.Done `date`, NetBridge.httpDate (NetBridgeTest) |
| FoxyBridge+MintPush.swift `mintQuoteSubscribe`/`Unsubscribe` `kind: "melt"`, push `_meltPushed` | a melt the mint answered PENDING followed by its NUT-17 socket, as a nudge to the sweep; at most one melt socket, five minutes; mint sockets only to a mint (`mayHoldMintSocket`: never Foxy's site or an explorer) | **done**: MintPush.Kind, MintPushes, MintPushBridge, HostApprovals.mayHoldMintSocket (MintPushBridgeTest) |
| FoxyBridge+Delivery.swift `nostrSend` `ecashId: true` | a payment to an Ecash ID is taken only when a relay its day inbox listens on took it (never relay.damus.io alone); else refused and the payer keeps it | **done**: NostrDelivery.verdict `counted`/`countable`, DeliveryBridge (NostrDeliveryTest, DeliveryNostrTest) |
| FoxyBridge+CashuID.swift `cashuIdInboxOpen` `skip`, push `_cashuIdArrived(body, index, wrap)` | wraps the page handled already are not opened again; the wrap id goes back with each payment; the day inbox never listens on relay.damus.io; today's REQs first and kept open | **done**: CashuIdBridge.skipIds, IdInbox skipWraps/onPaymentWrap/listenOn (B30InboxRulesTest); today's REQs first and kept open: **LATER** (below) |
| FoxyBridge+CardMail.swift `cardMailLook` `box: "hand"/"zero"` | a look in one kind of box keeps apart from the relays the other kind's looks used in the last 10 min | **done**: CardMailBridge.avoid/noted, IdInbox avoid/hostsTried/ordered (B30InboxRulesTest) |

### Money and keys

| iOS | What | Android |
|---|---|---|
| CounterStore.swift, SeedActions.swift, SeedCandidates.swift (B4-H13) | p2pkConfirm moves the lock index far only within an hour of a restore the person started by typing words (first adoption only); otherwise by at most `P2PK.mostReserved`, taken from the reservation pace | **done**: CounterStore.restoreStarted/restoreRunning/takePaceLocked, SeedCandidates.firstAdoption, SeedActions.adopt (SeedActionsTest, CardNeonAuditTest) |
| CardGate.swift | card 3.3's instructions allowed through the gate: 0x1F (printed code keys, viewing key), 0x28–0x2B (a pickup from the printed code), 0x2C (pickup owed, ring) | **done**: CardGate.INSTRUCTIONS 42 (CardGateTest, the fake host's card-host.js) |
| NativeSeedBridge.swift `adoptRecord` at GET_INFO (backlog 551, M04) | a card's record kept once GET_INFO says whether it has an owner | had (Android's RECORD_KEPT_AT_INFO, CardOwnerGate.kt) |
| Keychain/P2PK.swift | comment only | n/a |

### Security guards

| iOS | What | Android |
|---|---|---|
| SeedPhraseShape.swift `refusedOutright`, SeedPasteboard.swift | clipboard text over 262,144 UTF-16 units, or holding a Nostr secret key (nsec1 / ncryptsec1 and 50 bech32 letters, white space and zero-width characters left out), is never handed to the page | **done**: SeedPhraseShape.refusedOutright, ClipboardFilter.forPage (SeedPhraseShapeTest) |
| PagePasteGuard.swift | the page guard refuses the same pastes (`outright`), and `execCommand` runs only `copy` | **done**: web/PagePasteGuard.kt TEMPLATE at ab276d8b (conformance paste-guard.test.js) |
| FoxyWebView.swift `noFrames`, `switchOffWebRTC`; WebSchemeHandler.swift `framesAllowed` (keeper 2026-12-02, 6a) | no frame element can exist in the page (createElement refusal, every parser's answer scrubbed, frames taken out as added, window.open null, document.write only the language pack's tag, customElements.define refused), and no child frame navigation | **done** (keeper 2026-12-04, d6 A): web/Scripts.kt `noFrames`, iOS's script line for line plus Chromium's fenced frames and markup methods, first in every frame; `WebHost.framesDocument` refuses a frame's document natively, the stand-in for `framesAllowed`/`takeOutFrame`. The frame guards stay the second layer (their load handler finds a frame's window by its frameElement, since noFrames answers null for contentWindow). Known Android-only limit: a frame in a closed declarative shadow root of the page's own markup (none in the pinned page; checked). NoFramesGuardTest, conformance no-frames*.test.js, SECURITY-INVARIANTS S17a |
| NoSystemPaste.swift (keeper 2026-12-03, "A") | no system Paste and no drop into the page: WKWebView and its content view refuse every paste action and drop; WebKit's DOM paste callout off | **done**, Android's way: QuietKeyboardWebView takes Paste out of every selection menu and refuses drops, and the keyboard's Paste key pastes nothing (PhraseInputTest). A keyboard's clipboard strip still types its text (held to the phrase check) |
| FoxyBridge.swift `FaceLockSeen` (review of b32/paste-active, L2) | a Face ID "no" before a trip to the background no longer holds clipboard asks after it | **done**: PlatformBridge.away clears the no (ClipboardAskTest) |

### Speed and reliability (no bridge change)

| iOS | What | Android |
|---|---|---|
| Route.swift, WarmSlots.swift | the spare's kept connection in two slots | **LATER** (as above) |
| NostrInbox.swift `RelayHealth` changes | relay skip record cleared only on a network move or Foxy's own Tor restart (15 s quiet after), never fewer than `relaysWanted`, skipped relays asked last | **LATER**: Android has no RelayHealth yet (owed since Build 29); reliability only |
| NostrInbox.swift `hintRelay`, OnionInbox.swift `newPath` (8fc89c62, e7f7d2b2) | a request names one relay (one being listened on first) and a 64-bit onion path, so its code fits one still QR | **done**: NostrInbox.hintRelay (a listening relay first, else the first: no skip list on Android), OnionInbox.newPath (NostrInboxTest, OnionInboxTest) |
| NostrInbox.swift `avoid`, `hostsTried` | card box looks keep apart (above) | **done** with cardMailLook |
| CashuID.swift `listenAsks` order, `todayFirst`; NostrInbox `stayOpen` | today's REQs sent first and kept open | **LATER**: speed only; Android still sends today's REQs last, where they stay open, so a payment made while Foxy is in front is still heard |
| TorService.swift, TorReturn.swift (Build 30 return speed) | a timed nudge 10 s after NEWNYM if no host answered; `networkMoved`/`torRestarted` notices for RelayHealth; quote sockets ended at NEWNYM | quote sockets ended at Tor's new circuits **done** (Tor.kt onNewCircuits, MintPushBridgeTest); the timed nudge and the networkMoved/torRestarted notices **LATER** with RelayHealth (Android's TorReturn has its own counts) |
| TapLink.swift, TapProtocol.swift (SPD-15) | the iOS receiver offers write-without-response; the iOS payer sends all but each message's last piece that way | n/a for Android's receiver (it offers write with response only, which iOS still serves); the Android payer's quick writes are owed (LATER: needs a two-phone field test, as iOS says) |
| FoxyWebView.swift splash backstop 20 s on a first install; LaunchBlack colour | first-install splash time | **done**: SplashCover.backstopMs, MainActivity reads the seed on the seed thread (SplashCoverTest); LaunchBlack is an iOS asset only (n/a) |

### Tests, docs and fixtures

FoxyTests (B4ConnNostr, NativePaste, QrBox, Route, SeedActions, SeedPhraseShape, TapProtocol, TorObserverOrder,
TorRebuild, WebRTCBlock and others) are read for the rules each port pins. `tests/fixtures/card-gate-flows.json` and the
new `tests/fixtures/qr-claim/*` are carried in stage 2 where the conformance suite uses them.

## The re-pin to ab276d8b (stage 2)

`tools/sync-core.sh ab276d8b7c5dc9ce4b32f1bc1bd704e1c4efe162 <ios clone>`, `tools/verify-core.sh`: 66 files, page hash
`65ee8bca…6267696` (2796088f… at 2cb3fd1d). contract.json: 441 refs moved by git's line mapping, 4 found by their token,
one rewritten by hand (`covered`'s splash backstop is now `splashBackstop`), none lost; 110 actions (107 + `qrBoxAsk`,
`qrNotePost`, `cardViewKey`), 38 pushes (+ `_meltPushed`), 167 entries. New fields: `mintRequest` `clock` and `warm`
"twin", `mintQuoteSubscribe`/`Unsubscribe` `kind`, `nostrSend` `ecashId`, `cashuIdInboxOpen` `skip`, `_cashuIdArrived`'s
third argument, `cardMailLook` `box`. The page now asks `cardOwnerC`, `cardOwnerSign` and `cardSecretKeep` through
`cardNativeProved`, which contract.test.js now reads. Fixtures: `card-gate-flows.json` from ab276d8b (iOS keeps a card's
record at GET_INFO, so CardOwnerGateTest names no difference any more); `qr-claim-note.json` is iOS's
`tests/fixtures/qr-claim/note.json`; money, tap and seed-order vectors made again (only their source line moved). The fake
host: `card-gate.js` keeps the record at GET_INFO (iOS harness), `card-host.js` carries the 42 instructions;
`flashcard-card.js` stays Android's 2.3 model (iOS's 3.3 model changes are not used here). Conformance 126 of 126.

Gradle: run it with `--no-watch-fs` in a worktree under /private/tmp: with file-system watching on, a test run compiled
sources older than the ones on disk (a test of this branch failed on functions that were there).

## Open questions for the keeper

1. ~~**Frames.**~~ Decided 2026-12-04 (d6, A): iOS's rule is ported (Scripts.noFrames); both platforms now run one
   script, Android's with Chromium's additions.

## The build-4 re-pin (done) and what the next one needs

Android is pinned to iOS **Build 29**, getfoxy/iOS `main` at **2cb3fd1d** (`core/PIN`), a fast-forward from Build 28
(c493417f).

**2cb3fd1d over c493417f (29 Nov):** a new bridge action, `mintStop` (107 actions): the GETs still out on one circuit
are stopped and answered as stopped, never a POST; Android serves it from NetBridge (NetBridgeTest
mintStopStopsOnlyTheGetsStillOutOnItsCircuit, mintStopRefusesWhatIsNotACircuit), gated as iOS's StoreGate leaves it.
The page brings the rest (CLEAR re-teach, a swap sent again on its own circuit or a spare, the backup counters' guard,
invoice expiry, the warm-up cap, the books). contract.json: 291 refs moved by git's line mapping, 4 by their token,
none lost; vectors made again. Conformance 125 of 125. **Not ported yet (later, reliability, no bridge change):** iOS's
Nostr RelayHealth (a relay whose listen is refused twice while another takes it is skipped 30 min by every inbox),
BetaReports' transport words and its retry after a return, and Tor's lows N1, N2 and LOW 6 (TorService, TorReturn,
FoxyBridge+Delivery, OnionPost).

**Build 28 (c493417f):** its page is byte for byte 71b3c35f's, the commit build 4 was built and checked against: before
pushing, iOS reworded two commit messages and replayed the history after them. The iOS commits named below (d0deb8bb,
850dad5f, acba4461, 76377ef8, 71b3c35f and those of the iOS branches) are the local ids of that work; their content is
in getfoxy/iOS's history under new ids.

**71b3c35f over 76377ef8 (27 Nov, night):** page only. A PIN can reach only the card it was typed for, never a
drop-off's card (fcDpTake, fcPayRun; Android has no copy of either, so the page carries it); HISTORY's status words are
translated before the time is prefixed. tests/flashcard-card.js changed only a comment of its 3.2 model, which Android's
stand-in does not have. contract.json: every ref the same (4 found by their token), 106 actions; vectors made again
(only their source line moved). Conformance 125 of 125.

**76377ef8 over acba4461 (27 Nov, evening):** native: the BACKUP words screen (SeedScreens.swift: the eye, TAP TO REVEAL
at the foot, no route to the delete prompts, `seedShow` answers no `delete`) and six card-sheet lines (`pat.g.`), ported on
`ab4/g-native` with the hold-through check. Page: the change tap's amount, one tap for payment and change (hold-through),
no PIN just for change, offline change drop-off, set-up without the per-second limit, Deposit from afar and Drop Off IDs
on (CARD_DELIVERY), drop-off pickup rules, the receive, MY ECASH ID, HISTORY, SEND, cards and backup screens, fuller
top-ups. contract.json: 150 refs moved by git's line mapping, 4 by their token, none lost; no entry added or removed
(106 actions). iOS's fixtures did not change; tests/harness.js changed only in its fake mint (NUT-09), which the
conformance suite does not use. The money, tap and seed-order vectors were made again (only their source line moved).
One flow followed the page: MY ECASH ID shows the same ID until it is paid or named (iOS a3b0e29e), so the several-IDs
flow marks the first paid before asking the next, as iOS's tests/cashu-ids.js does. Conformance 125 of 125.

**acba4461 over 850dad5f (27 Nov):** its native changes were ported on their own branches (the card sheet's opening
and a queued card command after a new look, B4-H02; the tap receiver's own didAdd, M02; a Nostr receive key kept while
its relays reconnect, B4-H04; the paste guard's captured built-ins, B4-H15). Page: the early link opens whatever the
balance and once Tor is up (M01), the tap payer listens again after a tap that gave nothing (M22), the till drain reads
the Replace hold per row (B4-H08), the planted-piece card fixes, five new lines in 34 languages. contract.json: 190 refs
moved by git's line mapping, 4 found by their token, none lost; no entry added or removed (106 actions). iOS's fixtures
did not change; tests/flashcard-card.js changed only for a 3.2 card (LOAD_PROOF's short form), which Android's stand-in
does not model, so `conformance/lib/flashcard-card.js` is unchanged. The money, tap and seed-order vectors were made
again (only their source line moved). Conformance 120 of 120.

**850dad5f over d0deb8bb (27 Nov):** page only on the native side (the tap latch, 6b61cd6f, and the phrase check,
c8c8faf1, were ported on their own: `ab4/tap`, `ab4/host`). The card change work (at most 6 change pieces of the card's
own; fewer change pieces looked for only where the least-change set would need the PIN; a PIN held to the card that
refused, B4-H07; card sheets always count down, B4-H06; fcWriteAgain's timer checks the flow, M23), a card's HISTORY of
its payments at other phones, the translator's hang (B4-H03) and language packs. contract.json: 117 refs moved by git's
line mapping, 4 found by their token, none lost; no entry added or removed (106 actions). iOS's fixtures did not change;
the money, tap and seed-order vectors were made again (only their source line moved). Conformance 120 of 120.

## The build-4 re-pin

Repeatable steps (the second re-pin is the same list):

1. `FOXY_IOS_REPO=<ios clone> sh tools/sync-core.sh <commit>` then `sh tools/verify-core.sh` (regenerates `core/web`, `core/PIN`,
   `core/SHA256SUMS`; the page hash is printed).
2. Contract refs: every `file:line@token` in `conformance/contract.json` moved from the commit it was written at to the new one by
   `git diff -U0` line mapping (per ref: find the commit whose line carries the token, map through the diff; where the hunk covers
   the line, take the nearest line with the token; check by hand any that moved more than a few hundred lines). Take every
   `nextPin` off, give entries built ahead their page lines, add or remove entries the new page needs (compare
   `bridgeAsk(` calls, pushes and `docs/THREAT-MODEL.md` §1 at the commit with the contract and `FoxyBridge.swift`'s handlers), then
   `node conformance/tools/contract-table.js --write` and fix BRIDGE.md's counts paragraph by the numbers
   `contract.test.js` checks. Check with `cd conformance && FOXY_IOS_REF=<ios clone> node --test test/contract.test.js`.
3. Fixtures: `git -C <ios> show <commit>:tests/fixtures/<name>` over the Android copies of the files that differ
   (`card-gate-flows.json`, `flashcard-counts-23.json`; `native-store.json` is Android's own shape: only its `free` list is compared);
   run `tools/money-vectors/generate.sh <ios>`, `tools/tap-vectors/generate.sh <ios>`, `tools/seed-order-vectors/generate.sh <ios>`
   (each compiles a Swift script with swiftc; never xcodebuild). Update `app/src/test/resources/fixtures/README.md`.
4. The fake host's models (`conformance/lib`): `card-gate.js` is iOS's `tests/harness.js` `cardGate` three-way merged
   (`git merge-file` of iOS's function at the old pin, Android's file, iOS's function at the new pin; Android's own lines are the wrapper,
   `signed`, the move-to-end of `setUp`, sixteen moves and lifts, `selected`, `pageGone`, `loadAllows`, and BIP-340 over Buffers), and
   `flashcard-card.js` the same from iOS's model. Replay `card-gate-flows.json` through it (`harness.test.js`), and the Kotlin
   (`CardOwnerGateTest`, whose step list must name every step the recording has: `nonce` came at this pin).
5. Flows: `cd conformance && FOXY_IOS_REF=<ios clone> npm test` (all flow files, then the coverage check). The new page asks for a named
   card's PIN (`cardPinUnbound`): the flows say `anyCard: true`.
6. Gradle through the lock: `:app:testDebugUnitTest` in full, then `:app:lintDebug :app:assembleDebug`.

What this pin found and did:

- Page: 66 files, hash `368a4475…03d440f757` (at 7df1ac05 it was `80725c39…`; the page is now split in many files and 35 more of them
  are language files).
- Contract: 162 entries, 106 actions (the 102 of build 3 plus `cardOwnerNeedsProof`, `cardTapReady`, `onionOpen`, `onionDrop`,
  `mintQuoteSubscribe`, `mintQuoteUnsubscribe`, less `pasteStart` and `pasteStop`) and 2 messages, 54 native-to-page items (a new
  push `_cashuIdCopiesHeard` was in the page and not in the contract). All eight entries built ahead are `done at d0deb8bb`: no
  `nextPin` is left, and `conformance/lib/gone-at-next-pin.js` is gone with its two uses. `cashuIdInboxOpen` carries the page's
  `today` (Android's `CashuIdBridge` already reads it). `cardTapReady` has a p1 stub (the page now sends it).
- Flows that now post what was built ahead: `onionOpen` and `onionDrop` (flows-onion: PAY opens the way, the pay screen's own
  `onionEarly` opens it and `onionCool` lets it go), `mintQuoteSubscribe`, `mintQuoteUnsubscribe` and `_quotePushed`
  (the new flows-instant.test.js, over a fake mint that says it pushes quotes: NUT-17), `clipboard` and `cardOwnerNeedsProof`
  (already posted), `cardTapReady` (flows-p3). They are off the coverage file's NOT_EXERCISED list.
- The home screen of build 4 stays on the RECEIVED screen after a funding and lets its tap listen go there; DONE brings home back and
  it listens again. The tap flows press DONE (`toFundedHome`) and allow the listen's one "Stopped." and one saying of an unavailable
  radio for each listen.

## Not done: nothing is left waiting for the next pin

Nothing is waiting. The next re-pin is iOS's next build.

## The build-3 re-pin (kept)

Android is pinned to iOS **build 3**, `b30/final` at 7df1ac05 (`core/PIN`, 2026-11-24, the final build 3; first taken at b377babd, whose
native code is the same: since it, the page's store-doors list frees `_onNameAgain` and `_onPasteAgain`, and the rest is tests; the repository named stays
getfoxy/iOS). The steps were run on `android-b3`, which carries `android-b3-fixes` (the Android audit of 2026-11-23):

1. `tools/sync-core.sh 7df1ac05dae90f7324ed27f28dc4785d51ce2c5e ~/Desktop/Foxy`, `tools/verify-core.sh`: 31 files, page
   hash `80725c39…f5c19a246c7a` (at b377babd `5c06d620…358265f5`).
2. contract.json: refs moved to b377babd by git's line mapping from 69108290, each token checked on its new line (three
   re-found by hand: `p2pkKey`, `pasteStart`, `captured`). Three actions added: `cardAuthNonce` (the card's proof of its
   key over the phone's own sixteen bytes), `nameFieldStart` and `nameFieldStop` (NAME CARD's keyboard: Android keeps
   the page's own field and raises its keyboard, `bridge/NameField.kt`); five pushes added (`_pasteAgain`, `_nameAgain`,
   `_nameTyped`, `_nameDone`, `_nameGone`, of which Android sends only `_nameAgain`). `captured` is served but no longer
   asked, and `_captured` and `_screenshot` land on nothing (iOS 0b5044bc took the page's capture code out: `notInPage`).
   `share` may answer "cancelled"; `nostrSend` gains "That is not a message Foxy will send over Nostr.". 102 actions,
   BRIDGE.md regenerated.
3. Fixtures: `card-gate-flows.json` and `delivery-bodies.json` copied from b377babd; `native-store.json` and
   `store-page.json` gain the two NAME CARD free actions; every other copied fixture the same bytes.
4. `tools/money-vectors`, `tools/tap-vectors` and `tools/seed-order-vectors` run again. The last two needed a stand-in
   each for what build 3's sources newly name (`P2PK.lastScanned`; `TapReceiver`'s two waits, read from TapLink.swift).
5. Conformance: `lib/flashcard-card.js` refreshed from iOS's at b377babd; the fake host's owner-key rule
   (`lib/card-gate.js`) follows iOS build 3's `cardGate` (the phone's nonce, the owner key noted, set-up numbers kept
   only at a proved claim of ours, figures held at the first owner's read, rate bounds, whole reset only).

Every native (Swift) change of build 3, `git log 69108290..b377babd -- Foxy/`, was read and either ported, found
already on Android, or found to have nothing to match; the table for each area is in the build-3 catch-up report.
Nothing that moves money behaves differently from iOS build 3 except where the report says so.

## The build-2.1 re-pin (kept)

Android is pinned to iOS **build 2.1**, `b28/build2` at 69108290 (`core/PIN`, 2026-11-23; the repository named stays
getfoxy/iOS). The steps were run on `catch-up-build21`, as the build-2 re-pin's below:

1. `tools/sync-core.sh 691082903a9bee6b25d14a5ec2750633d5325be4 ~/Desktop/Foxy`, `tools/verify-core.sh`: 31 files, page
   hash `a07399ee…7447ab08e`. `foxy-wallet.js`, `foxy-tor-gate.js` and `index.html` changed; no file added or removed.
2. contract.json: 372 refs moved to 69108290 by git's line mapping (`git diff -U0`) from c5754036, each token checked on
   its new line; none lost. No bridge action or push added or removed (the page asks exactly the contract's actions).
   `httpsPost` gains "You did not allow Foxy to contact <host>." and `onionPost` "That is not a payment Foxy will send."
   (NET-H2, below), with refs to DeliveryRules.swift. BRIDGE.md regenerated.
3. Fixtures: `card-rate-vectors.json` (recorded again by iOS 64b732e3: limits turned off, a peg kept at a set-up, 13,295
   cases and 24 saws), `flashcard-transcript-30.json` and `flashcard-transcript-31.json` (recorded again by iOS f0bfc7b2
   from Island Bitcoin's 3.0 and 3.1 merged onto D228: GET_INFO P1 = 4 byte 55 is F7, the wait on every payment clear on
   3.x) copied again; every other copied fixture the same bytes at 69108290. Not copied: `leftovers.json` and
   `upgrade-rows.json` (the iOS upgrade's leftovers check, which Android does not have, below).
4. `tools/money-vectors`, `tools/tap-vectors` and `tools/seed-order-vectors` run again: only their source line moved.
5. Conformance: `lib/flashcard-card.js` refreshed from iOS's at 69108290 (D228's F7 03, 3.0's LOAD_PROOF 04 form, D212);
   the fake host's owner-key rule (`lib/card-gate.js`, `lib/card-owner.js`, `lib/host.js`) and its `onionPost` hold the
   red team's rules below, as iOS's tests/harness.js does.

### Every native change from c5754036 to 69108290, and where Android stands

From `git log c5754036..69108290 -- Foxy/` (the red team of 2026-11-22):

| iOS commit | What | Android |
|---|---|---|
| 67acc35c | Route.clearPathProblem: the open connection checks a URL again as it would leave (a caller's check was made before a wait), never an .onion | **ported**: `Route.clearPathProblem`, checked in `Route.start` before `RouteHttp.clearCall`; ClearDns still refuses an onion behind it (`RouteClientTest`) |
| 7747850a | Tor's per-request sessions ephemeral, no credential store: no TLS session cache shared across circuits, no lasting HSTS list | **ported**: each circuit label's OkHttp client has its own TLS context, so its session cache is that label's alone (`RouteHttp.Circuit.tls`); OkHttp keeps no HSTS list and no credentials, and Android had no cookies or cache already |
| 64b732e3 | Red team H3, H4, M5: a peg of 0 never re-pegs (`repegged`); a SET_LIMIT_PIN 9000 never replaces a kept peg (`pegsAtSetUp(seen:pegs:)`); no yes to an 80-byte reset, the dialog names an opening only for one byte; a load signed only for the card held in an open session (`loadSigns`); a gone page ends its card session | **ported**: `CardOwner.repegged`, `pegsAtSetUp(seen, pegs)`, `approval`, `question`, `loadSigns`; `CardOwnerGate.loadSigns`, `pageGone`; `SeedBridge.cardOwnerSign` (a load asks the gate, on the main thread); `CardBridge.pageGone` (the session ends whether or not a sheet is up, `tap` moves on, the yeses go). `CardOwnerRedTeamTest`, `CardOwnerApproveTest`, `CardRateVectorsTest` |
| 51ad6121 | NFC-H1: a card chosen again drops what the phone kept of its grant and limits, its key stays; a refused SELECT leaves nothing (`CardOwner.seenAfterSelect`) | **ported**: `CardOwner.seenAfterSelect`, `CardOwnerGate.selected`, called from `CardBridge.send` on every SELECT answered for the card in hand (`CardOwnerRedTeamTest`, `CardOwnerApproveTest`) |
| ecc4d0c3 | NET-H2: `httpsPost` to a website Foxy has not contacted asks first (HostApprovals); `onionPost` one payment's shape (1 to 500 proofs with id, secret, C) and size; `nostrSend` the page's own largest (DeliveryRules.swift); the host dialog's words name "a request that names a website" | **ported**: `bridge/DeliveryRules.kt`; `NetBridge.httpsPost` asks through `HostApprovals` before posting and checks Tor again after the dialog; `DeliveryBridge.onionPost`, `nostrSend`; `HostApprovals.message` (`DeliveryRulesTest`, `HttpsPostTest`, `DeliveryBridgeTest`) |
| a7cf8426 | LOCK-H2, QR-H1, LOCK-H3: going to the background closes what is over the page (alerts answered no, the scanner cancelled, the share sheet and the export sheet closed with its file deleted, the live camera stopped); `PromptQueue.cancelAll` | **ported in part**: `PromptQueue.cancelAll`, run from `WebHost.letGo` as Foxy is put away (`PromptQueueTest`). Already so on Android: the scanner (`ScannerActivity.onStop` answers cancelled and lets the camera go), the live camera and the paste button (`PlatformBridge.letGo`, `MainActivity.onStop`), the seed screens. **Not ported**: the share and export sheets. On Android they are other apps' screens (the chooser, the system's save screen), and Foxy is put away the moment one opens, so going away cannot be told from opening one; the export holds no file of Foxy's (the text is written only into the document the person makes). See "Decisions for the keeper" in the 2.1 report |
| 9c913786, 47cc2b16 | LOCK-C1: the time away counted on a clock that runs in sleep and that setting the date cannot move; any real trip to the background told as one second at least, so the page locks (the grace under a second dropped); the return cover waits for the lock | **ported**: Android already counted on `SystemClock.elapsedRealtime()` (counts sleep, not settable; no wall clock to go backwards). `PutAway.pageAway` makes any put-away at least one second, and a screen-lock confirmation answered no too (`PutAwayLeavingTest`). Android has no return cover. A trip shorter than ProcessLifecycleOwner's 700 ms stop delay is no put-away at all on Android (nothing is let go, Tor is not parked), so the page is told nothing; device test |
| b492ee6c, 7d9ab7d2, 24873d72, 053971a5, 41c8bdc2, 05dc4906, 972caf2d, c8d1a210, ae2483f6, 25d0263a | the upgrade launch's money rules (WebStore.alwaysMoney, `byEntry`, `offList`, `quoteMayBeMoney`'s `tillLocked`, Leftovers.carried and its versioned second carry round for card rows, `foxy.till.sales`, quarantine and the Ecash ID's rows; StoreLaunch's `carriedOwed`, StoreStages' check) | **nothing to match**: Android brings the WebView's old store into the native file whole at the first launch and never stops on leftovers or asks a mint about them (the keeper, 2026-11-12; docs/ANDROID-MAPPING.md "Storage"), so every row these carry (card rows, quarantine, sale notes, the Ecash ID's) is in Android's file already, and none of these keys can stop its launch (`OldStore.isMoney` is the piles, the log, words and the on-chain records) |
| 19b17e9d | comments only (FieldLog, Print, BetaReports, BetaReportsApp): the connection diary file, beta reports' gate by receipt | nothing to port; Android's FieldLog keeps its own diary (`FieldLog.saveForNextRun`), and beta reports stay off (`betaReports` the contract's stub) |

The page's own changes (101 commits: the till, units, split bills, the card screens, the lock's inert content and the scan
screen's camera off while FOXY IS LOCKED is up) ask no new bridge action; iOS's own suites run them.

Needs a device (no emulator image, no Android phone here): a trip to the Recents screen and back under a second and
over it (the page locks for each that is a put-away); a host dialog, a seed or card question up when Foxy is put away
(answered no, gone on the way back); a first `httpsPost` to a new website (the dialog, Allow and Don't Allow); the
per-circuit TLS against real mints over Tor (resumption within a label, none across labels); a card chosen twice in one
tap and a top-up after it.

## Ahead of the next pin: the 2026-11-23 audit's fixes (android-b3-fixes)

Native changes made on Android before iOS build 3 is pinned. What each does, and what the pin must bring with it:

- **AND-H10 (the owner key's limits).** `CardOwner.repegged` holds a limit written with nobody asked to the figures kept for the card (`Peg`, now with `held`: the card's figures at its first owner's read here, for both units), never to what GET_INFO said in the tap; a yes's figures are kept for both units; a GET_KEY that changes mid-tap starts the seen card afresh; only SET_OWNER P1 = 0 notes a card as set up. This follows iOS build 3's rule as it stood uncommitted on b30/postfix-native (59903a56). `card-rate-vectors.json` is the same bytes as iOS build 3 at b377babd; `card-gate-flows.json` was copied again at b377babd and `CardOwnerGateTest`'s `H10_SIGNS` and `H10_REFUSES` are gone (the recording agrees). iOS build 3's later card fixes (B3-H6, B3-H7 with `cardAuthNonce`, CRD-H1, CRD-H4, the kept lists set aside whole) are ported on branch ab3/card; `cardAuthNonce` needs its contract entry and `conformance/lib/card-gate.js` (and `flashcard-card.js`) may need refreshing from iOS's tests at the pin.
- **AND-H11.** A SELECT on its way chooses nothing and drops the grant; a command with no answer drops what the card said (`CardBridge.lost`). Compare with build 3's nil-SELECT clear at the pin.
- **The Nostr inbox's close** answers an open still waiting with no, once (as iOS 9274f963).
- **Android only:** the store reads values over 1 MiB in pieces (AND-C1); a seed behind a screen lock that was taken off reads invalidated and REPLACE AND RESTORE may write typed words over it (AND-H6); Tor's control link given up relaunches Tor; the relay frame counter ends a reply head at a bare line feed (AND-H13); `onionPost`, `nostrSend` and `httpsPost` count as money in flight; a page whose process ended is not made again after its activity went; questions are taken down with the page and answered no while Foxy is away; clipboard, header, DNS and animated-code limits; release builds keep no payment steps on disk.

## The build-2 re-pin (2026-11-22, kept)

Android was pinned to iOS **build 2**, main at c5754036. The steps below were run on `catch-up-build2`; what each found:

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

## Captive Wi-Fi pill (b32/captive)

The native strip is gone and `captive` rides in the `_privacy` snapshot. Until `core/` is re-pinned to a page that carries iOS b32/captive-pill (SIGN IN TO WI-FI in the price pill), Android shows no sign-in hint at all: merge this branch together with that re-pin. After a sign-in (flag cleared, network still there) Tor is asked to try again.

## Outside audit #3, Part B: activity, camera, page view and tap (ab34/r3-ui)

Fixed on Android only (none is a page change); tests in `r3probe/R3UiProbeTest`, `tap/R3TapProbeTest`, `QuestionLeftTest`
and the instrumented `PageFieldsTest`.
- **M7**: FRESH_TASK starts a fresh explicit launch (MAIN/LAUNCHER, or a debug `foxy:` ACTION_VIEW) carrying only
  `QuestionLeft.fresh`'s allowlist: a card tap's two extras (CardTapActivity's own, never from Recents) and, in a debug build,
  the three test switches. CLEANED carries this process's random word (`QuestionLeft.cleanedPass`), not `true`. Every extra
  MainActivity reads goes through `readable`/`string`/`flag` (BadParcelableException and RuntimeException caught; an
  unreadable intent becomes an empty one). A question's launch that throws answers its waiters (camera and Bluetooth
  unanswered, notifications no) through `OneAtATime.ask(failed = …)`, now or when its turn comes.
- **M8**: `scan` and `previewStart` asked while Foxy is away are refused (Cancelled. / no camera view), and WebHost checks
  again inside the camera question's answer (no scanner, no pane bound with Foxy away).
- **M9**: the page's WebView is IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS and (API 30+)
  IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS; the page's fields still take the keyboard (PageFieldsTest).
- **M10 (tap)**: the central keeps a BluetoothDevice only for an advertisement TapScanRules takes; `devices`, TapPayer's
  `seen`/`skip` and TapProximity's last-advert maps are `Recent` (LRU, 256).
- **LOWs**: PhraseInput measures SHORTEST after NFKC (plain ASCII stays on the fast path); NameField's 300 ms raise and
  an export's answer are dropped once their page went (`pageTurn`, bumped at pageGone); the last PAYMENT frame is held to
  MOST_PAYMENT_TOTAL with the parts; OPEN SETTINGS over a receiver Foxy made by itself clears `byItself` before
  `retryConsented`, so the press asks the system's question.

## Outside audit #3: the keys and the seed (ab34/r3-keys)

Local/reports/build34/OUTSIDE-AUDIT-R3-2026-12-12.md Part B, as verified in VERIFY-FIX-r3-android.md. Tests:
`OutsideAudit3KeysTest` (ver-keys's probes and the review's, each failing at 4fd3538 or at the review's base b9f4cce).

- **AND-H1** (docs only, as iOS 829266a9): SECURITY-INVARIANTS S7 and BRIDGE.md `p2pkKey` say the lock-key and quote-key
  window is not a boundary against the page itself, and why. No code; interval sets would be a change on both platforms.
- **AND-H2**: `SeedVault.wordsForScreen` always asks now (API 28-29's time-bound key no longer shows the words on an
  earlier unlock). Every biometric reason still keeps the seed for the visit, as iOS does (its M6, by design; the
  keeper's D3): limiting it to "Unlock Foxy" put a second prompt on SEND ALL with no lock and on the till's close and
  codes, so the review had it reverted.
- **M2**: `CardOwnerGate.seedChanged` clears the keeper's yeses and what the card said. Card secrets and kept lists stay.
- **M3**: a `"quote"` in foxy-p2pk.json that will not read refuses quote-key reservations (Unreadable) and is never
  confirmed past; it is written back as `"unreadable"` by a lock-key write and by a copy aside, and a set-aside one
  comes back so (the flag set only once the write lands). A peek and the walks' window read the lock keys' next as a
  hint, so FIND LOST MONEY still walks and opens what it served. Never reserved from the lock keys' next.
- **M4**: `setProtection(device)` records `device` only after the copy behind the lock is in and read back.
- **LOW**: the owner's yes on API 29 is the screen-lock confirmation (a prompt there takes a Class 2 face).
- **LOW zeroising**: CardOwnerC's pad, TapCrypto's okm, TapSession's agreed secret after the keys are made, and
  `TapSession.end()` (private key, both keys) wherever a link lets its session go.
- M5 is not real; nothing changed.

## Outside audit #3, Part B: SOMETHING NEW and the Ecash ID's inbox (ab34/r3-new)

Ported from iOS d149cb04 (33c8587e, 2cb5ac4f, d5ef2319, 2fa3039a's listen order) with ver-new's probes
(`notify/R3NewProbeTest`, its set-up now naming a seed tag as iOS's SomethingNewTests do) and new tests in
`notify/AuditR3NewTest`, `nostr/IdInboxR3Test`, `SomethingNewTest`, `CashuIDTest`, `CashuIdPeekTest`, `MoneyInFlightTest` and
`PutAwayLeavingTest`.
- **AND-H4**: `Kept.seed`; `underSeed` with review R2's rule (an earlier Build 34's file takes the seed known now and drops
  only its look); `lookAsks` asks `lookReqs(underSeed(k, tag), day, tag)` (the audit's IOS-H1 form: nothing while the seed is
  not known); `keepLook` keeps under the seed; FoxyServices `seedChanged` → `SomethingNew.seedIs` on SomethingNew's worker;
  `CashuIdBridge.planHash(plan, seed)` begins `seed:<tag>\n` (hashed on the worker, where the tag is read). The tag is
  StoreSeedTag.current() (FoxyApplication sets `SomethingNew.seedTag`).
- **AND-H5**: `NostrEvent.wrapFor`; NewPeek keeps each REQ's keys (`keysOf`) and counts only a kind 1059 p-tagged to them with
  its own id and BIP-340 signature. IdInbox `wrapRead` (never news again) only after kind 1059 and the signature (beyond iOS,
  whose own LOW is open), each id checked once. The tests' fake wraps are real gift wraps now.
- **AND-H6**: `endNow` is over only once Tor has parked, at most `PARK_WAIT_MOST_S` (1.5 s) and never past the deadline
  (`parkWait`); onStopJob calls `endRun` at once (no post). An activity's start (FoxyApplication) calls
  `cameToFrontDuringRun`: quietPage cleared, `_newLookEnd` pushed, `routeToPageAfterRun`, the NewPeek and the page's NewRun
  let go of, so the run ends (Tor left up in front); a run whose page work had not begun does not start it (the outside
  audit's IOS-M2). PutAway's leave does not shut the door under a run. FoxyBridge.resolve removes money in flight inside
  `host.post`, after the answer is handed to the page.
- **AND-H7**: `lookDrop` → `lookNextDropped` (on the worker). Beyond iOS: a listen whose next-day plan hashes differently
  from the kept look's `next` drops tomorrow's REQs (`nextStale`). **Left as they are (keeper: Build 35 design)**: the look's
  fillers and its one relay per wake, as on iOS.
- **M6**: `CashuID.listenAsks` sends today's group first (its last `TODAY_KEPT_OPEN` = 8, kept open: IdInbox `stayOpen`), the
  older groups newest first, the rest of today's last (iOS 2fa3039a). `takeKept` builds the REQ a kept wrap is to on demand
  (only today's group's places, `keptPlaces`, last first). Measured (IdInboxR3Test, JVM): a payment on today's keys at an open
  of 20 IDs away a week (80 REQs) lands in relay turn 1, before turn 5; a kept wrap to an unbuilt REQ opens in about 2 ms (before:
  never, until the relay sent it again).
- **M10 (SOMETHING NEW)**: IdInbox `relayWaiting` held to 4,096 lines and 16 MB a relay (past it the relay is let go for the
  listen); NewPeek reads at most 4,096 lines or 8 MB; `window.__foxyNewRun` deleted once read (`NewRun.clear`); the page's run
  stops reading back once its WebView is gone.
- **LOWs**: KeptFile.save writes beside, fsyncs, then ATOMIC_MOVE + REPLACE_EXISTING (never deletes first); `refusedAt` is
  cleared when SOMETHING NEW goes on and before every other permission ask with an OPEN SETTINGS (the camera's scan and
  preview, Bluetooth).
- Speed: the receive path's added work is one BIP-340 check per new wrap id (200 wraps: about 10 ms of 73 ms read-and-open in
  the JVM) and the today-first order, which brings the first payment forward.


## Outside audit #3: the last-run record's promise (ab34/r3-lastrun)

A fact-check of docs/PRIVACY.md found the record kept for the next launch (`foxy-lastrun.log`) breaking its promise of no
mint, no amount and no token: a release kept every `[tap] `, `[foxy] tap:` and `[foxy] a payment for a request` line, and the
page writes amounts and mints into them (`'[foxy] tap: they offer ' + q.sats + ' sats'`, `'… carried from ' + body.mint`,
`'… was claimed late: ' + said(got)`). Fixed in FieldLog (`forLastRun`): in a release those lines are still kept, but every
address and host becomes `<host>` and every figure `#`, except a time (`ms`, `s`, minutes), a size (bytes, parts, chars), a
signal (`dBm`), a share (`%`), a count of the tap's handshakes, advertisements, messages or tries, and a code (after error,
status, code, answered, version, API). Fail closed: a figure the rules do not know goes. The in-memory log (LOGS, COPY) and a
test build's record keep them whole; a record an earlier release saved is read back scrubbed. Chosen over moving the
prefixes to `keepInTesting` (as AND-H15c did for `pay steps`) because a release would then keep no record of a tap that went
wrong, which is what these lines were added to the diary for; scrubbed, they still say which step, how near, how big, how
long and which code. Test: `debug/LastRunNoMoneyTest` reads every page line of those shapes from core/web (foxy-wallet.js and
index.html's bundled page, 126 shapes), fills each value with an amount, a mint URL or a host, and checks none comes back
from the file; it fails at 0296d03. **iOS (d149cb04) has the same leak and a wider one**: FieldLog.swift keeps `[tap] `,
`[foxy] tap:` and `[foxy] a payment for a request` in every build, and also `[foxy] pay steps:` and `[foxy] a request was
paid` (Android moved those two to testing in AND-H15c); LogRedaction keeps sat amounts and does not touch hosts the page
writes into a line (`LogRedaction.host` covers only native lines that call it).

Review (MERGE AFTER FIXES), fixed: (1) a record an earlier release saved is read back keeping only rows this build keeps, so
v0.1.1's `pay steps` and `a request was paid` rows are dropped, not saved again; (2) the record is read back on the log's
thread, not in `begin()` on the main thread at launch: `LastRunNoMoneyTest.launchCostOfAFullRecord`, 3,000 kept tap rows,
begin() median 0.13 ms (0296d03 about 4 ms, 847f7b3 62-71 ms on this run); (3) free text is read as text: a figure after a
code word goes if money's words follow it (`error 21009 sats`), a figure is kept before a unit only for a time, a size, a
signal or a share and never when money follows (counts of parts, tries, handshakes and messages now go), dotless hosts with
a port, hosts with `_` and IPv6 addresses become `<host>`, digits of other scripts `#`; (4) the test's finder takes the calls
that begin with a condition too.
