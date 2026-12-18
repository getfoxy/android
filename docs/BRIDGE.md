# BRIDGE.md: the contract between the page and native

The Android app runs the iOS app's page (`core/web/`, byte for byte, pinned in
`core/PIN`) in an Android System WebView. Everything the page cannot do itself (the network, the seed, the camera, the
clipboard, notifications, Bluetooth, NFC) it asks native for over one channel,
and native answers or pushes back into the page. This document is that channel, exhaustively, as the iOS app
implements it at getfoxy/iOS `a935dcbb6e2b8fc93639dd4522b212c6d7fbdb02` (after Build 26,
not yet on GitHub when this pin was taken).
The Kotlin app was written against Build 15 (`e35eacf`) and caught up to Build 27; what it does not do yet
is phase LATER below, each such action answered by its `p1` stub, and
docs/ANDROID-MAPPING.md, "Build 26: not on Android yet", lists it. The pinned page runs on the native store
alone; this build wakes it, native-only (phase STORE, "The native store" below).
Android implements the same contract; nothing in `core/web` changes.

`conformance/contract.json` is the machine-readable form, and it is the
source: the per-item section and the closing table below are generated from it
(`node conformance/tools/contract-table.js --write`) and the suite fails when
they drift. Every `file:line` cited is checked against the pinned commit by
`conformance/test/contract.test.js` (refs into `Web/` on every run against
`core/web`; refs into `Foxy/` and `build/` when `FOXY_IOS_REF` names a clone,
which CI fetches).

**Counts:** 116 actions and 2 actionless messages the page
posts (the native store's `storePut` among them, phase STORE); 42 pushes and reads native makes into the running page
plus 18 scripts and globals it injects before the page runs (60 native → page items); 178
contract entries in all. Every entry cites iOS Build 35 + Step 1a at 87772252 (`b36/platform-and-android-legal`,
the commit the page is pinned at), the eight STORE
entries included. `pasteStart` and `pasteStop` (with the pushes `_pasted` and `_pasteAgain`) are gone: iOS build 4 took
its paste control away, and every PASTE reads through `clipboard`.

Phases: **P1** shell (WebView, bridge, lifecycle, seed and counters in the
Keystore), **P2** Tor (Route, tor-android, IPtProxy, mint/price/chart
requests), **P3** platform (scanner, clipboard, share, notifications, haptics,
biometrics, native seed screens, since ENG-666 and ENG-667 the NFC card's
owner key and session, since ENG-668 a card held to the phone
opening Foxy, since ENG-670 and ENG-671 Bluetooth tap to pay, both sides,
since ENG-672 the onion inbox and post, since ENG-677 Nostr, and since the
Build 26 catch-up's network stage `torRebuild` and `httpsPost`, and since its
stage 3 `cardOwnerApprove`, `cardSendMany` and `exportText`, and since the
Ecash ID job the Ecash ID's eight actions and three pushes, and since the b19
catch-up a Cashu Card's boxes, `cardMailLook` and `_cardMail`, behind the page's
Drop Off switch, off as Foxy ships, and since the Build 31 catch-up a Cashu Card 3.3's printed code, `qrBoxAsk`,
`qrNotePost` and `cardViewKey`, and a held melt's socket, `_meltPushed`, and since the Build 34 re-pin Tor's new
circuits told to the page, `_newCircuits`, and since the Build 34 catch-up's P4 SOMETHING NEW, `somethingNew` and
`newBackground`, and since its P3 REPORT A PROBLEM, `problemReport`), **LATER**
(Orbot's two actions, and everything else Build 26 added that the Kotlin app
does not do yet: `reminder`, the till's four, and their pushes and globals; and the beta reports' `__foxyPageLoad`;
each action answered by its stub; `cashuIdShop` is gone, from the page and from iOS's table, at the pin), **STORE**
(the native store's batch and its four pushes and three globals: served only while the store is awake for a page
that asks for `.store.js`. The pinned page asks, and this build does not wake the store (`StoreHost.WAKES`), so no
`.store.js` is served, the page's store object is plain localStorage, and none of these is ever posted or pushed;
"The native store" below).

## 1. How a message travels

### Page → native

The page posts plain objects to `window.webkit.messageHandlers.foxy.postMessage`
(`build/wallet/03-seed-counters-logs.js` `bridgeAsk`/`bridgeSeed`, and direct
calls). There are exactly three shapes, and native classifies them in this
order (`Foxy/Bridge/FoxyBridge.swift:564-574`, `dispatch`):

1. **`{ haptic: kind }`**: no action, no id. Buzz, answer nothing.
2. **`{ action, id, ...fields }`**: an action. `action` names a handler in the
   one table (`FoxyBridge.swift:427-552`, `handlers`); an action not in the
   table is answered `error: "Unknown action: <name>"`. `id` is a string the page
   made (`'b'|'s'|'p'|'c'|'q'|'n' + Date.now() + random`, or `'log-'`, `'copy-'`,
   `'covered-'`, `'bt-'` + time) and is echoed in the reply.
3. **anything else**: ignored, with no answer. The page does post one such
   message: `{ username }` from `pushToNative()` (`build/app/05-device-shell.js:153`),
   a leftover of a widget that does not exist. Android must drop it silently and
   must not answer it as an unknown action.

Before dispatch, every message is refused unless it came from the **main frame**
of the staged page (`FoxyBridge.swift:583-585`, `answers`: main frame and a
`file` origin; `FoxyBridge.swift:587-607`). On Android the equivalent is
androidx.webkit `WebViewCompat.addWebMessageListener` with the allowed-origin
rule `https://appassets.androidplatform.net` only, and `isMainFrame` checked in
`onPostMessage` (`docs/ANDROID-MAPPING.md`).

**The Android shim.** `addWebMessageListener` injects an object (call it
`foxyNative`) whose `postMessage` takes a string. A document-start script
defines `window.webkit = { messageHandlers: { foxy: { postMessage: m =>
foxyNative.postMessage(JSON.stringify(m)) } } }`, so the page is unchanged. It
must be injected with `WebViewCompat.addDocumentStartJavaScript` for the same
origin, before any page script. Every message the page posts survives a JSON
round trip (the conformance host carries them exactly that way and fails on a
function, `NaN`, `Infinity` or a non-plain object). WKWebView's own conversion
is structured; JSON is stricter, and the suite shows the page never relies on
the difference.

### Native → page

Native never calls the page except by evaluating JavaScript in its main frame
(`FoxyBridge.swift:1342-1344`, `evaluate`; `WebView.evaluateJavascript` on
Android, always on the main thread). Every evaluation is guarded
`window.FoxyWallet && window.FoxyWallet._x && …`, so a push into a page still
booting, or reloading, does nothing rather than throw.

**Replies.** Every action with an id is answered exactly once, through
`window.FoxyWallet._scanResult(id, text, error)` (`FoxyBridge.swift:1838-1844`):
`text` on success, `error` on refusal, the other `null`. Each argument is
written as a JSON string literal by serialising `[value]` and dropping the
brackets (`FoxyBridge.swift:1863-1869`), so a scanned string with quotes,
newlines or `</script>` cannot break out. Android must do the same
(`org.json.JSONArray().put(value).toString()` minus the brackets, or
`JSONObject.quote`). `null` is the literal `null`. The text of a JSON reply is
itself a string: the page parses it (`nativeJson`), and anything that is not a
JSON object is a refusal.

**Timeouts are the page's.** Every page call arms its own timer and gives up
(`bridgeAsk` 20 s by default; `bridgeSeed` 120 s; a person-facing screen 30
min; the per-action values are under *Timing* below). A reply after that is
dropped by the page (`_scanResult` finds no waiter). Native never times out on
the page's behalf except where stated (the seed-replace alert, 120 s).

**Threads.** iOS answers from whichever queue finished the work, hopping to
main to evaluate. The seed and counter actions run serially on one queue
(`NativeSeedBridge.swift`, `seedQueue`), which is what makes a reservation
atomic; Android must give them one single-threaded executor.

### What the page reads before it runs

Nine scripts and globals are installed at document start
(`Foxy/FoxyWebView.swift:159-262`, `377-380`), listed under *Lifecycle*,
*Debug* and *Network* below: no WebRTC in any frame, no text-selection callout,
the 12/24-hour clock, the debug flags, the release console silence, and the
page hash. On Android: `WebViewCompat.addDocumentStartJavaScript`, origin
allowlisted, plus the WebRTC removal in every frame.

### The native store

A page that uses the store (`Web/foxy-store.js`, in the pinned page) loads
`.store.js` before anything else, and from then on keeps its writes in a file
of the app's own (`webstore/`, ANDROID-MAPPING.md "Storage") instead of the
WebView's localStorage alone. The pinned page asks (`BuildConfig.PAGE_ASKS_STORE`
is true) and cannot run without it: with the app's bridge and no store given,
its store object refuses to start. So this build wakes the store
(`StoreHost.WAKES`), and its launch is native-only: mode 3, the file the
wallet's only store, the WebView's old store brought in once and never written
again (ANDROID-MAPPING.md "Storage"; `conformance/test/store-native.test.js`
runs the page so, and an upgrade from the Build 26 page over the file its
store makes).

- **The batch.** Every run of the page's script that wrote something posts one
  `storePut {gen, seq, ops}`, and a gated action posted in the middle of a run
  cuts the batch exactly there. `gen` is the page load's number, `seq` counts
  from 1 within it. Native takes a batch only as the next of the current load
  and commits it as one transaction on the store's own thread. It is answered
  to nobody: the page hears `FoxyStore._durable(gen, seq)` once it is on disk,
  `_stalled(gen, on)` while a commit cannot land, and `_down(gen, why)` when the
  store takes no more batches of this load.
- **The gate.** Every gated message carries `w`, the last batch made before it,
  `wg`, the `gen` of the page that made that batch, and `dl`, the page's own
  deadline. In modes 2 and 3 native runs it only once batch `w` is durable;
  until then it is held, first in first out (a free action waits behind a held
  one, except `storePut`, `log` and the haptics). A gated message with no `w`,
  or whose `wg` is not the page loaded now, is refused as it arrives, never
  held. A held action is refused at its deadline less half a second, and every
  gated action is refused while the store is stalled or down, always before
  anything is sent, with "Foxy could not save to this phone, so nothing was
  sent.". In mode 1, the stage Android ships at, nothing is held: the gate only
  measures what holding would have cost.
- **A stopped session.** When the session is stopped with its page still up
  (a seed read that is not the file's), the store is taken off the bridge and
  every gated action is refused the same way until the next page is loaded;
  free actions run.
- **Only the app loads the page.** Every load of the main frame the app starts
  carries a mark of its own in its address (`?load=`, `webstore/PageLoads.kt`).
  A load the WebView starts without one, or with one used already (a reload or
  a refresh the page started itself), is stopped as it starts, and the page is
  loaded again the app's own way: the page before gone, a new `gen`, and its
  `.store.js` armed.
- **What the page is given.** Before each load a document-start script
  `window.__foxyStoreMode = {mode, gen}`, and `.store.js` at the page's own
  origin, made from memory, served once per load (a second request, or one
  with no store, is refused): `window.__foxyStore = {mode, gen, cap, offered,
  stalled, report, data}`, pure ASCII, with the file's rows in modes 2 and 3.

Free at the store's door (`webstore/StoreGate.kt` `FREE`; StoreGateTest holds
this table to it and to the iOS vectors):

| action | why it needs no write to be durable first |
|---|---|
| `storePut` | the store's own batches |
| `log` | a line for the console and the LOGS screen |
| `covered` | a nudge that the page has the screen to itself |
| `fieldLog` | reads the LOGS screen's lines back |
| `fieldLogClear` | forgets the LOGS screen's lines |
| `scan` | opens the camera and reads a code into the page |
| `clipboard` | reads the pasteboard into the page |
| `biometric` | asks for the face or the passcode |
| `isDebug` | reads whether this is a Debug build |
| `seedStatus` | reads whether a seed is saved |
| `counterReserve` | advances a native counter, which is durable before it answers |
| `counterReserveAt` | advances a native counter, which is durable before it answers |
| `counterSnapshot` | reads the native counters |
| `p2pkReserve` | advances the native lock-key index, durable before it answers |
| `p2pkPubkeys` | reads public lock keys |
| `previewStart` | shows the camera inside the page |
| `previewStop` | takes the camera away |
| `nameFieldStart` | lays NAME CARD's field of the phone's own over the page's |
| `nameFieldStop` | takes NAME CARD's field away |
| `awake` | keeps the screen lit |
| `shakeStart` | arms a shake of the phone |
| `shakeStop` | disarms a shake of the phone |

Every other action is gated: 80 of the 102.

## 2. Ordering rules

- **Boot, observed** (conformance, a wallet with a seed and Tor up, `log`
  lines left out): `{username}` › `hostsKnown` › `captured` › `awake` ›
  `seedStatus` (quiet) › [`seedCreate` on a fresh install, or `seedMigrate` then
  `countersImport` when page storage holds `foxy.seed.v1` / `foxy.counter.v1`] ›
  `privacy` › `price` › `mintRequest` (GET `/v1/info`, `/v1/keysets`, `/v1/keys`)
  › `seedProtection` › `p2pkReserve` › `covered` (several). `candles` comes as
  the chart draws. With Tor still connecting, nothing after `privacy` that needs
  a route is asked at all.
- **P1 answers.** The page asks `hostsKnown` (P2), `captured` (P3) and
  `privacy` (P2) before anything else, and its Tor gate offers `torRetry`,
  `unprotected`, `orbotRefresh` and `orbotAccess`. A P1 host does not leave
  those as "Unknown action": each such entry in `contract.json` carries a `p1`
  stub, shown as **In P1** under §3, and the P1 host answers it. `privacy`,
  `torRetry` and `unprotected` answer the snapshot iOS answers in a build with
  no Tor (`tor: "none"`, `Foxy/Network/Route.swift:627-633`), so the gate shows
  CANNOT CONNECT TO TOR with PROCEED OFFLINE; `price`, `candles` and
  `mintRequest` answer the refusal (`ROUTE.md`, *P1, before Tor exists*). P1
  pushes no `_privacy`. The flow *P1: a host serving only P1 actions and the p1
  stubs* (`conformance/test/flows-p1-p2.test.js`) boots on exactly that host and is
  the one to run against the Kotlin bridge in P1; an action of a later phase
  with no stub fails it.
- **P2 answers.** The P2 host (ENG-648) serves the 18 P1 actions and the seven
  P2 ones (`privacy`, `torRetry`, `unprotected`, `mintRequest`, `price`,
  `candles`, `hostsKnown`) and answers the `p1` stub of every P3 and LATER
  action that has one: `captured`; `seedProtection` and `tapPayStart`,
  stubbed in P2 because a host that connects
  reaches the wallet's screens, which ask them with no one acting (the home
  screen asks the protection, a funded one listens for a tap); and
  `orbotRefresh` and `orbotAccess`, which are LATER on Android (ANDROID-MAPPING
  decision 3, Orbot is `none`), `torRebuild` and `httpsPost` (P3 since the
  Build 26 catch-up), and the seventeen Build 26 actions that are LATER
  until the Kotlin app does them. The Kotlin table emits those stubs (`ContractStubs`, from
  this file). The flow *P2: a host serving P1 and P2 actions …*
  (`conformance/test/flows-p1-p2.test.js`) goes from connecting to up, mints and
  melts, and fails on any later action with no stub.
- **P3 answers.** The P3 host (ENG-649) serves the P1, P2 and P3 actions,
  each P3 action by its real handler (the three with a `p1` stub, `captured`,
  `seedProtection` and, since ENG-671,
  `tapPayStart`, never by the stub), and answers the `p1` stub of every LATER
  action (`orbotRefresh`, `orbotAccess`, and Build 26's seventeen still LATER). The flow *P3: a host
  serving P1, P2 and P3 actions …* (`conformance/test/flows-p3.test.js`) asks
  every P3 action and fails on any LATER action with no stub.
- **The Bluetooth screen (ENG-656, ENG-670).** `bluetoothAsk` and
  `__foxyBluetoothAnswer` are P3, not LATER: the first-install Bluetooth
  screen's APPROVE posts `bluetoothAsk`, sets `asking` and leaves only when
  native calls `window.__foxyBluetoothAnswer(state)`, so an "Unknown action"
  reply left the screen up for good. ENG-656 answered `"unsupported"` on every
  phone; since tap to pay's receiver (ENG-670, `bridge/TapBridge.kt`) Android
  puts the system's question up for `BLUETOOTH_ADVERTISE` and
  `BLUETOOTH_CONNECT` (API 31+; API 28-30 holds `BLUETOOTH` and
  `BLUETOOTH_ADMIN` from the install) and answers as iOS's `BluetoothAsk`
  does: `allowed`, `denied`, `off`, `unsupported`, or `unknown` after a minute
  with no state, pushed to `__foxyBluetoothAnswer` first and then replied
  (`Foxy/Bridge/FoxyBridge+Tap.swift:254-265`, `504-539`). A phone with no
  adapter, or one whose adapter is on and cannot advertise, is `unsupported`
  and is asked nothing (`tap/TapBluetooth.kt` `BluetoothAnswer`; iOS reads the
  authorization first, but Android cannot tell whether an adapter can
  advertise while it is off, and a permission the phone could not use is not
  asked for). The flow *P3: APPROVE on the first-install Bluetooth screen …*
  presses it on a P3 host without Bluetooth, and *P3 (ENG-670): APPROVE …
  allowed* on one with it.
- **The receive screen's TAP (ENG-656, ENG-670).** `tapReceiveStart`,
  `tapReceiveStop` and the `_tap` push are P3 too. The page asks
  `tapReceiveStart` by itself on every receive screen (auto-arm, `foxy.tap.auto`
  on by default), and took an "Unknown action" reply as a refusal: it put
  UNKNOWN ACTION: TAPRECEIVESTART in the TAP card and asked again every 1.2 s
  while the screen was up (`build/app/26d-tap.js` `syncTap`). A payload iOS
  would refuse is refused with its words; otherwise `"ok"`, and, when that
  makes the receiver, its radio's state after the reply, as iOS's peripheral
  manager reports its state after the handler has answered
  (`Foxy/Bridge/FoxyBridge+Tap.swift:22-147`, `Foxy/Bluetooth/TapLink.swift:30-37`,
  `506-509`). On a phone without a Bluetooth LE peripheral that is
  `_tap({side: "receive", stage: "unsupported"})`, as ENG-656 answered
  everywhere: the page at the pin takes only `off` and `denied` from a
  receive-side `_tap`, so the TAP card says HOLD A PHONE HERE, as on an iPhone
  without Bluetooth. On a phone with one (ENG-670) the receiver is
  `tap/TapReceiver.kt`: a GATT server with iOS's four doors and a CCCD on each
  notify door, an advertisement of the service UUID and nothing else, and the
  ENG-669 link (`TapReceiverLink`) on top; `searching` once on the air, then
  `nearby`/`far`, `connecting`, `code`, `receiving`, `gone` and `version` as iOS
  says them. `tapReceiveStop` lets the receiver go, or holds it off the air
  while a payment or change is crossing, and answers `"ok"`. The flows *P3:
  the receive screen's TAP …* (a phone without Bluetooth) and *P3 (ENG-670):
  the receive screen on the air …* (a phone with it) hold the screen up on a
  P3 host.
- **Tap to pay's receiving side (ENG-670).** `tapChange`, `tapAsking`,
  `tapChangeDue`, `tapTerms`, `shakeStart`, `shakeStop` and `inboxAnswer`, and
  the pushes `_requestPaid(…, "tap")`, `_tapQuote`, `_tapChangeKeptLate` and
  `_turned`, are P3. A payment that has crossed the link is pushed as
  `_requestPaid(body, key, "tap")` and the page's `inboxAnswer` for that key
  becomes M6, iOS's one registry for the onion and the tap
  (`Foxy/Bridge/FoxyBridge+Tap.swift:77-122`,
  `Foxy/Bridge/FoxyBridge+Delivery.swift:240-252`); the onion inbox's keys join
  it with ENG-672, and until then a key nothing waits on is "No payment is
  waiting on that answer.". Change goes back over the same link (`tapChange`,
  answered when the payer says it kept it, 7 s, or late as
  `_tapChangeKeptLate`). Shake to TAP listens to the accelerometer only while
  armed and Foxy is in front; `_turned` comes from an
  `OrientationEventListener` while Foxy is in front (`Foxy/FoxyWebView.swift:59-69`).
  Nothing advertises while Foxy is not in front: the activity's stop takes the
  receiver off the air and lets it go (unless a payment is crossing), and its
  start puts a new receiver, with a new service UUID, on the air with what the
  page last offered.
- **Tap to pay's paying side (ENG-671, ENG-658).** `tapPayStart`,
  `tapPayStop`, `tapSend`, `tapChangeKept`, `tapQuote` and the pushes
  `_tapChange` and `_tapTerms` are P3 (`bridge/TapBridge.kt`,
  `tap/TapPayer.kt`, `tap/AndroidTapCentral.kt`; `Foxy/Bridge/FoxyBridge+Tap.swift:167-245`,
  `Foxy/Bridge/FoxyBridge+Tap.swift:267-272`, `Foxy/Bridge/FoxyBridge+Tap.swift:433-442`,
  `Foxy/Bridge/FoxyBridge+Tap.swift:478-489`, and `TapPayer` in `Foxy/Bluetooth/TapLink.swift:962-2059`).
  The home and send screens listen with no one acting: `tapPayStart` starts a
  BLE scan (no hardware filter, since the receiver's service is new for every
  invoice and the "has a service UUID" filter, an all-zero mask, matched
  nothing on the Pixel 8 Pro, ENG-679; iOS's own rules then decide in
  software what is a Foxy: connectable, no
  manufacturer data, one full 128-bit service UUID), the proximity verdict
  (`TapProximity`, iOS's thresholds), the quiet link and the near doors, and
  answers `{payload, code}` once the nearest receiver's offer is in. It is
  never answered for a radio that is off, refused or missing: that is pushed
  once as `_tap({side: "pay", stage})` and the listen waits for the radio, as
  iOS's central manager does. Until ENG-671 it was answered "Stopped." at once
  and the page, reading a search that had ended, listened again with a backoff
  from one second to a minute for as long as Foxy was open (ENG-658). A second
  `tapPayStart` answers the first "Started again."; `tapPayStop` and the page
  going answer a waiting one "Stopped.". `now: true` (TAP TO PAY on the toast)
  answers "ok" at once and lets the listen take the receiver it hears from
  eight below the toast's line for five seconds. Over the held link: `tapSend`
  answers the receiver's M6 as it sealed it, or why the link went first;
  `tapQuote` is M10; change arrives as `_tapChange` and the page's
  `tapChangeKept` is M8; M11 arrives as `_tapTerms`. Nothing scans while Foxy is
  put away: the scan and a quiet link stop, a link holding the offer stays up,
  and back in front a payer with a payment handed over asks the receiver again
  (M12) after 0.4 s, as iOS's `tapWoke`. The flows in
  `conformance/test/flows-tap-pay.test.js` hold the listen open on a P3 host
  with each Bluetooth state, and run one tap through.
- **A card's owner key (ENG-666).** `cardOwnerKey` and
  `cardOwnerSign` are P3: neither needs NFC, and a card set up
  from an iPhone has to be operable from an Android phone restored from the
  same twelve words. `cardOwnerKey` and `cardOwnerSign` are seed actions on
  the seed executor (`SeedBridge`, `keychain/CardOwner.kt`, the port of
  `CardOwner` in `Foxy/Keychain/NUT13.swift:365-1429`): the owner key is
  HMAC-SHA256(seed, "FoxyCard/owner" ‖ 0x00 ‖ the card's compressed key
  [‖ counter]) mod n on P-256, and the owner signs ECDSA P-256/SHA-256, DER,
  over "FoxyCard/" ‖ label ‖ nonce ‖ value for the six labels iOS signs
  (`change-pin`, `set-limit`, `set-owner`, `set-card`, `load`, `reset`), each
  with its value shape (Build 26's: set-limit may carry the rate, set-card the
  card's design, reset the number of an opening of change); `lock`, `tag`,
  `time` and every other shape are "bad request" before the seed is read.
  `cardTime`, the INTERIM signed time for a card of software 1.14 and before,
  left with Build 26 (and left the Kotlin bridge with the catch-up:
  `flashcard/CardTime.kt` is gone, `cardTime` is an unknown action): every card takes block headers, which the page fetches
  over Tor itself (`mintRequest`) and sends through the card session, so
  nothing of a card's clock is native's. Build 26 also holds every label but
  load to the keeper's yes, asked before the tap (`cardOwnerApprove`), and a
  record's refund key to this phone's own (`refundIndex`); Android does the same
  since stage 3 of the catch-up (below, "The keeper's yes on a card"). The JVM tests hold
  Kotlin to iOS's `tests/fixtures/card-owner-vectors.json` and to the card's
  own `spec/vectors/owner.json`.
- **The keeper's yes on a card (Build 26, Android since stage 3).**
  `cardOwnerApprove` asks the person in a native dialog, at the screen where an
  owner's command begins and before any card is held up, in iOS's words
  (`CardOwner.question`); for set-owner, set-card, change-pin and reset the
  screen lock follows, asked fresh by a prompt of its own; set-limit asks the
  dialog alone, and so (since the a935dcbb pin) is refused for 10 s after any
  card question was answered no or not at all, in iOS's words ("A change to a
  card was just turned down. ..."). A set-limit's `off` names the figures set
  to no limit: the dialog says "taken off: no limit" for those, and a figure
  set is signed as 0 only when it is in `off`, never otherwise. The PIN
  question names the new PIN's number of digits and never the PIN; a new
  owner's key is shown by its first 24 hex characters in groups of four. One
  question at a time; 50 s with no answer is a no; the
  dialog's yes takes no tap for its first 600 ms, and neither button takes a
  touch that came through another window over it. A yes is kept for the next
  card session or 90 s, counted on `SystemClock.elapsedRealtime()`, which keeps
  counting while the phone sleeps (four at the most; a lift's lasts its
  session); the page starting to load again, a reload included, drops every
  yes it was given. A move with `keep` and a lift's figures are kept in two
  files in `noBackupFilesDir` until the card is seen to take them; a move that
  cannot be written there is no yes (the page is told no), and a lift whose
  figures cannot be written there is not signed. `cardOwnerSign` then
  signs every label but load only by `bridge/CardOwnerGate.kt` `allows`, iOS's
  `cardOwnerAllows` rule for rule: only for the card that gave its key in this
  session, and only a lift against a lift's yes, what changes nothing the keeper
  chose (a rate with the card's own figures, a card's first limits, a record at
  its own mint and unit; a card's first limits only from a card whose key this
  phone has never seen take an owner, kept in a third file, `foxy.card.setup`,
  from its SET_OWNER or its first limits on), a lift put back as the card said it, the keeper's yes
  for exactly that command (used up), or a move kept for that card. The card's
  answers reach the rule from the session in hand only (`CardBridge` hands every
  9000 answer to `CardOwnerGate.saw` before the page hears it), and only from
  the card still in hand. A `cardSendMany` batch
  sends nothing more once the card is looked for again or the session ends. A set-owner that is
  no point on P-256 is a bad request; a record whose refund key is not this seed's
  lock key at `refundIndex`, or whose `refundIndex` is past the lock keys the
  wallet walks (`P2PK.LAST_SCANNED`, 20,000), is declined. JVM tests replay iOS's
  `tests/fixtures/card-gate-flows.json` through the Kotlin; the fake host's model
  (`conformance/lib/card-gate.js`) is held to the same file.
- **A card's load in batches (`cardSendMany`, Build 26, Android since stage 3).**
  `CardBridge.sendMany`: one to 16 LOADs to the chosen applet, each also through
  `CardGate.allows`, the whole batch refused with nothing sent otherwise; answers
  joined by commas, stopping after the first that is not 9000, `lost` last where
  the card left part way.
- **A text saved outside Foxy (`exportText`, Build 26, Android since stage 3).**
  The system's own save screen (`ACTION_CREATE_DOCUMENT`, text/plain, the name
  "Foxy <label> <yyyy-mm-dd>.txt"); the text is written into the one document the
  person made and nowhere else, with no permission and no temporary file;
  "saved" or "cancelled". Never the clipboard.
- **A card session (ENG-667).** `cardBegin`, `cardSend`, `cardSay`,
  `cardAgain`, `cardEnd` and the `_card` push are P3, ported from
  `Foxy/Bridge/FoxyBridge+Flashcard.swift` and `Foxy/Flashcard/CardGate.swift`,
  `CardLink.swift` (`bridge/CardBridge.kt`, `flashcard/CardGate.kt`,
  `flashcard/NfcCardLink.kt`). One session at a time; every command is read by
  the gate before it is carried: the SELECT of a card's applet by its whole
  name first, then only the applet's instructions under class `B0` (SET_TAG
  `52` is not one, as upstream), and the applet chosen again after a card
  comes back. One name is chosen, the Cashu Card's
  (`F0 43 41 53 48 55 43 41 52 44 01`), and only a card that answers `02 03` or
  later, or `03` and any minor, is carried anything after it; the instructions
  are `CardGate.INSTRUCTIONS` (ANDROID-MAPPING.md, "The card's protocol"). Android has no system NFC
  sheet: Foxy draws its own over the page (`flashcard/CardSheetView.kt`, "Ready
  to Scan", the page's line, Cancel; a tick and a word or the reason in red),
  and reads the card in reader mode on the resumed activity only
  (`NfcAdapter.enableReaderMode`, NFC-A/B, IsoDep). The sheet waits 60 s for a
  card; Cancel or Back cancels; Foxy put away ends it. Progress is pushed
  (`_card`) only from the session in hand, before the reply it goes with. A
  debug build with no NFC (the emulator), or started with the `FoxyCardSim`
  extra, reaches the Cashu Card's applet in jCardSim over loopback instead
  (`SimCardLink`, ports 47431-47434), as iOS's Simulator build does.
  ENG-668 adds the card held to the phone with no session open: its NDEF
  address, `https://getfoxy.io/card`, reaches `CardTapActivity` (an invisible
  door, never MainActivity itself) from Android's tag dispatch (or as a link),
  is held to `CardAddress.isCard`, and goes to a new page, to the page on top of
  its task, or nowhere while a seed screen or the scanner is over the page
  (`CardTapRoute`: a card never makes a second page), and the page is told
  only `_cardTapped()`, by `CardTapDelivery` as iOS tells it (not under the
  splash, not before `_resumed`, every 0.3 s until it answers true, given up
  60 s after the latest address). An address while a session is open, or within
  3 s of reader mode going off, is the card being read and is dropped.
- **The onion inbox and post (ENG-672).** `inboxOpen`, `inboxClose`,
  `inboxAnswer`, `onionPost` and the `_requestPaid` push are P3: a port of the
  onion half of `Foxy/Bridge/FoxyBridge+Delivery.swift:13-264` and of
  `Foxy/Network/OnionInbox.swift`, `OnionPost.swift` and `OnionAddress.swift`
  (`bridge/DeliveryBridge.kt`, `network/OnionInbox.kt`, `network/OnionPost.kt`,
  `network/OnionHttp.kt`, `network/OnionAddress.kt`). The page asks
  `inboxOpen` on every render of a receive screen until it has an address, and
  after a refusal every 4 s (`syncInbox`), so the "Unknown action" Android
  answered had a receive screen ask again for as long as it was up. Now:
  - `inboxOpen` answers `{"onion": "http://<56>.onion/<32 hex>"}`: the
    address already open, else the warm spare (handed over, and another
    started at once), else a new one: a listener on 127.0.0.1 port 0 and
    `ADD_ONION NEW:ED25519-V3 Flags=DiscardPK,Detach Port=80,127.0.0.1:<port>`
    on tor-android's control link (jtorctl), iOS's command
    (`Foxy/Tor/TorService.swift:2187-2201`). Tor makes the key and discards
    it, so every request has an address never seen before; nothing is
    persisted, as on iOS. Since ENG-677 the answer is
    `{"onion": …, "nostr": "nprofile1…"}`: a Nostr key made for the request
    (`nostr/NostrInbox.kt`, never derived from the seed) listening on the four
    fallback relays, or the onion alone when no relay would listen, which the
    page takes as it takes such an iPhone (see Nostr, below).
  - The inbox's bounds and bytes are iOS's: four connections, 8 kB of head,
    256 kB of body, the request path (128 random bits) checked before
    anything else (404), POST only (405), one Content-Length of digits and no
    Transfer-Encoding, 30 s to send the request, 100 s for the page's answer
    (then 504), a payment arriving at a closed inbox 410; the answer is
    `HTTP/1.1 <status> <reason>`, `Content-Length`, `Connection: close` and,
    with a body, `Content-Type: application/json`, then the write side shut.
    `OnionHttpTest` is `FoxyTests/OnionHTTPTests.swift` case for case,
    fuzzing included.
  - `inboxAnswer` lets only 200, 409 and 422 through (anything else is 422)
    and 300 characters of text; the payer reads `{"ok":true}` or
    `{"error": text}` as Apple's JSONSerialization writes it. The answers
    owed are one table (`bridge/InboxAnswers.kt`, FoxyBridge.swift
    `inboxAnswers`), shared with tap to pay's receiving side (ENG-670), whose
    answer reads the reason back out of that JSON for M6.
  - `inboxClose{hold}` keeps a retiring address answering 0..180 s, then
    `DEL_ONION`; the screen gets the spare at once.
  - `onionPost{url, body, timeout, circuit}` takes `http://<v3>.onion` only
    (no user, query or fragment, the path as encoded), speaks SOCKS5 to Tor
    through `Socks5SocketFactory` (the circuit label as the login, the onion
    by name), writes iOS's request byte for byte and reads one answer, cut at
    64 kB; the attempt's ceiling is the page's `timeout`, 3..120 s. Tor only:
    never the open connection, even with CONTINUE WITHOUT TOR on, and not
    while Route's door is shut as Foxy is put away.
  - Put away, every address of this phone's ends (the one on screen, the
    spare, the retiring ones, with their answers; a tap's answer is kept,
    as iOS keeps `tapAnswerKeys`, since the payer deletes its only copy of a
    tap payment on it) before Tor parks, and none
    is made until Foxy is back (`DeliveryBridge.closeForBackground`/`cameBack`,
    `Foxy/FoxyWebView.swift:1458`); the page reopens one on its return
    (`inboxWake`). The bridge going with its page (`WebHost.destroy`) closes
    them too: on Android the bridge lives with the activity's page.
  The flows *P3: the receive screen's onion inbox …* (asked once, the request
  on screen names the address), its control (an "Unknown action" re-asked),
  and *P3 two phones: a payment request paid over the onion …* (two pages, the
  payer's `onionPost` carried to the receiver's inbox, redeemed and answered
  200) run on P3 hosts.
- **Nostr** (ENG-677; `bridge/DeliveryBridge.kt`, `nostr/`, `network/RouteSocket.kt`),
  the Nostr half of `FoxyBridge+Delivery.swift` and `Foxy/Nostr/*` at
  8df0bb1 (Build 26's changes noted):
  - `inboxOpen`'s `nostr`: a key made for the request alone (secp256k1-kmp,
    from SecureRandom), an nprofile naming it and the three relays it listens
    on since Build 26 (`wss://relay.damus.io`, `wss://relay.primal.net`,
    `wss://relay.minibits.cash`; nos.lol is gone), each a WebSocket over Tor on a circuit of
    its own asking for kind-1059 wraps tagged with the key since two days and
    an hour ago (NIP-59's backdating). The same key while a relay listens; a
    fresh one when none does any more. It ends with `inboxClose` (whatever the
    hold), when Foxy is put away (no key is made while it is) and with the page.
  - A wrap that arrives is opened and checked as NIP-59 asks: the wrap's
    signature over its recomputed id, the seal's, the rumor's author the
    seal's and its id recomputed; each wrap once, a wrap remembered only once
    it has checked out, a line over 256 kB dropped unread. The payment reaches
    the page as `_requestPaid(body, "")`: nobody waits on its answer, so no
    key goes in `InboxAnswers` and `inboxAnswer("")` is told nothing waits,
    as on iOS.
  - `nostrSend {target, body}` wraps the payment for the request's nprofile
    (a kind-14 rumor, a kind-13 seal and a kind-1059 wrap, the last two signed
    by keys made for this payment and backdated up to two days; NIP-44 v2,
    whose official vectors and RFC 8439's ChaCha20 vectors the JVM tests
    replay byte for byte) and publishes it to the relays the request names
    (wss, each once, at most five; the three fallbacks when it names none),
    each over Tor on its own circuit, 25 s each, with nothing asked (keeper,
    2026-11-26): public names and v3 onion addresses only (no IP, LAN,
    localhost or malformed .onion), at most three hosts Foxy does not ship,
    counted by host. The answer is how many took
    it, or iOS's words. iOS since Build 26 answers at the first relay that
    takes it; Android still waits for them all (LATER).
  - Every relay socket is `RouteSocket`'s: OkHttp's WebSocket on the Tor
    client, Tor only (never the open connection, even with CONTINUE WITHOUT
    TOR on), wss only, a host Route would ask for, not while Route's door is
    shut. `tools/check-no-network.sh` allows a WebSocket nowhere else.
  The flows of `conformance/test/flows-nostr.test.js` run on P3 hosts: the
  request naming both addresses, Nostr first; the onion alone when no relay
  listens (the control); two phones paying a Nostr-only request with
  `nostrSend`, the receiver redeeming `_requestPaid(body, "")`; and a key
  closed with its request hearing nothing after.
  Left LATER: Orbot's two actions (`orbotRefresh`, `orbotAccess`) and Build
  26's six not built yet, each answered by its `p1` stub. `tapPayStart` keeps its
  `p1` stub (`Stopped.`) for P1 and P2 hosts only.
- **Build 26's doors, against iOS's table.** `conformance/test/flows-build26.test.js`
  runs each new action and push on a host with no phase (iOS's table: the
  return's `torRebuild`, `httpsPost` to a website, the reminder, `exportText`,
  the keeper's yes, a card's batch, the Ecash ID's keys and inbox, the till's
  keys and inbox, `_shaken`, `_arrived`), and on a P3 host checks that each
  LATER one is answered by its stub and the screens that ask them stand, and
  runs `torRebuild` and `httpsPost` as Android serves them (below), and stage
  3's three: a card set up and loaded in batches, CHANGE PIN, a daily limit and
  WITHDRAW each refused with no yes and done once with it, and a text saved.
- **Build 26's network doors (P3).** `torRebuild`: `NetBridge` hands the
  page's count (a whole number, clamped to 0..1000, as iOS's `as? Int`) and
  whether a swap or restore is out (`moneyInFlight`) to `Tor.silentAskings`,
  which runs `TorMachine.silentAskings` on the main looper: `tor/TorReturn.kt`'s
  `Rebuild` (SIGNAL NEWNYM on tor-android's jtorctl link, at three unanswered,
  once per return from parked, never within a minute of the last) and
  `Restart` (the machine's network off and on, three more within 20 s after
  the new circuits, once per return, five minutes apart, never with money out
  or once any host has answered since the return: `Route.onHostAnswered`),
  in iOS's words (`Foxy/Tor/TorReturn.swift:294-436`). `httpsPost`:
  `NetBridge.httpsPost`, iOS's checks in iOS's order and words, then **Tor
  only** (an iPhone honours CONTINUE WITHOUT TOR here; Android refuses with
  Route's refusal, and `RouteRequest.torOnly` keeps the route from picking the
  open connection), one POST of JSON on a fresh circuit label, never sent on
  (`RouteRequest.followRedirects` false), never retried, the page's `timeout`
  clamped to 3..60 s. And with them the return itself as Build 26 has it
  (`TorReturn.returnFindsRouteUp`, `returnLeavesSetUpAlone`) and a mint
  request to an .onion that waits up to 10 s for Tor on its way
  (`TorReturn.onionWhenTorIsBack`). Kotlin: `TorReturnTest`, `TorMachineTest`,
  `HttpsPostTest`, `TorRebuildTest`, `RouteTest`, `RouteClientTest`.
- **Native pushes the route first.** iOS starts Tor before the page loads and
  pushes `_privacy` on every change (`FoxyBridge.swift:119-148`, `startTor`); the
  page also asks `privacy`. Android: `_privacy` is pushed on every change of
  Tor's or of the network (`Tor.onChange`, `NetworkKind`), through the bridge's
  one evaluate path; there is no Orbot to push.
- **One seed change at a time.** `seedCreate`, `seedMigrate`, `seedAdopt` and
  `seedWipe` are refused while another waits (`FoxyBridge.swift:295-304`), with
  "Another change to the seed is still waiting. Nothing was changed.".
- **A reservation is written before it is answered.** `counterReserve`,
  `counterReserveAt` and `p2pkReserve` persist the new counter (fsync, rename)
  before the secrets or keys leave native.
- **Going to the background** (`FoxyWebView.swift:1422-1568`): cover the screen,
  drop typed words and the unlock, close seed screens, save the field log,
  release `awake`, close the onion and Nostr inboxes, then push `_putAway(true)`;
  after 0.4 s poll `_tidying` and the requests in flight every 0.25 s; leave
  the network once no money request is out (20 s at most) and other requests
  have had 3 s (`Route.swift:224-230`); shut the door (nothing new leaves); hold
  Tor while the OS allows, then park it. Android has no such allowance: Tor is
  parked as soon as the waiting ends (`web/PutAway.kt`). Android only, API
  28-29: the screen-lock confirmation Foxy itself starts is Settings' activity
  over Foxy and stops it; that stop drops nothing until the confirmation
  answers (120 s at most). A yes carries on with nothing put away; a no, a
  cancel, or no answer within 2 s of the return puts away what was skipped
  and is a return like any other below (`_resumed(secondsAway)`, so the page
  PIN-locks).
- **Coming back** (`FoxyWebView.swift:1570-1634`): open the door, drop the
  seed kept for the putting-away, push `__foxyUptime`, tell Tor
  (`torResumed`), then push `_resumed(secondsAway)`. Take the cover off at once
  for an absence under a second, otherwise when the page says `covered` (4 s
  backstop).
- **The page's process dies** (`FoxyWebView.swift:1879-1920`): forget the
  unlock, drop native state held for the page (camera, a held clipboard ask, seed in
  memory, seed screens, tap), reload. Android: `onRenderProcessGone` returns true
  and recreates the WebView.

## 3. Every message, by domain

Generated from `conformance/contract.json`. "Called from" cites the shipped
page (`Web/`) where the call is in a shipped file, or the page's source under
`build/app/` where it is packed inside `index.html`.

<!-- contract-detail:begin -->
### The reply path

#### `_scanResult` — P1

- **Shape:** native → page, push: `window.FoxyWallet._scanResult(id, text, error)`
- **Payload:** `text`: string|null, `error`: string|null
- **Called from:** `Web/foxy-wallet.js:80023`
- **Native:** The one reply path for every action with an id. Exactly one of text/error is non-null. Each argument is a JSON string literal (JSONSerialization of [value], brackets dropped), so a scanned string cannot break out. An id the page no longer waits for is ignored by the page.
- **Timing:** Async, on the main thread. Late replies after the page's own timeout are dropped by the page.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:2314-2321`, `Foxy/Bridge/FoxyBridge.swift:2314-2320`

### Lifecycle, splash and app-switcher cover

#### `covered` — P1

- **Shape:** page → native, action: `{ action: "covered", id }`
- **Payload:** —
- **Called from:** `Web/foxy-tor-gate.js:195`
- **Native:** The page has the screen covered (launch intro, CONNECTING, gate screen): native takes the splash and the app-switcher cover down. Nothing is read from the message. Sent on every gate screen, twice per showing is normal. And, until the page has taken it, the route as it is now (since the a935dcbb pin): a page that started after Tor last changed heard no `_privacy` push, so on each covered native evaluates `_privacy` with the route and asks whether the wallet took it; once it has, not again for that page, until a reload or a new page (FoxyBridge.swift `tellPageTheRoute`; Android NetBridge.tellPageTheRoute).
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **Timing:** Before the 8 s splash backstop. Native treats a second one as no news.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:528`, `Foxy/Bridge/FoxyBridge.swift:774-779`, `Foxy/FoxyWebView.swift:433`, `Foxy/FoxyWebView.swift:50`

#### `awake` — P1

- **Shape:** page → native, action: `{ action: "awake", id, on }`
- **Payload:** `on`: boolean
- **Called from:** `Web/foxy-wallet.js:80078`
- **Native:** Hold the screen lit while a screen is looked at rather than touched (an invoice held up, the gate). Released by native whenever the app leaves the foreground.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:668`, `Foxy/Bridge/FoxyBridge.swift:751-762`, `Foxy/Bridge/FoxyBridge.swift:767-771`

#### `captured` — P3

- **Shape:** page → native, action: `{ action: "captured", id }`
- **Payload:** —
- **Called from:** nothing in the page at the pinned commit
- **Native:** Whether the screen is being recorded or mirrored right now. Served, but nothing in the page at the pinned commit asks it: iOS 0b5044bc (red team CAP-M3) took the page's capture code out; the seed words are on the phone's own screens.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "yes" / "no"
- **In P1:** `no`. No capture detection until P3.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:569`, `Foxy/Bridge/FoxyBridge.swift:1267-1269`

#### `username` — P1

- **Shape:** page → native, message: `{ username }` (no action, no id)
- **Payload:** `username`: string
- **Called from:** `build/app/05-device-shell.js:153`
- **Native:** pushToNative(): { username } with no action and no id, on every change, left over from a widget that does not exist. Native dispatch reads it as `.ignored` and does nothing. Android must ignore it the same way (and must not treat it as an unknown action).
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:689-699`

#### `_captured` — P3

- **Shape:** native → page, push: `window.FoxyWallet._captured(bool)`
- **Payload:** `on`: boolean
- **Called from:** native
- **Native:** Screen recording/mirroring started or stopped: the page hides the seed and secrets while it lasts.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:232-235`, `Foxy/FoxyWebView.swift:2232`

#### `_screenshot` — P3

- **Shape:** native → page, push: `window.FoxyWallet._screenshot()`
- **Payload:** —
- **Called from:** native
- **Native:** A screenshot was taken (cannot be stopped on iOS).
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:238-240`, `Foxy/FoxyWebView.swift:2236`

#### `_putAway` — P1

- **Shape:** native → page, push: `window.FoxyWallet._putAway && window.FoxyWallet._putAway(true)`
- **Payload:** `on`: boolean
- **Called from:** `Web/foxy-wallet.js:85369`
- **Native:** The app went to the background: the page starts its small-change top-up. Native then polls _tidying and Route.out every 0.25 s and keeps Tor up for up to 20 s while money moves, 3 s for other requests, then shuts the door.
- **iOS:** `Foxy/FoxyWebView.swift:2433`, `Foxy/FoxyWebView.swift:2268-2429`, `Foxy/Network/Route.swift:251-257`

#### `_tidying` — P1

- **Shape:** native → page, read: `!!(window.FoxyWallet && window.FoxyWallet._tidying)`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:85370`
- **Native:** Read by native (evaluateJavaScript with a result) while putting away: true while the change top-up is waiting or with the mint.
- **iOS:** `Foxy/FoxyWebView.swift:2398`

#### `_resumed` — P1

- **Shape:** native → page, push: `window.FoxyWallet._resumed(secondsAway)`
- **Payload:** `away`: integer
- **Called from:** `Web/foxy-wallet.js:85378`
- **Native:** Back from the background after `away` whole seconds (0 for focus loss without backgrounding). Sent after Tor is told (torResumed) and __foxyUptime is pushed. iOS since Build 26: Tor is told whether the time away is known (a run launched in the background is not, the first time it comes to the front: TorReturn.leftKnown), and the fifteen-day reminder is moved fifteen days on (Reminder.refresh) on every coming to the front and every going away.
- **iOS:** `Foxy/FoxyWebView.swift:2510`, `Foxy/FoxyWebView.swift:2431-2506`, `Foxy/FoxyWebView.swift:2439`, `Foxy/Tor/TorReturn.swift:271`

#### `__foxyUptime` — P1

- **Shape:** native → page, global: `window.__foxyUptime = { s: systemUptimeSeconds, p: performance.now() }`
- **Payload:** `s`: number, `p`: number
- **Called from:** `Web/foxy-wallet.js:85879`
- **Native:** Monotonic device uptime, for the PIN back-off clock (22-screen-lock.js). Pushed on didFinish and on every return. Android: SystemClock.elapsedRealtime()/1000.
- **iOS:** `Foxy/FoxyWebView.swift:2536`

#### `deepLink` — P3

- **Shape:** native → page, global: `location.hash = 'foxy=<screen>&amt=..&unit=..&rail=..'`
- **Payload:** `hash`: string
- **Called from:** native
- **Native:** DEBUG BUILDS ONLY: foxy://receive?amt=50&unit=sat&rail=cashu rebuilt from a whitelist (home, receive, send, token, nfc, split) into the page's own hash. foxy://card (since getfoxy/iOS 9832f7d) sets no hash and takes no parameters: it is a card tap said by hand, delivered as a card's own address is (CardTapDelivery.received: `_cardTapped`, or on a first run `_arrived('card', '')`). Release registers no scheme and has no handler; the page reads the hash only where FOXY_DEBUG is set. Android (web/DeepLink.kt): foxy://card is recognised and handed to MainActivity's CardTapDelivery, as a card's own address is (ENG-668); nothing of the link reaches the page. The card's https address is not a deep link (see `_cardTapped`).
- **iOS:** `Foxy/FoxyWebView.swift:1721-1761`, `Foxy/FoxyWebView.swift:1778`, `Foxy/FoxyWebView.swift:1730`, `Foxy/FoxyWebView.swift:1740`

#### `noCallout` — P1

- **Shape:** native → page, script: `a <style>: no touch callout / user-select outside inputs; document end, main frame`
- **Called from:** native
- **Native:** Look Up / Translate / Search Web would hand selected text to services on the open network.
- **iOS:** `Foxy/FoxyWebView.swift:196-206`

#### `__foxyClock24` — P1

- **Shape:** native → page, global: `window.__foxyClock24 = true|false`
- **Payload:** `value`: boolean
- **Called from:** native
- **Native:** The phone's 12/24-hour setting (Android: DateFormat.is24HourFormat).
- **iOS:** `Foxy/FoxyWebView.swift:214`

#### `__foxyPageHash` — P1

- **Shape:** native → page, global: `window.__foxyPageHash = '<64 hex>'`
- **Payload:** `value`: string
- **Called from:** native
- **Native:** sha256 of the staged page manifest (= sha256(core/SHA256SUMS)); the drawer shows its first 12 characters so a person can compare with the reviewed commit.
- **iOS:** `Foxy/FoxyWebView.swift:590`, `Foxy/FoxyWebView.swift:2104-2126`

#### `__foxyLaunch` — P1

- **Shape:** native → page, global: `window.__foxyLaunch = Object.freeze({beta, betaSeen, bluetooth}) (not writable, not configurable)`
- **Payload:** `beta`: boolean, `betaSeen`: boolean, `bluetooth`: string
- **Called from:** `Web/foxy-tor-gate.js:1994`
- **Native:** Set before any page script runs, read by the opening screen and Foxy's Bluetooth question (iOS b19/first-run): beta, whether this is a beta build, which alone may say anything about beta reports; betaSeen, whether their notice was seen (false unless beta); bluetooth, the system's word on Bluetooth read without asking (allowed, denied, restricted, notDetermined). Android (web/LaunchFacts.kt, WebHost): beta is BuildConfig.BETA, false for every build (no TestFlight; a closed-testing build may set it only once beta reports are ported, and the build refuses foxy.beta=true until then), so betaSeen is false and the opening screen carries no reports paragraph and sends no seen; bluetooth is restricted with no adapter, allowed where Foxy's question was approved on this install or the system's Bluetooth permissions are granted already (API 31+), denied where the system's question was refused since and nothing is granted, and notDetermined otherwise. Read once at launch: no permission asked, no radio started.
- **iOS:** `Foxy/FoxyWebView.swift:223-228`, `Foxy/FoxyWebView.swift:985-996`

#### `__foxyPageLoad` — LATER

- **Shape:** native → page, global: `window.__foxyPageLoad = Object.freeze({n, at}) (a document-start script replaced at every load)`
- **Payload:** `n`: integer, `at`: integer
- **Called from:** `Web/index.html:401`
- **Native:** Which load of the page this is in this run (`n`) and when it was asked for (`at`, ms since 1970), read only by the beta reports: a load after the first is `app.page.reload` rather than `app.launch.home` (iOS Build 32, FoxyWebView `loadPage`). Android has no beta reports and sets nothing; the page reads undefined as a first load.
- **iOS:** `Foxy/FoxyWebView.swift:646-655`

#### `__foxyKeyboard` — LATER

- **Shape:** native → page, global: `window.__foxyKeyboard && window.__foxyKeyboard(points)`
- **Payload:** `covered`: integer
- **Called from:** `Web/index.html:401`
- **Native:** How many points of the page's foot the keyboard covers (0 as it goes), told on every keyboard frame change: the web view is not made smaller for the keyboard, so the page lifts what is typed into above it (`watchKeyboard`), counting it only while one of its fields has the focus. Defined by the app (index.html) while it watches, and taken away after. Android: the WebView's own resize and visualViewport may say this already; LATER decides.
- **iOS:** `Foxy/FoxyWebView.swift:2248`

### Debug and the field log

#### `log` — P1

- **Shape:** page → native, action: `{ action: "log", id, text }`
- **Payload:** `text`: string
- **Called from:** `build/app/13-console-and-qr.js:36`
- **Native:** Every console.log/warn/error of the page, mirrored in every build (mirrorConsole). Native writes it to its log; in Release iOS print() reaches only FieldLog, which redacts (LogRedaction, since Build 26) tokens, invoices, payment requests, onion addresses, keys and long hex on the way in.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:520`, `Foxy/Bridge/FoxyBridge.swift:794-797`, `Foxy/Debug/FieldLog.swift:399`, `Foxy/Debug/LogRedaction.swift:53-85`

#### `fieldLog` — P1

- **Shape:** page → native, action: `{ action: "fieldLog", id, bad }`
- **Payload:** `bad`: boolean
- **Called from:** `Web/foxy-wallet.js:85167`
- **Native:** The ERRORS (bad=true) and LOGS screens: native and page lines, redacted, newest last.
- **Reply:** FoxyWallet._scanResult(id, text, error) — JSON array of {at: integer, text: string, bad: boolean}
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:521`, `Foxy/Bridge/FoxyBridge.swift:802-804`, `Foxy/Debug/FieldLog.swift:384-391`

#### `fieldLogClear` — P1

- **Shape:** page → native, action: `{ action: "fieldLogClear", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:85173`
- **Native:** Forgets every FieldLog line.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:522`, `Foxy/Bridge/FoxyBridge.swift:806-810`

#### `betaStep` — P3

- **Shape:** page → native, action: `{ action: "betaStep", id, step, ms, outcome, code, counts, mint, card, screen, path, answer }`
- **Payload:** `step`: string, `ms`: integer, `outcome`: string, `code`: string?, `counts`: object?, `mint`: string?, `card`: string?, `screen`: string?, `path`: string?, `answer`: string?
- **Called from:** `Web/foxy-wallet.js:50882`
- **Native:** One step of the beta reports' queue (docs/BETA-REPORTS.md): what the page measured itself, by fixed names and codes only. Since Build 32 iOS answers "queued" at once and keeps the step on the reports' own queue (BetaReports.flushQueue), where every field is checked against fixed lists and the whole step dropped on any mismatch; off a beta build, before the notice, or with BETA REPORTS off, nothing is kept. The page never reads the answer.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "queued"
- **In P1:** `queued`. A P1 or P2 host has no Diagnostics: answers "queued" and keeps nothing. A P3 host serves it (debug/DiagnosticsApp.kt, Build 35 D5 override).
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:524`, `Foxy/Bridge/FoxyBridge.swift:819`, `Foxy/Debug/DiagnosticsApp.swift:18`, `Foxy/Bridge/FoxyBridge.swift:816`

#### `betaReports` — P3

- **Shape:** page → native, action: `{ action: "betaReports", id, op }`
- **Payload:** `op`: string
- **Called from:** `Web/foxy-wallet.js:50947`
- **Native:** The SHARE DIAGNOSTICS switch, the first-launch notice, DELETE and what is waiting, word for word (named Diagnostics on screen on every build since iOS 9054a6e3/a8249ffd; the code keeps its beta names). `op` is 'seen', 'on', 'off' or 'clear'; anything else ('state') only reads. The answer is the state after it. TESTER CODE and PAIR CODE are gone (the keeper, 2026-12-12): no code is asked for or passed on.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {beta: boolean, on: boolean, seen: boolean, count: integer, addressed: boolean, envelope: string, waiting: array}
- **In P1:** `{"beta":false,"on":false,"seen":false,"count":0,"addressed":false,"envelope":"","waiting":[]}`. A P1 or P2 host has no Diagnostics: answers with beta=false and empty state. A P3 host serves it (debug/DiagnosticsApp.kt, Build 35 D5 override).
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:525`, `Foxy/Bridge/FoxyBridge.swift:827`, `Foxy/Debug/DiagnosticsApp.swift:290`

#### `problemReport` — P3

- **Shape:** page → native, action: `{ action: "problemReport", id, op, body, key, case, watch }`
- **Payload:** `op`: string, `body`: string?, `key`: string?, `case`: string?, `watch`: string?
- **Called from:** `Web/foxy-wallet.js:58975`, `Web/foxy-wallet.js:58975`, `Web/foxy-wallet.js:59041`, `Web/foxy-wallet.js:60458`, `Web/foxy-wallet.js:59041`, `Web/foxy-wallet.js:60362`
- **Native:** REPORT A PROBLEM (iOS Builds 33 and 34, docs/PROBLEM-REPORTS.md). `op` "info": {build, ios, phone} for the report's app line; "facts": the screen, the device's memory, battery, Low Power Mode and heat, the network's kind, generation and Low Data Mode, and the beta steps held, each from a fixed list and rounded (a help request's fields); "send": `body`, the exact text WHAT'S SENT showed, checked again (ProblemReports.check) and posted over Tor to the beta collector's onion, path /p, on a circuit of its own, answered with the collector's status, or "Not yet: <n> s" within two minutes of a beta batch (the page waits that long and sends again) or "Foxy was put away before the report went. Nothing was sent."; "reply": one case's secret `key` (and its `case`) with its proof of work, alone, to /q, never logged, at most once in two minutes of a beta batch, answered with the team's signed answer (HelpTeam, Ed25519) or an error; (Build 34) with `watch` (16 lowercase hex), a case screen's watch of that one case (ProblemReports.swift ReplyWatches): every lookup of that visit on one circuit, `reply-w-<watch>`, bound to the first case it names; another case, an ended watch, money moving over Tor or a card sheet up answers "Not sent: the screen's watch stopped." and nothing goes; "replyEnd": `{watch}`, the screen went: its lookup in flight stopped (answered as ended), the watch never asked on again, its circuit closed (TorService.closeCircuits), answered "ok"; "answer": the person's APPROVE or DENY to a team's request, sealed to the team's inbox keys (FoxySeal v1) and posted with the case's secret to /a ("It could not be reached in time. Nothing was sent." when it timed out before it went). Only where the build may send (a beta build, or an App Store build while ProblemReports.allowOnAppStore; "facts" too, since outside audit #3), and Tor only. Android (outside audit #3, AND-H3 and M11): a lookup and an answer go only while Foxy is in front, asked right before the post (a lookup away answers "Not sent: the screen's watch stopped.", an answer "Foxy was put away before the answer went. Nothing was sent."); every watch ends, its lookups in flight stopped and its circuits closed, when Foxy is put away (the page told each lookup ended) and when the page goes or loads again (iOS dd1cdc61); lookups in flight are kept by request, so two of one watch are both stopped; the two minutes from a beta batch are claimed only right before the post, after the watch's check and the proof of work, and given back when Tor did not take it; the answer's check runs on the worker.
- **Reply:** FoxyWallet._scanResult(id, text, error) — text (info: {"build","ios","phone"}; facts: the phone's facts as JSON; send and answer: the collector's HTTP status; reply: the team's answer, read and checked (HelpTeam.readAnswer); replyEnd: "ok")
  The text is info: {"build","ios","phone"}; facts: the phone's facts as JSON; send and answer: the collector's HTTP status; reply: the team's answer, read and checked (HelpTeam.readAnswer); replyEnd: "ok".
- **Errors:** "Reports cannot be sent from this build."; "This report could not be sent (<why>)."; "That is not a case's key."; "Not now: asked again later."; "Our server did not answer."; "This answer could not be sent (<why>)."; "Answers to the team cannot be sent from this build yet."; "Not sent: the screen's watch stopped."; "Not yet: <n> s"; "Foxy was put away before the report went. Nothing was sent."; "Foxy was put away before the answer went. Nothing was sent."; "It could not be reached in time. Nothing was sent."; "Unknown problemReport step."; "<onion post failure>"
- **In P1:** the error "Reports cannot be sent from this build.". A P1 or P2 host has no REPORT A PROBLEM: every op answered as iOS answers a build that may not send one (ProblemReports.maySend false). The page reads info and facts as {} and shows the error at SEND, at a reply's look and at APPROVE or DENY; nothing leaves the phone. `replyEnd` gets the same answer (iOS answers it "ok" on every build): the page fires it as a screen goes and catches any error, and with no watch ever begun there is no circuit to close. A P3 host serves it (bridge/ProblemBridge.kt, Build 34 catch-up P3).
- **Timing:** The page waits 10 s for info, facts and replyEnd, 100 s for send (PROBLEM_SEND_WAIT_MS), 90 s for reply and 120 s for answer.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:527`, `Foxy/Bridge/FoxyBridge+Problem.swift:140`, `Foxy/Debug/ProblemReports.swift:33`, `Foxy/Bridge/FoxyBridge+Problem.swift:182`, `Foxy/Bridge/FoxyBridge+Problem.swift:233`, `Foxy/Debug/ProblemReports.swift:377`, `Foxy/Debug/ProblemReports.swift:256`

#### `isDebug` — P1

- **Shape:** page → native, action: `{ action: "isDebug", id }`
- **Payload:** —
- **Called from:** nothing in the page at the pinned commit
- **Native:** Whether this is a debug build. Served, but nothing in the page at the pinned commit asks it: the page reads window.FOXY_DEBUG, injected at document start.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "yes" / "no"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:581`, `Foxy/Bridge/FoxyBridge.swift:1414-1420`

#### `FOXY_DEBUG` — P1

- **Shape:** native → page, global: `window.FOXY_DEBUG = true (debug builds only)`
- **Payload:** `value`: boolean
- **Called from:** native
- **Native:** Debug build marker read synchronously by the page.
- **iOS:** `Foxy/FoxyWebView.swift:235`

#### `FOXY_SHOW_WARNING` — P1

- **Shape:** native → page, global: `window.FOXY_SHOW_WARNING = true (debug, env FOXY_SHOW_WARNING=1)`
- **Payload:** `value`: boolean
- **Called from:** `Web/foxy-tor-gate.js:1999`
- **Native:** Show the first-launch warning again.
- **iOS:** `Foxy/FoxyWebView.swift:266`

#### `consoleSilence` — P1

- **Shape:** native → page, script: `console.log/warn/info/debug = noop (release builds only)`
- **Called from:** native
- **Native:** Release builds silence the page console except console.error. Note: mirrorConsole() still forwards log/warn/error to the `log` action in every build.
- **iOS:** `Foxy/FoxyWebView.swift:278-291`

#### `_shaken` — LATER

- **Shape:** native → page, push: `window.FoxyWallet && window.FoxyWallet._shaken && window.FoxyWallet._shaken()`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:80467`
- **Native:** The phone was shaken anywhere but the receive screen that armed shake to TAP (shakeStart): the page asks whether to copy the logs (`onShaken`). Asked, never done on the shake alone.
- **iOS:** `Foxy/Bridge/FoxyBridge+Tap.swift:341-350`

#### `__foxyRequestIdHosts` — LATER

- **Shape:** native → page, global: `window.__foxyRequestIdHosts = ["host", …] (debug builds launched with -FoxyRequestIdHosts only)`
- **Payload:** `value`: string[]
- **Called from:** `Web/foxy-wallet.js:63659`
- **Native:** The test mint hosts whose requests may carry a request mark (mintRequest `requestId`); the phone keeps the same list and a request must be on both. A Release build never reads the argument, so never sets it.
- **iOS:** `Foxy/FoxyWebView.swift:238-251`

#### `__foxyFirstDepth` — LATER

- **Shape:** native → page, global: `window.__foxyFirstDepth = N (debug builds launched with -FoxyFirstDepth N only, 1 to 8)`
- **Payload:** `value`: integer
- **Called from:** `Web/foxy-wallet.js:23838`
- **Native:** How deep a card's first load is cut, for a phone test of the five seconds a tap may take; read once, and only where FOXY_DEBUG is set (`cardFirstDepthNow`). A Release build never reads the argument.
- **iOS:** `Foxy/FoxyWebView.swift:253-262`

### Tor gate

#### `privacy` — P2

- **Shape:** page → native, action: `{ action: "privacy", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:64234`
- **Native:** Reads the route snapshot (Route.snapshot). The same object is pushed with _privacy on every change.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {tor: string, progress: integer, everUp: boolean, unprotected: boolean, transport: string, orbot: string, firstSetup: boolean, vpn: boolean, orbotKey: boolean, captive: boolean, network: string}
- **In P1:** `{"tor":"none","progress":0,"everUp":false,"unprotected":false,"transport":"direct","orbot":"none","firstSetup":false,"vpn":false,"orbotKey":false,"captive":false,"network":"unknown"}`. No Tor in P1: the snapshot a build without Tor answers (Route.snapshot, the #else branch), so the gate shows CANNOT CONNECT TO TOR.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:568`, `Foxy/Bridge/FoxyBridge.swift:1261-1263`, `Foxy/Network/Route.swift:794-827`

#### `torRetry` — P2

- **Shape:** page → native, action: `{ action: "torRetry", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:64240`
- **Native:** RETRY / RESTART TOR: a full Tor restart (TorService.restart), answered with the snapshot.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {tor: string, progress: integer, everUp: boolean, unprotected: boolean, transport: string, orbot: string, firstSetup: boolean, vpn: boolean, orbotKey: boolean, captive: boolean, network: string}
- **In P1:** `{"tor":"none","progress":0,"everUp":false,"unprotected":false,"transport":"direct","orbot":"none","firstSetup":false,"vpn":false,"orbotKey":false,"captive":false,"network":"unknown"}`. Nothing to restart: the same no-Tor snapshot as privacy.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:570`, `Foxy/Bridge/FoxyBridge.swift:1274-1279`

#### `unprotected` — P2

- **Shape:** page → native, action: `{ action: "unprotected", id, on }`
- **Payload:** `on`: boolean
- **Called from:** `Web/foxy-wallet.js:64257`
- **Native:** CONTINUE WITHOUT TOR. on=true asks a native alert ("Continue without Tor?") that no script can answer, and is ignored while Tor is running; on=false clears it with no question. Session only; Tor connecting clears it. Pushes _privacy and answers the snapshot.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {tor: string, progress: integer, everUp: boolean, unprotected: boolean, transport: string, orbot: string, firstSetup: boolean, vpn: boolean, orbotKey: boolean, captive: boolean, network: string}
- **In P1:** `{"tor":"none","progress":0,"everUp":false,"unprotected":false,"transport":"direct","orbot":"none","firstSetup":false,"vpn":false,"orbotKey":false,"captive":false,"network":"unknown"}`. The unprotected path is not built until P2 (ROUTE.md): on is ignored, and the no-Tor snapshot answers.
- **Timing:** The page waits up to 600 s for an on=true answer (a person is reading an alert).
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:573`, `Foxy/Bridge/FoxyBridge.swift:1285-1309`, `Foxy/Bridge/FoxyBridge.swift:398-410`, `Foxy/Network/Route.swift:42-45`

#### `orbotRefresh` — LATER

- **Shape:** page → native, action: `{ action: "orbotRefresh", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:64249`
- **Native:** Poll Orbot now instead of on its 15 s timer; answers OrbotLink.name.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "none" / "needs-access" / "bypass"
- **In P1:** `none`. No Orbot link on Android yet (ANDROID-MAPPING decision 3): Orbot is reported as none.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:567`, `Foxy/Bridge/FoxyBridge.swift:1253-1257`, `Foxy/Network/OrbotLink.swift:95-101`

#### `orbotAccess` — LATER

- **Shape:** page → native, action: `{ action: "orbotAccess", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:64253`
- **Native:** Opens Orbot's own permission flow for a key with bypass.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "opened" / "no"
- **In P1:** `no`. No Orbot link on Android yet (ANDROID-MAPPING decision 3): nothing is opened.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:566`, `Foxy/Bridge/FoxyBridge.swift:1240-1244`

#### `torRebuild` — P3

- **Shape:** page → native, action: `{ action: "torRebuild", id, silent }`
- **Payload:** `silent`: integer
- **Called from:** `Web/foxy-wallet.js:1802`
- **Native:** The page has asked again on another circuit `silent` times in a row since Foxy came back from the background, each left unanswered (any mint answering puts its count back to none). First stage (TorReturn.Rebuild): at three, and only after a return, Tor is asked once for new circuits (SIGNAL NEWNYM on the control link it has; no restart, its network stays on), at most once per return and not within 60 s of the last: "rebuilding"; fewer is "counted". Second stage (TorReturn.Restart), once the first has gone on this return: three more unanswered within 20 s with no host at all answering anything since the return, and Tor's network is switched off and on, every connection closed and made again, at most once per return, never within 5 minutes of the last, and never while a swap or restore is out: "restarting". Every other answer says why not, in the words listed. The page turns the shield's ring while Tor is at it (`torRebuilding`, `torRestarting`). `silent` clamped to 0..1000. Android (P3): NetBridge torRebuild → Tor.silentAskings → TorMachine.silentAskings on the main looper, with tor/TorReturn.kt's Rebuild and Restart ported from TorReturn.swift: the count armed only by a return from parked (TorMachine.resumed), SIGNAL NEWNYM on tor-android's one jtorctl control link (4 s, 250 = taken; a NO from Tor still uses up this return's asking, as on iOS), the second stage on the machine's own nudge (DisableNetwork 1 then 0), a host answering being any Route answer with an HTTP status (Route.onHostAnswered), money out being NetBridge.moneyInFlight. `silent` read as iOS's `as? Int`: a whole number, clamped to 0..1000, anything else 0. No Tor at all: "no control link".
- **Reply:** FoxyWallet._scanResult(id, text, error) — "rebuilding" / "counted" / "not after a return" / "already asked on this return" / "asked a moment ago" / "no control link" / "restarting" / "counted after new circuits" / "no new circuits asked for on this return" / "a host answered since the return" / "already restarted on this return" / "Tor's connections started again a moment ago" / "money in flight"
- **In P1:** `no control link`. What a phone with no control link to ask on answers (iOS without Tor, Android before P3): nothing is asked of Tor, and the page shows nothing.
- **Timing:** The page waits 5 s and treats no answer as no news.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:572`, `Foxy/Bridge/FoxyBridge.swift:1289-1296`, `Foxy/Tor/TorService.swift:2479-2507`, `Foxy/Tor/TorService.swift:2401-2427`, `Foxy/Tor/TorService.swift:2432-2436`, `Foxy/Tor/TorService.swift:575`, `Foxy/Tor/TorReturn.swift:407-417`, `Foxy/Tor/TorReturn.swift:480-493`

#### `mintStop` — P3

- **Shape:** page → native, action: `{ action: "mintStop", id, circuit }`
- **Payload:** `circuit`: string
- **Called from:** `Web/foxy-wallet.js:37530`
- **Native:** The page names one circuit label, sixteen to sixty-four lowercase hex characters as mintRequest takes them, and every GET of its own still out on that circuit is stopped (the call cancelled) and answered as stopped ("<host> was not waited for: it was stopped."); its own late answer, or a retry waiting its turn, says nothing more. A POST is never on that list, so nothing that moves money (a swap, a melt, a mint, a restore) can be stopped this way. Answers how many were stopped. Used by the card clock for a source beaten by another or past its time (headerStop). Android (P3): NetBridge mintStop over the GETs kept by request id as they are sent, each let go as it is answered.
- **Reply:** FoxyWallet._scanResult(id, text, error) — text
- **Errors:** "That is not a circuit."
- **Timing:** The page waits 5 s and treats no answer as nothing stopped.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:576`, `Foxy/Bridge/FoxyBridge.swift:2199`

#### `_privacy` — P2

- **Shape:** native → page, push: `window.FoxyWallet._privacy(snapshot)`
- **Payload:** `tor`: string, `progress`: integer, `everUp`: boolean, `unprotected`: boolean, `transport`: string, `orbot`: string, `firstSetup`: boolean, `vpn`: boolean, `orbotKey`: boolean, `captive`: boolean, `network`: string
- **Called from:** `Web/foxy-wallet.js:62346`
- **Native:** Route snapshot on every Tor, Orbot or network change (and once at start without Tor). The page whitelists these fields.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:253-258`, `Foxy/Bridge/FoxyBridge.swift:152-192`

### Network (Route)

#### `mintRequest` — P2

- **Shape:** page → native, action: `{ action: "mintRequest", id, url, method, headers, circuit, body, requestId, warm, clock, notMint }`
- **Payload:** `url`: string, `method`: string, `headers`: object|null, `circuit`: string, `body`: string, `requestId`: string?, `warm`: boolean|string?, `clock`: boolean?, `notMint`: boolean?
- **Called from:** `Web/foxy-wallet.js:85565`
- **Native:** Every mint, LNURL / lightning-address and block-explorer request the page makes (cashu-ts customRequest, nativeRequest). In order: url parses; Route.urlProblem (https, or http to .onion; no localhost, IP literal, single label, .local family; .onion needs Tor); method GET or POST only; Route.available or the refusal; HostApprovals (an unknown host is asked about in a native alert first); then sent on the Tor circuit labelled `circuit` (16-64 lowercase hex, else a fresh one). Only content-type and accept headers are passed; generic Tor-Browser User-Agent. Plain http to an .onion goes through Tor SOCKS by hand (GET only). Answer capped at 4 MB. Redirects re-checked and never to another host. NSURLErrorBadURL retried once after 0.4 s. Since Build 26: an .onion refused only because Tor was not up at that moment, while Tor is on its way back (a control link being reconnected), waits up to 10 s for Tor and is checked once more (TorReturn.onionWhenTorIsBack), rather than failing at once. `warm` (the page's spare circuit being opened, `warmSpare`) asks native to keep that connection for up to 30 s for the job that takes the circuit (Route.start `warm`). `requestId` is a test mint's mark, sent as a header only when the page made one for that host and a debug build was launched naming the host too (NetDiary.applyMark, `__foxyRequestIdHosts`); every other request carries no such field. Each request is one line of the connection diary (method, host, path, circuit, milliseconds, outcome), in every build. Android: the two fields are taken and ignored until LATER (no warm connection, no mark); the onion wait is LATER. Since Build 31: `warm` true is the spare's slot and "twin" the twin's (a card payment's swap raced on two circuits; iOS keeps one connection per slot, Route.warmSlot, WarmSlots); anything else is no warm request. `clock` true: the first line of the answer is "<status> <unix seconds>", the seconds read from the answer's own `Date` header (RFC 9110 IMF-fixdate, at most 64 characters), and the plain "<status>" where it has none or it does not read (the printed-QR payer dates by the mint's clock). Android: NetBridge reads `clock` (RouteAnswer.Done carries the answer's Date header; NetBridge.httpDate); `warm` of either kind is a circuit label only, as Android keeps no warm connection (docs/ROUTE.md). `notMint` (Build 32): the page says this is no mint's question (a block explorer, an address's server, the help chat); iOS leaves it out of the beta reports' mint steps and nothing else. Android has no beta reports and ignores it.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "<HTTP status>\n<body>"
- **Errors:** "That is not a mint address Foxy will use."; "That is not a request Foxy will send."; "Foxy is not connected to Tor."; "You did not allow Foxy to contact <host>."; "The answer from <host> was too large."; "An .onion address needs Tor, and Foxy is not connected to Tor."; "<host> could not be asked over Tor: <why>"; "Foxy's private connection was rebuilt mid-request. Try again."
- **In P1:** the error "Foxy is not connected to Tor.". Route.available is false in P1 (ROUTE.md): the refusal, nothing contacted.
- **Timing:** The page waits 65 s. A swap/melt/mint/restore POST is counted in moneyInFlight so backgrounding waits up to 20 s for it.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:574`, `Foxy/Bridge/FoxyBridge.swift:1316-1377`, `Foxy/Bridge/FoxyBridge.swift:1399-1402`, `Foxy/Bridge/FoxyBridge.swift:2022-2156`, `Foxy/Bridge/FoxyBridge.swift:2212-2273`, `Foxy/Bridge/FoxyBridge.swift:2337-2342`, `Foxy/Network/Route.swift:557-563`, `Foxy/Network/Route.swift:513-535`, `Foxy/Network/Route.swift:16-26`, `Foxy/Tor/TorReturn.swift:581-598`, `Foxy/Bridge/FoxyBridge.swift:2108-2120`, `Foxy/Network/Route.swift:304`, `Foxy/Debug/NetDiary.swift:176`, `Foxy/Network/Route.swift:297`, `Foxy/Bridge/FoxyBridge.swift:2303`, `Foxy/Bridge/FoxyBridge.swift:2126`

#### `mintQuoteSubscribe` — P3

- **Shape:** page → native, action: `{ action: "mintQuoteSubscribe", id, url, quote, circuit, kind }`
- **Payload:** `url`: string, `quote`: string, `circuit`: string, `kind`: string?
- **Called from:** `Web/foxy-wallet.js:67402`
- **Native:** Instant pay (PERF-APP-06), on in iOS build 4 with the page's MINT_PUSH: a mint quote's state pushed by its mint over NUT-17, for an invoice a person is waiting on (the watch's pushStart: at most three tries a watch, twenty seconds apart, only from a poll's pass). In order: MintPush.enabled, or refused before anything opens; Route.available, or the refusal; the url is the mint's https address (no user, password, query or fragment) and its socket is wss to the same host and port at its path + /v1/ws; the quote id is 1 to 128 letters, digits, - and _; the host is one HostApprovals already approves (never asked about); then a socket on the quote's own circuit (`circuit`, 16-64 lowercase hex, else a fresh one) over Tor alone, never the open connection even when the person chose it, never while Route's door is shut, its frames 16 KB at most. "ok" once it is dialled and its subscribe sent (or queued); nothing waits on the mint. Sockets keyed by mint and quote (a new one for the same key replaces the old, told nothing), at most four at once, fifteen minutes each, let go on more than four frames in a second, 32 frames or 64 KB in all, a refused subscribe, an error or close, or Foxy put away (told CLOSED); the page gone or loaded again ends them told nothing. What reaches the page is only FoxyWallet._quotePushed(quote, state, mint): UNPAID, PAID or ISSUED for that quote on that subscription, each once, then CLOSED at any end but the page's own; the page only asks the mint now over mintRequest, and its poll keeps its own pace beside the socket: nothing is claimed or shown paid on the socket's word. Android: MintPushBridge, network/MintPush.kt, network/MintPushes.kt (RouteSocket.start with the 16 KB cap, the pinged socket client; the sockets on a thread of their own, so an opening never waits in front of a poll); a page whose store session was stopped is refused at the store's gate. Since Build 30: `kind` absent or "mint" is a mint quote, told to `_quotePushed`; "melt" is a melt quote the mint answered PENDING (NUT-17 bolt11_melt_quote, its states UNPAID, PENDING, PAID), told to `_meltPushed`, at most one melt socket at once and kept at most five minutes; anything else is refused as not a quote. The host must be one a mint's socket may be opened to (HostApprovals.mayHoldMintSocket: approved, and never Foxy's own site or a block explorer). Android: MintPushBridge, MintPush.Kind and HostApprovals.mayHoldMintSocket.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **Errors:** "Foxy does not open a mint's socket yet."; "Foxy is not connected to Tor."; "That is not a quote of a mint Foxy uses."; "The mint's socket could not be opened."
- **Timing:** The page waits 15 s (bridgeAsk, 15000) and lets the subscribe go on a refusal or no answer (pushStop). Android answers as soon as the socket is dialled, on the sockets' own thread.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:578`, `Foxy/Bridge/FoxyBridge+MintPush.swift:8-36`, `Foxy/Network/MintPush.swift:13-103`, `Foxy/Network/MintPushes.swift:82-112`, `Foxy/Network/MintPushes.swift:114-141`, `Foxy/Bridge/FoxyBridge.swift:1578`, `Foxy/FoxyWebView.swift:2318`, `Foxy/Bridge/FoxyBridge+MintPush.swift:54`, `Foxy/Network/Route.swift:1070`

#### `mintQuoteUnsubscribe` — P3

- **Shape:** page → native, action: `{ action: "mintQuoteUnsubscribe", id, url, quote, kind }`
- **Payload:** `url`: string?, `quote`: string, `kind`: string?
- **Called from:** `Web/foxy-wallet.js:67422`
- **Native:** Closes that mint's socket for the quote, told nothing (every socket for the quote when no mint is named, or the url is not one a socket is made for), if one is open; nothing else. Always "ok", the switch off included. Android: MintPushBridge, MintPushes.close. Since Build 30: `kind` "melt" lets go of that mint's melt socket for the quote only (a melt is let go by its mint alone); a mint quote's as before.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:579`, `Foxy/Bridge/FoxyBridge+MintPush.swift:38-50`, `Foxy/Network/MintPushes.swift:144-154`

#### `_quotePushed` — P3

- **Shape:** native → page, push: `window.FoxyWallet && window.FoxyWallet._quotePushed(quote, state, mint)`
- **Payload:** `quote`: string, `state`: string, `mint`: string
- **Called from:** `Web/foxy-wallet.js:67262`
- **Native:** What a mint's quote socket (mintQuoteSubscribe) said: UNPAID, PAID or ISSUED for that quote, each once, or CLOSED when the socket ended for any reason but the page's own unsubscribe, a new socket for the same mint and quote, or the page gone. `mint` is the url the page subscribed with. The page hands it to that quote's watch, for that mint only, which asks the mint now over mintRequest on a PAID or ISSUED; nothing is claimed on it. Android: MintPushBridge, through the one evaluate path.
- **iOS:** `Foxy/Bridge/FoxyBridge+MintPush.swift:30`

#### `_meltPushed` — P3

- **Shape:** native → page, push: `window.FoxyWallet && window.FoxyWallet._meltPushed(quote, state, mint)`
- **Payload:** `quote`: string, `state`: string, `mint`: string
- **Called from:** `Web/foxy-wallet.js:69117`
- **Native:** What a melt quote's socket (mintQuoteSubscribe with kind "melt": a payment the mint answered PENDING) said: UNPAID, PENDING or PAID, each once, or CLOSED. A nudge only: the page's sweep asks the mint over mintRequest and settles on that answer alone. At most one melt socket, kept at most five minutes. Android: MintPushBridge with MintPush.Kind.MELT (MintPushes keys a melt apart, waits through PENDING, one at a time, five minutes).
- **iOS:** `Foxy/Bridge/FoxyBridge+MintPush.swift:30`

#### `_newCircuits` — P3

- **Shape:** native → page, push: `window.FoxyWallet && window.FoxyWallet._newCircuits && window.FoxyWallet._newCircuits()`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:64015`
- **Native:** Tor took SIGNAL NEWNYM (TorService `rebuild`): the page's spare request, kept on a circuit Tor has just retired, is let go (`dropSpare`), so the next one opens a fresh circuit rather than timing out on it (outside review of Build 31, M3). Only after NEWNYM, never on a move between networks. Android: TorMachine `onNewnym` → Tor.newCircuits → FoxyBridge.pushNewCircuits, through the one evaluate path (TorResilienceTest, BridgeContractTest).
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:184-186`, `Foxy/Tor/TorService.swift:2416`

#### `price` — P2

- **Shape:** page → native, action: `{ action: "price", id, agree, source }`
- **Payload:** `agree`: boolean?, `source`: string?
- **Called from:** `Web/foxy-wallet.js:64953`
- **Native:** BTC/USD from six operators in order (mempool onion, Kraken, Bitstamp, blockchain.info, Gemini, Coinbase), two at a time, first usable answer wins; agree=true needs two within 2% (a payment typed in dollars). 4 s per source direct, 20 s on a bridge, 10/25 s for the onion; whole walk 12/30 s (25/45 s with agree). Since Build 34, `source` asks one source on its own, for the one price (build/wallet/98b-one-price.js; Flash's at Forge only in 9c904b80, at every mint since fe25a351): "flash" (Flash's public GraphQL, a POST, no redirect followed, on a circuit of its own destination, read by PriceRules.flash and answered as "<usd> <seconds>"), "mempool" or "kraken" (one of the walk's, 10 s direct, 25 s bridged); anything else "No such price source.". Since d149cb04 (iOS 9ada0268) the page names only "flash": its round is judged against the market walk's own answer, so mempool and Kraken are not asked a second time; Flash not answering is asked again after 1, 2, then 5 minutes. Both hosts still serve all three. And since d149cb04 the walk follows no redirect (iOS PriceWalk `redirects: false`; Android NetBridge PriceWalk `followRedirects = false`, NetBridgeTest `thePriceWalkFollowsNoRedirect`). Android (P2c of the Build 34 catch-up): as iOS, NetBridge `priceOne` and PriceRules.flash, Flash on the route every price takes (keeper 2026-12-11, as iOS): Tor whenever it is up, the open connection only once the person chose CONTINUE WITHOUT TOR for the session (Route.unprotected), never while Tor is merely not up yet (refused with Route's words, nothing sent); on the circuit every unlabelled request shares (SHARED_CIRCUIT, iOS's unlabelled session); a `source` that is not text is no source and the walk answers, as iOS's `as? String` reads it.
- **Reply:** FoxyWallet._scanResult(id, text, error) — text (USD per BTC as a decimal string; with `source` "flash", "<dollars a bitcoin> <Flash's time in seconds>"; "" with an error when none answered)
  The text is USD per BTC as a decimal string; with `source` "flash", "<dollars a bitcoin> <Flash's time in seconds>"; "" with an error when none answered.
- **Errors:** "Foxy is not connected to Tor."; "no price source answered"; "the price sources did not agree"; "Flash's price did not answer."; "Flash's price was not usable."; "No such price source."
- **In P1:** the error "Foxy is not connected to Tor.". Route.available is false in P1 (ROUTE.md): the refusal, nothing contacted.
- **Timing:** Page waits 14 s (34 s bridged; 29/49 s with agree).
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:529`, `Foxy/Bridge/FoxyBridge.swift:846-944`, `Foxy/Bridge/FoxyBridge.swift:854`, `Foxy/Bridge/FoxyBridge.swift:948`, `Foxy/Bridge/FoxyBridge.swift:966`, `Foxy/Bridge/PriceRules.swift:29`

#### `candles` — P2

- **Shape:** page → native, action: `{ action: "candles", id, g, span }`
- **Payload:** `g`: integer, `span`: integer
- **Called from:** `Web/foxy-wallet.js:65033`
- **Native:** Chart history from Kraken OHLC, interval chosen from the fixed set so the range fits 720 candles. g clamped to 60..86400 s, span to 3600 s..4 years.
- **Reply:** FoxyWallet._scanResult(id, text, error) — JSON array of array of [unixSeconds, close] number pairs, oldest first
- **Errors:** "Foxy is not connected to Tor."; "unreadable candles"; "could not encode candles"
- **In P1:** the error "Foxy is not connected to Tor.". Route.available is false in P1 (ROUTE.md): the refusal, nothing contacted.
- **Timing:** Page waits 16 s; native times the request out at 12 s.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:530`, `Foxy/Bridge/FoxyBridge.swift:993-1044`, `Foxy/Bridge/FoxyBridge.swift:1028`

#### `hostsKnown` — P2

- **Shape:** page → native, action: `{ action: "hostsKnown", id, hosts }`
- **Payload:** `hosts`: string[]
- **Called from:** `Web/foxy-wallet.js:87834`
- **Native:** Once, the first time a version with host approvals runs: the mints and contact domains the wallet already used are carried over as approved (each approves only itself). Later calls change nothing.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **In P1:** `ok`. No host approvals until P2, so nothing to carry over.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:580`, `Foxy/Bridge/FoxyBridge.swift:1406-1409`, `Foxy/Network/Route.swift:1101`

#### `httpsPost` — P3

- **Shape:** page → native, action: `{ action: "httpsPost", id, url, body, timeout }`
- **Payload:** `url`: string, `body`: string, `timeout`: number
- **Called from:** `Web/foxy-wallet.js:17762`
- **Native:** A payment posted to the https address a payment request names (NUT-18 `post` with an https target). Through the route as a mint is reached (Route.start): Tor's SOCKS session on a circuit of its own, so the page's server and the mint never share one, the bland headers, no cookies, no cache. https only, at most 2048 characters, with no user, password or fragment, never an .onion ("x.onion." too: an onion is onionPost's): else "That is not an https address."; and the checks every mint address meets (no LAN name, no IP literal, no localhost: "That is not an address Foxy will pay to."). Body non-empty and at most 256 kB, sent as application/json. `timeout` in ms, clamped to 3..60 s (60 s when none). Never redirected: a 3xx is the answer itself ("301\n…"), which the page treats as not taken; an answer from another place than the one asked is "redirected N". A timeout or a lost connection is "The payment may have reached them; Foxy is checking." (the token's claim watch decides); any other failure is "Their address could not be reached over Tor.". No route, or Foxy being put away: Route's refusal. iOS honours the person's choice of the open connection here as for a mint. Android (P3): NetBridge httpsPost, Tor only: refused with Route's refusal when Tor is not up, even with CONTINUE WITHOUT TOR on (RouteRequest.torOnly, so the route never picks the open connection for it), as onionPost and nostrSend; sent once, with no retry even of a failed SOCKS handshake (RouteRequest.followRedirects false, MintCircuit.label(null)); a failure before any byte left (Tor's handshake), an unknown host, a TLS failure or a cancel is "could not be reached", a timeout or a connection lost after the handshake "may have reached them". The address is read as iOS's URL(string:) would keep it: written "https://" exactly, no space or control character. Since build 2.1 (iOS ecc4d0c3, red team NET-H2): a website Foxy has not contacted is asked about first in a native dialog (HostApprovals, exactly as mintRequest), nothing posted while it is up, and a Don't Allow is "You did not allow Foxy to contact <host>." (DeliveryRules.askBeforePosting; Android NetBridge httpsPost, bridge/DeliveryRules.kt).
- **Reply:** FoxyWallet._scanResult(id, text, error) — text ("<HTTP status>\n<body>" from their server, or "redirected <status>\n<body>" when it answered with a redirect, which is never followed and never counts as taken)
  The text is "<HTTP status>\n<body>" from their server, or "redirected <status>\n<body>" when it answered with a redirect, which is never followed and never counts as taken.
- **Errors:** "That is not an https address."; "That is not an address Foxy will pay to."; "That payment is too large to send."; "The answer from <host> was too large."; "The payment may have reached them; Foxy is checking."; "Their address could not be reached over Tor."; "You did not allow Foxy to contact <host>."; "Foxy is not connected to Tor."
- **In P1:** the error "Their address could not be reached over Tor.". What a phone that does not post to a web address answers (Android before P3): nothing leaves the phone, and the page offers the payment another way.
- **Timing:** The page waits the post's 60 s and a little more. The post's own time is the page's `timeout`, 3 to 60 s, the whole exchange.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:609`, `Foxy/Bridge/FoxyBridge+Delivery.swift:654-739`, `Foxy/Network/Route.swift:118-128`, `Foxy/Network/Route.swift:194-202`, `Foxy/Bridge/FoxyBridge+Delivery.swift:687`, `Foxy/Bridge/DeliveryRules.swift:543`

#### `noWebRTC` — P1

- **Shape:** native → page, script: `every RTC* constructor defined as undefined, non-writable, non-configurable; document start, ALL frames`
- **Called from:** native
- **Native:** WebRTC STUN is UDP no request block sees; it is removed before any page script so it cannot leak the IP.
- **iOS:** `Foxy/FoxyWebView.swift:1010`, `Foxy/FoxyWebView.swift:1010`

#### `_hostPrompt` — P2

- **Shape:** native → page, push: `window.FoxyWallet._hostPrompt(up)`
- **Payload:** `up`: boolean
- **Called from:** `Web/foxy-wallet.js:1818`
- **Native:** Pushed when a host-approval prompt opens (`true`) or closes (`false`) so page retry timers pause while the user reads the prompt.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:166`

### Seed and keychain

#### `seedStatus` — P1

- **Shape:** page → native, action: `{ action: "seedStatus", id, quiet }`
- **Payload:** `quiet`: boolean?
- **Called from:** `Web/foxy-wallet.js:5274`, `Web/foxy-wallet.js:77018`
- **Native:** Whether a seed is saved. quiet=true answers from presence alone (no biometric prompt); without it the seed is read (may prompt). "passcode": false only on a phone with no device credential. Finding a seed closes the seedMigrate window.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {exists: boolean, passcode: boolean?}
- **Errors:** "the seed could not be read"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:537`, `Foxy/Bridge/NativeSeedBridge.swift:360-363`, `Foxy/Keychain/SeedActions.swift:264-278`

#### `seedCreate` — P1

- **Shape:** page → native, action: `{ action: "seedCreate", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:5281`
- **Native:** Twelve words made natively (128 bits from the platform CSPRNG, the bundled wordlist used only if its SHA-256 is pinned) and saved; never replaces a saved seed; counters left from a gone seed are moved aside first. One seed change at a time.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {created: boolean}
- **Errors:** "a seed already exists"; "the seed could not be read"; "the wordlist could not be checked"; "the seed could not be made"; "Another change to the seed is still waiting. Nothing was changed."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:538`, `Foxy/Bridge/NativeSeedBridge.swift:379-385`, `Foxy/Keychain/SeedActions.swift:298-338`, `Foxy/Bridge/FoxyBridge.swift:367-376`

#### `seedMigrate` — P1

- **Shape:** page → native, action: `{ action: "seedMigrate", id, words }`
- **Payload:** `words`: string|string[]
- **Called from:** `Web/foxy-wallet.js:5376`
- **Native:** The one-time move of words a pre-keychain page still holds (localStorage foxy.seed.v1). Only a valid BIP-39 phrase (<=1000 bytes, or <=24 words), written only inside the one-time window and only where no seed is saved; otherwise same/different, changing nothing. Never answers words. Since Build 26 a write asks first, as seedAdopt does: the phone's own alert ("Save this wallet's seed?", Save or Cancel), then Face ID or the passcode with a context of its own. A compare asks nothing. A no is "Nothing was changed." and leaves the window open, so an older install's words can still be moved at the next launch. Android: SeedBridge writes with no question today (LATER: the same alert and BiometricPrompt as seedAdopt).
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {migrated: boolean, same: boolean?, different: boolean?}
- **Errors:** "bad request"; "no migration here"; "the wordlist could not be checked"; "Another change to the seed is still waiting. Nothing was changed."; "Nothing was changed."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:539`, `Foxy/Bridge/NativeSeedBridge.swift:405-427`, `Foxy/Bridge/NativeSeedBridge.swift:307`, `Foxy/Keychain/SeedActions.swift:389-396`, `Foxy/Bridge/NativeSeedBridge.swift:418-423`, `Foxy/Keychain/SeedActions.swift:396-409`

#### `seedShow` — P3

- **Shape:** page → native, action: `{ action: "seedShow", id, verify }`
- **Payload:** `verify`: boolean
- **Called from:** `Web/foxy-wallet.js:73072`
- **Native:** Native screen showing the words (behind biometric/device credential), with the verify quiz when verify=true. Answers only whether the quiz was finished and whether the words were revealed; no delete (DELETE ALL DATA is in the page's SETTINGS, iOS 14a33466). One seed screen at a time; none within 10 s of a cancelled read. A cancelled/closed screen answers {"verified": false}. Android: the words always ask now, never through an earlier unlock (API 28-29's time-bound key; outside audit #3, AND-H2).
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {verified: boolean, revealed: boolean?}
- **Errors:** "a seed screen is already open"; "try again in a moment"; "no seed"; "the seed could not be read"; "Nothing to present the screen from."
- **Timing:** Page waits 30 min (PERSON_MS).
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:559`, `Foxy/Bridge/NativeSeedBridge.swift:1037-1090`

#### `seedEnter` — P3

- **Shape:** page → native, action: `{ action: "seedEnter", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:73089`
- **Native:** Native screen where the person types words to restore. Answers a random 128-bit candidate id, never the words. Two candidates at most, dropped on unlock-forget, page reload or background.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {candidate: string}
- **Errors:** "a seed screen is already open"; "too many candidates"; "cancelled"; "the words could not be read"; "the wordlist could not be checked"; "Nothing to present the screen from."
- **Timing:** Page waits 30 min.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:560`, `Foxy/Bridge/NativeSeedBridge.swift:1093-1130`

#### `seedAdopt` — P3

- **Shape:** page → native, action: `{ action: "seedAdopt", id, candidate, counters, reach }`
- **Payload:** `candidate`: string, `counters`: object?, `reach`: object?
- **Called from:** `Web/foxy-wallet.js:6209`
- **Native:** Replace the saved seed with a candidate: native alert "Replace this wallet's seed?" (gives up after 120 s as no), then device credential; counters set aside and raised to 1000 short of the furthest range served. Since b19/money (iOS 1a896855, 78f609a6, d80131c6): `counters`, where the page sends them, are the counters its scans proved, raised to instead, each no further than its slot was served (RestoreWindow.adoptedCounters(_:proved:), review R6); `reach`, how far its walks proved each keyset is the mint's own, raises the reach file (CounterStore.raiseReach, review X1) the saved seed's RESTORE reads to (max(counter, reach) + 1000). Each, where its key is there, is an object of at most 4,096 entries, every id a 00 or 01 hex keyset id and every value a safe integer, or the whole adoption is "bad request" before anything is asked; then one per slot and the 256 highest (review N8). Android: SeedBridge.seedAdoptCountersCheck and SeedActions.adopt, the same checks; old counters that cannot be set aside are deleted (CounterStore.discard), as on iOS.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {adopted: boolean, same: boolean?}
- **Errors:** "bad request"; "unknown candidate"; "Nothing was changed."; "Another change to the seed is still waiting. Nothing was changed."
- **Timing:** Page waits 30 min.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:561`, `Foxy/Bridge/NativeSeedBridge.swift:1138-1177`, `Foxy/Bridge/FoxyBridge.swift:329-351`, `Foxy/Bridge/NativeSeedBridge.swift:279-289`, `Foxy/Keychain/SeedActions.swift:907`

#### `seedCandidateForget` — P3

- **Shape:** page → native, action: `{ action: "seedCandidateForget", id, candidate }`
- **Payload:** `candidate`: string
- **Called from:** `Web/foxy-wallet.js:73109`
- **Native:** Forget a candidate id.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {forgotten: boolean}
- **Errors:** "bad request"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:562`, `Foxy/Bridge/NativeSeedBridge.swift:1198-1206`

#### `seedWipe` — P3

- **Shape:** page → native, action: `{ action: "seedWipe", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:63713`, `Web/foxy-wallet.js:85462`
- **Native:** Native alert "Delete this wallet's seed?", then device credential; the seed is checked gone before counters move, and a new seed is always made.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {wiped: boolean, created: boolean}
- **Errors:** "Nothing was erased."; "Another change to the seed is still waiting. Nothing was changed."
- **Timing:** Page waits 30 min.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:563`, `Foxy/Bridge/NativeSeedBridge.swift:1217-1238`, `Foxy/Keychain/SeedActions.swift:1075-1111`

#### `seedProtection` — P3

- **Shape:** page → native, action: `{ action: "seedProtection", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:85434`
- **Native:** Which protection the person chose: "device" (behind biometric/credential) or "none".
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {mode: string, passcode: boolean}
- **In P1:** `{"mode":"none","passcode":true}`. Before P3 the seed is kept under protection none only (SeedVault, P1); device protection and the passcode question come with BiometricPrompt in P3. Asked as the wallet's home screen opens, so a host that connects (P2) meets it.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:564`, `Foxy/Bridge/NativeSeedBridge.swift:366-368`, `Foxy/Keychain/SeedStore.swift:849`

#### `seedProtect` — P3

- **Shape:** page → native, action: `{ action: "seedProtect", id, mode }`
- **Payload:** `mode`: string
- **Called from:** `Web/foxy-wallet.js:85441`
- **Native:** Move the seed between the two protections. Taking protection off reads the seed from behind it first; written and read back where it is going before the old copy is deleted.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {mode: string}
- **Errors:** "bad request"; "the seed could not be read"
- **Timing:** Page waits 30 min.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:565`, `Foxy/Bridge/NativeSeedBridge.swift:373-376`, `Foxy/Keychain/SeedActions.swift:1081-1087`

#### `biometric` — P3

- **Shape:** page → native, action: `{ action: "biometric", id, reason, passcode }`
- **Payload:** `reason`: string, `passcode`: boolean
- **Called from:** `Web/foxy-wallet.js:85815`
- **Native:** Biometric (or device credential when passcode=true, the screen lock only) for the PIN lock. The reason shown is one of native's (FoxyBridge `biometricReasons`: "Unlock Foxy", "Leave POS mode", the till's, a mint's, a PIN's, the Ecash IDs', and since Build 34 SEND ALL's "Send everything"); anything else shows "Unlock Foxy". A yes is remembered so the following seed read does not ask again. Android, as iOS (its M6, judged by design; the keeper's D3): every reason's yes, with the seed behind the screen lock and not yet kept, is the seed's own prompt and keeps the seed for the visit, so SEND ALL and the till ask once (outside audit #3, AND-H2: limiting it to "Unlock Foxy" was tried and reverted on review). The words screen (seedShow) always asks again. iOS since Build 26: while this question is up, a seed read on the seed queue waits for its answer (up to 60 s) rather than asking Face ID a second time (SeedVault.awaitLockAnswer).
- **Reply:** FoxyWallet._scanResult(id, text, error) — "yes" / "no" / "unavailable"
- **Timing:** Page treats no answer in 60 s as "no".
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:533`, `Foxy/Bridge/FoxyBridge.swift:1177-1204`, `Foxy/Bridge/FoxyBridge.swift:1227`, `Foxy/Bridge/FoxyBridge.swift:1206`, `Foxy/Bridge/FoxyBridge.swift:1232`

### Counters, NUT-13 secrets and P2PK lock keys

#### `countersImport` — P1

- **Shape:** page → native, action: `{ action: "countersImport", id, counters }`
- **Payload:** `counters`: object
- **Called from:** `Web/foxy-wallet.js:5474`
- **Native:** Once per install: the page's old NUT-13 counters ({keysetId: next}) raised into the native file (max of each). At most 256 keysets.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {counters: object}
- **Errors:** "bad request"; "counters were already imported"; "too many keysets"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:540`, `Foxy/Bridge/NativeSeedBridge.swift:433-438`, `Foxy/Bridge/NativeSeedBridge.swift:263`

#### `counterReserve` — P1

- **Shape:** page → native, action: `{ action: "counterReserve", id, keysetId, count }`
- **Payload:** `keysetId`: string, `count`: integer
- **Called from:** `Web/foxy-wallet.js:5982`, `Web/foxy-wallet.js:5982`, `Web/foxy-wallet.js:5982`
- **Native:** Reserve `count` (0..1000) counters for a 00/01 keyset and answer their NUT-13 secrets and blinding factors (hex). The range is written to the counter file BEFORE the secrets are answered. count=0 is a peek: answers start=next with empty lists and needs no seed.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {keysetId: string, start: integer, secrets: string[], blindingFactors: string[]}
- **Errors:** "bad request"; "no seed"; "the seed could not be read"; "too many keysets"; "outside the keyset's counters"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:541`, `Foxy/Bridge/NativeSeedBridge.swift:456-461`, `Foxy/Bridge/NativeSeedBridge.swift:77`, `Foxy/Keychain/SeedActions.swift:458-474`, `Foxy/Keychain/NUT13.swift:168-173`

#### `counterReserveAt` — P1

- **Shape:** page → native, action: `{ action: "counterReserveAt", id, keysetId, start, count }`
- **Payload:** `keysetId`: string, `start`: integer, `count`: integer
- **Called from:** `Web/foxy-wallet.js:5991`
- **Native:** Reserve an explicit range: refused if it starts below next (already issued) or more than 100 past it.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {keysetId: string, start: integer, secrets: string[], blindingFactors: string[]}
- **Errors:** "bad request"; "range already issued"; "too far ahead"; "no seed"; "the seed could not be read"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:542`, `Foxy/Bridge/NativeSeedBridge.swift:466-471`, `Foxy/Keychain/SeedActions.swift:479-494`

#### `counterAdvance` — P1

- **Shape:** page → native, action: `{ action: "counterAdvance", id, keysetId, next }`
- **Payload:** `keysetId`: string, `next`: integer
- **Called from:** `Web/foxy-wallet.js:5985`, `Web/foxy-wallet.js:5985`
- **Native:** Move a counter up, never down; at most 100 past next, or to the end of a range restoreSecrets served this session.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {keysetId: string, next: integer}
- **Errors:** "bad request"; "too far ahead"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:543`, `Foxy/Bridge/NativeSeedBridge.swift:447-452`, `Foxy/Keychain/SeedActions.swift:458-466`

#### `counterSnapshot` — P1

- **Shape:** page → native, action: `{ action: "counterSnapshot", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:6024`
- **Native:** Reads every keyset's next counter; moves nothing; needs no seed. Since b19/money (iOS 78f609a6): also `reach`, by slot, how far a restore from typed words read when they were adopted (CounterStore.reach), which the page restores the saved seed to. Android: SeedActions.counterSnapshot, CounterStore.reachAll.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {counters: object, reach: object}
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:544`, `Foxy/Bridge/NativeSeedBridge.swift:441-443`, `Foxy/Keychain/SeedActions.swift:444`

#### `restoreSecrets` — P1

- **Shape:** page → native, action: `{ action: "restoreSecrets", id, keysetId, start, count, candidate }`
- **Payload:** `keysetId`: string, `start`: integer, `count`: integer, `candidate`: string?
- **Called from:** `Web/foxy-wallet.js:5533`, `Web/foxy-wallet.js:6383`, `Web/foxy-wallet.js:6383`
- **Native:** Secrets for a restore scan, moving no counter: for the saved seed only ranges ending at most 1000 past next; for a typed-words candidate (seedEnter) contiguously from 0 up to 20000. Notes the furthest range served (counterAdvance may reach it; seedAdopt raises counters to 1000 short of it).
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {keysetId: string, start: integer, secrets: string[], blindingFactors: string[]}
- **Errors:** "bad request"; "outside the restore window"; "unknown candidate"; "no seed"; "the seed could not be read"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:545`, `Foxy/Bridge/NativeSeedBridge.swift:478-483`, `Foxy/Bridge/NativeSeedBridge.swift:105`, `Foxy/Keychain/SeedActions.swift:502-529`

#### `p2pkReserve` — P1

- **Shape:** page → native, action: `{ action: "p2pkReserve", id, count, use }`
- **Payload:** `count`: integer, `use`: string?
- **Called from:** `Web/foxy-wallet.js:14293`
- **Native:** Reserve 0..64 lock-key indexes on NUT-13's P2PK path m/129373'/10'/0'/0'/i (last level normal) and answer their compressed PUBLIC keys; the index is written first. count=0 is a peek. `use` (iOS Build 33, pinned with Build 34): absent or "lock" a lock key (NUT-13's path), "quote" a mint quote's NUT-20 key from its own index (m/129373'/30'/0'/0'/i, CounterStore.p2pkQuoteReserve), the answer saying which (`use`); anything else "bad request". The quote keys' index is `"quote"` in the lock keys' file, its absence the lock keys' `next`: no pace, no daily most and no 20,000, at most 64 a call, refused past 2^31 − 1 ("past the last quote key", the page then makes a random key). Android (P2b): SeedBridge.p2pkUseCheck, SeedActions.p2pkReserve(use), CounterStore.p2pkQuoteReserve, P2PK.Use.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {start: integer, next: integer, pubkeys: string[], use: string?}
- **Errors:** "bad request"; "no seed"; "the seed could not be read"; "past the last quote key"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:548`, `Foxy/Bridge/NativeSeedBridge.swift:489-495`, `Foxy/Keychain/SeedActions.swift:540-558`, `Foxy/Keychain/P2PK.swift:289-300`, `Foxy/Bridge/NativeSeedBridge.swift:159`, `Foxy/Keychain/CounterStore.swift:1121`

#### `p2pkPubkeys` — P1

- **Shape:** page → native, action: `{ action: "p2pkPubkeys", id, start, count, use }`
- **Payload:** `start`: integer, `count`: integer, `use`: string?
- **Called from:** `Web/foxy-wallet.js:14266`, `Web/foxy-wallet.js:16975`, `Web/foxy-wallet.js:46473`
- **Native:** Public keys only, 1..300 at a time, no index past 20000; moves nothing but notes the scan's reach (which p2pkKey may then answer). `use` (iOS Build 33, pinned with Build 34): absent or "lock" a lock key (NUT-13's path), "quote" a mint quote's NUT-20 key from its own index (m/129373'/30'/0'/0'/i, CounterStore.p2pkQuoteReserve), the answer saying which (`use`); anything else "bad request". A quote walk (`use` "quote") has no 20,000: any 1..300 normal children (p2pkQuotePubkeysCheck), its `next` the quote keys' index, and it opens quote keys only (its own served end): a quote walk opens no lock key and a lock walk no quote key. Android (P2b): SeedBridge.p2pkQuotePubkeysCheck, SeedActions.p2pkPubkeys(use), CounterStore.noteQuoteServed.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {start: integer, next: integer, pubkeys: string[], use: string?}
- **Errors:** "bad request"; "no seed"; "the seed could not be read"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:549`, `Foxy/Bridge/NativeSeedBridge.swift:499-505`, `Foxy/Keychain/SeedActions.swift:574-591`, `Foxy/Bridge/NativeSeedBridge.swift:159`, `Foxy/Bridge/NativeSeedBridge.swift:148`

#### `p2pkKey` — P1

- **Shape:** page → native, action: `{ action: "p2pkKey", id, index, use }`
- **Payload:** `index`: integer, `use`: string?
- **Called from:** `Web/foxy-wallet.js:5225`, `Web/foxy-wallet.js:5225`, `Web/foxy-wallet.js:16988`
- **Native:** One lock key's private half, only within 1000 of the last index reserved or inside a range this session's scan served. The chain code is never answered. `use` (iOS Build 33, pinned with Build 34): absent or "lock" a lock key (NUT-13's path), "quote" a mint quote's NUT-20 key from its own index (m/129373'/30'/0'/0'/i, CounterStore.p2pkQuoteReserve), the answer saying which (`use`); anything else "bad request". A quote key's window is the quote keys' own index and walks; a key a walk found moves the quote keys' index past it (CounterStore.p2pkQuoteConfirm) by at most 100,000 (P2PK.quoteConfirmMost) outside a restore the person started, however far during one, and never the lock keys'. Android (P2b): SeedActions.p2pkKey(use), CounterStore.p2pkQuoteConfirm. The window is not a boundary against the page itself (outside audit #3, AND-H1, as iOS 829266a9): the served end is one number per path, so one p2pkPubkeys of a single key near the top (lock 19,999, quote 2^31−2) opens every key below it, and nothing paces the walk. It is kept so: a script in the page already holds every proof and locked token the phone has, which is more than these keys open. The window keeps a page working as written from asking for keys it has no token for; the seed, the chain codes and NUT-13 secrets past the restore window stay native-only. A quote index file whose `"quote"` will not read refuses quote-key reservations ("the counters could not be read"; outside audit #3, M3), never the lock keys' next in their place; a peek and a walk's window read the lock keys' next as a hint, so FIND LOST MONEY still walks and opens what it served.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {index: integer, privkey: string, pubkey: string, use: string?}
- **Errors:** "bad request"; "outside the lock-key window"; "no seed"; "the seed could not be read"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:550`, `Foxy/Bridge/NativeSeedBridge.swift:510-516`, `Foxy/Keychain/SeedActions.swift:601-648`, `Foxy/Keychain/P2PK.swift:306-309`, `Foxy/Bridge/NativeSeedBridge.swift:159`, `Foxy/Keychain/CounterStore.swift:1149`

### Clipboard, paste and share

#### `clipboard` — P3

- **Shape:** page → native, action: `{ action: "clipboard", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:85990`
- **Native:** Reads the clipboard, text only; a seed phrase, or text shaped like one written down (SeedPhraseShape: ten list words within any forty, in columns, under labels, mistyped), reads as empty (SeedPasteboard.forPage). Every PASTE reads through it since the paste control went (iOS 36b8a82b, where iOS asks Allow Paste each time; Android asks nothing). Read only with Foxy in front and nothing of Foxy's over the page, one at a time, and answered empty for 2 s after an empty read; an ask made while Foxy is not yet in front again (the biometric prompt going) waits for it, 3 s at most, and is asked again (ClipboardAsk, iOS 0ca5c88d). Android: in front is the activity started with its window focused, the one time Android 10+ hands an app the clipboard.
- **Reply:** FoxyWallet._scanResult(id, text, error) — text (the clipboard text, "" when empty or when it is a seed phrase)
  The text is the clipboard text, "" when empty or when it is a seed phrase.
- **Timing:** Page gives up after 60 s with "" (CLIPBOARD_WAIT_MS at iOS 2cb3fd1d, long enough for iOS's Allow Paste); a held ask is answered within 3 s.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:531`, `Foxy/Bridge/FoxyBridge.swift:1046-1062`, `Foxy/Bridge/FoxyBridge.swift:1967-1989`, `Foxy/Keychain/PagePasteGuard.swift:473`, `Foxy/Keychain/PagePasteGuard.swift:486`, `Foxy/Bridge/SeedPasteboard.swift:99`

#### `copy` — P3

- **Shape:** page → native, action: `{ action: "copy", id, text, sensitive }`
- **Payload:** `text`: string, `sensitive`: boolean
- **Called from:** `build/app/17-split-bill-and-copy.js:640`
- **Native:** Copy text. sensitive=true (tokens, anything that is money): device-only and expires after 120 s.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **Errors:** "nothing to copy"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:532`, `Foxy/Bridge/FoxyBridge.swift:1133-1156`

#### `share` — P3

- **Shape:** page → native, action: `{ action: "share", id, text }`
- **Payload:** `text`: string
- **Called from:** `Web/foxy-wallet.js:86015`
- **Native:** System share sheet with plain text only (no URL item, no link preview fetched). Asked just before Foxy went to the background, it shows nothing and answers "cancelled" (iOS 438a52c6, F8; Android: PageHost.inFront).
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok" / "cancelled"
- **Errors:** "Nothing to share."; "Something else is already open."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:592`, `Foxy/Bridge/FoxyBridge.swift:1427-1429`, `Foxy/Bridge/FoxyBridge.swift:1853-1890`

#### `exportText` — P3

- **Shape:** page → native, action: `{ action: "exportText", id, text, label }`
- **Payload:** `text`: string, `label`: string
- **Called from:** `Web/foxy-wallet.js:85275`
- **Native:** A text kept outside Foxy as a file the person puts where they choose: the unclaimed tokens a full store lists before anything is cleared, which can be the only copy of money. Never the pasteboard (it reaches the person's other devices and never expires). iOS writes it to a file of its own in a folder of its own under the app's temporary folder ("Foxy <label> <yyyy-mm-dd>.txt", the label cut to letters, digits and spaces), protected while the phone is locked, offers it in the share sheet with Copy, Assign to Contact, Print, Add to Reading List and Save to Photos left out, and deletes it when the sheet closes, whatever was chosen; a file left by a sheet that never closed is removed at the next export. Empty or whitespace text is "Nothing to save."; at most 16 Mi characters. "saved" or "cancelled" as the sheet closes. Logged by its length alone. Android (P3): PlatformBridge exportText with bridge/TextExport.kt (the same checks: blank is "Nothing to save.", at most 16 Mi characters counted in code points, which is never fewer than iOS's count; the same file name, "Foxy <label> <yyyy-mm-dd>.txt", UTC, the label cut to letters, marks, numbers and spaces, "export" when none is left), in iOS's order of refusals (nothing to show it on, nothing to save, something else open). Instead of a share sheet Android shows the system's own save screen (the storage access framework, ACTION_CREATE_DOCUMENT, text/plain): the person picks the folder and the name, and only then is the text written, UTF-8, into that one document, off the main thread; no temporary file, no permission, never the clipboard. "saved" once it is written, "cancelled" when no document was made, "The file could not be written." when the write fails (the half document deleted where the provider allows). Logged by its length alone.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "saved" / "cancelled"
- **Errors:** "Nothing to show the sheet on."; "Nothing to save."; "Something else is already open."; "The file could not be written."
- **In P1:** the error "Nothing to show the sheet on.". What a host without file export answers (P1/P2, or a phone without the door): the answer iOS gives with nothing to show the sheet on, so the page keeps the tokens on screen.
- **Timing:** The page waits ten minutes for the person to choose.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:594`, `Foxy/Bridge/FoxyBridge.swift:1431-1433`, `Foxy/Bridge/FoxyBridge.swift:1897-1943`, `Foxy/Bridge/TextExport.swift:20-43`, `Foxy/Bridge/TextExport.swift:39-43`, `Foxy/Bridge/TextExport.swift:47-55`

### Scanner

#### `scan` — P3

- **Shape:** page → native, action: `{ action: "scan", id, prompt }`
- **Payload:** `prompt`: string
- **Called from:** `Web/foxy-wallet.js:80012`
- **Native:** Full-screen camera scanner. The prompt is shown only if it is one of native's fixed prompts ("Scan an ecash token", "Scan the mint address"), else blank.
- **Reply:** FoxyWallet._scanResult(id, text, error) — text (the decoded text)
  The text is the decoded text.
- **Errors:** "Nothing to present the scanner from."; "<camera error>"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:519`, `Foxy/Bridge/FoxyBridge.swift:782-784`, `Foxy/Bridge/FoxyBridge.swift:1540`, `Foxy/Bridge/FoxyBridge.swift:1461-1483`

#### `previewStart` — P3

- **Shape:** page → native, action: `{ action: "previewStart", id, x, y, w, h }`
- **Payload:** `x`: integer, `y`: integer, `w`: integer, `h`: integer
- **Called from:** `Web/foxy-wallet.js:86043`
- **Native:** Live camera laid over the page at a rectangle (CSS px) the page measured: finite, larger than 40x40, inside the web view. Each decoded code is pushed with _liveScan; a refusal is also pushed with _previewRefused.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **Errors:** "Nothing to show the camera in."; "That pane is too small for a camera (<w>x<h>)."; "The camera pane must be on screen (...)"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:582`, `Foxy/Bridge/FoxyBridge.swift:1576-1623`

#### `previewStop` — P3

- **Shape:** page → native, action: `{ action: "previewStop", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:86053`
- **Native:** Stops the live preview.
- **Reply:** FoxyWallet._scanResult(id, text, error) — ""
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:583`, `Foxy/Bridge/FoxyBridge.swift:1422-1425`

#### `_previewRefused` — P3

- **Shape:** native → page, push: `window.FoxyWallet._previewRefused(why)`
- **Payload:** `why`: string
- **Called from:** `Web/foxy-wallet.js:86059`
- **Native:** previewStart was refused (as well as its error reply).
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:1601`

#### `_liveScan` — P3

- **Shape:** native → page, push: `window.FoxyWallet._liveScan(text)`
- **Payload:** `text`: string
- **Called from:** `Web/foxy-wallet.js:86065`
- **Native:** A code the live preview decoded.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:1634`

### Haptics

#### `haptic` — P3

- **Shape:** page → native, message: `{ haptic }` (no action, no id)
- **Payload:** `haptic`: string
- **Called from:** `build/app/05-device-shell.js:80`, `build/app/26d-tap.js:1623`
- **Native:** A message with no action and no id: { haptic: kind }, dispatched before the action guard. Kinds seen: success, error, warning, pulse, long, heavy, triple; anything else (tap, light) is a light impact. The page rate-limits (one per kind per 1.2 s).
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:667-677`, `Foxy/Bridge/FoxyBridge.swift:453-496`

### Notifications

#### `_newLookEnd` — P3

- **Shape:** native → page, push: `window.FoxyWallet && window.FoxyWallet._newLookEnd && window.FoxyWallet._newLookEnd()`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:84976`
- **Native:** Foxy came to the front while SOMETHING NEW's run was under way (iOS d149cb04, outside audit #2 OPEN-H9 b, SomethingNewWake `cameToFrontDuringRun`): the page's quiet time for the look ends at once (`newLookingUntil` = 0), so the person does not wait out the run's time before Foxy connects, sweeps or pays; the phone then tells the page the route. Answers true. Android (outside audit #3 AND-H6): an activity of Foxy's started during the run (FoxyApplication → SomethingNewWake `cameToFrontDuringRun`) pushes it, tells the page the route, and lets go of the run's look and page work.
- **iOS:** `Foxy/Notify/SomethingNewWake.swift:245-250`

#### `newBackground` — P3

- **Shape:** native → page, push: `await window.FoxyWallet.newBackground({ ms }) (callAsyncJavaScript), after `!!(window.FoxyWallet && window.FoxyWallet.newBackground)``
- **Payload:** `ms`: integer
- **Called from:** `Web/foxy-wallet.js:84963`
- **Native:** SOMETHING NEW's background run (SomethingNewWake.swift), only where Foxy has a page loaded: the page looks at its own mints' outstanding invoices and addresses within `ms` and answers what it found as JSON. With no page, iOS looks at the Ecash ID inboxes alone with no seed (CashuIDPeek). Android (P4, notify/SomethingNewWake.kt, WebHost.newPage): JobScheduler's job, only while no activity of Foxy's is resumed, and only with the activity alive and its page loaded (never a WebView made for the run, D2): Android's WebView has no callAsyncJavaScript, so the call is started under a ticket of the run's own and its answer read back from `window.__foxyNewRun` every 250 ms (notify/NewRun.kt). The page is not told the route (`_privacy`) while it runs and is told it after. With no live page only the Ecash ID's seedless look runs (NewPeek).
- **iOS:** `Foxy/Notify/SomethingNewWake.swift:285`, `Foxy/Notify/SomethingNewWake.swift:290`

#### `notify` — P3

- **Shape:** page → native, action: `{ action: "notify", id, kind }`
- **Payload:** `kind`: string
- **Called from:** `Web/foxy-wallet.js:86032`
- **Native:** A local notification. kind is "sent" or "received"; the words are native's ("Payment sent"/"Payment received", titled "Foxy"), no amount. At most one every 3 s.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok" / "throttled"
- **Errors:** "unknown notification kind"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:587`, `Foxy/Bridge/FoxyBridge.swift:1765-1816`, `Foxy/Bridge/FoxyBridge.swift:1775`

#### `reminder` — LATER

- **Shape:** page → native, action: `{ action: "reminder", id, days, ask, cancel }`
- **Payload:** `days`: integer?, `ask`: boolean?, `cancel`: boolean?
- **Called from:** `Web/foxy-wallet.js:47937`, `Web/foxy-wallet.js:47937`, `Web/foxy-wallet.js:47937`
- **Native:** The one reminder Foxy makes for itself, on the phone and sent by nobody: a local notification fifteen days after Foxy was last in front, so a payment waiting at the relays is not missed. `{cancel: true}` turns it off ("ok"). `{days: 15}` turns it on, and only 15, exactly (15.5, "15" are "unknown reminder"); with `ask` false iOS's permission question is never shown, and "needs" says it is still to be asked; otherwise the question is asked if it never was. "ok" when it is on, "refused" when notifications are refused. From then on every coming to the front and every going away replaces the pending notification with one fifteen days out (Reminder.refresh). The words are the phone's ("You have not opened Foxy in 15 days. A payment may be waiting for you."); the page supplies no text. Asked only while an Ecash ID is in use.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok" / "needs" / "refused"
- **Errors:** "unknown reminder"; "Unknown action: reminder"
- **In P1:** the error "Unknown action: reminder". No reminder on Android yet: the answer the bridge gives an action it does not serve, which the page takes as no phone to ask (nothing is saved, so it asks again once Android has one).
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:589`, `Foxy/Bridge/FoxyBridge.swift:1838-1853`, `Foxy/Bridge/Reminder.swift:61-65`, `Foxy/Bridge/Reminder.swift:81-102`, `Foxy/Bridge/Reminder.swift:111-121`

#### `somethingNew` — P3

- **Shape:** page → native, action: `{ action: "somethingNew", id, op }`
- **Payload:** `op`: string
- **Called from:** `Web/foxy-wallet.js:62165`, `Web/foxy-wallet.js:62165`, `Web/foxy-wallet.js:62165`, `Web/foxy-wallet.js:62165`, `Web/foxy-wallet.js:62242`
- **Native:** SOMETHING NEW (iOS Build 34, Foxy/Notify): a switch in SETTINGS, off by default. `op` "first": the first home screen's one ask, by itself, once ("skip" where notifications are allowed already, else iOS's question: "ok" or "refused"); "on": the switch turned on ("ok", or "refused" where iOS was told no); "off": off, the kept look's REQs wiped, the relay told to forget the push token ("ok"); "status": "on" or "off"; "lookDrop" (iOS d149cb04, outside audit #2 H10): a new Ecash ID shown (`cidVisit`, `cidShownAgain`), so the kept look lets go of the next day's REQs, made for the IDs before it (SomethingNewRules `lookNextDropped`), "ok". The page posts it only while the switch is on and never waits for it (`newLookDrop`). On, the phone looks every 6 hours (a silent push from the relay, else iOS's background time) at its own mints and inboxes over Tor and says "You have something new in Foxy" only if something came. DELETE ALL DATA turns it off (SomethingNew.walletDeleted). Android (P4 of the Build 34 catch-up, notify/SomethingNew.kt, PlatformBridge): the keeper's D1 to D4. No relay and no push (D8): nothing about the switch leaves the phone. "first" is Android 13+'s POST_NOTIFICATIONS question, once; on Android 12 and older, or where it is granted already, "skip" (no question; off until the switch). "on" where Android was told no is "refused", and OPEN SETTINGS in the next ten minutes opens the app's notification settings. On, JobScheduler's periodic job (about every 6 hours, a network required, kept across a reboot only while on) runs the look (SomethingNewWake.kt); never the battery-optimisation question (D4). "off" cancels the job and removes the kept file; DELETE ALL DATA (seedWipe) turns it off. Android: "lookDrop" (outside audit #3 AND-H7): SomethingNew.handle answers "ok" as iOS does and drops the kept look's next-day REQs (SomethingNewRules.lookNextDropped).
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok" / "skip" / "refused" / "on" / "off" / ""
- **Errors:** "unknown op"
- **In P1:** `refused`. A P1 or P2 host has no SOMETHING NEW: every op answered as iOS answers a phone that may not notify ("refused"; the page reads it as off for "first" and "status", and says notifications are off for "on"). Nothing is scheduled and nothing leaves the phone.
- **Timing:** The page waits 180 s for first and on (the system's question), 20 s for off, status and lookDrop.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:591`, `Foxy/Bridge/FoxyBridge.swift:1858-1864`, `Foxy/Notify/SomethingNew.swift:98-108`, `Foxy/Notify/SomethingNewRules.swift:424`

### Other platform doors

#### `openSettings` — P3

- **Shape:** page → native, action: `{ action: "openSettings", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:86003`
- **Native:** Opens this app's own system settings page and no other URL (a camera or Bluetooth permission refused once).
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **Errors:** "No settings page to open."; "Settings would not open."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:595`, `Foxy/Bridge/FoxyBridge.swift:1439-1449`

#### `openCompany` — P3

- **Shape:** page → native, action: `{ action: "openCompany", id, which }`
- **Payload:** `which`: string
- **Called from:** `Web/foxy-wallet.js:86009`
- **Native:** Opens one of five fixed sites by name in the system browser, outside Foxy and outside Tor: the GET DOLLARS screen's four (cashapp, strike, river, flash) and, since Build 26, foxycard (https://getfoxy.io/cashucard, the card's learn-more page). The page never supplies a URL.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **Errors:** "Not one of the listed sites."; "The browser would not open."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:596`, `Foxy/Bridge/FoxyBridge.swift:1464-1475`, `Foxy/Bridge/FoxyBridge.swift:1456-1462`

#### `nameFieldStart` — P3

- **Shape:** page → native, action: `{ action: "nameFieldStart", id, x, y, w, h, bx, by, bw, bh, max }`
- **Payload:** `x`: integer, `y`: integer, `w`: integer, `h`: integer, `bx`: integer, `by`: integer, `bw`: integer, `bh`: integer, `max`: integer
- **Called from:** `Web/foxy-wallet.js:86108`
- **Native:** NAME CARD's keyboard with no touch. iOS lays a text field of its own over the page's (NameFieldHost) and hands each change back (_nameTyped, _nameDone, _nameGone). Android lays none: it always refuses, so the page focuses its own field as it does with no phone, and where iOS's rules pass (the field wider than 30 and taller than 10, inside its box within two points, the box no taller than 160 and inside the view, Foxy in front, no native question up) it raises the soft keyboard 300 ms later (NameField, WebHost.raiseKeyboard). Refused for not being in front, the page is told _nameAgain on the return.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **Errors:** "Nothing to lay the field over."; "That is not where a name field goes."; "Foxy is not in front."; "A screen of the phone's is up."; "No name field of the page's is there."; "Stopped."; "Android keeps the page's own field and raises its keyboard."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:585`, `Foxy/Bridge/FoxyBridge.swift:1659`

#### `nameFieldStop` — P3

- **Shape:** page → native, action: `{ action: "nameFieldStop", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:86126`
- **Native:** Takes the phone's name field and its keyboard away (iOS). Android has no field: it forgets a _nameAgain owed and answers "".
- **Reply:** FoxyWallet._scanResult(id, text, error) — ""
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:586`, `Foxy/Bridge/FoxyBridge.swift:1747`

#### `_nameAgain` — P3

- **Shape:** native → page, push: `window.FoxyWallet._nameAgain()`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:86134`
- **Native:** Foxy is in front again after NAME CARD's field was refused for not being so: the page asks again (REVIEW-b4-paste F3). Android: PlatformBridge.cameBack, once per refusal.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:52`

#### `_nameTyped` — P3

- **Shape:** native → page, push: `window.FoxyWallet._nameTyped(text)`
- **Payload:** `text`: string
- **Called from:** `Web/foxy-wallet.js:86085`
- **Native:** What is in the phone's name field after each change, handed to the page's field. Never on Android: the page's own field is typed into.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:1720`

#### `_nameDone` — P3

- **Shape:** native → page, push: `window.FoxyWallet._nameDone()`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:86085`
- **Native:** RETURN in the phone's name field: the screen's NEXT. Never on Android.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:1722`

#### `_nameGone` — P3

- **Shape:** native → page, push: `window.FoxyWallet._nameGone()`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:86086`
- **Native:** The phone took its name field away by itself (the background, a native screen); the page lays it again when it may. Never on Android.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:1753`

### Onion inbox and post

#### `inboxOpen` — P3

- **Shape:** page → native, action: `{ action: "inboxOpen", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:77540`
- **Native:** An ephemeral v3 onion address (key made and discarded by Tor) forwarding to a 127.0.0.1 listener, plus a Nostr nprofile listening on the fallback relays over Tor (three since Build 26: relay.damus.io, relay.primal.net, relay.minibits.cash), for the payment request on screen. A spare is kept warm. Android (ENG-672): DeliveryBridge.inboxOpen, a port of handleInboxOpen: the open inbox, else the warm spare handed over (and another started), else a new OnionInbox (network/OnionInbox.kt) on a 127.0.0.1 listener with ADD_ONION NEW:ED25519-V3 Flags=DiscardPK,Detach Port=80,127.0.0.1:<port> through tor-android's control link (TorMachine.addOnion; null unless Tor is up). Android (ENG-677): the same request is also paid to a Nostr key made for it alone (nostr/NostrInbox.kt, a port of NostrInbox.swift and openNostrInbox): the key listening on the four fallback relays over Tor, each a WebSocket on its own circuit (network/RouteSocket.kt) asking ["REQ",<sub>,{kinds:[1059],#p:[key],since: now - 2 days - 1 h,limit:64}]; the answer is {"onion","nostr"} with the nprofile naming the key and those relays, the open key kept while a relay listens, a fresh one otherwise, and {"onion"} alone when no relay would listen (as an iPhone answers). A gift wrap from a relay is opened and checked as NIP-59 asks (the wrap's and the seal's signatures over recomputed ids, the rumor's author the seal's) and each wrap taken once. While Foxy is put away no address is made and the answer is "No onion address: Tor is not ready." iOS since Build 26: the onion inbox keeps at most 32 connections, gives a connection 5 s to send its request line, and lets the oldest one with no request go when every place is taken (InboxPlaces); Android keeps its own limit (LATER: the same places).
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {onion: string?, nostr: string?}
- **Errors:** "No address: Tor is not ready."; "No onion address: Tor is not ready."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:598`, `Foxy/Bridge/FoxyBridge+Delivery.swift:147-187`, `Foxy/Bridge/FoxyBridge+Delivery.swift:61-79`, `Foxy/Bridge/FoxyBridge+Delivery.swift:31-50`, `Foxy/Network/OnionInbox.swift:144-224`, `Foxy/Tor/TorService.swift:2705-2739`, `Foxy/Bridge/FoxyBridge+Delivery.swift:83-132`, `Foxy/Nostr/NostrInbox.swift:781-987`, `Foxy/Nostr/NostrInbox.swift:1380-1635`, `Foxy/Nostr/NostrEvent.swift:86-96`, `Foxy/Nostr/NostrDelivery.swift:27-28`

#### `inboxClose` — P3

- **Shape:** page → native, action: `{ action: "inboxClose", id, hold }`
- **Payload:** `hold`: number
- **Called from:** `Web/foxy-wallet.js:77558`
- **Native:** End the address (after `hold` seconds, 0..180, if a payment may be on its way) and the Nostr inbox. Android (ENG-672): DeliveryBridge.inboxClose: hold clamped to 0..180 s (a number only), the retiring inbox closed (DEL_ONION) when the hold ends, then the warm spare restarted. Putting Foxy away closes every inbox (the one on screen, the spare and the retiring ones) and drops their answers before Tor parks, as closeInboxForBackground; the bridge going with its page (WebHost.destroy) does the same. Android (ENG-677): the request's Nostr key and its sockets end with it, whatever the hold (handleInboxClose), and with Foxy put away; no key is made while it is. iOS since Build 26: putting Foxy away also closes the till's inboxes and the Ecash ID's (closeInboxForBackground), which the page opens again on its wake.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:599`, `Foxy/Bridge/FoxyBridge+Delivery.swift:256-290`, `Foxy/Bridge/FoxyBridge+Delivery.swift:194-231`, `Foxy/FoxyWebView.swift:2315`, `Foxy/Tor/TorService.swift:2775-2902`, `Foxy/Bridge/FoxyBridge+Delivery.swift:287`, `Foxy/Nostr/NostrInbox.swift:1678-1712`, `Foxy/Bridge/FoxyBridge+Delivery.swift:209-211`

#### `inboxAnswer` — P3

- **Shape:** page → native, action: `{ action: "inboxAnswer", id, answer, status, text }`
- **Payload:** `answer`: string, `status`: integer, `text`: string
- **Called from:** `Web/foxy-wallet.js:78048`
- **Native:** Answer a payment that arrived (_requestPaid): status 200, 409 or 422 only, 300 characters of text. Android (ENG-670, ENG-672): one table of the answers owed, by key, the onion's and the tap's (InboxAnswers, as FoxyBridge.swift's inboxAnswers with tapAnswerKeys); a key nothing is waiting on is "No payment is waiting on that answer." The answer's JSON is {"ok":true} for 200, else {"error":<text>} written as Apple's JSONSerialization writes it (the slash escaped), the text cut at 300 characters as a person counts them. An onion payment's key is 32 lowercase hex, kept 110 s, and the inbox writes iOS's answer byte for byte (HTTP/1.1 <status> <reason>, Content-Length, Connection: close, Content-Type: application/json when there is a body); its keys go when Foxy is put away. A tap's (_requestPaid(.., "tap")) is kept across Foxy being put away and dropped 30 s after it was pushed, and its status and the JSON's reason become the M6 the payer reads (status 200 with no reason; any other status clamped to 422). A payment over Nostr (_requestPaid(body, ""), ENG-677) has no key in the table: its answer is that nothing is waiting, as on iOS.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **Errors:** "No payment is waiting on that answer."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:600`, `Foxy/Bridge/FoxyBridge+Delivery.swift:447-459`, `Foxy/Bridge/FoxyBridge+Delivery.swift:251-261`, `Foxy/Network/OnionInbox.swift:333`

#### `onionPost` — P3

- **Shape:** page → native, action: `{ action: "onionPost", id, url, body, timeout, warm }`
- **Payload:** `url`: string, `body`: string, `timeout`: number, `warm`: string?
- **Called from:** `Web/foxy-wallet.js:17673`
- **Native:** POST a payment to another phone's onion: http:// v3 .onion only, no user/query/fragment, through Tor SOCKS, never the open connection; body <=256 kB, answer cut at 64 kB. timeout in ms, clamped to 3..120 s. Android (ENG-672): DeliveryBridge.onionPost and network/OnionPost.kt: the URL is read by hand (http only as written, a v3 onion host, no user, query or fragment, the path as encoded and printable ASCII, a port that fits), SOCKS5 through Socks5SocketFactory with the circuit label as the login and the onion by name (ATYP 3), then iOS's request byte for byte (POST <path> HTTP/1.1, Host, Content-Type: application/json, Content-Length, Connection: close) and one answer read to the close, cut at 64 kB. Tor only: refused with Route's refusal when Tor is not up, even with CONTINUE WITHOUT TOR on, and (Android) while Route's door is shut as Foxy is put away. Since build 2.1 (iOS ecc4d0c3, NET-H2): no dialog, but the body is one payment and nothing else: a JSON object whose proofs is a list of 1 to 500 proofs, each with a string id, secret and C; anything else is "That is not a payment Foxy will send." (DeliveryRules.onionPaymentProblem; Android bridge/DeliveryRules.kt). Build 3 (iOS b8fa6955, 7b3da8a4, d86041bf): the body is checked field by field and the payment rebuilt from its proofs and keys before it is posted; nothing else the page put in it goes. Since iOS a09bf299: `warm`, the name of the way to this onion opened ahead (`onionOpen`), handed to the payment once (DeliveryBridge.onionPost, OnionPost.send's warm): the payment goes on it where it is still connecting or was connected at most 0.5 s ago (OnionPost.WARM_FRESH_MS, review F1), else on a new stream under its circuit name, and every timeout and failure means what it did; a name nothing holds is a payment as before.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "<HTTP status>\n<body>"
- **Errors:** "That is not an onion address."; "That payment is too large to send."; "That is not a payment Foxy will send."; "Foxy is not connected to Tor."; "Their phone could not be reached over Tor."; "Tor refused the connection."; "Their phone did not answer in time."; "The connection to their phone broke."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:605`, `Foxy/Bridge/FoxyBridge+Delivery.swift:544-590`, `Foxy/Network/OnionPost.swift:18-79`, `Foxy/Network/OnionPost.swift:111`, `Foxy/Network/OnionPost.swift:588-624`, `Foxy/Bridge/DeliveryRules.swift:45`

#### `onionOpen` — P3

- **Shape:** page → native, action: `{ action: "onionOpen", id, url, warm }`
- **Payload:** `url`: string, `warm`: string
- **Called from:** `Web/foxy-wallet.js:17613`
- **Native:** The connection to a request's onion opened ahead of its payment (when its pay screen offers PAY, and at PAY): Tor's SOCKS CONNECT alone, the same address checks as onionPost (http://, a v3 .onion, no user, query or fragment; an address of at most 512 characters), nothing sent on it, on a fresh circuit of its own; a name (`warm`) of 8 to 64 lower-case hex characters the page picks, else "That way has no name."; two at most open, the oldest let go for a third, one opened again under its name letting the first go; each let go after 90 s with no payment, and all of them as Foxy leaves the foreground; handed to onionPost by that name once. Answers "connected" once Tor has reached their phone, or why not (Tor's failure in onionPost's words); the payment goes either way. Tor only, as onionPost. Android: DeliveryBridge.onionOpen, network/OnionPost.kt open and Warm (SOCKS5 through Socks5SocketFactory, a read on the idle connection hears their side let it go, as their inbox does after 5 s with no request); also refused with Route's refusal while Foxy is put away (Route's door, and DeliveryBridge's away). Gated by the store, as iOS's StoreGate.swift leaves it.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "connected"
- **Errors:** "That is not an onion address."; "That way has no name."; "Foxy is not connected to Tor."; "Their phone could not be reached over Tor."; "Their phone's address cannot be reached over Tor."; "Their phone could not be reached over Tor (the connection broke before the payment went)."; "Tor refused the connection."; "Their phone did not answer in time."; "The connection to their phone broke."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:607`, `Foxy/Bridge/FoxyBridge+Delivery.swift:598-629`, `Foxy/Network/OnionPost.swift:202-213`, `Foxy/Network/OnionPost.swift:165`, `Foxy/Bridge/FoxyBridge+Delivery.swift:197`

#### `onionDrop` — P3

- **Shape:** page → native, action: `{ action: "onionDrop", id, warm }`
- **Payload:** `warm`: string
- **Called from:** `Web/foxy-wallet.js:17652`
- **Native:** Ends a connection onionOpen made, by its name, with nothing sent: the payment failed or was stopped before it was made. "ok" whether or not a way was open under that name. Android: DeliveryBridge.onionDrop, OnionPost.Warm.drop.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:608`, `Foxy/Bridge/FoxyBridge+Delivery.swift:631-635`

#### `_requestPaid` — P3

- **Shape:** native → page, push: `window.FoxyWallet._requestPaid(body, answerId[, "tap"])`
- **Payload:** `body`: string, `answerId`: string, `via`: string?
- **Called from:** `Web/foxy-wallet.js:77488`
- **Native:** A payment arrived for the request on screen (onion inbox, Nostr inbox with answerId "", or a tap with "tap"). The page redeems it and answers with inboxAnswer. Android: pushed with a fresh 32-hex answer key for a payment posted to an onion inbox (DeliveryBridge, ENG-672), and as `_requestPaid(body, key, "tap")` the moment a tap payment has crossed the link (TapBridge, ENG-670). And with answerId "" for a payment that came over Nostr (DeliveryBridge.nostrPaymentArrived, ENG-677): nobody waits on its answer, so no key is put in InboxAnswers and the page's inboxAnswer("") is told "No payment is waiting on that answer."
- **iOS:** `Foxy/Bridge/FoxyBridge+Delivery.swift:140`, `Foxy/Bridge/FoxyBridge+Delivery.swift:338`, `Foxy/Bridge/FoxyBridge+Tap.swift:132`, `Foxy/Bridge/FoxyBridge+Delivery.swift:138-142`

### Nostr

#### `nostrSend` — P3

- **Shape:** page → native, action: `{ action: "nostrSend", id, target, body, ecashId }`
- **Payload:** `target`: string, `body`: string, `ecashId`: boolean?
- **Called from:** `Web/foxy-wallet.js:17810`
- **Native:** NIP-17/59 gift-wrap the payment for the nprofile in a request and publish to at most five wss relays it names (fallback since Build 26: damus, primal, minibits; nos.lol is gone, its host could not be reached through Tor's exits), each over Tor on its own circuit; never the open connection. Android (ENG-677): DeliveryBridge.nostrSend and nostr/NostrDelivery.kt, a port of handleNostrSend and NostrDelivery.swift: target a non-empty string, body non-empty and at most 32767 UTF-8 bytes (half NIP-44's 65535); the nprofile read by hand (bech32, NIP-19 TLVs), the relays wss only, each once, at most five, the fallbacks when it names none; the payment wrapped as iOS wraps it (nostr/NostrEvent.kt: a kind 14 rumor with the real time, a kind 13 seal and a kind 1059 wrap each signed by a key made for this payment, both backdated up to two days, NIP-44 v2 with ChaCha20 per RFC 8439, HMAC-SHA256 and HKDF in nostr/NostrCrypto.kt, BIP-340 by libsecp256k1 through secp256k1-kmp; the official NIP-44 vectors replayed byte for byte); ["EVENT",<wrap>] sent down a WebSocket per relay (network/RouteSocket.kt: OkHttp on the Tor client, a fresh circuit label per relay, the relay's name handed to Tor, never the open connection, not while Route's door is shut), the relay's OK read (a duplicate: refusal counts as taken), 25 s each. The answer is how many relays took it; none is "No relay took the payment: <why>" with the first relay's reason (Foxy is not connected to Tor. when no socket would open). iOS since Build 26 answers at the first relay that takes the payment (so the count is usually 1), or once every relay has refused or timed out, and a refusal's reason is NostrInbox.whyNot's words. Android: the fallbacks are the same three since this re-pin; it still waits for every relay before it answers (LATER). Build 3 (B3-H11, iOS b8fa6955 and 14480067): every field of the message held to its shape and size (DeliveryRules), a till's passed-on pieces to their sizes. Keeper 2026-11-26: the relays a request names are sent to with nothing asked (no dialog, the relay gate and HostApprovals gone from this path; mints and websites still ask), held instead by NostrDelivery.relays: wss, printable ASCII, at most 256 bytes, a public name or a v3 onion address only (no IP literal in any form, localhost, one-label or local-network name, no .onion that is not 56 base32 characters with at most a subdomain before it, no user or password, no backslash), the host exactly as the parser read it (no bracket, percent sign or empty label, and no trailing dot on an onion, which Tor would read as an ordinary name and have an exit look up), a port, if any, of digits from 1 to 65535, and at most three hosts Foxy does not ship per request, counted by host, an onion among them. Keeper 2026-11-26, "Yes allow them": an onion relay is taken as before this change, wss only and only over Tor (RouteSocket.start refuses an .onion while Tor is not running); a request naming relays but none of those is "That request names no relay Foxy can reach." before any socket (iOS RelayOpenTests, Android RelayOpenTest). Since Build 30 (review 2 of b30/return-speed, M1, M2): `ecashId` true is a payment to one of an Ecash ID's day keys, settled only by the relays its day inbox listens on (every relay but relay.damus.io, NostrInbox.notListened): taken by none of them, it is refused though another relay took it, and the payer keeps the money and tries again. Absent or anything but true, every relay counts, as before. Android: DeliveryBridge hands `ecashId` to NostrDelivery.send, whose verdict counts only NostrInbox.listened relays for it.
- **Reply:** FoxyWallet._scanResult(id, text, error) — text (how many relays had accepted it when native answered, as a decimal string (iOS answers at the first))
  The text is how many relays had accepted it when native answered, as a decimal string (iOS answers at the first).
- **Errors:** "That request names no Nostr address."; "That payment is too large to send over Nostr."; "That is not a message Foxy will send over Nostr."; "No relay took the payment: <why>"; "The payment could not be sent over Nostr."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:610`, `Foxy/Bridge/FoxyBridge+Delivery.swift:477-530`, `Foxy/Nostr/NostrDelivery.swift:27-28`, `Foxy/Nostr/NostrDelivery.swift:104-183`, `Foxy/Nostr/NostrDelivery.swift:189-212`, `Foxy/Nostr/NostrDelivery.swift:287`, `Foxy/Nostr/NostrDelivery.swift:339-350`, `Foxy/Nostr/NostrEvent.swift:45-69`, `Foxy/Nostr/NostrCrypto.swift:168-183`, `Foxy/Network/Route.swift:471-484`, `Foxy/Nostr/NostrDelivery.swift:102`, `Foxy/Bridge/DeliveryRules.swift:367`, `Foxy/Nostr/NostrDelivery.swift:56`

#### `reqKeyKeep` — P3

- **Shape:** page → native, action: `{ action: "reqKeyKeep", id, reqId, pub }`
- **Payload:** `reqId`: string, `pub`: string
- **Called from:** `Web/foxy-wallet.js:77279`
- **Native:** Keeps the open or retiring request Nostr inbox secret matching `pub` in the Keystore/Keychain for 24 hours under `reqId`. Never returns the secret to the page.
- **Reply:** window.FoxyWallet._scanResult(id, text, error) — "ok"
- **Errors:** "That is not a request id."; "That is not a request pubkey."; "The request key does not match the open inbox."; "The request key could not be kept."
- **iOS:** `Foxy/Bridge/FoxyBridge+Delivery.swift:298`

#### `reqKeyDrop` — P3

- **Shape:** page → native, action: `{ action: "reqKeyDrop", id, reqId }`
- **Payload:** `reqId`: string
- **Called from:** `Web/foxy-wallet.js:13619`
- **Native:** Drops a saved 24-hour request Nostr inbox key once paid or closed and forgets it from the combined request inbox if unused.
- **Reply:** window.FoxyWallet._scanResult(id, text, error) — "ok"
- **Errors:** "That is not a request id."
- **iOS:** `Foxy/Bridge/FoxyBridge+Delivery.swift:316`

#### `reqInboxOpen` — P3

- **Shape:** page → native, action: `{ action: "reqInboxOpen", id, ids, since }`
- **Payload:** `ids`: string[], `since`: number?
- **Called from:** `Web/foxy-wallet.js:77578`
- **Native:** Opens one combined Nostr inbox listening on saved 24-hour request keys for `ids`, delivering payments via `_requestPaid`.
- **Reply:** window.FoxyWallet._scanResult(id, text, error) — text (count of saved keys listened on)
  The text is count of saved keys listened on.
- **Errors:** "No requests were named."
- **iOS:** `Foxy/Bridge/FoxyBridge+Delivery.swift:339`

#### `reqInboxClose` — P3

- **Shape:** page → native, action: `{ action: "reqInboxClose", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:5638`
- **Native:** Closes the combined saved-request Nostr inbox. Keys stay stored until paid, expired (24 h), or wiped.
- **Reply:** window.FoxyWallet._scanResult(id, text, error) — "ok"
- **iOS:** `Foxy/Bridge/FoxyBridge+Delivery.swift:427`

### Bluetooth tap to pay

#### `tapReceiveStart` — P3

- **Shape:** page → native, action: `{ action: "tapReceiveStart", id, payload, early }`
- **Payload:** `payload`: string, `early`: boolean
- **Called from:** `Web/foxy-wallet.js:80103`
- **Native:** Advertise the invoice/payment request on screen over BLE (service UUID only). Payment, quote and stage events come back as _requestPaid(.., "tap"), _tapQuote, _tap. Android (ENG-670, bridge/TapBridge.kt, tap/TapReceiver.kt): a non-empty payload iOS would refuse (TapProtocol.isPayload) is refused with its words and nothing else. Otherwise "ok", and a receiver held since the last tapReceiveStop takes the payload and early flag and stays on the air; one that has handed its offer to a payer is refused "That payment is still going through. A moment." while a payment or change is crossing, keeps that payer's offer and answers "ok" while the payer holds it, and is otherwise retired for a new one. A new receiver (a fresh random service UUID) reports its radio after the reply, as iOS's peripheral manager does: _tap receive stage unsupported (no adapter, or one that cannot advertise), denied (BLUETOOTH_ADVERTISE/CONNECT refused; asked by the system's own question if never answered), off, or, once armed, the GATT server up and searching when the advertisement is on the air. The GATT service is iOS's: out (notify), in (write with response), near left and near right (notify), UUIDs SHA-256(label ‖ service)[0..16], a CCCD on each notify door, no encryption or bonding, every read refused; long (prepared) writes are queued per central and taken on the execute; notifications go one at a time, at most MTU - 3 bytes. The advertisement is the service UUID and nothing else: connectable, no name, no TX power, no manufacturer data. Nothing advertises while Foxy is not in front: the activity stopping takes the receiver off the air (and lets it go unless a payment is crossing), and its start puts a new one on the air with what the page last offered. The page asks this by itself on every receive screen (auto-arm); an "Unknown action" reply put UNKNOWN ACTION: TAPRECEIVESTART in the TAP card and was retried every 1.2 s while the screen was up (ENG-656). iOS since Build 26: a batch of writes is taken only when every write in it is the holder's, on the input characteristic; a payer whose words never reached the page gives its place back and the phone goes on the air again; and the near threshold is -35 dBm (it was -33). Android keeps -33 dBm until it is tuned on two phones (LATER).
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **Errors:** "Not something a payer could pay."; "That payment is still going through. A moment."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:629`, `Foxy/Bridge/FoxyBridge+Tap.swift:22-159`, `Foxy/Bluetooth/TapLink.swift:30-37`, `Foxy/Bluetooth/TapLink.swift:748-751`, `Foxy/Bluetooth/TapLink.swift:716-746`, `Foxy/Bluetooth/TapLink.swift:943-974`, `Foxy/Bluetooth/TapLink.swift:1173-1197`

#### `tapReceiveStop` — P3

- **Shape:** page → native, action: `{ action: "tapReceiveStop", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:80106`
- **Native:** Stop advertising. Android (ENG-670): the receiver is stopped and let go, unless a payment or change is crossing, when it is held (off the air) until that is answered or the result wait (25 s) and 2 s more have passed; "ok" either way.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:630`, `Foxy/Bridge/FoxyBridge+Tap.swift:177-193`

#### `tapPayStart` — P3

- **Shape:** page → native, action: `{ action: "tapPayStart", id, now }`
- **Payload:** `now`: boolean?
- **Called from:** `Web/foxy-wallet.js:80122`, `Web/foxy-wallet.js:80122`
- **Native:** Search for a receiver close enough to be touching and answer its offer plus the four-digit code both phones show; now=true only nudges a search already running and answers "ok". Android (ENG-671): the payer listens (TapPayer: a BLE scan with no hardware filter (ENG-679: the all-zero service filter matched nothing on the Pixel), then iOS's rules for a Foxy advert, the near verdict, the quiet link, the near doors) and answers {payload, code} once the nearest receiver's offer is in. A radio that is off, refused or missing is pushed as _tap({side:"pay",stage}) and the call is not answered, so the page has nothing to re-ask (ENG-658); it is answered "Started again." by the next tapPayStart and "Stopped." by tapPayStop or the page going. now=true answers "ok" at once. Nothing scans while Foxy is put away. The p1 stub is for P1 and P2 hosts only.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json-or-text {payload: string, code: string} or "ok"
- **Errors:** "Started again."; "Stopped."
- **In P1:** the error "Stopped.". No Bluetooth tap on Android before LATER: every search ends at once, as a stopped one does, and the page backs off its re-listen (up to a minute). A funded wallet's home screen listens with no one acting, so a host that connects (P2) meets it.
- **Timing:** Page waits 30 min for a payer to touch.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:631`, `Foxy/Bridge/FoxyBridge+Tap.swift:195-246`

#### `tapSend` — P3

- **Shape:** page → native, action: `{ action: "tapSend", id, body }`
- **Payload:** `body`: string
- **Called from:** `Web/foxy-wallet.js:80169`
- **Native:** The payment, over the link this tap already holds, <=64 KB. Android (ENG-671): "There is nothing to hand over." for an empty body; "That phone is no longer connected." with no listen or no held link; otherwise the receiver's M6 text as it sealed it, or, when the link went first, why (the TapPayerLink.Handover.Lost words).
- **Reply:** FoxyWallet._scanResult(id, text, error) — text (the receiver's answer)
  The text is the receiver's answer.
- **Errors:** "There is nothing to hand over."; "That phone is no longer connected."; "A payment is already going over."; "That payment could not be sealed."; "That phone went away before it said what became of the payment."; "That phone stopped taking the payment."; "That phone did not answer after Foxy came back."; "Nobody is connected any more."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:640`, `Foxy/Bridge/FoxyBridge+Tap.swift:251-273`

#### `tapChange` — P3

- **Shape:** page → native, action: `{ action: "tapChange", id, body }`
- **Payload:** `body`: string
- **Called from:** `Web/foxy-wallet.js:80234`
- **Native:** Change token back to the payer over the same link; resolves when the payer says it kept it (7 s), or late via _tapChangeKeptLate. Android (ENG-670): "There is no change to send." for an empty body, "That phone is no longer connected." with no receiver or no link (nothing sealed), "The payer's phone did not say it kept the change." after 7 s, and a later "kept" as _tapChangeKeptLate.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **Errors:** "There is no change to send."; "That phone is no longer connected."; "The payer's phone did not say it kept the change."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:632`, `Foxy/Bridge/FoxyBridge+Tap.swift:380-436`

#### `tapChangeKept` — P3

- **Shape:** page → native, action: `{ action: "tapChangeKept", id, kept }`
- **Payload:** `kept`: boolean
- **Called from:** `Web/foxy-wallet.js:80333`
- **Native:** The payer's page saying it wrote the change down (M8). Android (ENG-671): "ok" and M8 sent when kept is true (nothing is sent for false: the receiver's own 7 s wait answers it); "No change is waiting to be kept." when no _tapChange is waiting.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **Errors:** "No change is waiting to be kept."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:633`, `Foxy/Bridge/FoxyBridge+Tap.swift:511-522`

#### `tapAsking` — P3

- **Shape:** page → native, action: `{ action: "tapAsking", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:80246`
- **Native:** The receiver is asking its person about an offline payment (M9). Android (ENG-670): "ok" when M9 went to the payer (the result wait becomes 90 s), "no link" when there is none.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok" / "no link"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:634`, `Foxy/Bridge/FoxyBridge+Tap.swift:449-458`

#### `tapChangeDue` — P3

- **Shape:** page → native, action: `{ action: "tapChangeDue", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:80322`
- **Native:** This payment owes change: keep the link. Android (ENG-670): "ok" always; a linked receiver is held (busy) until the payer says it kept the change or goes.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:635`, `Foxy/Bridge/FoxyBridge+Tap.swift:500-505`

#### `tapQuote` — P3

- **Shape:** page → native, action: `{ action: "tapQuote", id, body }`
- **Payload:** `body`: string
- **Called from:** `Web/foxy-wallet.js:80255`
- **Native:** Payer's price quote (M10). Android (ENG-671): "ok" when M10 was sealed and sent over the held link, else "That phone is no longer connected."
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **Errors:** "That phone is no longer connected."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:636`, `Foxy/Bridge/FoxyBridge+Tap.swift:466-475`

#### `tapTerms` — P3

- **Shape:** page → native, action: `{ action: "tapTerms", id, body }`
- **Payload:** `body`: string
- **Called from:** `Web/foxy-wallet.js:80260`
- **Native:** Receiver agreeing the price (M11). Android (ENG-670): "ok" when M11 was sealed and sent to the payer, else "That phone is no longer connected."
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **Errors:** "That phone is no longer connected."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:637`, `Foxy/Bridge/FoxyBridge+Tap.swift:482-491`

#### `tapPayStop` — P3

- **Shape:** page → native, action: `{ action: "tapPayStop", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:80442`
- **Native:** Stop searching/connecting; a waiting tapPayStart is answered with the error "Stopped.". Android (ENG-671): "ok" always; the listen and its link let go (a word still going out goes first).
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:638`, `Foxy/Bridge/FoxyBridge+Tap.swift:295-300`

#### `bluetoothAsk` — P3

- **Shape:** page → native, action: `{ action: "bluetoothAsk", id }`
- **Payload:** —
- **Called from:** `Web/foxy-tor-gate.js:2414`
- **Native:** Foxy's Bluetooth question, APPROVE (since b19/first-run asked at the first RECEIVE or SEND, or the first screen that would start Bluetooth, never at launch): put the OS Bluetooth permission question up, answer the state (also pushed to window.__foxyBluetoothAnswer). Scans and advertises nothing. Android (ENG-670, bridge/TapBridge.kt): the system's question for BLUETOOTH_ADVERTISE and BLUETOOTH_CONNECT (API 31+; API 28-30 has them at install), never BLUETOOTH_SCAN or location. The state, read once the question is answered: no Bluetooth adapter, or one that is on and cannot advertise (BluetoothAdapter.isMultipleAdvertisementSupported false), is "unsupported" and nothing is asked; a permission refused is "denied"; the adapter off or turning off is "off"; on is "allowed"; one turning on is waited for, and "unknown" after 60 s with no state. Native pushes window.__foxyBluetoothAnswer(state) and then answers state, in iOS's order, so the page writes foxy.bt.asked and closes the screen. A reply without the push left the screen up for good (ENG-656): the page leaves only on the push, and every later APPROVE returns early on `asking`. Since the 2dd2b216 pin, Android also keeps APPROVE as Foxy's yes for Bluetooth (TapBluetooth.consent): until there is one, or a grant from before (API 31+), the receiver and the payer start no radio and put up no system question, and say `denied` (REJECT holds); OPEN SETTINGS on the receive screen's BLUETOOTH NOT ALLOWED card, while it is held only by that, is taken as the yes (TapBridge.consentFromPress), and a grant made in Android's settings is a yes when Foxy is back in front.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "allowed" / "denied" / "off" / "unsupported" / "unknown"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:639`, `Foxy/Bridge/FoxyBridge+Tap.swift:282-293`, `Foxy/Bridge/FoxyBridge+Tap.swift:563-576`

#### `shakeStart` — P3

- **Shape:** page → native, action: `{ action: "shakeStart", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:80092`
- **Native:** While set, a shake is pushed as _tap({side:"receive",stage:"shake"}). Android (ENG-670): the accelerometer is listened to only while set and Foxy is in front; two jolts of 1.6 g or more within 0.6 s are a shake, then 1.2 s of quiet (tap/Motion.kt ShakeDetector). Idempotent, "ok". Since Build 26 a shake while it is not set is pushed as `_shaken()`, and the page asks whether to copy the logs (LATER on Android).
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:666`, `Foxy/Bridge/FoxyBridge+Tap.swift:307-313`, `Foxy/Bridge/FoxyBridge+Tap.swift:341-350`, `Foxy/FoxyWebView.swift:73-76`

#### `shakeStop` — P3

- **Shape:** page → native, action: `{ action: "shakeStop", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:80092`
- **Native:** Clears the shake flag. Android (ENG-670): and lets the accelerometer go. Idempotent, "ok".
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:667`, `Foxy/Bridge/FoxyBridge+Tap.swift:315-321`

#### `_tapQuote` — P3

- **Shape:** native → page, push: `window.FoxyWallet._tapQuote(text)`
- **Payload:** `text`: string
- **Called from:** `Web/foxy-wallet.js:80266`
- **Native:** M10 arrived on the receiver. Android (ENG-670): pushed with the payer's text as it opened.
- **iOS:** `Foxy/Bridge/FoxyBridge+Tap.swift:141`

#### `_tapChange` — P3

- **Shape:** native → page, push: `window.FoxyWallet._tapChange(token)`
- **Payload:** `token`: string
- **Called from:** `Web/foxy-wallet.js:80203`
- **Native:** Change arrived on the payer; it answers with tapChangeKept. Android (ENG-671): pushed with the token as it opened, for the listen that made the link; the answer is tapChangeKept.
- **iOS:** `Foxy/Bridge/FoxyBridge+Tap.swift:222`

#### `_tapTerms` — P3

- **Shape:** native → page, push: `window.FoxyWallet._tapTerms(text)`
- **Payload:** `text`: string
- **Called from:** `Web/foxy-wallet.js:80305`
- **Native:** M11 arrived on the payer. Android (ENG-671): pushed with the receiver's text as it opened.
- **iOS:** `Foxy/Bridge/FoxyBridge+Tap.swift:228`

#### `__foxyBluetoothAnswer` — P3

- **Shape:** native → page, global: `window.__foxyBluetoothAnswer(state)`
- **Payload:** `state`: string
- **Called from:** `Web/foxy-tor-gate.js:2381`
- **Native:** The Bluetooth question was answered (defined by the gate's first-install screen). Android (ENG-670): pushed with the state bluetoothAsk answers (allowed, denied, off, unsupported or unknown) on every bluetoothAsk, before its reply; "unsupported" on a phone with no Bluetooth LE peripheral, as ENG-656 answered on every phone.
- **iOS:** `Foxy/Bridge/FoxyBridge+Tap.swift:287`

#### `_turned` — P3

- **Shape:** native → page, push: `window.FoxyWallet._turned(upsideDown)`
- **Payload:** `upsideDown`: boolean
- **Called from:** `Web/foxy-wallet.js:80456`
- **Native:** Device turned portrait/upside-down (the receive screen turns itself for the payer across the table). Android (ENG-670): OrientationEventListener while Foxy is in front (the activity stays portrait): pushed each time the phone comes to portrait (false) or upside down (true), within 30° of each; face up, face down and landscape leave it as it was (tap/Motion.kt TurnDetector).
- **iOS:** `Foxy/Bridge/FoxyBridge+Tap.swift:331-335`, `Foxy/FoxyWebView.swift:70`, `Foxy/FoxyWebView.swift:66-71`

#### `_tapChangeKeptLate` — P3

- **Shape:** native → page, push: `window.FoxyWallet._tapChangeKeptLate()`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:80203`
- **Native:** The payer said it kept the change after tapChange had already answered. Android (ENG-670): pushed once, for a "kept" that comes after tapChange's 7 s.
- **iOS:** `Foxy/Bridge/FoxyBridge+Tap.swift:414`

#### `_tap` — P3

- **Shape:** native → page, push: `window.FoxyWallet._tap({side, stage, code?, edge?, pct?})`
- **Payload:** `side`: string, `stage`: string, `code`: string?, `edge`: string?, `pct`: integer?
- **Called from:** `Web/foxy-wallet.js:80188`
- **Native:** Tap progress. side receive|pay; stage one of searching, far, connecting, linked, sending, receiving, code, asking, gone, shake, nearby, version, off, denied, unsupported, paused. paused (iOS a935dcbb, both sides): three handshakes in a row ended with a key given and no code shown on this screen, so the side is off the air (the receiver until TAP is pressed again, the payer for the rest of its listen); the page says the other phone was let go. code only for four digits (stage code), edge left|right only with nearby, pct 0-100 only with sending or receiving. Android (ENG-670): the receive side, as iOS's TapReceiver says it: off/denied/unsupported for the radio, searching when on the air, nearby (edge) and far for payers on the near doors, connecting at a payer's first word, code with the four digits, receiving (pct) for a large payment, gone, version, and shake while shake to TAP is armed. A phone with no Bluetooth LE peripheral says {side:"receive",stage:"unsupported"} once per receiver, after the reply to the tapReceiveStart that made it (ENG-656). The pay side (ENG-671), as iOS's TapPayer says it: off/denied/unsupported for the radio (the listen goes on), nearby (edge: this screen's) and far for a receiver near enough to be told about, connecting when the verdict picks one, gone then searching when that link comes to nothing, linked with the offer, sending (pct) for a large payment, asking while a person decides (M9), and version.
- **iOS:** `Foxy/Bridge/FoxyBridge+Tap.swift:524-535`, `Foxy/Bluetooth/TapLink.swift:5-28`

### NFC card

#### `cardBegin` — P3

- **Shape:** page → native, action: `{ action: "cardBegin", id, text }`
- **Payload:** `text`: string
- **Called from:** `Web/foxy-wallet.js:83945`
- **Native:** Open the NFC session with one printable line (<=120 chars) of the page's text; answers when a card is there. One session at a time. Android (ENG-667): bridge/CardBridge.kt over a flashcard/CardLink: on a phone with NFC, reader mode (NfcAdapter.enableReaderMode, NFC-A/B, the NDEF check skipped) with Foxy's own card sheet over the page (Android has no system one: "Ready to Scan", the line, Cancel), on the resumed activity only; in a debug build with no NFC (the emulator), or started with the FoxyCardSim extra, the Cashu Card's simulator over loopback (SimCardLink, ports 47431-47434). The sheet waits 60 s for a card ("the session timed out"); Cancel or Back is "the session was cancelled"; no NFC adapter, or NFC switched off, is "NFC is not available on this phone". With no line from the page the sheet says "Hold the card to the back of the phone" (iOS: the top). Foxy put away while the sheet waits ends it "Foxy was put away" (the begin answered "the session was cancelled"); with a card in hand the card is lost. iOS since Build 26: each session counts as one for the keeper's yeses (cardOwnerApprove): yeses given since the last session are bound to this one, and what the last card said is forgotten; Android the same since stage 3 (CardOwnerGate.sessionBegan, and sessionEnded when the session ends for any reason, the page's own cardEnd, the sheet gone, Foxy put away, the page gone, or a new session over an old one). A sheet ended by iOS for a reason that is not the person's own (Foxy put away while it waits, a system interruption) answers "the session was interrupted" (CardLinkError.interrupted) where it used to answer "the session was cancelled"; Android still answers "the session was cancelled" there (LATER: the fifth word in CardLink.kt).
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **Errors:** "<CardLinkError words>"
- **Timing:** Page waits 63 s.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:642`, `Foxy/Bridge/FoxyBridge+Flashcard.swift:45-99`, `Foxy/Flashcard/CardLink.swift:27-52`, `Foxy/Flashcard/CardLink.swift:360-369`, `Foxy/Flashcard/CardLink.swift:523`, `Foxy/Flashcard/CardLink.swift:360-369`

#### `cardSend` — P3

- **Shape:** page → native, action: `{ action: "cardSend", id, apdu }`
- **Payload:** `apdu`: string
- **Called from:** `Web/foxy-wallet.js:83810`
- **Native:** One APDU (hex) and its answer. Only SELECT of a card applet by its whole AID, then only the applet's instructions (CLA B0). iOS at Build 26: Foxy's own applet (F0 46 4F 58 59 43 41 52 44 01) and its 32 instructions (CardGate.instructions): 01, 10, 11, 13-1A, 20, 22-26, 30-34, 36, 37, 40-45, 51, 53. Since Build 15: 35 (SET_TIME, cards of 1.14 and before) is gone; 33 (the holder's limits under the PIN, on a card with no owner, card software 1.21) and 53 (the card's own change loaded, 1.21, and under another key with the PIN, 1.22) came in. iOS also keeps what the card itself said in this tap (its key, its limits, its record: cardSaw), which is what the owner key will sign unasked (cardOwnerSign). Android (ENG-682) also carries card protocol 2.0, the one Flash and Foxy share (lnflash/cashu-javacard DECISIONS.md D19, D25): the SELECT of F0 43 41 53 48 55 43 41 52 44 01 (CASHUCARD), never its package's name alone (which reaches the opener on a chip), and REFRESH, also 53: under CASHUCARD 53 is the owner's proof over a block header, under FOXYCARD it is the card's change loaded; the gate passes the byte either way and the applet chosen decides what it means. 1A (GET_DLEQ, card software 1.20) reads back the mint's NUT-12 proof a card keeps with an unspent piece, two places per command; 30 with P1 = 1 (LOAD_PROOF) writes a piece with its proof, 96 more bytes of data (e, s, r), still a short APDU. 12 and 50, which the applet has, stay out. Never logged: one carries the PIN. Android (ENG-667): flashcard/CardGate.kt is CardGate.swift's 32 byte for byte (since this re-pin), and the CASHUCARD applet besides (CardGateTest also holds it to the page's CARD_INS, and tries every class, instruction and P1/P2). SET_TAG (52, card software 1.19) is not carried, as CardGate.swift does not carry it, though the card's FOXY-CARD-SPEC.md section 7 says a phone's gate should. Android keeps what the card said as iOS does since stage 3 of the Build 26 catch-up (CardOwnerGate.saw, from the session in hand only, before the page hears the answer). Today (Build 34, outside audit #3 docs sync): the Cashu Card's applet alone (Foxy's 1.x and Flash 0.x are chosen no more) and 42 instructions (`CardGate.INSTRUCTIONS`: iOS's 36 at Build 27 and 3.3's 1F, 28 to 2C), with SECURITY-INVARIANTS S32 the rule as it stands.
- **Reply:** FoxyWallet._scanResult(id, text, error) — text (the response APDU, hex)
  The text is the response APDU, hex.
- **Errors:** "That is not a command for a card."; "That is not a command Foxy sends to a card."; "<CardLinkError words>"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:643`, `Foxy/Bridge/FoxyBridge+Flashcard.swift:104-180`, `Foxy/Flashcard/CardGate.swift:35-72`, `Foxy/Flashcard/CardGate.swift:50`, `Foxy/Bridge/NativeSeedBridge.swift:840-1008`

#### `cardSay` — P3

- **Shape:** page → native, action: `{ action: "cardSay", id, text }`
- **Payload:** `text`: string
- **Called from:** `Web/foxy-wallet.js:83856`
- **Native:** Change the line on the NFC sheet. Android (ENG-667): the line on Foxy's card sheet (CardGate.line: one printable line, 120 characters), and a `_card` say push; "ok" with or without a session.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:645`, `Foxy/Bridge/FoxyBridge+Flashcard.swift:332-338`

#### `cardAgain` — P3

- **Shape:** page → native, action: `{ action: "cardAgain", id, text }`
- **Payload:** `text`: string
- **Called from:** `Web/foxy-wallet.js:83874`
- **Native:** The card left part way: look for it again; the applet must be selected again. Android (ENG-667): reader mode is turned off and on again, so a card still in the field is found afresh (iOS: restartPolling), with a new 60 s wait; the sheet shows the page's line ("Hold the card here again" with none). No session: "the session was cancelled". iOS since Build 26: what the last card said (its key, limits and record) is forgotten, since the card found again may be another. Android (REL-CONN-43): a cardBegin or cardAgain still waiting for its card when another cardAgain comes is answered "the session was interrupted" (CardLinkError.INTERRUPTED), and the session goes on.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **Errors:** "<CardLinkError words>"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:646`, `Foxy/Bridge/FoxyBridge+Flashcard.swift:268-292`, `Foxy/Flashcard/CardLink.swift:194`

#### `cardEnd` — P3

- **Shape:** page → native, action: `{ action: "cardEnd", id, text, error, outcome }`
- **Payload:** `text`: string?, `error`: string?, `outcome`: string?
- **Called from:** `Web/foxy-wallet.js:83776`, `Web/foxy-wallet.js:83776`, `Web/foxy-wallet.js:83776`
- **Native:** Close the sheet with a word or a reason. Android (ENG-667): a tick and the word (1.2 s), or the reason in red (2.4 s), then the sheet goes; reader mode off and the card let go. A sheet still waiting for a card is answered "the session was cancelled". "ok" with or without a session. iOS since Build 26: the session's yeses (cardOwnerApprove) end with it. Build 27: the page names how the tap ended (`outcome`); the sheet ends with the tick only for `done` and `released`, and for no outcome with no error; every other outcome, one the table does not know included, is the reason in red with the page's line, or "See the screen." (CardGate.endMark).
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:647`, `Foxy/Bridge/FoxyBridge+Flashcard.swift:343-361`, `Foxy/Flashcard/CardGate.swift:287`

#### `cardTimes` — P3

- **Shape:** page → native, action: `{ action: "cardTimes", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:20028`
- **Native:** A test build's time for each command of the last card session, once, then forgotten (iOS b19/card-speed, CardTimes.swift): each command's instruction byte (A4 for a SELECT), first parameter, status word, the tag's time in ms and whether the answer was work, a "not yet" (SPEND_ALL_SIGN answered 9000 with two bytes) or a "keep holding" (6A98); at most 400 a session, and how many times the sheet looked for the card again. Never any command's data or any answer's, nor a length. A shipped build answers "off" and times nothing. Android (P3): CardBridge.times over flashcard/CardTimes.kt, the link's `timed` measure set at cardBegin only in a debug build (NfcCardLink times transceive on its io thread; the simulator's link the Mac's answer), begun again at each cardBegin; a release build answers "off".
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {c: array, looks: integer} ({"looks": n, "c": [[ins, p1, "sw", ms, "kind"], ...]}: ins and p1 as numbers, sw four hex digits ("" where the card left), ms to a tenth, kind work, not-yet or hold)
- **Errors:** "off"
- **Timing:** The page waits 3 s, once a sheet, and never waits on it for anything.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:648`, `Foxy/Bridge/FoxyBridge+Flashcard.swift:307-320`, `Foxy/Flashcard/CardTimes.swift:18-73`

#### `cardOwnerKey` — P3

- **Shape:** page → native, action: `{ action: "cardOwnerKey", id, key }`
- **Payload:** `key`: string
- **Called from:** `Web/foxy-wallet.js:20102`
- **Native:** The P-256 owner PUBLIC key (04||X||Y hex) derived from the seed for one card (its 33-byte compressed key, hex). Android (ENG-666): SeedBridge.cardOwnerKey on the seed executor, refused "bad request" before the seed is read for anything but a 66-hex compressed key; the same key, byte for byte, as an iPhone restored from the same words (app/src/test CardOwnerTest, the iOS tests/fixtures/card-owner-vectors.json). P-256 through the platform's JCA only. Build 3 (B3-H7, iOS 8e70e8d6): the key answered is noted for the tap, and a claim counts as set up and pegged on this phone only when it gave the card this key.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {pub: string}
- **Errors:** "bad request"; "no seed"; "the seed could not be read"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:657`, `Foxy/Bridge/NativeSeedBridge.swift:568-580`, `Foxy/Keychain/SeedActions.swift:790-800`, `Foxy/Bridge/NativeSeedBridge.swift:246-249`, `Foxy/Keychain/NUT13.swift:1703-1721`

#### `cardOwnerSign` — P3

- **Shape:** page → native, action: `{ action: "cardOwnerSign", id, key, label, nonce, value, refundIndex }`
- **Payload:** `key`: string, `label`: string, `nonce`: string, `value`: string, `refundIndex`: integer?
- **Called from:** `Web/foxy-wallet.js:20139`
- **Native:** ECDSA P-256 DER signature over "FoxyCard/"+label, nonce, value for one of six labels (change-pin, set-limit, set-owner, set-card, load, reset), each with its value shape: change-pin 4 to 8 ASCII digits; set-limit 4, 8, 12 or 16 bytes (the 16: the rate, sats per dollar, for a card of software 1.23); set-owner 65 bytes starting 04, and since Build 26 a point on P-256; set-card the record (unit, refund key, time key or zeros, mint length and mint), and since Build 26 optionally the card's three-letter design after a mint of 77 bytes at most; load nothing; reset nothing, or one byte 0 to 7 (the let-go of one opening of change, card software 1.22). `refundIndex` (set-card only): the lock-key index this phone took the record's refund key at. iOS since Build 26: load signs as before; every other label signs only against the keeper's yes given before the tap (cardOwnerApprove), which it uses up, or by the rules that change nothing the keeper chose (a rate before a top-up with the card's own figures, a record at the card's own mint and unit; limits lifted and put back for a yes that named a lift), and only for the card that gave its key in this tap; anything else is "Nothing was changed on the card.". A set-card is signed only when its refund key is the lock key this seed derives at `refundIndex`. Android (ENG-666): SeedBridge.cardOwnerSign on the seed executor; the six labels and their value shapes are CardOwner.Label (the Build 26 shapes since this re-pin), anything else is "bad request" before the seed is read, and `refundIndex` is read as iOS reads it (a whole number 0 to 2^31 - 1, set-card only; anything else "bad request"). Since stage 3 of the Build 26 catch-up Android holds every label but load to iOS's rule (bridge/CardOwnerGate.kt `allows`, on the main thread after the card's answers it carried): a set-owner that is no point on P-256 is "bad request" before anything else; then a lift against a lift's yes, what signs unasked, a lift put back, the keeper's yes (used up), a move kept for the card, in iOS's order, and only for the card that gave its key in this session; anything else "Nothing was changed on the card.". SeedActions.cardOwnerSign declines a set-card with no `refundIndex` or whose refund key is not this seed's lock key there (P2PK). Signatures verify against the key cardOwnerKey answers, as iOS's do.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {sig: string}
- **Errors:** "bad request"; "no seed"; "the seed could not be read"; "Nothing was changed on the card."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:658`, `Foxy/Bridge/NativeSeedBridge.swift:633-743`, `Foxy/Keychain/SeedActions.swift:823-844`, `Foxy/Bridge/NativeSeedBridge.swift:255-258`, `Foxy/Keychain/NUT13.swift:1659-1677`, `Foxy/Keychain/NUT13.swift:1724-1733`, `Foxy/Bridge/NativeSeedBridge.swift:659-743`, `Foxy/Keychain/NUT13.swift:443-471`, `Foxy/Keychain/NUT13.swift:560`, `Foxy/Keychain/NUT13.swift:1432`, `Foxy/Keychain/NUT13.swift:1041-1098`, `Foxy/Keychain/NUT13.swift:497-500`

#### `cardSendMany` — P3

- **Shape:** page → native, action: `{ action: "cardSendMany", id, apdus }`
- **Payload:** `apdus`: string[]
- **Called from:** `Web/foxy-wallet.js:83820`
- **Native:** Several commands for the card sent back to back with no trip to the page between them: a card's load is many commands of one size. One to 16 of them (CardGate.batchMost), or to 32 where every one only reads (01 10 16 17 19 1A, CardGate.batchMostReads), every one a string, every one of GET_INFO (01), GET_KEY (10), the record (16), the pieces (17), the change's openings (19), the mint's proof kept with a piece (1A), a payment's outputs (23), its change (26), that change loaded (27), LOAD (30), or KEYSET_KEYS (38) with P1 = 1 or 3 (PERF-CARD-08; the same list on iOS and Android), to the Cashu Card's applet once it has been chosen, and each one cardSend would carry (CardGate.batch, CardGate.allows); anything else (the choosing, AUTH, a PIN, the owner's commands, limits, a reset, a signature, the clock) is refused with nothing sent. Answers stop after the first that is not 9000; a card that leaves after the first answer ends the list with `lost`, and before it is the link's words. What the card said is kept as cardSend keeps it (cardSaw). Android (P3): CardBridge.sendMany with CardGate.batch/batchAnswer (flashcard/CardGate.kt, BATCH_MOST 16, BATCH_MOST_READS 32): the same gate on every command (each one of the batch's instructions to the chosen applet, each one CardGate.allows), refused whole with nothing sent otherwise; on the phone's radio the whole batch is one task on the card's thread and one post back to the main thread (NfcCardLink.sendBatch), each command through CardGate.allows just before it goes and none after the card was looked for again; stopping after the first answer that is not 9000; a card lost after the first answer ends the list with `lost`, before it the link's words; every answer from the session in hand handed to the owner key's rule (CardOwnerGate.saw) before the page hears it.
- **Reply:** FoxyWallet._scanResult(id, text, error) — text (each reply as hex, in order, joined by commas; it stops after the first reply that is not 9000, which is the last, and ends with `lost` where the card left part way)
  The text is each reply as hex, in order, joined by commas; it stops after the first reply that is not 9000, which is the last, and ends with `lost` where the card left part way.
- **Errors:** "That is not a command Foxy sends to a card."; "<CardLinkError words>"; "Unknown action: cardSendMany"
- **In P1:** the error "Unknown action: cardSendMany". What a host without the batch answers (P1/P2, or a phone without the door): the page reads this answer as a phone with no such step and sends the commands one at a time (`sendMany`, `cardTalk`).
- **Timing:** The page waits 15 s and 2 s more for each command.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:644`, `Foxy/Bridge/FoxyBridge+Flashcard.swift:222-262`, `Foxy/Flashcard/CardGate.swift:190-229`, `Foxy/Flashcard/CardGate.swift:227-229`

#### `cardOwnerApprove` — P3

- **Shape:** page → native, action: `{ action: "cardOwnerApprove", id, label, value, mint, units, keep, figures, off, lift, card, numbers, unit, rate }`
- **Payload:** `label`: string, `value`: string?, `mint`: string?, `units`: string[]?, `keep`: boolean?, `figures`: string[]?, `off`: string[]?, `lift`: boolean?, `card`: string?, `numbers`: object?, `unit`: string?, `rate`: integer?
- **Called from:** `Web/foxy-wallet.js:20305`
- **Native:** The keeper's yes to one owner's command, asked at the screen where it begins and before any card is held up (an alert during a tap sits under the card sheet, and Face ID there can end the session). The shape each label's approval takes, and nothing else (CardOwner.approval): change-pin, reset and set-owner the exact `value` (hex) the card will be given (set-owner a point on P-256; reset nothing or the opening's number); set-card a `mint` (1 to 80 printable ASCII) and `units` ("sat", "usd"; either where none are named) and `keep` (a move written at a later tap, kept in the Keychain for its `card` until the card takes the record; needs `card`); set-limit the `figures` the keeper set ("day", "tap", "noPin") and `off`, those of them set to no limit (each one of the figures, once; a figure set and not in `off` is never signed as 0, and one in it only as 0), or with `lift` alone (and no `off`) the lift a withdrawal needs; `lift` (reset, set-card, set-limit) covers the card's limits lifted for money coming off and put back after; `card` the card's key where the page knows it, and then no other card. load is never asked ("bad request"). The phone's own alert, its words built from the approval; then for set-owner, set-card, change-pin and reset Face ID or the passcode with a fresh context, so neither a seed already unlocked nor the seconds after an unlock stand in for the keeper; set-limit asks the alert alone, and so is refused for 10 s after any card question was answered no or not at all (the paused words). One question at a time (another is the busy words); no answer in 50 s is a no. A yes lasts for the next card session or 90 s, whichever ends first; at most four are kept. A no is "Nothing was changed on the card.". Android (P3): SeedBridge.cardOwnerApprove, CardOwner.approval/split/question (keychain/CardOwner.kt) and bridge/CardOwnerGate.kt, ported rule for rule: the same shapes (a key present with JSON null is refused, as iOS refuses NSNull); the question in a native dialog (PromptQueue, the yes button destructive, as iOS's), its words iOS's own; then for set-owner, set-card, change-pin and reset the screen lock asked fresh by its own prompt (DeviceAuth.ownerApproves: BiometricPrompt with the device credential, never the seed's key already opened), on a thread of its own; a phone with no screen lock asks the dialog alone, as iOS with no passcode. One question at a time; 50 s with no answer is a no and the dialog is taken down so a late tap counts for nothing. The dialog's yes takes no tap for its first 600 ms, and neither button takes a touch that came through another window (`filterTouchesWhenObscured`); Back or a tap outside is a no. A yes is kept as iOS keeps it (CardOwner.split; at most four; the next session or 90 s, a lift's for its whole session), the 90 s counted on `SystemClock.elapsedRealtime()`, which keeps counting while the phone sleeps as iOS's wall time does; a yes is for the page that asked: the page starting to load again (a reload keeps the bridge) drops every yes, and a dialog answered after it gives none. A move with `keep` is kept in a file in noBackupFilesDir (foxy.card.moves.json) until the card answers 9000 to the record it signs; a lift's figures likewise (foxy.card.lifts.json) until the card is seen holding them again. Each is written and read back before it counts: a move that cannot be kept answers "Nothing was changed on the card.", and a lift whose figures cannot be kept is not signed. The owner key never leaves native code (S31). Build 27: set-limit's figures come with `numbers` (the number each is set to, as the card holds it, 0 exactly where named in `off`) and `unit` ("usd": cents, "sat": sats), both required with figures, and the value signed must carry each at that number; an optional `rate` (whole sats per dollar above 0) is the rate the keeper was shown, and with no figures it is the yes to that rate alone ("Change this card's Bitcoin price?"). The dialog says each figure's amount. Every card question's yes takes no tap for 0.6 s, and every card question is refused for 10 s after any was answered no. refresh is never asked.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {approved: boolean}
- **Errors:** "bad request"; "Nothing was changed on the card."; "Another change to a card is still waiting for an answer. Nothing was changed."; "A change to a card was just turned down. Try again in a moment. Nothing was changed."
- **In P1:** the error "Nothing was changed on the card.". What a host without the keeper's question answers (P1/P2, or a phone without the door): every flow that asks a yes first (CHANGE PIN, the limits, RESET, WITHDRAW, the SWAP, RENEW, TRANSFER) stops before the card is held up, so nothing on a card changes. A card's set-up, loads, reads and payments ask none and go on.
- **Timing:** The page waits 60 s.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:659`, `Foxy/Bridge/NativeSeedBridge.swift:760-808`, `Foxy/Keychain/NUT13.swift:571-678`, `Foxy/Bridge/NativeSeedBridge.swift:1012-1013`, `Foxy/Bridge/NativeSeedBridge.swift:813-817`, `Foxy/Bridge/NativeSeedBridge.swift:820-828`, `Foxy/Bridge/NativeSeedBridge.swift:1012`, `Foxy/Bridge/NativeSeedBridge.swift:1247-1282`, `Foxy/Bridge/NativeSeedBridge.swift:1285-1328`, `Foxy/Keychain/NUT13.swift:563`, `Foxy/Keychain/NUT13.swift:675-683`, `Foxy/Keychain/NUT13.swift:1496-1585`

#### `cardOwnerC` — P3

- **Shape:** page → native, action: `{ action: "cardOwnerC", id, key, pinKey, pinSig, c, n }`
- **Payload:** `key`: string, `pinKey`: string?, `pinSig`: string?, `c`: string?, `n`: integer?
- **Called from:** `Web/foxy-wallet.js:20847`, `Web/foxy-wallet.js:20870`, `Web/foxy-wallet.js:20870`
- **Native:** A Cashu Card 2.3's c from the owner's words (Build 27): s = HMAC-SHA256(seed, "CashuCard/c" || 00 || the card's key) never leaves native code. Three shapes and nothing else: {key, pinKey, pinSig} seals s to the card's PIN key (an envelope of 113 bytes, a fresh one-message key each time) and answers the sixteen bytes a claim ends with, only after the card key's BIP-340 signature over SHA-256("CashuCard/pinkey" || pinKey) is checked; {key, c} answers which n from 1 to 256 that c is (0 for none); {key, n} answers c = SHA-256("CashuCard/c" || s || n) with no card (a phone restored from the words). The first two only for the card held, as it gave its key (GET_KEY) in this tap; anything else is "bad request" before the seed is read. No counter moves. Android (P3): SeedBridge.cardOwnerC on the main thread, then SeedActions.cardOwnerC on the seed executor (keychain/CardOwnerC.kt), held to the card program's own vector (fixtures/cashucard-owner-c.json, CardOwnerCTest).
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {envelope: string?, check: string?, n: integer?, c: string?} ({envelope, check} for {key, pinKey, pinSig}; {n} for {key, c} (0 where no n from 1 to 256 gives that c); {c} for {key, n})
- **Errors:** "bad request"; "no seed"; "the seed could not be read"
- **Timing:** The page waits CARD_OWNER_C_MS.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:661`, `Foxy/Bridge/NativeSeedBridge.swift:596`, `Foxy/Keychain/SeedActions.swift:858`, `Foxy/Keychain/CardOwnerC.swift:113`, `Foxy/Keychain/CardOwnerC.swift:63`

#### `cardSecretKeep` — P3

- **Shape:** page → native, action: `{ action: "cardSecretKeep", id, key, refundKey, c }`
- **Payload:** `key`: string, `refundKey`: string, `c`: string
- **Called from:** `Web/foxy-wallet.js:20760`
- **Native:** A card's secret c (which works out its keys of each date: keys per load) kept beside the ones kept for that card before, the newest last, one already kept moved to the end, 64 at the most (one more is refused). key and refundKey are compressed points in lowercase hex (refundKey may be ""), c 64 lowercase hex and not all zeros. Never in the page's store. Android (P3): bridge/CardSecrets.kt, one request at a time on its own thread, one file per card in noBackupFilesDir sealed with a Keystore key of its own (foxy.card.secrets.v1), written and read back before it is kept.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {kept: boolean}
- **Errors:** "bad request"; "the keychain did not answer"; "the card's secrets could not be read"; "too many secrets kept for that card"; "the keychain did not keep it"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:663`, `Foxy/Bridge/FoxyBridge+Flashcard.swift:27`, `Foxy/Keychain/CardSecrets.swift:184`

#### `cardSecretRead` — P3

- **Shape:** page → native, action: `{ action: "cardSecretRead", id, key }`
- **Payload:** `key`: string
- **Called from:** `Web/foxy-wallet.js:20730`
- **Native:** The secrets kept for that card, {"secrets": [{"c", "refundKey"}]}, the newest last; [] for none. A store that does not answer, or a list that does not read, is refused, and the page then learns the card's keys from the card. Android (P3): bridge/CardSecrets.kt.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {secrets: array}
- **Errors:** "bad request"; "the keychain did not answer"; "the card's secrets could not be read"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:664`, `Foxy/Bridge/FoxyBridge+Flashcard.swift:35`, `Foxy/Keychain/CardSecrets.swift:195`

#### `cardMailLook` — P3

- **Shape:** page → native, action: `{ action: "cardMailLook", id, asks, relays, box }`
- **Payload:** `asks`: array, `relays`: number?, `box`: string?
- **Called from:** `Web/foxy-wallet.js:49446`
- **Native:** A Cashu Card's boxes (Drop Off, b18/delivery; behind the page's CARD_DELIVERY switch, off as Foxy ships): `asks` is 1 to 4 REQs, each {secrets: [1 to 48 keys' 64 lowercase hex secrets], since (within the last 24 days), until? (after since, at most 3 days ahead)}, else "That is not a card's box.". One inbox at one relay picked at random, each REQ padded to 48 keys with keys made for it, read back two pages of 500; each message reaches the page as `_cardMail(body)`. The answer is how many relays answered every REQ to its end (1 by default; `relays` 1 to 3 asks that many in turn), 0 when none would or the look was ended first; where a counted relay's last page was full with more before it, " cut:" follows with each cut REQ's place and the oldest second its last page reached ("1 cut:0@1795000000"). A second look ends the first, and so does Foxy being put away. Android: CardMailBridge over IdInbox (its `until`, `relaysWanted`, `cutOldest`), a port of FoxyBridge+CardMail.swift. Since Build 30 (review of b30 mailbox-fix L-c): `box` "hand" (the hand-off box) or "zero" (box 0): a look in one kind of box is made at a relay the other kind's looks of the last ten minutes were not made at, where another relay is there; anything else names no box. The relays stay native; the page is never told which. Android: CardMailBridge.avoid and noted, IdInbox avoid and hostsTried.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "1" / "0"
- **Errors:** "That is not a card's box."; "The card's box could not be opened."
- **In P1:** `0`. A P1 or P2 host has no relay to look in; and the page asks this only with its Drop Off switch on, off as Foxy ships.
- **Timing:** The page waits 60 s for each relay asked.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:622`, `Foxy/Bridge/FoxyBridge+CardMail.swift:94-121`, `Foxy/Bridge/FoxyBridge+CardMail.swift:68-91`, `Foxy/Bridge/FoxyBridge+CardMail.swift:124-138`, `Foxy/Bridge/FoxyBridge+CardMail.swift:45`

#### `qrBoxAsk` — P3

- **Shape:** page → native, action: `{ action: "qrBoxAsk", id, box, since, untils, limit, most }`
- **Payload:** `box`: string, `since`: number, `untils`: array?, `limit`: number, `most`: number
- **Called from:** `Web/foxy-wallet.js:53321`
- **Native:** A Cashu Card 3.3's daily mailbox for its printed code (card33-qr SPEC.md 4, 6.2): ONE box (`box`, 32 lowercase hex bytes, worked out by the page) on ONE fresh Tor circuit, at every relay of QrBox.relays (relay.minibits.cash, nostr.bitcoiner.social, relay.primal.net, purplerelay.com) at once, each its own socket on that circuit: ["REQ", sub, {kinds:[1059], #p:[box], since, until? (that relay's from `untils`), limit}] read to EOSE/CLOSED, 20 s, `limit` events or its share of `most` bytes. A box ends 3 s after its second relay ended; the relays cut so answer ok:false. Refused: a box not 64 hex, `since` outside the last 32 days (and a day ahead), an until not after since or over a day ahead, limit outside 1-500, most outside 1 B-2 MiB. Answers {relays:[{ok, full, events}]} in the relays' order, events raw (the page opens them). Nothing kept. Android: QrBoxBridge and nostr/QrBox.kt, a port of QrBox: the four relays on one fresh circuit (RouteSocket, Tor alone), each its share, 20 s, cut 3 s after the second relay ended (a relay cut once spared its patience at a look a minute on, a dead one cut at the grace).
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {relays: array}
- **Errors:** "That is not a card's mailbox."; "Unknown action: qrBoxAsk"
- **In P1:** the error "Unknown action: qrBoxAsk". A P1 or P2 host has no Tor socket or card store for it: the page reads no printed-code mailbox, so a 3.3 card's deposits to its printed code are found at its next PIN tap instead.
- **Timing:** The page waits 30 s.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:624`, `Foxy/Bridge/FoxyBridge+QrBox.swift:338`, `Foxy/Bridge/FoxyBridge+QrBox.swift:50`

#### `qrNotePost` — P3

- **Shape:** page → native, action: `{ action: "qrNotePost", id, box, inner }`
- **Payload:** `box`: string, `inner`: string
- **Called from:** `Web/foxy-wallet.js:55006`, `Web/foxy-wallet.js:55006`
- **Native:** A note about money this phone sent to a card's printed code (card33-qr SPEC.md 3.5, 4.1): `inner` is the page's sealed {v:1,E,n,c} (exactly those four, E a compressed point, n 24 hex, c base64url of 22 or more, at most 48 KiB), wrapped here with NIP-44 v2 to `box` from a throwaway key, kind 1059, tags exactly [["p", box], ["work", n as 16 hex]] where n is the first from 0 whose SHA-256(c' ‖ u64 n) has 20 leading zero bits, c' = SHA-256("CashuCard/qr-work" ‖ x(pubkey) ‖ box ‖ u64(created_at) ‖ SHA-256(content)); signed by the throwaway key and posted to the four QrBox relays over Tor, each on its own circuit. Answered as soon as two relays said OK (or all answered): {took, relays:4}. Android: QrBoxBridge and nostr/QrNote.kt, a port of QrNote: the work ground on a thread of its own, each relay through NostrDelivery.publish on its own circuit over Tor; counted in money in flight until answered (FoxyBridge.MONEY_DELIVERIES), as iOS counts it out over Tor.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {took: number, relays: number}
- **Errors:** "That is not a note Foxy will post."; "The note could not be made."; "Unknown action: qrNotePost"
- **In P1:** the error "Unknown action: qrNotePost". A P1 or P2 host has no Tor socket or card store for it: a payment to a card's printed code posts no note, so the page does not offer it.
- **Timing:** The page waits 90 s.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:626`, `Foxy/Bridge/FoxyBridge+QrBox.swift:351`, `Foxy/Bridge/FoxyBridge+QrBox.swift:213`

#### `cardViewKey` — P3

- **Shape:** page → native, action: `{ action: "cardViewKey", id, op, key, V, v }`
- **Payload:** `op`: string, `key`: string, `V`: string?, `v`: string?
- **Called from:** `Web/foxy-wallet.js:53256`, `Web/foxy-wallet.js:53256`
- **Native:** A Cashu Card 3.3's viewing key v (card33-qr SPEC.md 6.1), kept for the card `key` (a compressed point, lowercase hex) beside the V it opens: op "keep" with V and v (64 lowercase hex each, v not zero), "read" ({} when none), "wipe". Kept like the card's c (CardSecrets): in the phone's protected store, never in the page's store, given back only to the page; wiped with the seed (a new or restored seed takes every card's keys with it). Android: bridge/CardViewKeys.kt, a port of CardViewKeys: one sealed file per card in noBackupFilesDir under a Keystore key of its own (FoxyServices.cardViewStore), on the card secrets thread; every file wiped when the seed is made, replaced or deleted (FoxyServices seedChanged), and gone with the app.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {kept: boolean?, wiped: boolean?, V: string?, v: string?}
- **Errors:** "bad request"; "the keychain did not keep it"; "the keychain did not answer"; "the keychain did not wipe it"; "Unknown action: cardViewKey"
- **In P1:** the error "Unknown action: cardViewKey". A P1 or P2 host has no Tor socket or card store for it: no viewing key is kept, so the page reads no printed-code mailbox.
- **Timing:** The page waits 5 s (8 s to keep).
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:627`, `Foxy/Bridge/FoxyBridge+QrBox.swift:372`, `Foxy/Keychain/CardViewKeys.swift:38`

#### `_card` — P3

- **Shape:** native → page, push: `window.FoxyWallet._card({stage, text})`
- **Payload:** `stage`: string, `text`: string
- **Called from:** `Web/foxy-wallet.js:81724`
- **Native:** NFC session progress: stage connected|say|end|lost. Android (ENG-667): pushed by CardBridge through CardGate.progressScript (the text cut to a line and quoted as JSON, `<` `>` `&` and every control escaped) only while the link is the session in hand: connected ("Reading the card") when a card answers, say on cardSay, end when the page closes it, lost when the card leaves mid-command, the wait runs out, the sheet is cancelled or Foxy is put away with a card in hand.
- **iOS:** `Foxy/Flashcard/CardGate.swift:248-254`

#### `_cardTapped` — P3

- **Shape:** native → page, push: `window.FoxyWallet && window.FoxyWallet._cardTapped && window.FoxyWallet._cardTapped() | _cardTapped('new') | _cardTapped('other') | _cardTapped('mine', '<card key>')`
- **Payload:** `kind`: string?, `key`: string?
- **Called from:** `Web/index.html:401`, `build/app/06-wallet-boot-and-restore.js:257`, `build/app/26f-flashcard.js:411`
- **Native:** A Foxy card was held to the phone (its NDEF address https://getfoxy.io/card, CardAddress), or foxy://card in a debug build. Nothing of the address is passed. The page decides by its screen (`cardTapRule`): act on a home-like screen (opens the Flashcard screen and the card sheet), keep for up to 60 s while locked or starting, ignore anywhere a payment is in progress. The evaluated value is the page's answer: the JS value true once the app has registered it on the wallet (after the lock is decided), anything else means not yet. Native asks again every 0.3 s and gives up 60 s after the latest address arrived (an address that arrives while one waits is the same tap and renews the 60 s); never while the splash or app-switcher cover is up, never after a return before `_resumed` has been told, and never while the page's process is gone: after it ends (pageGone) nothing is asked until the reload has finished (pageLoaded); told once per tap. Set by the app (index.html), not declared in foxy-wallet.js. Android (ENG-668), in every build: CardTapActivity, an invisible door (Theme.NoDisplay, no history, no Recents entry, a task of its own), filters Android's tag dispatch (NDEF_DISCOVERED) and links (VIEW, BROWSABLE, autoVerify true: getfoxy.io's assetlinks.json names the Play app signing and upload keys, so a debug build never verifies) for exactly https://getfoxy.io/card, never MainActivity: flashcard/CardTapRoute.kt starts a new page when none is alive, hands the tap to the page when MainActivity is the top of its task (singleTop, onNewIntent, a one-shot extra with nothing of the address), and drops it while anything is over the page (a seed screen, the scanner, the screen-lock confirmation), as iOS ignores a tap while anything is up, so a card never makes a second page; flashcard/CardTapIntake.kt holds each to flashcard/CardAddress.kt (the iOS rules byte for byte) and drops an intent replayed from Recents, an address while the page has a card session open, and one within 3 s of reader mode going off (the card just read, still resting on the phone): a card being read never re-opens the Flashcard screen. flashcard/CardTapDelivery.kt is the iOS state machine (0.3 s, 60 s from the latest address, once), per MainActivity: the cover is the splash (Android has no app-switcher cover, FLAG_SECURE), the return is told by PutAway after `_resumed`, pageGone is onRenderProcessGone and pageLoaded onPageFinished. The page's answer is read with evaluateJavascript, with no timer on it, as on iOS: a page slow to answer is not asked again, so `_cardTapped()` is never queued twice; a question out to a page whose process ended is forgotten (pageGone) and the reloaded page is asked. iOS since Build 26: on a first run (no seed when Foxy launched) a card's address is kept for the end of the set-up and asked of the page as `_arrived('card', '')` instead; only when the page answers "over" does it become a `_cardTapped`. Since iOS d7a00a41, a Cashu Card 2.3 with the rotating tag adds a fragment (RotatingTag.kt, iOS CardTag.swift): `#new` sends `_cardTapped('new')` (the card's set-up); `#<R><M>` (48 lowercase hex) is checked against the c kept for each card the page lists as this phone's (`_cardTagKeys`, at most 32, each sealed file read by name) and sends `_cardTapped('mine', key)` for a match, `_cardTapped('other')` (SET AMOUNT) when every card was tried and none matched, and the plain call when a card may have gone untried. A hint for the first screen only: nothing is kept or claimed because of it. Android: CardTapActivity passes the address on (CardTapRoute.TAG_EXTRA) only when its fragment has the tag's shape.
- **Timing:** Retried every 0.3 s until the page answers true; given up 60 s after the latest address arrived; a tap while one waits renews it (CardTapDelivery.retryAfter, lapse; cardTapped sets since = now() on every tap, Foxy/Flashcard/CardTapDelivery.swift:64-67). The page keeps a tap it cannot act on yet for up to 60 s (CARD_TAP_KEEP_MS). Android: the same numbers (CardTapDelivery.LAPSE_MS, RETRY_AFTER_MS), and no timeout on a question, as on iOS.
- **iOS:** `Foxy/Flashcard/CardAddress.swift:64`, `Foxy/Flashcard/CardTapDelivery.swift:75`, `Foxy/Flashcard/CardTapDelivery.swift:77`, `Foxy/Flashcard/CardTapDelivery.swift:197-200`, `Foxy/Flashcard/CardTapDelivery.swift:223-228`, `Foxy/Flashcard/CardTapDelivery.swift:289-363`, `Foxy/FoxyWebView.swift:395`, `Foxy/FoxyWebView.swift:2514`, `Foxy/FoxyWebView.swift:2799`, `Foxy/FoxyWebView.swift:2914`, `Foxy/Flashcard/CardTag.swift:180-190`

#### `_cardTagKeys` — P3

- **Shape:** native → page, push: `window.FoxyWallet && window.FoxyWallet._cardTagKeys && window.FoxyWallet._cardTagKeys()`
- **Payload:** —
- **Called from:** `Web/index.html:401`, `build/app/26u-my-cards.js:177`
- **Native:** Asked only when a rotating tag's address (`#<R><M>`) waits to be told: the evaluated value is JSON text, the keys of the cards MY CARDS lists as this phone's now, newest seen first. Not text yet: asked again every 0.3 s; text that is not a list of text (or over 64 KiB): the plain address. Put on with `_cardTapped`, so it waits for the same moment. Android: CardTapDelivery.KEYS_CALL, read with keysEvaluated (evaluateJavascript hands back the value as JSON).
- **Timing:** Within the tap's 60 s; asked again every 0.3 s while the page cannot say (CardTapDelivery.retryAfter).
- **iOS:** `Foxy/Flashcard/CardTapDelivery.swift:129`, `Foxy/FoxyWebView.swift:402`, `Foxy/Flashcard/CardTapDelivery.swift:300-304`

#### `_arrived` — LATER

- **Shape:** native → page, push: `window.FoxyWallet && window.FoxyWallet._arrived && window.FoxyWallet._arrived(kind, code)`
- **Payload:** `kind`: string, `code`: string
- **Called from:** `Web/index.html:401`
- **Native:** What opened Foxy on its first run (no seed when it launched), kept for when home is first reached: `kind` 1 to 16 lowercase letters ("card": a card's address), `code` up to 32 letters and digits ("" for a card). The evaluated value is the page's answer: "keep" (the first run is still going on: asked again every 0.5 s), "shown" (the page showed it) or "over" (the first run was over before it came: a card's becomes a `_cardTapped`). Given up after half an hour. Set by the app (index.html), not declared in foxy-wallet.js.
- **iOS:** `Foxy/Flashcard/CardTapDelivery.swift:46-68`, `Foxy/Flashcard/CardTapDelivery.swift:252-286`, `Foxy/FoxyWebView.swift:410`

#### `_cardMail` — P3

- **Shape:** native → page, push: `window.FoxyWallet._cardMail(body)`
- **Payload:** `body`: string
- **Called from:** `Web/foxy-wallet.js:84504`
- **Native:** One message from a card's box while a `cardMailLook` is open: money sent to the card for pickup, or a pickup proof. Nobody to answer; the page reads it only with its Drop Off switch on. Android: CardMailBridge, guarded as iOS pushes it.
- **iOS:** `Foxy/Bridge/FoxyBridge+CardMail.swift:140-142`

#### `cardAuthNonce` — P3

- **Shape:** page → native, action: `{ action: "cardAuthNonce", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:83837`
- **Native:** Sixteen random bytes made on the phone for the card held to sign when it proves its key (AUTH), in this tap, for the card that gave its key in it, in an open session; refused otherwise. Kept for that tap and used once: the phone takes an AUTH as proof only over these bytes, and only a proof in the claim's own tap lets the holder's numbers be kept at the claim (B3-H7). A page that gets no nonce proves the card with its own bytes, to itself alone. Android: CardBridge (SecureRandom), CardOwnerGate.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "<32 lowercase hex>"
- **Errors:** "the tag was lost"; "No random bytes for the card."
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:652`, `Foxy/Bridge/FoxyBridge+Flashcard.swift:186`

#### `cardTapReady` — P3

- **Shape:** page → native, action: `{ action: "cardTapReady", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:80085`
- **Native:** Said once the page has registered FoxyWallet._cardTapped (bootWallet): a card tap that launched Foxy, or came while the page booted, is told now rather than at the native side's next ask, every 300 ms (PERF-CARD-13). It only moves the ask forward: the cover, the return from the background and the page's own lock hold it back exactly as before, and the asks stay as the fallback for a page that never says it. Android: CardBridge ("ok"), PageHost.cardTapReady, PageHooks.cardTapReady, CardTapDelivery.pageReady (one chain of asks at a time, FOXY-LOW-33).
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **In P1:** `ok`. No card is tapped before P3, so there is nothing to tell the phone: the page ignores the answer.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:650`

#### `cardOwnerNeedsProof` — P3

- **Shape:** page → native, action: `{ action: "cardOwnerNeedsProof", id, key }`
- **Payload:** `key`: string
- **Called from:** `Web/foxy-wallet.js:83848`
- **Native:** Read only: whether a read of the card whose key the page gives (66 hex characters, 02 or 03; anything else is "bad request") that asks no proof of its key (a withdrawal's) should ask it after all: false where the card proved its key in this tap and it is this card's key; true where the phone's kept settings cannot be read, keep none for this card, or lack its unit, mint, budget or switch. Changes nothing; every rule of what the owner key signs still holds (iOS review of b32/ios-native R2). Android: CardBridge.needsProof, CardOwner.needsProof.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {needs: boolean}
- **Errors:** "bad request"
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:654`, `Foxy/Bridge/FoxyBridge+Flashcard.swift:206`

### Ecash ID

#### `cashuIdPublic` — P3

- **Shape:** page → native, action: `{ action: "cashuIdPublic", id, index }`
- **Payload:** `index`: integer?
- **Called from:** `Web/foxy-wallet.js:42895`
- **Native:** The Ecash ID's public half, from the seed at its own paths: `id` the ID public key (33 bytes compressed, hex), `nostr` the delivery key's x-only public key (32), `sig` the ID key's BIP-340 signature binding the two (SHA-256 of "foxy-cashu-id-bind-v1", the ID and the delivery key), and `recovery` the recovery key's x-only public key (32, m/129373'/20'/3'/0'/0'). No counter moves; nothing private is answered. A seed action (nativeSeedActions). `index` (whole, below 2^31, 0 when absent) names which of the phone's IDs: ID k at m/129373'/20'/0'/0'/k' and m/129373'/20'/1'/0'/k', index 0 the one ID of every build before. Android (Ecash ID): SeedBridge on the seed executor, keychain/CashuID.kt, every vector of the iOS app's cashu-id-vectors.json held (CashuIDTest).
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {id: string, nostr: string, sig: string, recovery: string}
- **Errors:** "bad request"; "no seed"; "the seed could not be read"; "the secrets could not be derived"; "Unknown action: cashuIdPublic"
- **In P1:** the error "Unknown action: cashuIdPublic". A P1 or P2 host has no Ecash ID: the seed action that answers it is served from P3 on.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:553`, `Foxy/Bridge/NativeSeedBridge.swift:522-524`, `Foxy/Keychain/SeedActions.swift:692-699`, `Foxy/Keychain/CashuID.swift:140-143`

#### `cashuIdSign` — P3

- **Shape:** page → native, action: `{ action: "cashuIdSign", id, pieces, index }`
- **Payload:** `pieces`: array, `index`: integer?
- **Called from:** `Web/foxy-wallet.js:44378`
- **Native:** {pieces: [{secret, e}]}: 1 to 100 pieces, each a NUT-10 P2PK secret of at most 1,024 characters that does not ask for SIG_ALL, with the E it carried (`p2pk_e`, 66 hex, a point). Answers each piece's one-time key's signature, for secrets whose lock key is this ID blinded by that piece's E (NUT-28) and nothing else. The key itself is never answered: with an e of its own choosing a page could take the ID key out of it. `index`: the ID the pieces were paid to (0 when absent). Android (Ecash ID): SeedBridge.cashuIdSignCheck, then CashuID.sign on the seed executor; one piece not locked to the ID's blinding by its own E refuses the whole request.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {sigs: string[]}
- **Errors:** "bad request"; "no seed"; "the seed could not be read"; "the secrets could not be derived"; "That ecash is not locked to this Ecash ID."; "That is not a payment to this Ecash ID."; "Unknown action: cashuIdSign"
- **In P1:** the error "Unknown action: cashuIdSign". A P1 or P2 host has no Ecash ID: the seed action that answers it is served from P3 on.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:554`, `Foxy/Bridge/NativeSeedBridge.swift:189-202`, `Foxy/Bridge/NativeSeedBridge.swift:529-534`, `Foxy/Keychain/SeedActions.swift:698-707`

#### `cashuIdSignUnblinded` — P3

- **Shape:** page → native, action: `{ action: "cashuIdSignUnblinded", id, secrets, index }`
- **Payload:** `secrets`: string[], `index`: integer?
- **Called from:** `Web/foxy-wallet.js:45391`
- **Native:** {secrets}: 1 to 100 NUT-10 P2PK secrets locked to the ID as it is (not blinded), none asking for SIG_ALL. The ID key's own signatures, for the one delivery paid to it unblinded that the receiver said TAKE IT ANYWAY to; logged every time it signs. No key is answered. `index` as cashuIdSign's. Android (Ecash ID): CashuID.signUnblinded on the seed executor, logged each time it signs.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {sigs: string[]}
- **Errors:** "bad request"; "no seed"; "the seed could not be read"; "the secrets could not be derived"; "That ecash is not locked to this Ecash ID."; "Unknown action: cashuIdSignUnblinded"
- **In P1:** the error "Unknown action: cashuIdSignUnblinded". A P1 or P2 host has no Ecash ID: the seed action that answers it is served from P3 on.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:558`, `Foxy/Bridge/NativeSeedBridge.swift:213-224`, `Foxy/Keychain/SeedActions.swift:713-724`

#### `cashuIdTag` — P3

- **Shape:** page → native, action: `{ action: "cashuIdTag", id, peer, e, index }`
- **Payload:** `peer`: string, `e`: string, `index`: integer?
- **Called from:** `Web/foxy-wallet.js:43942`, `Web/foxy-wallet.js:44154`
- **Native:** {peer, e}: two points (66 hex), the other wallet's ID and the E the tag is bound to. Answers SHA-256("foxy-cashu-id-from-v1" ‖ x(d·peer) ‖ E): the payer's name on a delivery, proved, the same on both sides. `index`: which of this phone's IDs makes the tag (0 when absent). Android (Ecash ID): CashuID.tag on the seed executor.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {tag: string}
- **Errors:** "bad request"; "no seed"; "the seed could not be read"; "the secrets could not be derived"; "Unknown action: cashuIdTag"
- **In P1:** the error "Unknown action: cashuIdTag". A P1 or P2 host has no Ecash ID: the seed action that answers it is served from P3 on.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:555`, `Foxy/Bridge/NativeSeedBridge.swift:227-230`, `Foxy/Keychain/SeedActions.swift:738-745`

#### `cashuIdEphemeral` — P3

- **Shape:** page → native, action: `{ action: "cashuIdEphemeral", id, to, index, locktime }`
- **Payload:** `to`: string, `index`: integer, `locktime`: integer
- **Called from:** `Web/foxy-wallet.js:46349`, `Web/foxy-wallet.js:46349`
- **Native:** {to, index, locktime}: the receiver's ID as a point (`to`, not `id`, which names the request), the payment's index below 2^32 and its locktime in whole seconds. Answers `base`, HMAC-SHA256 keyed by the paying key over the receiver's ID, the index and the locktime: what one payment's throwaway keys come from (the page makes piece j's key from it). The paying key itself is never answered. Android (Ecash ID): CashuID.payBase on the seed executor.
- **Reply:** FoxyWallet._scanResult(id, text, error) — json {base: string}
- **Errors:** "bad request"; "no seed"; "the seed could not be read"; "the secrets could not be derived"; "Unknown action: cashuIdEphemeral"
- **In P1:** the error "Unknown action: cashuIdEphemeral". A P1 or P2 host has no Ecash ID: the seed action that answers it is served from P3 on.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:556`, `Foxy/Bridge/NativeSeedBridge.swift:236-241`, `Foxy/Keychain/SeedActions.swift:750-757`

#### `cashuIdInboxOpen` — P3

- **Shape:** page → native, action: `{ action: "cashuIdInboxOpen", id, ids, days, any, today, skip, next }`
- **Payload:** `ids`: array?, `days`: array?, `any`: string[], `today`: number?, `skip`: string[]?, `next`: array?
- **Called from:** `Web/foxy-wallet.js:45745`
- **Native:** Listen for payments to this Ecash ID (NIP-17 over NIP-59 on the delivery key the seed derives). A payer wraps each payment not to the delivery key Q but to one of the sixteen keys Q moves to on the UTC day it posts, and a second copy to one of the next day's. `days`: whole UTC day numbers from 32 days ago to today, each once (today alone when none are); the relays are always asked in the same number of REQs of 48 keys covering the window three days each, the days not asked filled with keys made for the REQ, so neither a REQ's size nor their count says how long the phone was away; one relay picked at random, page by page back to the window's start. Q itself is never asked for. `any`: the ANY WALLET requests' ids (8 hex each, at most 960), whose keys are asked a random 3 to 30 s later in REQs of their own at every relay; once every relay has ended or failed them, `_cashuIdAnyHeard(ids)`. Each delivery reaches the page as `_cashuIdArrived(body)`. Answers "1" once the relay has answered every REQ of the day keys to its end, "0" when none would or the listen was ended first. A second open closes the first; Foxy put away closes it. The private half is read on the seed queue and never reaches the page. Several IDs: `ids` [[index, oldest day], …] names every ID the listen asks (the IDs that can wait first) and they are listened on together, in REQs packed three (index, day) pairs each, a power of two of them a three-day group, at most 16 open at once on the one socket; each delivery reaches the page as `_cashuIdArrived(body, index)`, and each ID whose REQs have all ended is handed back as `_cashuIdHeard(day, "0,3,7")` (pushed guarded: the pinned page has no such member, and ignores the index). With no `ids`, `days` names ID 0's days, as above. Android (Ecash ID): CashuIdBridge (a port of FoxyBridge+CashuID.swift) and nostr/IdInbox.kt, every socket a WebSocket over Tor on its own circuit (RouteSocket); the keys are read on the seed executor; closed when Foxy is put away and when the page goes. Since Build 30: `skip` is the ids of wraps whose payment the page handled already (64 hex each, at most 1,024, anything else dropped): neither opened nor handed on again. The day inbox never listens on relay.damus.io (it stays in every nprofile and in what a payment is sent to), today's REQs go first and its last eight stay open to hear a payment made while Foxy is in front, and each payment is pushed with its wrap's id (`_cashuIdArrived(body, index, wrap)`). Android: CashuIdBridge.skipIds, IdInbox skipWraps, onPaymentWrap and listenOn (NostrInbox.LISTEN_RELAYS). Today's REQs sent first and kept open is not built on Android yet (LATER, speed only: Android still sends today's REQs last, where they stay open). `next` (Build 34): [[index, oldest day], …] for the day after `today` (the page's cidIdsNext): while SOMETHING NEW is on, iOS makes that day's REQs with the seed in hand and keeps them for the background look with no seed (CashuIDPeek.swift); off, it is not read. Android (P4): CashuIdBridge.nextPlan and lookReqs (IdInbox.stableReqs), the same while SOMETHING NEW is on; every wrap read to an ID's key is told to the look (IdInbox.onWrapRead, only a wrap that is the event its id names, audit M11), a look kept for another plan of the day is dropped (planSeen, H10), and the wraps the look kept are opened first at the open, before any relay (IdInbox.takeKept).
- **Reply:** FoxyWallet._scanResult(id, text, error) — "1" / "0"
- **Errors:** "bad request"; "no seed"; "the seed could not be read"; "the secrets could not be derived"; "The Ecash ID's inbox could not be made."; "Unknown action: cashuIdInboxOpen"
- **In P1:** the error "Unknown action: cashuIdInboxOpen". A P1 or P2 host has no Ecash ID, so nothing to listen on.
- **Timing:** The page waits 120 s.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:617`, `Foxy/Bridge/FoxyBridge+CashuID.swift:269-307`, `Foxy/Bridge/FoxyBridge+CashuID.swift:345-445`, `Foxy/Bridge/FoxyBridge+CashuID.swift:162-174`, `Foxy/Bridge/FoxyBridge+CashuID.swift:187`, `Foxy/Keychain/CashuID.swift:405`, `Foxy/Bridge/FoxyBridge+CashuID.swift:283`, `Foxy/Bridge/FoxyBridge+CashuID.swift:119`

#### `cashuIdCopiesOpen` — P3

- **Shape:** page → native, action: `{ action: "cashuIdCopiesOpen", id, since }`
- **Payload:** `since`: number
- **Called from:** `Web/foxy-wallet.js:45818`
- **Native:** The same on the recovery key (m/129373'/20'/3'/0'/0'): the copies this phone sends itself of its own payments to contacts, read back only after its words were restored, each reaching the page as `_cashuIdCopy(body)`. `since` in unix seconds, inside the last 32 days, else 32 days back. "1" when a relay is listening, "0" when none would. Closed by cashuIdInboxClose and by Foxy being put away. Android (Ecash ID): CashuIdBridge, an IdInbox of the one key at every relay, paged back to `since`.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "1" / "0"
- **Errors:** "bad request"; "no seed"; "the seed could not be read"; "the secrets could not be derived"; "The Ecash ID's inbox could not be made."; "Unknown action: cashuIdCopiesOpen"
- **In P1:** the error "Unknown action: cashuIdCopiesOpen". A P1 or P2 host has no Ecash ID, so no copies to read.
- **Timing:** The page waits 70 s.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:620`, `Foxy/Bridge/FoxyBridge+CashuID.swift:492-502`, `Foxy/Bridge/FoxyBridge+CashuID.swift:65-71`

#### `cashuIdInboxClose` — P3

- **Shape:** page → native, action: `{ action: "cashuIdInboxClose", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:45699`
- **Native:** Stop listening on both of the ID's keys (the delivery key and the recovery key), the ANY WALLET listen with them; an open still waiting is answered "0". The keys are the seed's; nothing is thrown away. Android (Ecash ID): CashuIdBridge.close, which Foxy being put away and the page going call too.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **In P1:** `ok`. Nothing listens on a P1 or P2 host, so there is nothing to close.
- **Timing:** The page waits 5 s.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:618`, `Foxy/Bridge/FoxyBridge+CashuID.swift:574-577`, `Foxy/Bridge/FoxyBridge+CashuID.swift:587-607`

#### `_cashuIdArrived` — P3

- **Shape:** native → page, push: `window.FoxyWallet._cashuIdArrived(body[, index[, wrap]])`
- **Payload:** `body`: string, `index`: integer?, `wrap`: string?
- **Called from:** `Web/foxy-wallet.js:84146`
- **Native:** One delivery to this Ecash ID (cashuIdInboxOpen). Nobody to answer; the page decides whether it takes it: "taken", "kept", "waiting", "away", "there", "back", "seen", "held" or "refused", never a rejection. Pushed with the index of the ID whose key the wrap opened with; a page that takes one argument ignores it. Android (Ecash ID): CashuIdBridge, guarded as iOS pushes it. Since Build 30 with the wrap's id third, which the page keeps in memory once it has handled the payment and names in the next open's `skip`.
- **iOS:** `Foxy/Bridge/FoxyBridge+CashuID.swift:611-615`

#### `_cashuIdCopy` — P3

- **Shape:** native → page, push: `window.FoxyWallet._cashuIdCopy(body)`
- **Payload:** `body`: string
- **Called from:** `Web/foxy-wallet.js:84147`
- **Native:** One of this phone's own copies of a payment it made, read back on the recovery key after a restore (cashuIdCopiesOpen). The page believes it only where this seed made it: "rebuilt", "seen", "collected" or "refused". Android (Ecash ID): CashuIdBridge, guarded as iOS pushes it.
- **iOS:** `Foxy/Bridge/FoxyBridge+CashuID.swift:620-624`

#### `_cashuIdHeard` — P3

- **Shape:** native → page, push: `window.FoxyWallet._cashuIdHeard(day, ids)`
- **Payload:** `day`: integer, `ids`: string
- **Called from:** `Web/foxy-wallet.js:84323`
- **Native:** Several Ecash IDs (cashuIdInboxOpen with `ids`): each ID whose REQs have all ended at the relay listening, handed back as heard on that UTC day, the indexes comma-separated ("0,3,7"), so a listen cut short keeps what it finished. A REQ that went as filler alone (its keys could not be made) is no end for the IDs it was to carry. A move to another relay keeps the count. Pushed guarded (`window.FoxyWallet._cashuIdHeard && ...`). Android: CashuIdBridge, built (P3); the page defines it since the build-2 pin (c5754036).
- **iOS:** `Foxy/Bridge/FoxyBridge+CashuID.swift:396`

#### `_cashuIdAnyHeard` — P3

- **Shape:** native → page, push: `window.FoxyWallet._cashuIdAnyHeard(ids)`
- **Payload:** `ids`: string
- **Called from:** `Web/foxy-wallet.js:84331`
- **Native:** The ANY WALLET requests (8-hex ids, comma-separated) whose REQs every relay has answered to their end, or failed: the page marks them asked today, so the next asking is by their schedule. Only now: a listen put away before this asks them again. Android (Ecash ID): CashuIdBridge, once the ANY WALLET inbox has ended or failed at every relay it opened.
- **iOS:** `Foxy/Bridge/FoxyBridge+CashuID.swift:403-416`

#### `_cashuIdCopiesHeard` — P3

- **Shape:** native → page, push: `window.FoxyWallet._cashuIdCopiesHeard(cut)`
- **Payload:** `cut`: number
- **Called from:** `Web/foxy-wallet.js:84329`
- **Native:** The read of this seed's copies (cashuIdCopiesOpen, after a restore) has ended or failed at every relay: how many of its REQs were cut short (0 when none; a read that ended short counts as cut). The page asks again when it is more than 0, a minute or two on at random and longer each time, at most five times a listen (neon audit REL-CONN-56). Android (Ecash ID): CashuIdBridge, once every relay of the copies inbox has ended or failed.
- **iOS:** `Foxy/Bridge/FoxyBridge+CashuID.swift:550`

### The till (point of sale)

#### `tillKeyMake` — LATER

- **Shape:** page → native, action: `{ action: "tillKeyMake", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:39853`
- **Native:** The message's own `id` is the cashier code's id, 16 lowercase hex (the page's `tillAsk` posts {action, id: passId}, and the answer comes back to that id), checked before it goes near the Keychain so it can name no other item. A Nostr key made for that code alone and kept in the Keychain (this device only) as "till.nostr.<id>" for the code's three days and the week after it, answered as an nprofile naming its key and the inbox relays. A key already kept for the id is answered again, never replaced (a page that asks twice may already have shown the first); a Keychain that does not answer is not taken for "no key".
- **Reply:** FoxyWallet._scanResult(id, text, error) — text (the nprofile the cashier's phone delivers to)
  The text is the nprofile the cashier's phone delivers to.
- **Errors:** "That is not a cashier code."; "The Keychain did not answer. Try again."; "A key for the cashier code could not be made."; "The cashier code's key could not be kept."
- **In P1:** the error "A key for the cashier code could not be made.". No till on Android yet: a keeper's CASHIER CODE cannot be made here, and the page says so.
- **Timing:** The page waits 20 s.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:612`, `Foxy/Bridge/FoxyBridge+Till.swift:183-215`, `Foxy/Bridge/FoxyBridge+Till.swift:159-165`

#### `tillKeyDrop` — LATER

- **Shape:** page → native, action: `{ action: "tillKeyDrop", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:39467`
- **Native:** The message's `id` is the cashier code's id. The code is over: its inbox closes and its key is deleted, so whatever the relays still hold for it is unreadable from here on.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **Errors:** "That is not a cashier code."; "The cashier code's key could not be thrown away."
- **In P1:** `ok`. No till on Android yet: no code's key is ever kept here, so there is none to throw away.
- **Timing:** The page waits 10 s.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:613`, `Foxy/Bridge/FoxyBridge+Till.swift:219-230`

#### `tillInboxOpen` — LATER

- **Shape:** page → native, action: `{ action: "tillInboxOpen", id, ids, since }`
- **Payload:** `ids`: string[], `since`: number
- **Called from:** `Web/foxy-wallet.js:42401`
- **Native:** Listen on the keys of up to eight cashier codes (`ids`, each 16 lowercase hex, once; an id with no key kept is skipped), each payment a cashier's phone gift-wrapped to one reaching the page as `_tillArrived(id, body)`. The set before is closed first, so a page that calls this on every connect and wake never has two sockets per relay on one key. `since` in unix seconds, inside the last 12 days (a code's three days, its week after, NIP-59's two of backdating), else 5 days back. Answers once each has opened or failed. Foxy put away closes them; the page opens them again on its wake.
- **Reply:** FoxyWallet._scanResult(id, text, error) — text (how many inboxes are listening, as a decimal string)
  The text is how many inboxes are listening, as a decimal string.
- **Errors:** "No cashier codes were named."
- **In P1:** `0`. No till on Android yet: no code has a key kept here, and iOS answers 0 for codes with none.
- **Timing:** The page waits 20 s.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:614`, `Foxy/Bridge/FoxyBridge+Till.swift:246-307`, `Foxy/Bridge/FoxyBridge+Till.swift:137-154`

#### `tillInboxClose` — LATER

- **Shape:** page → native, action: `{ action: "tillInboxClose", id }`
- **Payload:** —
- **Called from:** `Web/foxy-wallet.js:84018`
- **Native:** Stop listening on every code; an open still waiting is told how many are open, none. The keys stay: the codes are still live.
- **Reply:** FoxyWallet._scanResult(id, text, error) — "ok"
- **In P1:** `ok`. Nothing is listening on Android, so there is nothing to close.
- **Timing:** The page waits 5 s.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:615`, `Foxy/Bridge/FoxyBridge+Till.swift:310-318`

#### `_tillArrived` — LATER

- **Shape:** native → page, push: `window.FoxyWallet._tillArrived(pass, body)`
- **Payload:** `pass`: string, `body`: string
- **Called from:** `Web/foxy-wallet.js:83966`
- **Native:** One payment from a cashier's phone, read from a code's inbox (tillInboxOpen): `pass` the code's id and `body` the payment as sent (NUT-18's {id, mint, unit, proofs, memo}). Nobody waits on the answer, as with any payment over Nostr; the page resolves "taken", "kept", "seen" or "refused" and takes each proof once (a till's window holds payments already taken every time it opens).
- **iOS:** `Foxy/Bridge/FoxyBridge+Till.swift:322-326`

### The native store (phase STORE)

#### `storePut` — STORE

- **Shape:** page → native, action: `{ action: "storePut", id, gen, seq, ops }`
- **Payload:** `gen`: integer, `seq`: integer, `ops`: array
- **Called from:** `Web/foxy-store.js:196`
- **Native:** One batch of the page's writes for the native store: ops is [[key, value or null], ...] in the order the page made them, gen the page load's number and seq the batch's, from 1. Taken only as the next batch of the current page (an older page's is ignored, one out of order breaks the store for that page), checked for shape on the main thread, then committed on the store's own thread as one transaction (webstore/StoreLink, StoreWriter). Free and never held behind a gated action. Served only while the store is awake for a page that asks for .store.js; the pinned page never posts it, and with no store it is dropped unanswered.
- **Timing:** At the end of each run of the page's script, or at once before a gated action is posted, so the cut falls exactly at the send.
- **iOS:** `Foxy/Bridge/FoxyBridge.swift:670`, `Foxy/Bridge/FoxyBridge+Store.swift:20`

#### `_durable` — STORE

- **Shape:** native → page, push: `window.FoxyStore._durable(gen, seq)`
- **Payload:** `gen`: integer, `seq`: integer
- **Called from:** `Web/foxy-store.js:374`
- **Native:** Every batch of page gen up to seq is on disk (cumulative). The page releases what waited for it (settled()). Native runs the gated actions held for those batches.
- **iOS:** `Foxy/WebStore/StoreGate.swift:396`

#### `_stalled` — STORE

- **Shape:** native → page, push: `window.FoxyStore._stalled(gen, on)`
- **Payload:** `gen`: integer, `on`: boolean
- **Called from:** `Web/foxy-store.js:375`
- **Native:** Modes 2 and 3: a commit cannot land (no room, an error that may pass, 10 s with no commit), or one has landed again. While stalled every gated action is refused before sending. The same word is left on window.__foxyStoreStall.
- **iOS:** `Foxy/WebStore/StoreGate.swift:412`

#### `_down` — STORE

- **Shape:** native → page, push: `window.FoxyStore._down(gen, why)`
- **Payload:** `gen`: integer, `why`: string
- **Called from:** `Web/foxy-store.js:376`
- **Native:** Modes 2 and 3: the store takes no more batches of this page (a batch out of order or past a ceiling, a damaged file); every gated action is refused and the page is loaded again from the file. Mode 1: the copy to the file stopped for this session, and the wallet runs on as before.
- **iOS:** `Foxy/WebStore/StoreGate.swift:441`

#### `_report` — STORE

- **Shape:** native → page, push: `window.FoxyStore._report(gen, line)`
- **Payload:** `gen`: integer, `line`: string
- **Called from:** `Web/foxy-store.js:373`
- **Native:** A row of the launch's report (JSON text with no value and no whole key name). The page still takes it, but from Build 27 (the file alone) iOS pushes none, and neither does Android: no launch step lands after the page has loaded.
- **iOS:** `Web/foxy-store.js:373`

#### `__foxyStoreMode` — STORE

- **Shape:** native → page, global: `window.__foxyStoreMode={"mode":m,"gen":g};`
- **Payload:** `mode`: integer, `gen`: integer
- **Called from:** `Web/foxy-store.js:79`
- **Native:** A document-start script added before each load of the page while the store is awake: the mode (1, 2 or 3) and the load's gen. Absent, the page object is plain localStorage.
- **iOS:** `Foxy/WebStore/StoreStages.swift:300`

#### `__foxyStore` — STORE

- **Shape:** native → page, global: `window.__foxyStore={mode, gen, cap, offered, stalled, report, data}`
- **Payload:** `mode`: integer, `gen`: integer, `cap`: integer, `offered`: boolean, `stalled`: boolean, `report`: string[], `data`: array?
- **Called from:** `Web/foxy-store.js:80`
- **Native:** The body of .store.js, served once per load from memory (pure ASCII, every other code unit escaped). data, the rows of the file, only in modes 2 and 3; a second request in one load, or one with no store, is refused.
- **iOS:** `Foxy/WebStore/StoreStages.swift:275`

#### `__foxyStoreStall` — STORE

- **Shape:** native → page, global: `window.__foxyStoreStall = [gen, on]`
- **Payload:** `gen`: integer, `on`: boolean
- **Called from:** `Web/foxy-store.js:167`
- **Native:** The stall word of _stalled, left on the window for a page whose store object has not run yet.
- **iOS:** `Foxy/WebStore/StoreGate.swift:412`
<!-- contract-detail:end -->

## 4. What the contract leaves to the architect

Found while writing this, and not decided here:

1. **`isDebug` has no caller.** iOS serves it; the page reads
   `window.FOXY_DEBUG` instead. Android can serve it for parity or drop it;
   the contract keeps it (P1, trivial).
2. **`{username}` is posted and ignored.** It is harmless today. If Android
   ever answers unknown shapes with an error, the page would not notice, but a
   strict listener that throws would. Keep it ignored.
3. **`log` carries every console line in every build.** The page's
   `mirrorConsole()` posts `log`, `warn` and `error` in Release too. iOS keeps
   them only in its redacting FieldLog. Android must redact the same way
   (`SECURITY-INVARIANTS.md` S10) and must not send them to logcat in release.
4. **`pasteStart` exists because of an iOS-only control.** Android has no
   `UIPasteControl` and no paste prompt to avoid: reading the clipboard on a
   tap is allowed in the foreground. The decision for P3 is whether `pasteStart`
   answers `"ok"` and does nothing (the page's own PASTE button then calls
   `clipboard`), or lays a native button over the rect as iOS does. The
   rectangle checks must be kept either way. **Decided (ENG-649):** a native
   button over the rect, which reads the clipboard only in its tap and pushes
   `_pasted`. **Gone (iOS 36b8a82b, build 4):** iOS took its control away and
   every PASTE reads through `clipboard`; Android's button, `pasteStart`,
   `pasteStop`, `_pasted` and `_pasteAgain` went with it (`bridge/ClipboardAsk.kt`
   guards the read, `web/PagePasteGuard.kt` closes the WebView's own ways in).
5. **`captured` and `_captured` / `_screenshot`.** Android cannot report
   mirroring the way `sceneCaptureState` does; `FLAG_SECURE` blocks capture
   instead, and Android 14's `Activity.ScreenCaptureCallback` reports
   screenshots. Proposed: `FLAG_SECURE` always, `captured` answers `"no"`,
   `_screenshot` pushed from the callback on API 34+. **Built (ENG-649).**
6. **`biometric` reasons are iOS wording.** The fixed list ("Unlock Foxy",
   "Leave POS mode") maps to `BiometricPrompt` titles; keep the list fixed.
7. **`openCompany` leaves Tor by design.** It opens a browser outside the app.
   Android must use an `ACTION_VIEW` intent with the fixed URL table and nothing
   from the page.
8. **Debug-only deep links** (`foxy://receive?...`): iOS registers the scheme in
   Debug builds only. Android should register the intent filter only in the
   debug source set. **Built (ENG-649):** `app/src/debug/AndroidManifest.xml`;
   the release manifest has no scheme (`ManifestTest`). `foxy://card` (since
   getfoxy/iOS `9832f7d`) names no screen: it is a card tap said by hand, which
   iOS passes on as `_cardTapped`. Android reads it (`web/DeepLink.kt`,
   `DeepLink.Link.CardTap`) and hands it to `CardTapDelivery` like a card's own
   address (ENG-668). The release manifest's only https filters are the card's
   address (NDEF and an App Link verified by getfoxy.io's assetlinks.json,
   `ManifestTest`); nothing of it reaches
   the page.
9. **`seedProtection` "device" vs "none".** iOS has two keychain items;
   Android's equivalent is two Keystore keys, one requiring user authentication
   (`setUserAuthenticationRequired`, StrongBox where available). The wording of
   the protection answer is unchanged.
10. **The P1 network stub.** P1 ships before Tor. The contract's answer for
    `mintRequest`, `price` and `candles` with no route is the refusal
    "Foxy is not connected to Tor.", and `unprotected` can only be turned on
    through a native dialog. P1 must answer exactly that and contact nothing
    (`ROUTE.md`).

Found at the Build 26 re-pin, and not decided here:

11. **The page's address.** iOS now serves the page at `foxy-app://wallet/index.html`
    from a scheme handler, answers the bridge only from that origin (scheme and
    host: `FoxyBridge.swift:583-585`), and checks the page's store before the
    page runs (`Foxy/WebStore/WebStore.swift`), because iOS's web view could lose
    track of a store whose folder name changed. Android already serves the page at
    one fixed origin (`https://appassets.androidplatform.net`), and its
    WebView's storage is keyed by that origin, so nothing moves with the app's
    files. Android has no store check of iOS's kind; it has iOS's native store
    instead, which wakes only for a page that asks for it (ANDROID-MAPPING.md,
    "Storage").
12. **The keeper's yes on a card.** Built in stage 3 of the catch-up
    (`cardOwnerApprove`, `CardOwnerGate`). Its `p1` stub still declines for a
    P1 or P2 host, so no flow that asks a yes goes on unasked there. Not yet run
    on a phone with a card: DEVICE-TESTS.md "Build 26: the keeper's yes, the
    batch, a saved file".
13. **`tillKeyMake` and `tillKeyDrop` use the request's own id.** The page's
    `tillAsk` posts `{action, id}` with the cashier code's id as the message id,
    and native reads the code from it; the answer comes back on that id. Two
    asks for one code at once share an id. Android must read the code from
    `id`, not from a field of its own.
14. **`__foxyKeyboard`.** iOS tells the page how much of it the keyboard covers
    because iOS's web view is not resized for it. Android's WebView is resized when
    the activity is `adjustResize`, and the page also listens to
    `visualViewport`; whether Android pushes it at all is open.

## 5. The table

One row per entry of `conformance/contract.json` (array of `{ name, direction,
kind, domain, phase, payloadSchema, reply, iosRef, pageRef, behaviour, timing? }`).

<!-- contract-table:begin -->
| name | direction | kind | phase | payload | reply | iOS |
|---|---|---|---|---|---|---|
| `covered` | page → native | action | P1 | — | "ok" | Foxy/Bridge/FoxyBridge.swift:528 |
| `log` | page → native | action | P1 | `text`: string | "ok" | Foxy/Bridge/FoxyBridge.swift:520 |
| `fieldLog` | page → native | action | P1 | `bad`: boolean | JSON array of {at: integer, text: string, bad: boolean} | Foxy/Bridge/FoxyBridge.swift:521 |
| `fieldLogClear` | page → native | action | P1 | — | "ok" | Foxy/Bridge/FoxyBridge.swift:522 |
| `betaStep` | page → native | action | P3 | `step`: string, `ms`: integer, `outcome`: string, `code`: string?, `counts`: object?, `mint`: string?, `card`: string?, `screen`: string?, `path`: string?, `answer`: string? | "queued" | Foxy/Bridge/FoxyBridge.swift:524 |
| `betaReports` | page → native | action | P3 | `op`: string | json {beta: boolean, on: boolean, seen: boolean, count: integer, addressed: boolean, envelope: string, waiting: array} | Foxy/Bridge/FoxyBridge.swift:525 |
| `problemReport` | page → native | action | P3 | `op`: string, `body`: string?, `key`: string?, `case`: string?, `watch`: string? | text (info: {"build","ios","phone"}; facts: the phone's facts as JSON; send and answer: the collector's HTTP status; reply: the team's answer, read and checked (HelpTeam.readAnswer); replyEnd: "ok") | Foxy/Bridge/FoxyBridge.swift:527 |
| `isDebug` | page → native | action | P1 | — | "yes" / "no" | Foxy/Bridge/FoxyBridge.swift:581 |
| `awake` | page → native | action | P1 | `on`: boolean | "ok" | Foxy/Bridge/FoxyBridge.swift:668 |
| `captured` | page → native | action | P3 | — | "yes" / "no" | Foxy/Bridge/FoxyBridge.swift:569 |
| `privacy` | page → native | action | P2 | — | json {tor: string, progress: integer, everUp: boolean, unprotected: boolean, transport: string, orbot: string, firstSetup: boolean, vpn: boolean, orbotKey: boolean, captive: boolean, network: string} | Foxy/Bridge/FoxyBridge.swift:568 |
| `torRetry` | page → native | action | P2 | — | json {tor: string, progress: integer, everUp: boolean, unprotected: boolean, transport: string, orbot: string, firstSetup: boolean, vpn: boolean, orbotKey: boolean, captive: boolean, network: string} | Foxy/Bridge/FoxyBridge.swift:570 |
| `unprotected` | page → native | action | P2 | `on`: boolean | json {tor: string, progress: integer, everUp: boolean, unprotected: boolean, transport: string, orbot: string, firstSetup: boolean, vpn: boolean, orbotKey: boolean, captive: boolean, network: string} | Foxy/Bridge/FoxyBridge.swift:573 |
| `orbotRefresh` | page → native | action | LATER | — | "none" / "needs-access" / "bypass" | Foxy/Bridge/FoxyBridge.swift:567 |
| `orbotAccess` | page → native | action | LATER | — | "opened" / "no" | Foxy/Bridge/FoxyBridge.swift:566 |
| `torRebuild` | page → native | action | P3 | `silent`: integer | "rebuilding" / "counted" / "not after a return" / "already asked on this return" / "asked a moment ago" / "no control link" / "restarting" / "counted after new circuits" / "no new circuits asked for on this return" / "a host answered since the return" / "already restarted on this return" / "Tor's connections started again a moment ago" / "money in flight" | Foxy/Bridge/FoxyBridge.swift:572 |
| `mintStop` | page → native | action | P3 | `circuit`: string | text | Foxy/Bridge/FoxyBridge.swift:576 |
| `mintRequest` | page → native | action | P2 | `url`: string, `method`: string, `headers`: object\|null, `circuit`: string, `body`: string, `requestId`: string?, `warm`: boolean\|string?, `clock`: boolean?, `notMint`: boolean? | "<HTTP status>\n<body>" | Foxy/Bridge/FoxyBridge.swift:574 |
| `mintQuoteSubscribe` | page → native | action | P3 | `url`: string, `quote`: string, `circuit`: string, `kind`: string? | "ok" | Foxy/Bridge/FoxyBridge.swift:578 |
| `mintQuoteUnsubscribe` | page → native | action | P3 | `url`: string?, `quote`: string, `kind`: string? | "ok" | Foxy/Bridge/FoxyBridge.swift:579 |
| `_quotePushed` | native → page | push | P3 | `quote`: string, `state`: string, `mint`: string | none | Foxy/Bridge/FoxyBridge+MintPush.swift:30 |
| `_meltPushed` | native → page | push | P3 | `quote`: string, `state`: string, `mint`: string | none | Foxy/Bridge/FoxyBridge+MintPush.swift:30 |
| `_newCircuits` | native → page | push | P3 | — | none | Foxy/Bridge/FoxyBridge.swift:184-186 |
| `_newLookEnd` | native → page | push | P3 | — | none | Foxy/Notify/SomethingNewWake.swift:245-250 |
| `newBackground` | native → page | push | P3 | `ms`: integer | none | Foxy/Notify/SomethingNewWake.swift:285 |
| `price` | page → native | action | P2 | `agree`: boolean?, `source`: string? | text (USD per BTC as a decimal string; with `source` "flash", "<dollars a bitcoin> <Flash's time in seconds>"; "" with an error when none answered) | Foxy/Bridge/FoxyBridge.swift:529 |
| `candles` | page → native | action | P2 | `g`: integer, `span`: integer | JSON array of array of [unixSeconds, close] number pairs, oldest first | Foxy/Bridge/FoxyBridge.swift:530 |
| `hostsKnown` | page → native | action | P2 | `hosts`: string[] | "ok" | Foxy/Bridge/FoxyBridge.swift:580 |
| `httpsPost` | page → native | action | P3 | `url`: string, `body`: string, `timeout`: number | text ("<HTTP status>\n<body>" from their server, or "redirected <status>\n<body>" when it answered with a redirect, which is never followed and never counts as taken) | Foxy/Bridge/FoxyBridge.swift:609 |
| `seedStatus` | page → native | action | P1 | `quiet`: boolean? | json {exists: boolean, passcode: boolean?} | Foxy/Bridge/FoxyBridge.swift:537 |
| `seedCreate` | page → native | action | P1 | — | json {created: boolean} | Foxy/Bridge/FoxyBridge.swift:538 |
| `seedMigrate` | page → native | action | P1 | `words`: string\|string[] | json {migrated: boolean, same: boolean?, different: boolean?} | Foxy/Bridge/FoxyBridge.swift:539 |
| `countersImport` | page → native | action | P1 | `counters`: object | json {counters: object} | Foxy/Bridge/FoxyBridge.swift:540 |
| `counterReserve` | page → native | action | P1 | `keysetId`: string, `count`: integer | json {keysetId: string, start: integer, secrets: string[], blindingFactors: string[]} | Foxy/Bridge/FoxyBridge.swift:541 |
| `counterReserveAt` | page → native | action | P1 | `keysetId`: string, `start`: integer, `count`: integer | json {keysetId: string, start: integer, secrets: string[], blindingFactors: string[]} | Foxy/Bridge/FoxyBridge.swift:542 |
| `counterAdvance` | page → native | action | P1 | `keysetId`: string, `next`: integer | json {keysetId: string, next: integer} | Foxy/Bridge/FoxyBridge.swift:543 |
| `counterSnapshot` | page → native | action | P1 | — | json {counters: object, reach: object} | Foxy/Bridge/FoxyBridge.swift:544 |
| `restoreSecrets` | page → native | action | P1 | `keysetId`: string, `start`: integer, `count`: integer, `candidate`: string? | json {keysetId: string, start: integer, secrets: string[], blindingFactors: string[]} | Foxy/Bridge/FoxyBridge.swift:545 |
| `p2pkReserve` | page → native | action | P1 | `count`: integer, `use`: string? | json {start: integer, next: integer, pubkeys: string[], use: string?} | Foxy/Bridge/FoxyBridge.swift:548 |
| `p2pkPubkeys` | page → native | action | P1 | `start`: integer, `count`: integer, `use`: string? | json {start: integer, next: integer, pubkeys: string[], use: string?} | Foxy/Bridge/FoxyBridge.swift:549 |
| `p2pkKey` | page → native | action | P1 | `index`: integer, `use`: string? | json {index: integer, privkey: string, pubkey: string, use: string?} | Foxy/Bridge/FoxyBridge.swift:550 |
| `seedShow` | page → native | action | P3 | `verify`: boolean | json {verified: boolean, revealed: boolean?} | Foxy/Bridge/FoxyBridge.swift:559 |
| `seedEnter` | page → native | action | P3 | — | json {candidate: string} | Foxy/Bridge/FoxyBridge.swift:560 |
| `seedAdopt` | page → native | action | P3 | `candidate`: string, `counters`: object?, `reach`: object? | json {adopted: boolean, same: boolean?} | Foxy/Bridge/FoxyBridge.swift:561 |
| `seedCandidateForget` | page → native | action | P3 | `candidate`: string | json {forgotten: boolean} | Foxy/Bridge/FoxyBridge.swift:562 |
| `seedWipe` | page → native | action | P3 | — | json {wiped: boolean, created: boolean} | Foxy/Bridge/FoxyBridge.swift:563 |
| `seedProtection` | page → native | action | P3 | — | json {mode: string, passcode: boolean} | Foxy/Bridge/FoxyBridge.swift:564 |
| `seedProtect` | page → native | action | P3 | `mode`: string | json {mode: string} | Foxy/Bridge/FoxyBridge.swift:565 |
| `scan` | page → native | action | P3 | `prompt`: string | text (the decoded text) | Foxy/Bridge/FoxyBridge.swift:519 |
| `previewStart` | page → native | action | P3 | `x`: integer, `y`: integer, `w`: integer, `h`: integer | "ok" | Foxy/Bridge/FoxyBridge.swift:582 |
| `previewStop` | page → native | action | P3 | — | "" | Foxy/Bridge/FoxyBridge.swift:583 |
| `clipboard` | page → native | action | P3 | — | text (the clipboard text, "" when empty or when it is a seed phrase) | Foxy/Bridge/FoxyBridge.swift:531 |
| `copy` | page → native | action | P3 | `text`: string, `sensitive`: boolean | "ok" | Foxy/Bridge/FoxyBridge.swift:532 |
| `share` | page → native | action | P3 | `text`: string | "ok" / "cancelled" | Foxy/Bridge/FoxyBridge.swift:592 |
| `exportText` | page → native | action | P3 | `text`: string, `label`: string | "saved" / "cancelled" | Foxy/Bridge/FoxyBridge.swift:594 |
| `notify` | page → native | action | P3 | `kind`: string | "ok" / "throttled" | Foxy/Bridge/FoxyBridge.swift:587 |
| `reminder` | page → native | action | LATER | `days`: integer?, `ask`: boolean?, `cancel`: boolean? | "ok" / "needs" / "refused" | Foxy/Bridge/FoxyBridge.swift:589 |
| `somethingNew` | page → native | action | P3 | `op`: string | "ok" / "skip" / "refused" / "on" / "off" / "" | Foxy/Bridge/FoxyBridge.swift:591 |
| `biometric` | page → native | action | P3 | `reason`: string, `passcode`: boolean | "yes" / "no" / "unavailable" | Foxy/Bridge/FoxyBridge.swift:533 |
| `openSettings` | page → native | action | P3 | — | "ok" | Foxy/Bridge/FoxyBridge.swift:595 |
| `openCompany` | page → native | action | P3 | `which`: string | "ok" | Foxy/Bridge/FoxyBridge.swift:596 |
| `haptic` | page → native | message | P3 | `haptic`: string | none | Foxy/Bridge/FoxyBridge.swift:667-677 |
| `username` | page → native | message | P1 | `username`: string | none | Foxy/Bridge/FoxyBridge.swift:689-699 |
| `inboxOpen` | page → native | action | P3 | — | json {onion: string?, nostr: string?} | Foxy/Bridge/FoxyBridge.swift:598 |
| `inboxClose` | page → native | action | P3 | `hold`: number | "ok" | Foxy/Bridge/FoxyBridge.swift:599 |
| `inboxAnswer` | page → native | action | P3 | `answer`: string, `status`: integer, `text`: string | "ok" | Foxy/Bridge/FoxyBridge.swift:600 |
| `onionPost` | page → native | action | P3 | `url`: string, `body`: string, `timeout`: number, `warm`: string? | "<HTTP status>\n<body>" | Foxy/Bridge/FoxyBridge.swift:605 |
| `onionOpen` | page → native | action | P3 | `url`: string, `warm`: string | "connected" | Foxy/Bridge/FoxyBridge.swift:607 |
| `onionDrop` | page → native | action | P3 | `warm`: string | "ok" | Foxy/Bridge/FoxyBridge.swift:608 |
| `nostrSend` | page → native | action | P3 | `target`: string, `body`: string, `ecashId`: boolean? | text (how many relays had accepted it when native answered, as a decimal string (iOS answers at the first)) | Foxy/Bridge/FoxyBridge.swift:610 |
| `tapReceiveStart` | page → native | action | P3 | `payload`: string, `early`: boolean | "ok" | Foxy/Bridge/FoxyBridge.swift:629 |
| `tapReceiveStop` | page → native | action | P3 | — | "ok" | Foxy/Bridge/FoxyBridge.swift:630 |
| `tapPayStart` | page → native | action | P3 | `now`: boolean? | json-or-text {payload: string, code: string} or "ok" | Foxy/Bridge/FoxyBridge.swift:631 |
| `tapSend` | page → native | action | P3 | `body`: string | text (the receiver's answer) | Foxy/Bridge/FoxyBridge.swift:640 |
| `tapChange` | page → native | action | P3 | `body`: string | "ok" | Foxy/Bridge/FoxyBridge.swift:632 |
| `tapChangeKept` | page → native | action | P3 | `kept`: boolean | "ok" | Foxy/Bridge/FoxyBridge.swift:633 |
| `tapAsking` | page → native | action | P3 | — | "ok" / "no link" | Foxy/Bridge/FoxyBridge.swift:634 |
| `tapChangeDue` | page → native | action | P3 | — | "ok" | Foxy/Bridge/FoxyBridge.swift:635 |
| `tapQuote` | page → native | action | P3 | `body`: string | "ok" | Foxy/Bridge/FoxyBridge.swift:636 |
| `tapTerms` | page → native | action | P3 | `body`: string | "ok" | Foxy/Bridge/FoxyBridge.swift:637 |
| `tapPayStop` | page → native | action | P3 | — | "ok" | Foxy/Bridge/FoxyBridge.swift:638 |
| `bluetoothAsk` | page → native | action | P3 | — | "allowed" / "denied" / "off" / "unsupported" / "unknown" | Foxy/Bridge/FoxyBridge.swift:639 |
| `shakeStart` | page → native | action | P3 | — | "ok" | Foxy/Bridge/FoxyBridge.swift:666 |
| `shakeStop` | page → native | action | P3 | — | "ok" | Foxy/Bridge/FoxyBridge.swift:667 |
| `cardBegin` | page → native | action | P3 | `text`: string | "ok" | Foxy/Bridge/FoxyBridge.swift:642 |
| `cardSend` | page → native | action | P3 | `apdu`: string | text (the response APDU, hex) | Foxy/Bridge/FoxyBridge.swift:643 |
| `cardSay` | page → native | action | P3 | `text`: string | "ok" | Foxy/Bridge/FoxyBridge.swift:645 |
| `cardAgain` | page → native | action | P3 | `text`: string | "ok" | Foxy/Bridge/FoxyBridge.swift:646 |
| `cardEnd` | page → native | action | P3 | `text`: string?, `error`: string?, `outcome`: string? | "ok" | Foxy/Bridge/FoxyBridge.swift:647 |
| `cardTimes` | page → native | action | P3 | — | json {c: array, looks: integer} | Foxy/Bridge/FoxyBridge.swift:648 |
| `cardOwnerKey` | page → native | action | P3 | `key`: string | json {pub: string} | Foxy/Bridge/FoxyBridge.swift:657 |
| `cardOwnerSign` | page → native | action | P3 | `key`: string, `label`: string, `nonce`: string, `value`: string, `refundIndex`: integer? | json {sig: string} | Foxy/Bridge/FoxyBridge.swift:658 |
| `cardSendMany` | page → native | action | P3 | `apdus`: string[] | text (each reply as hex, in order, joined by commas; it stops after the first reply that is not 9000, which is the last, and ends with `lost` where the card left part way) | Foxy/Bridge/FoxyBridge.swift:644 |
| `cardOwnerApprove` | page → native | action | P3 | `label`: string, `value`: string?, `mint`: string?, `units`: string[]?, `keep`: boolean?, `figures`: string[]?, `off`: string[]?, `lift`: boolean?, `card`: string?, `numbers`: object?, `unit`: string?, `rate`: integer? | json {approved: boolean} | Foxy/Bridge/FoxyBridge.swift:659 |
| `cardOwnerC` | page → native | action | P3 | `key`: string, `pinKey`: string?, `pinSig`: string?, `c`: string?, `n`: integer? | json {envelope: string?, check: string?, n: integer?, c: string?} | Foxy/Bridge/FoxyBridge.swift:661 |
| `cardSecretKeep` | page → native | action | P3 | `key`: string, `refundKey`: string, `c`: string | json {kept: boolean} | Foxy/Bridge/FoxyBridge.swift:663 |
| `cardSecretRead` | page → native | action | P3 | `key`: string | json {secrets: array} | Foxy/Bridge/FoxyBridge.swift:664 |
| `cashuIdPublic` | page → native | action | P3 | `index`: integer? | json {id: string, nostr: string, sig: string, recovery: string} | Foxy/Bridge/FoxyBridge.swift:553 |
| `cashuIdSign` | page → native | action | P3 | `pieces`: array, `index`: integer? | json {sigs: string[]} | Foxy/Bridge/FoxyBridge.swift:554 |
| `cashuIdSignUnblinded` | page → native | action | P3 | `secrets`: string[], `index`: integer? | json {sigs: string[]} | Foxy/Bridge/FoxyBridge.swift:558 |
| `cashuIdTag` | page → native | action | P3 | `peer`: string, `e`: string, `index`: integer? | json {tag: string} | Foxy/Bridge/FoxyBridge.swift:555 |
| `cashuIdEphemeral` | page → native | action | P3 | `to`: string, `index`: integer, `locktime`: integer | json {base: string} | Foxy/Bridge/FoxyBridge.swift:556 |
| `cashuIdInboxOpen` | page → native | action | P3 | `ids`: array?, `days`: array?, `any`: string[], `today`: number?, `skip`: string[]?, `next`: array? | "1" / "0" | Foxy/Bridge/FoxyBridge.swift:617 |
| `cashuIdCopiesOpen` | page → native | action | P3 | `since`: number | "1" / "0" | Foxy/Bridge/FoxyBridge.swift:620 |
| `cardMailLook` | page → native | action | P3 | `asks`: array, `relays`: number?, `box`: string? | "1" / "0" | Foxy/Bridge/FoxyBridge.swift:622 |
| `qrBoxAsk` | page → native | action | P3 | `box`: string, `since`: number, `untils`: array?, `limit`: number, `most`: number | json {relays: array} | Foxy/Bridge/FoxyBridge.swift:624 |
| `qrNotePost` | page → native | action | P3 | `box`: string, `inner`: string | json {took: number, relays: number} | Foxy/Bridge/FoxyBridge.swift:626 |
| `cardViewKey` | page → native | action | P3 | `op`: string, `key`: string, `V`: string?, `v`: string? | json {kept: boolean?, wiped: boolean?, V: string?, v: string?} | Foxy/Bridge/FoxyBridge.swift:627 |
| `cashuIdInboxClose` | page → native | action | P3 | — | "ok" | Foxy/Bridge/FoxyBridge.swift:618 |
| `tillKeyMake` | page → native | action | LATER | — | text (the nprofile the cashier's phone delivers to) | Foxy/Bridge/FoxyBridge.swift:612 |
| `tillKeyDrop` | page → native | action | LATER | — | "ok" | Foxy/Bridge/FoxyBridge.swift:613 |
| `tillInboxOpen` | page → native | action | LATER | `ids`: string[], `since`: number | text (how many inboxes are listening, as a decimal string) | Foxy/Bridge/FoxyBridge.swift:614 |
| `tillInboxClose` | page → native | action | LATER | — | "ok" | Foxy/Bridge/FoxyBridge.swift:615 |
| `_scanResult` | native → page | push | P1 | `text`: string\|null, `error`: string\|null | none | Foxy/Bridge/FoxyBridge.swift:2314-2321 |
| `_privacy` | native → page | push | P2 | `tor`: string, `progress`: integer, `everUp`: boolean, `unprotected`: boolean, `transport`: string, `orbot`: string, `firstSetup`: boolean, `vpn`: boolean, `orbotKey`: boolean, `captive`: boolean, `network`: string | none | Foxy/Bridge/FoxyBridge.swift:253-258 |
| `_captured` | native → page | push | P3 | `on`: boolean | none | Foxy/Bridge/FoxyBridge.swift:232-235 |
| `_screenshot` | native → page | push | P3 | — | none | Foxy/Bridge/FoxyBridge.swift:238-240 |
| `_previewRefused` | native → page | push | P3 | `why`: string | none | Foxy/Bridge/FoxyBridge.swift:1601 |
| `_liveScan` | native → page | push | P3 | `text`: string | none | Foxy/Bridge/FoxyBridge.swift:1634 |
| `_putAway` | native → page | push | P1 | `on`: boolean | none | Foxy/FoxyWebView.swift:2433 |
| `_tidying` | native → page | read | P1 | — | none | Foxy/FoxyWebView.swift:2398 |
| `_resumed` | native → page | push | P1 | `away`: integer | none | Foxy/FoxyWebView.swift:2510 |
| `__foxyUptime` | native → page | global | P1 | `s`: number, `p`: number | none | Foxy/FoxyWebView.swift:2536 |
| `deepLink` | native → page | global | P3 | `hash`: string | none | Foxy/FoxyWebView.swift:1721-1761 |
| `_requestPaid` | native → page | push | P3 | `body`: string, `answerId`: string, `via`: string? | none | Foxy/Bridge/FoxyBridge+Delivery.swift:140 |
| `_tapQuote` | native → page | push | P3 | `text`: string | none | Foxy/Bridge/FoxyBridge+Tap.swift:141 |
| `_tapChange` | native → page | push | P3 | `token`: string | none | Foxy/Bridge/FoxyBridge+Tap.swift:222 |
| `_tapTerms` | native → page | push | P3 | `text`: string | none | Foxy/Bridge/FoxyBridge+Tap.swift:228 |
| `__foxyBluetoothAnswer` | native → page | global | P3 | `state`: string | none | Foxy/Bridge/FoxyBridge+Tap.swift:287 |
| `_turned` | native → page | push | P3 | `upsideDown`: boolean | none | Foxy/Bridge/FoxyBridge+Tap.swift:331-335 |
| `_tapChangeKeptLate` | native → page | push | P3 | — | none | Foxy/Bridge/FoxyBridge+Tap.swift:414 |
| `_tap` | native → page | push | P3 | `side`: string, `stage`: string, `code`: string?, `edge`: string?, `pct`: integer? | none | Foxy/Bridge/FoxyBridge+Tap.swift:524-535 |
| `_card` | native → page | push | P3 | `stage`: string, `text`: string | none | Foxy/Flashcard/CardGate.swift:248-254 |
| `_cardTapped` | native → page | push | P3 | `kind`: string?, `key`: string? | none | Foxy/Flashcard/CardAddress.swift:64 |
| `_cardTagKeys` | native → page | push | P3 | — | none | Foxy/Flashcard/CardTapDelivery.swift:129 |
| `_arrived` | native → page | push | LATER | `kind`: string, `code`: string | none | Foxy/Flashcard/CardTapDelivery.swift:46-68 |
| `noWebRTC` | native → page | script | P1 | — | none | Foxy/FoxyWebView.swift:1010 |
| `noCallout` | native → page | script | P1 | — | none | Foxy/FoxyWebView.swift:196-206 |
| `__foxyClock24` | native → page | global | P1 | `value`: boolean | none | Foxy/FoxyWebView.swift:214 |
| `FOXY_DEBUG` | native → page | global | P1 | `value`: boolean | none | Foxy/FoxyWebView.swift:235 |
| `FOXY_SHOW_WARNING` | native → page | global | P1 | `value`: boolean | none | Foxy/FoxyWebView.swift:266 |
| `consoleSilence` | native → page | script | P1 | — | none | Foxy/FoxyWebView.swift:278-291 |
| `_shaken` | native → page | push | LATER | — | none | Foxy/Bridge/FoxyBridge+Tap.swift:341-350 |
| `__foxyRequestIdHosts` | native → page | global | LATER | `value`: string[] | none | Foxy/FoxyWebView.swift:238-251 |
| `__foxyFirstDepth` | native → page | global | LATER | `value`: integer | none | Foxy/FoxyWebView.swift:253-262 |
| `__foxyPageHash` | native → page | global | P1 | `value`: string | none | Foxy/FoxyWebView.swift:590 |
| `__foxyLaunch` | native → page | global | P1 | `beta`: boolean, `betaSeen`: boolean, `bluetooth`: string | none | Foxy/FoxyWebView.swift:223-228 |
| `__foxyPageLoad` | native → page | global | LATER | `n`: integer, `at`: integer | none | Foxy/FoxyWebView.swift:646-655 |
| `__foxyKeyboard` | native → page | global | LATER | `covered`: integer | none | Foxy/FoxyWebView.swift:2248 |
| `_tillArrived` | native → page | push | LATER | `pass`: string, `body`: string | none | Foxy/Bridge/FoxyBridge+Till.swift:322-326 |
| `_cashuIdArrived` | native → page | push | P3 | `body`: string, `index`: integer?, `wrap`: string? | none | Foxy/Bridge/FoxyBridge+CashuID.swift:611-615 |
| `_cashuIdCopy` | native → page | push | P3 | `body`: string | none | Foxy/Bridge/FoxyBridge+CashuID.swift:620-624 |
| `_cardMail` | native → page | push | P3 | `body`: string | none | Foxy/Bridge/FoxyBridge+CardMail.swift:140-142 |
| `_cashuIdHeard` | native → page | push | P3 | `day`: integer, `ids`: string | none | Foxy/Bridge/FoxyBridge+CashuID.swift:396 |
| `_cashuIdAnyHeard` | native → page | push | P3 | `ids`: string | none | Foxy/Bridge/FoxyBridge+CashuID.swift:403-416 |
| `_cashuIdCopiesHeard` | native → page | push | P3 | `cut`: number | none | Foxy/Bridge/FoxyBridge+CashuID.swift:550 |
| `storePut` | page → native | action | STORE | `gen`: integer, `seq`: integer, `ops`: array | none | Foxy/Bridge/FoxyBridge.swift:670 |
| `_durable` | native → page | push | STORE | `gen`: integer, `seq`: integer | none | Foxy/WebStore/StoreGate.swift:396 |
| `_stalled` | native → page | push | STORE | `gen`: integer, `on`: boolean | none | Foxy/WebStore/StoreGate.swift:412 |
| `_down` | native → page | push | STORE | `gen`: integer, `why`: string | none | Foxy/WebStore/StoreGate.swift:441 |
| `_report` | native → page | push | STORE | `gen`: integer, `line`: string | none | Web/foxy-store.js:373 |
| `__foxyStoreMode` | native → page | global | STORE | `mode`: integer, `gen`: integer | none | Foxy/WebStore/StoreStages.swift:300 |
| `__foxyStore` | native → page | global | STORE | `mode`: integer, `gen`: integer, `cap`: integer, `offered`: boolean, `stalled`: boolean, `report`: string[], `data`: array? | none | Foxy/WebStore/StoreStages.swift:275 |
| `__foxyStoreStall` | native → page | global | STORE | `gen`: integer, `on`: boolean | none | Foxy/WebStore/StoreGate.swift:412 |
| `cardAuthNonce` | page → native | action | P3 | — | "<32 lowercase hex>" | Foxy/Bridge/FoxyBridge.swift:652 |
| `cardTapReady` | page → native | action | P3 | — | "ok" | Foxy/Bridge/FoxyBridge.swift:650 |
| `cardOwnerNeedsProof` | page → native | action | P3 | `key`: string | json {needs: boolean} | Foxy/Bridge/FoxyBridge.swift:654 |
| `nameFieldStart` | page → native | action | P3 | `x`: integer, `y`: integer, `w`: integer, `h`: integer, `bx`: integer, `by`: integer, `bw`: integer, `bh`: integer, `max`: integer | "ok" | Foxy/Bridge/FoxyBridge.swift:585 |
| `nameFieldStop` | page → native | action | P3 | — | "" | Foxy/Bridge/FoxyBridge.swift:586 |
| `_nameAgain` | native → page | push | P3 | — | none | Foxy/Bridge/FoxyBridge.swift:52 |
| `_nameTyped` | native → page | push | P3 | `text`: string | none | Foxy/Bridge/FoxyBridge.swift:1720 |
| `_nameDone` | native → page | push | P3 | — | none | Foxy/Bridge/FoxyBridge.swift:1722 |
| `_nameGone` | native → page | push | P3 | — | none | Foxy/Bridge/FoxyBridge.swift:1753 |
| `reqKeyKeep` | page → native | action | P3 | `reqId`: string, `pub`: string | "ok" | Foxy/Bridge/FoxyBridge+Delivery.swift:298 |
| `reqKeyDrop` | page → native | action | P3 | `reqId`: string | "ok" | Foxy/Bridge/FoxyBridge+Delivery.swift:316 |
| `reqInboxOpen` | page → native | action | P3 | `ids`: string[], `since`: number? | text (count of saved keys listened on) | Foxy/Bridge/FoxyBridge+Delivery.swift:339 |
| `reqInboxClose` | page → native | action | P3 | — | "ok" | Foxy/Bridge/FoxyBridge+Delivery.swift:427 |
| `_hostPrompt` | native → page | push | P2 | `up`: boolean | none | Foxy/Bridge/FoxyBridge.swift:166 |
<!-- contract-table:end -->
