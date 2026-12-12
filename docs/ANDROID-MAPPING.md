# ANDROID-MAPPING.md: each iOS component, and what it becomes

The iOS app (getfoxy/iOS `a935dcbb6e2b8fc93639dd4522b212c6d7fbdb02`, after Build 26;
the Kotlin app was written against `e35eacf` and `8df0bb1`, Build 15, whose
native code is the same, and caught up to Build 26 and then to this pin) is a WKWebView host around the page plus a Swift
bridge. What Build 26 added that Android does not do yet is listed below,
"Build 26: not on Android yet". The Android app is the same
shape: a Kotlin host around an Android System WebView running `core/web`
unchanged, and a Kotlin bridge implementing `docs/BRIDGE.md`. This table takes
every directory and top-level file under `Foxy/` (and the vendored native code
it depends on) and says what replaces it, with the phase it lands in.

**Decided:** Kotlin; androidx.webkit `addWebMessageListener` with an origin
allowlist (never `addJavascriptInterface`) and a document-start shim that
exposes `window.webkit.messageHandlers.foxy.postMessage`, so `core/web` is not
edited; `WebViewAssetLoader` at `https://appassets.androidplatform.net`; OkHttp
for every native request, through Tor's SOCKS port; Guardian Project
`tor-android`; the IPtProxy AAR for obfs4 and Snowflake; Android Keystore
AES-GCM (StrongBox where available) for the seed and the counter files;
CameraX with zxing-cpp; `minSdk 28` (debug; the Play release is `minSdk 30` until ENG-654, RELEASE.md), `targetSdk 36`.

Phases: **P1** shell, **P2** Tor, **P3** platform (the first build for a
phone; since ENG-666 and ENG-667 the NFC card's owner key and session
too, since ENG-670 tap to pay's receiving side, since ENG-671 its paying
side, since ENG-672 the onion inbox and post, and since ENG-677 Nostr),
**LATER** (Orbot's stubs, and Build 26's twenty new actions, each answered by
its stub until it is built).

## Components

| iOS | What it does there | Android | Phase |
|---|---|---|---|
| `Foxy/FoxyApp.swift` | SwiftUI app; starts the field log; refuses third-party keyboards (`shouldAllowExtensionPointIdentifier`) | `FoxyApplication` (field log start) + one `MainActivity`, portrait, `windowSoftInputMode=adjustResize`. Third-party keyboards cannot be refused on Android; the WebView's input connection and native text fields set `IME_FLAG_NO_PERSONALIZED_LEARNING` (and `textNoSuggestions` on the seed screen) | P1 (keyboard flags P3) |
| `Foxy/FoxyWebView.swift` | stages `Web/` into Caches; WKWebView config; content-rule network block; dead-end proxy; document-start scripts (no WebRTC, no callout, clock, debug flags, console silence, page hash); navigation lock; splash and app-switcher cover; lifecycle pushes (`_putAway`, `_tidying`, `_resumed`, `__foxyUptime`); reinstall detection; web-store backup exclusion; process-death reload | `WebHost` in `MainActivity`: `WebViewAssetLoader` serving `core/web` from APK assets (no staging copy needed); `shouldInterceptRequest` refuse-all except the loader; `setBlockNetworkLoads(true)`; `ProxyController` dead-end override; `addDocumentStartJavaScript` for the same seven scripts; `shouldOverrideUrlLoading` → deny; `onRenderProcessGone` → drop native page state, recreate; `FLAG_SECURE` on the window (covers the recents thumbnail and blocks capture, which is the cover and more); AndroidX SplashScreen fades (200 ms) onto `SplashCover`, the intro's still over the web view until `covered` or 8 s, then a 350 ms fade (as `addSplash`/`hideSplash`; ENG-665); lifecycle from `ProcessLifecycleOwner`/`onStop`/`onStart`; page hash computed at build time from `core/SHA256SUMS` and checked at launch against the APK's assets. Reinstall: Keystore keys and app data are deleted with the app on Android, so no marker is needed | P1 |
| `Foxy/Assets.xcassets` | icon, accent, splash art | `res/mipmap-*` adaptive icon (foreground and monochrome layers cut from the iOS icon), `res/drawable-nodpi/splash_fox.png` (Android 12+ splash icon, from `Web/foxy-splash-still.png`), the full-screen still over the page until `covered` (`SplashCover`, as `FoxyWebView.addSplash`), `res/drawable-*/ic_notify.png`, theme colours; cut by `tools/make-art.py`, sources and licence in `app/art/NOTICE.md` (ENG-665) | P1, ENG-665 |
| `Foxy/PrivacyInfo.xcprivacy` | App Store privacy manifest: nothing collected, no tracking | Play Console Data safety form (nothing collected or shared); no SDKs to declare | P3 |
| `Foxy/Bridge/FoxyBridge.swift` | the action table, dispatch, frame gate, `_scanResult` replies, haptics, price/candles/mintRequest, clipboard/copy/share, biometric, notify, preview/paste controls, open settings/company, Orbot, privacy/torRetry/unprotected | `bridge/FoxyBridge.kt`: one `Map<String, Handler>` with the names of the contract (74 served at Build 15, less `cardTime`, taken out as iOS took it out, plus Build 26's `torRebuild` and `httpsPost`; Build 26's seventeen LATER ones answered by the generated `ContractStubs`); `WebMessageListener.onPostMessage` checks `sourceOrigin == https://appassets.androidplatform.net` and `isMainFrame`, parses JSON, dispatches as `dispatch` does (haptic / action+id / ignored); replies through one `resolve(id, text, error)` that JSON-quotes each argument and calls `evaluateJavascript` on the main thread. Each handler's argument checks are ported with its Swift tests | P1 transport and P1 actions; others by their phase |
| `Foxy/Bridge/NativeSeedBridge.swift` | the seed, counter, P2PK and card-owner actions, argument checks, one serial seed queue, the seed screens' entry points | `bridge/SeedBridge.kt`: the same checks (`exactInteger`, `keyset`, ranges), one single-thread `Executor` for every seed action | P1 (screens P3; card owner P3, ENG-666) |
| `Foxy/Bridge/SeedScreens.swift` | native SHOW WORDS (with quiz) and ENTER WORDS screens; one at a time; closed on background; hidden while captured | `seed/ShowWordsActivity.kt`, `seed/EnterWordsActivity.kt`: two `ComponentActivity` screens in plain Views (no Compose, ENG-649 decision 4), `FLAG_SECURE`, finished in `onStop`; the words handed over in-process (`SeedScreenHost`), never in an Intent; the pure parts (`seed/SeedScreens.kt`: quiz, cells, one-at-a-time queue, 10 s pause after a failed read) ported with their tests. No capture hiding: `FLAG_SECURE` keeps every capture blank | P3 (built) |
| `Foxy/Bridge/NativePrompts.swift` | one queue of native alerts (host approval, seed replace/delete, continue without Tor) | `bridge/PromptQueue.kt`: `AlertDialog`s on the activity in front in `Theme.Foxy.Dialog` (the page's card, heavy spaced orange buttons, a dangerous yes in red; ENG-665), one at a time, `FLAG_SECURE` like the activity; any way a dialog goes down without a button is no; nothing in front is no (`PromptQueueTest`) | P2 (host/Tor, built), P3 (seed) |
| `Foxy/Bridge/SeedPasteboard.swift` | a seed phrase on the clipboard reads as empty; remembers what Foxy itself copied | `bridge/ClipboardFilter.kt` (the rules) and `web/Clipboard.kt`: the same BIP-39 phrase test on read; Foxy's copies labelled `foxy:<nonce>` (the restore screen refuses them) and, when sensitive, marked `android.content.extra.IS_SENSITIVE` and cleared after 120 s while still Foxy's, looked at again when the window has focus | P3 (built) |
| `Foxy/Bridge/PasteHost.swift` (gone in iOS 36b8a82b); `Foxy/Keychain/PagePasteGuard.swift`, `SeedPhraseShape.swift` | every PASTE reads through `clipboard` (iOS asks Allow Paste each time), guarded (in front, nothing over the page, one at a time, quiet after an empty read, an ask held for the front 3 s at most); the WebView's own clipboard reads closed and a phrase pasted into the page's fields stopped; a phrase written down loosely refused | `bridge/ClipboardAsk.kt` (in front is the window focused, Android 10+'s own rule), `bridge/SeedPhraseShape.kt` (in `ClipboardFilter.holdsSeedPhrase`), `web/PagePasteGuard.kt` (iOS's script, run once at document start with its built-ins taken then; each child frame gets that guard); the see-through paste button is gone. Android asks nothing before a read; Android 12+ shows its own "pasted from" note | P3 (built) |
| `Foxy/Bridge/ForegroundNotifications.swift` | show banners while in the foreground | `notify/Notifier.kt`: `NotificationChannel` "Payments" (`payments_heads_up`, IMPORTANCE_HIGH so it shows as a heads-up as iOS's foreground banner; made in `FoxyApplication`, which deletes the default-importance `payments` of earlier builds, ENG-665), framework `Notification.Builder` with fixed text, `VISIBILITY_PRIVATE` with a public version that says only "Foxy"; `POST_NOTIFICATIONS` asked on the first `notify`, and refused the answer is still `"ok"` | P3 (built) |
| `Foxy/Bridge/FoxyBridge+Delivery.swift` | onion inbox, Nostr inbox, `onionPost`, `nostrSend` | the onion half in `bridge/DeliveryBridge.kt` (ENG-672): `inboxOpen` (the open inbox, the warm spare, or a new one), `inboxClose{hold}`, `inboxAnswer` (from `bridge/InboxAnswers.kt`, shared with the tap), `onionPost`, `_requestPaid`, and every address closed when Foxy is put away (`closeForBackground`, from `PutAway` through `WebHost.letGo`) and warmed again on the return (`cameBack`) and on Tor's changes (`Tor.onChange` → `torChanged`); addresses over tor-android's control link (`ADD_ONION NEW:ED25519-V3 Flags=DiscardPK,Detach`, `TorMachine.addOnion`, jtorctl). The Nostr half (ENG-677) in the same file: the `nostr` field of `inboxOpen` (`openNostrInbox`, a `nostr/NostrInbox.kt` per request, closed with the request and when Foxy is put away), `_requestPaid(body, "")` for a payment over Nostr (nothing waits in `InboxAnswers`), and `nostrSend` (`nostr/NostrDelivery.kt`) | onion P3 (ENG-672); Nostr P3 (ENG-677) |
| `Foxy/Bridge/FoxyBridge+Tap.swift` | Bluetooth tap to pay, shake to TAP | `bridge/TapBridge.kt` (ENG-670): the receiving side. `bluetoothAsk` puts the system's question up for `BLUETOOTH_ADVERTISE` and `BLUETOOTH_CONNECT` (API 31+; `BLUETOOTH`/`BLUETOOTH_ADMIN` to API 30) and answers `allowed`/`denied`/`off`/`unsupported`/`unknown`, pushed to `__foxyBluetoothAnswer` first; `tapReceiveStart`/`tapReceiveStop` drive a `tap/TapReceiver.kt` (a GATT server and an advertiser, `tap/AndroidTapBluetooth.kt`) and push `_tap` as iOS's `pushTap`; a payment is `_requestPaid(…, "tap")` answered by `inboxAnswer`, from the one registry the onion's payments wait in too (`bridge/InboxAnswers.kt`, FoxyBridge.swift `inboxAnswers`; a tap's answer is kept when Foxy is put away, as `tapAnswerKeys`); `tapChange`, `tapAsking`, `tapChangeDue`, `tapTerms`, `_tapQuote`, `_tapChangeKeptLate`; shake to TAP (`SensorManager` accelerometer, `tap/Motion.kt` `ShakeDetector`, only while armed and in front) and `_turned` (`OrientationEventListener`, `TurnDetector`). A phone without a Bluetooth LE peripheral answers `unsupported` as ENG-656 did. Nothing advertises while the activity is stopped. The paying side (ENG-671): `tapPayStart` listens with a `tap/TapPayer.kt` over `tap/AndroidTapCentral.kt` (`BluetoothLeScanner` with no hardware filter, ENG-679, then iOS's rules for a Foxy advertisement, `connectGatt` LE, an MTU of 517, one GATT operation at a time, CCCD writes, long writes by the stack, `readRemoteRssi`) and is answered `{payload, code}`, never "Stopped." for a radio that cannot listen (ENG-658); `tapPayStop`, `tapSend`, `tapQuote`, `tapChangeKept`, `_tapChange`, `_tapTerms`; `BLUETOOTH_SCAN` (neverForLocation) and `BLUETOOTH_CONNECT`, asked in the APPROVE question; the payer runs from API 31 only and is `unsupported` on 28-30 (a scan there needs location, which Foxy never asks for); nothing scans while the activity is stopped | P3 (ENG-670 receiving, ENG-671 paying) |
| `Foxy/Bridge/FoxyBridge+Flashcard.swift` | NFC card sessions, APDU gate, owner key; since Build 26 a batch of LOADs (`cardSendMany`), the keeper's yeses bound to a session, and what the card said in it (`cardSaw`); the interim card time is gone | Sessions in ENG-667: `bridge/CardBridge.kt` (`cardBegin`, `cardSend`, `cardSay`, `cardAgain`, `cardEnd`, one at a time, the gate before the link, the applet chosen again after a card comes back, `_card` only from the session in hand) over `flashcard/NfcCardLink.kt` (`NfcAdapter.enableReaderMode` NFC-A/B with the NDEF check skipped, `IsoDep` with a 10 s answer, on the resumed activity only, 60 s wait, Cancel/Back, put away ends it) and Foxy's own card sheet (`flashcard/CardSheetView.kt`: Android has no system NFC sheet). Owner key and interim time done in ENG-666: `keychain/CardOwner.kt` (P-256 through JCA from the seed, via `keychain/P256.kt`), `cardOwnerKey`/`cardOwnerSign` in `bridge/SeedBridge.kt`, `cardTime` in `bridge/FoxyBridge.kt` (still served: iOS dropped it at Build 26 and the page no longer asks it, so it goes with the Kotlin work). Since stage 3 of the Build 26 catch-up: `cardSendMany` (`CardBridge.sendMany`), and the session bookkeeping for the keeper's yes (`bridge/CardOwnerGate.kt`: sessions numbered, the card's answers kept from the session in hand) | P3 (sessions ENG-667; owner key ENG-666; the yes and the batch stage 3) |
| `Foxy/Bluetooth/` (`TapCrypto`, `TapSession`, `TapProtocol`, and `TapLink`'s state with no radio in it) | the tap wire protocol and its crypto: the doors, the X25519 handshake with the payer's commitment, HKDF keys and the four digits, ChaCha20-Poly1305 bound to `th ‖ kind`, padding, M1 to M12, the proximity rule, change handed over, and every wait the links set | `tap/`: `TapCrypto.kt` (X25519 by Google Tink 1.23.0, since the platform has XDH only from API 33; the rest JCA), `TapSession.kt`, `TapProtocol.kt` (framing; what an offer may be is `bridge/TapRules.kt`), `TapProximity.kt`, and `TapReceiverLink.kt` / `TapPayerLink.kt`, the two sides' state machines with their clocks (`TapClock`), which the GATT server (`TapGattServer.kt`: iOS's four doors, a CCCD on each notify door, long writes, one notification at a time, the near doors and their byte; ENG-670) and the client (`TapPayer.kt` over `TapCentral`: the scan, the verdict, the quiet link, the near doors and the receiver's model, ENG-671) plug into as a `Radio`. JVM tests port `TapCryptoTests`, `TapSessionTests` and `TapProtocolTests` (`TapCryptoTest`, `TapSessionTest`, `TapProtocolTest`), run the two links against each other (`TapLinkTest`), and replay the iOS code's own bytes (`TapVectorsTest`, `fixtures/tap-vectors.json`, made by `tools/tap-vectors/generate.sh`). The receiver's radio is ENG-670 (`TapGattServerTest` runs it against a paying `TapPayerLink` over a fake GATT stack); the payer's is ENG-671 (`TapPayerTest` runs `TapPayer` against Android's own receiver, both at the ATT level, `PayerAir`) | P3 (ENG-669, ENG-670, ENG-671) |
| `Foxy/Debug/FieldLog.swift` | in-memory log for the ERRORS/LOGS screens, redacting tokens, invoices, requests, onion addresses, keys and long hex; a subset saved for the next run | `FieldLog.kt`: same ring and redaction regexes (ported with tests), last-run file in `noBackupFilesDir`, never logcat in release | P1 |
| `Foxy/Debug/Print.swift` | `print` reaches only FieldLog in release | a `log()` wrapper: logcat in debug, FieldLog only in release (`ReleaseBuildTest`: no Foxy release class calls `android.util.Log`); R8 is off in 0.1.0 (RELEASE.md §2) | P1 |
| `Foxy/Debug/DebugLog.swift`, `ResumeDiagnostics.swift`, `KeychainSelfTest.swift` | debug-only diagnostics, a file log, the Tor check | `src/debug` source set only; none in release | P1 (debug) |
| `Foxy/Flashcard/` (`CardGate`, `CardLink`; `CardTime` until Build 26) | card APDU gate (32 instructions at Build 26: `35` out, `33` and `53` in; with `0x1A` GET_DLEQ), NFC link, interim signed time (removed at Build 26) | `flashcard/CardGate.kt` (iOS's 32, byte for byte since this re-pin, `53` being 1.x's change load and 2.0's REFRESH alike; SET_TAG `52` left out as upstream; Foxy 1.x's applet and 2.0's CASHUCARD chosen, "Card protocol 2.0" below; `CardGateTests` ported, and every class, instruction and P1/P2 tried); `flashcard/CardLink.kt` + `NfcCardLink.kt` (reader mode and IsoDep, ENG-667); iOS's Simulator stand-in `SimCardLink` is `src/debug/.../flashcard/SimCardLink.kt` (getfoxy/card's jCardSim CardServer on loopback ports 47431-47434, debug builds only: the emulator, or the `FoxyCardSim` extra; `tools/cardsim-test.sh` drives the real applet through it); `CardTime` is `flashcard/CardTime.kt` (`InterimCardTime`, iOS's key pair byte for byte, `CardTimeTests` ported) | P3 (gate and link ENG-667; `CardTime` ENG-666) |
| `Foxy/Flashcard/CardAddress.swift`, `CardTapDelivery.swift` (since `9832f7d`) | a card held to the phone (its NDEF address `https://getfoxy.io/card`, or `foxy://card` in Debug) opens Foxy; the page is told `_cardTapped()`, kept until it can take it (not under a cover, not before `_resumed`), asked every 0.3 s, given up after 60 s, told once | `flashcard/CardAddress.kt` + `CardTapDelivery.kt` (ports, with `CardAddressTest`/`CardTapDeliveryTest` from iOS's tests), `CardTapIntake.kt` (Android only: the two intent actions, an intent replayed from Recents, no tap while a card session is open or 3 s after reader mode goes off); `CardTapActivity` (Theme.NoDisplay, no history, a task of its own) filters `NDEF_DISCOVERED` and an https App Link (autoVerify true since 0.1.2; a debug build never verifies) for exactly `https://getfoxy.io/card` and routes the tap (`CardTapRoute.kt`: a new page, the page on top of its task via singleTop, or dropped while anything is over the page, so never a second MainActivity); the splash cover, `onPageFinished`, `onRenderProcessGone` and PutAway's `_resumed` drive the delivery; `foxy://card` (`web/DeepLink.kt`) goes to the same delivery | P3 (ENG-668) |
| `Foxy/Keychain/SeedStore.swift` | the seed in the keychain, this device only; two protections (`device`: `.userPresence`; `none`); three-way read (found/absent/failed); seed kept in memory for the visit; the putting-away window | `SeedVault.kt`: the words encrypted with an AES-256-GCM Keystore key (`setUnlockedDeviceRequired(true)`, StrongBox when `FEATURE_STRONGBOX_KEYSTORE`, else TEE), ciphertext in `noBackupFilesDir`; protection `device` uses a second key (`foxy.seed.device.v1`, its own file) with `setUserAuthenticationRequired(true)`: on API 30+ per use, through the framework `BiometricPrompt` (`BIOMETRIC_STRONG or DEVICE_CREDENTIAL`) with a `CryptoObject`; on API 28-29 a 10 s time-bound key opened by `KeyguardManager`'s screen-lock confirmation (`keychain/DeviceAuth.kt`); not invalidated by a new fingerprint; `none` uses the key without auth. A new install, and every P1/P2 install, is `none` until `seedProtect` moves it. Read answers found/absent/failed, never "absent" on an error. A first write cut off between keygen and the file rename leaves a key, no file and `foxy-seed.creating`; that reads absent and the orphan key is removed; a key without file and without the marker stays failed (iOS has no such window: one `SecItemAdd` is atomic). Because a read can remove that orphan key, `isThere`/`read`/`write` run on the `foxy-seed` executor only. Memory copy dropped on `onStop`, on page death, on write | P1 (`none`), P3 (`device`) |
| `Foxy/Keychain/BIP39.swift`, `bip39-english.txt` | words from 128 bits of `SecRandomCopyBytes`; wordlist pinned by SHA-256 | `SecureRandom` (128 bits); the same wordlist as an asset, refused unless its SHA-256 is the pinned one; the BIP-39 vectors as JVM tests | P1 |
| `Foxy/Keychain/NUT13.swift` | NUT-13 secrets: PBKDF2-SHA512 seed; HMAC-SHA256 for `01` keysets; BIP-32 on secp256k1 for `00` | `PBKDF2WithHmacSHA512` (JCA), `HmacSHA256`; BIP-32 with `fr.acinq.secp256k1:secp256k1-kmp-jni-android` (libsecp256k1, pinned); the spec vectors and iOS's 856 cashu-ts answers as JVM tests | P1 |
| `Foxy/Keychain/CounterRules.swift`, `CounterStore.swift` | counter file: atomic, fsynced, never lowered, capped moves, 256 keysets, one entry per derivation index | `CounterStore.kt`: `AtomicFile` in `noBackupFilesDir` with `FileDescriptor.sync()` before the rename; the same rules ported with `CounterRulesTests`/`CounterStoreTests`/`CounterRangeCheckTests` | P1 |
| `Foxy/Keychain/P2PK.swift` | P2PK lock keys at m/129373'/10'/0'/0'/i; since Build 33 a mint quote's NUT-20 key at m/129373'/30'/0'/0'/i (`Use.quote`) from its own index (`"quote"` in foxy-p2pk.json: no pace, no 20,000, to 2^31 − 1) | secp256k1-kmp; `P2PKTests` vectors, the quote path's too (`P2PK.Use`, `CounterStore.p2pkQuoteReserve`/`p2pkQuoteConfirm`) | P1; quote keys P2b of the Build 34 catch-up |
| `Foxy/Keychain/SeedActions.swift`, `SeedCandidates.swift`, `SeedMigrationWindow.swift` | the seed and counter actions' logic, typed-word candidates, the one-time migration window | ported one to one with their tests (`SeedActionsTests`, `NativeSeedTests`, `SeedMigrationWindowTests`); candidates in memory only | P1 (candidates P3) |
| `Foxy/Network/Route.swift` | the one route decision; URL/host/redirect rules; answer cap; headers; door; host approvals | `network/Route.kt` (the decision, the rules, `inet_aton`'s grammar, the door), `network/RouteHttp.kt` (OkHttp: Tor's client per circuit label and the open connection's), `network/Socks5SocketFactory.kt` (SOCKS5 to Tor by name, the label as the login; `TorDns`), `network/HostApprovals.kt` (sealed with a Keystore key in `noBackupFilesDir`); `RouteTests` ported (`RouteTest`, `RouteClientTest`, `Socks5SocketFactoryTest`, `HostApprovalsTest`) | P2 (built) |
| `Foxy/Network/NetworkKind.swift` | path monitor: wifi/cellular/wired/other/none/unknown, tunnel with nothing under it | `network/NetworkKind.kt`: `registerDefaultNetworkCallback`, `NetworkCapabilities` transports (a VPN with no other transport is none); feeds the snapshot's `network` and `vpn` and Tor's `networkWent` | P2 (built) |
| `Foxy/Network/OrbotLink.swift`, `LoopbackHTTP.swift` | Orbot's local API on 127.0.0.1:15182 and its bypass port | Not ported (decision 3): Orbot is reported as `none`, and `orbotRefresh`/`orbotAccess` are LATER in `contract.json` and answer their stubs. Under Orbot's VPN, Foxy's Tor runs inside it: Tor over Tor, slower, no leak | LATER |
| `Foxy/Network/OnionAddress.swift`, `OnionInbox.swift`, `OnionPost.swift` | v3 onion parsing, the inbox listener, posting to an onion through SOCKS | `network/OnionAddress.kt`, `network/OnionInbox.kt` (a `ServerSocket` on `127.0.0.1` port 0, the same bounds and answers byte for byte), `network/OnionHttp.kt` (`HTTPRequestHead`, `HTTPAnswer`), `network/OnionPost.kt` (SOCKS5 through `Socks5SocketFactory`, iOS's request byte for byte; `OnionPost.get` for the price's onion is not needed: that goes through OkHttp). `OnionHTTPTests` ported as `OnionHttpTest` (ENG-672) | P3 (ENG-672) |
| `Foxy/Network/Locked.swift` | a lock-protected value | `AtomicReference` / `Mutex` | P1 |
| `Foxy/Nostr/` | NIP-17/59 gift wrap, NIP-44, inbox | `nostr/NostrCrypto.kt` (secp256k1-kmp for keys, BIP-340 and the shared point; HMAC-SHA256 and SHA-256 from javax.crypto/java.security; HKDF per RFC 5869 over that HMAC; ChaCha20 per RFC 8439 in Kotlin, as iOS has it, because Conscrypt's and the JVM's ChaCha20 take different parameter types and neither lets the vectors' counter be set, so the JCA one could not be tested off a phone), `nostr/NostrEvent.kt` (NIP-01 events, the three-layer gift wrap, bech32 nprofile), `nostr/NostrDelivery.kt`, `nostr/NostrInbox.kt`; relays over `network/RouteSocket.kt` (OkHttp WebSockets on the Tor client). `NostrCryptoTest` replays iOS's `NostrCryptoTests` and the official NIP-44 v2 vectors (the long messages too), `NostrInboxTest` iOS's `NostrInboxTests` | P3 (ENG-677) |
| `Foxy/Scanner/QRScannerViewController.swift`, `LiveScanner.swift` | full-screen scanner; live preview laid over a page rectangle | CameraX 1.5.3 `PreviewView` + `ImageAnalysis` (4K, else the closest below) with zxing-cpp 3.0.2 (`scanner/QrDecoder.kt`); `scanner/ScannerActivity.kt` (full screen) and `scanner/LivePreview.kt` (an overlay at the page's CSS rect × density, unbound on every stop); close-focus zoom from Camera2's minimum focus distance; the same rect checks | P3 (built) |
| `Foxy/Scanner/AnimatedQR.swift` | animated (UR fountain) QR assembly | `scanner/AnimatedQR.kt`, a byte-for-byte port, checked against iOS's `animated-qr.json` (`AnimatedQRReaderTest`) and, drawn as QR codes, through zxing-cpp on the phone (`QrDecodeTest`) | P3 (built) |
| `Foxy/Tor/TorService.swift`, `TorTransport.swift` | Tor in-process: start, ready (circuit + directory + SOCKS port read back), transport ladder (direct, obfs4, Snowflake), stuck detection, park/resume, restart | `tor/TorMachine.kt` (the state machine, ported: ready, the port and its generation guard, the ladder and its patience, the stall watch, stuck, park/resume with Build 26's return rules, the phone's network; `silentAskings`, `hostAnswered`, `onItsWay`, `whenUp`) over `tor/Tor.kt` (tor-android's `TorService`, bound and never started, so never in the foreground; its jtorctl control link; the main looper), `tor/TorConfig.kt` (the torrc), `tor/TorTransport.kt` (order, patience, the day's bridge memory, `TorStuck`), `tor/TorReturn.kt` (Build 26's `TorReturn.swift` rules: `returnFindsRouteUp`, `returnLeavesSetUpAlone`, `Rebuild`, `Restart`, `onionWhenTorIsBack`). Not ported, being iOS's: the control-link reconnects and the reclaimed-listener recovery (tor-android owns one Unix control socket) | P2 (built) |
| `Foxy/Tor/Bridges.swift` | built-in obfs4 and Snowflake lines; IPtProxy controller | `tor/Bridges.kt`: the lines between the markers byte for byte (pinned by SHA-256 in `TorConfigTest`), and the IPtProxy controller wrapped as iOS wraps it (state dir 0700) | P2 (built) |
| `Foxy/Tor/TorSeed.swift`, `Foxy/TorSeed/` | a bundled relay directory so a first start does not fetch the whole consensus | `app/tor-seed/tor-microdescs.xz` is iOS's file byte for byte; the build unpacks it (`gradle/tor-seed.gradle.kts`, pinned in `app/tor-seed/PIN`) and the APK carries the plain file, because a Kotlin xz decoder on the phone took 33-73 s in a debug build; `tor/TorSeed.kt` copies it into tor-android's cache directory on a first run, checking its SHA-256, with iOS's unproven marker | P2 (built) |
| `Vendor/TorPod`, `Vendor/Tor.sha256` | Tor 0.4.9.17 built from signed sources | `info.guardianproject:tor-android:0.4.9.17` (and its `jtorctl` 0.4.5.7, declared too) pinned by version and SHA-256 in Gradle dependency verification; its AAR asks for compile SDK 37.1. A reproducible build of it is a follow-up | P2 (built) |
| `Vendor/IPtProxy.sha256` | IPtProxy built here, byte-identical twice | `com.netzarchitekten:IPtProxy:5.5.0` pinned the same way (iOS builds 5.5 too) | P2 (built) |
| `Vendor/secp256k1` | libsecp256k1 v0.8.0 | secp256k1-kmp (wraps libsecp256k1), pinned and verified | P1 |
| `FoxyTests/` | 382 XCTest cases for the native rules | JVM unit tests (`src/test`) for every ported rule, using the same vectors and fixtures; instrumented tests (`src/androidTest`) for WebView, Keystore and backup behaviour; `conformance/` for the bridge | P1 onwards |

## Card protocol 2.0 (ENG-682)

Flash and Foxy agreed one card protocol, **2.0** (ENG-673): Foxy's
getfoxy/card 1.20 is its base, merged into
[lnflash/cashu-javacard](https://github.com/lnflash/cashu-javacard) (its
`docs/DECISIONS.md` D18 to D25, `spec/APDU.md`). Two applet names matter here:

| | Applet AID (SELECT by the whole name) | SELECT answers | Labels in hashes and owner proofs |
|---|---|---|---|
| Foxy 1.x (getfoxy/card) | `F0 46 4F 58 59 43 41 52 44 01` (FOXYCARD) | `01 14` (1.20) | `FoxyCard/…` |
| Protocol 2.0 (cashu-javacard) | `F0 43 41 53 48 55 43 41 52 44 01` (CASHUCARD) | `02 00` | `CashuCard/…` |

A 2.0 card answers `6A82` to FOXYCARD, so the page at the pin, which chooses
FOXYCARD, says "That is not a Foxy card." to it. The 2.0 package's name alone
(`F0 43 41 53 48 55 43 41 52 44`) is never chosen: on a chip it reaches the
opener (`…4D`), which answers `90 00` with no version and `6D 00` after (D25).
On the wire 2.0 adds REFRESH (`53`, the owner's proof over a block header),
lets SET_OWNER carry an 80-byte anchor header after the 65-byte key, and lets
the owner's SET_LIMIT (`34`) carry a thirteenth byte, the rollover budget
(D20). It drops `20` and `35`, which a 2.0 card answers `6D 00`. The page
dropped `35` itself at Build 26. Under FOXYCARD, `53` is now the card's own
change loaded (card software 1.21): the same byte as 2.0's REFRESH, two
commands, told apart only by the applet chosen.

**What this build carries.** `CardGate` chooses either applet and carries the
32 instructions of iOS's gate at Build 26 (`53` among them) to whichever was chosen. It does not keep per-version
lists: both applets are this app's, a card answers `6D 00` to an instruction it
does not have, and the 1.x entry is for the change-over only (the apps and the
cards have no users yet, so nothing needs 1.x kept). The longer SET_OWNER and
SET_LIMIT are short commands the gate already reads. The owner key's rule
(`CardOwnerGate`) reads 1.x answers only: `CardBridge` keeps which applet
answered the SELECT, hands the rule no answer of CASHUCARD's, and while
CASHUCARD is the one chosen the rule signs nothing (loads sign as before). `tools/cardsim-test.sh`
runs the bridge, the gate and `SimCardLink` against both applets in jCardSim: getfoxy/card at
`tools/cardsim.PIN` (`CardSimEndToEndTest`, the page's 1.x session) and
cashu-javacard at `tools/cardsim-2.PIN` (`CardSim2EndToEndTest`, a 2.0 card
set up, refreshed, limited, loaded and paid from, with its owner proofs signed
in the test under `CashuCard/`). There is no change a person can see: the
page is the same bytes.

**The plan.** getfoxy/iOS at Build 26 has **not** made this move: its page
still chooses FOXYCARD, signs `FoxyCard/…`, and its gate knows one applet. So
this re-pin is not v0.1.3, and `FOXY_APPLET` stays. (1) A getfoxy/iOS PR moves the page and iOS's native code to 2.0
only: `CARD_AID` CASHUCARD, the `CashuCard/` labels, the 2.0 version, REFRESH.
(2) Android re-pins `core/web` to it as **v0.1.3**, and in the same change
takes `FOXY_APPLET` out of `CardGate` (and `conformance/lib/card-host.js`),
holds `CARD_AID` and `CARD_INS` to the gate both ways again, moves the
owner's key derivation and proof prefix in `keychain/CardOwner.kt` from
`FoxyCard/owner` and `FoxyCard/` to `CashuCard/owner` and `CashuCard/` as iOS's
`NUT13.swift` does (those are native on both platforms), and drops the 1.x
cardsim run. Until then a 2.0 card does not read in Foxy on Android.

## Build 26: not on Android yet

Every iOS piece below came between Build 15 (`e35eacf`) and Build 26
(`34b338a`) and has no Android counterpart yet, except the first two rows,
built in the catch-up's network stage and kept here with what was left out. Each new action is LATER in
`contract.json`, answered by its `p1` stub (the generated `ContractStubs`), so
the page stands on Android and says, in its own words, that the thing is not
there; `conformance/test/flows-build26.test.js` runs each against iOS's table
and against a P3 host.

| iOS | What it does there | On Android today |
|---|---|---|
| `Foxy/Tor/TorReturn.swift`, `TorService.swift` (`silentAskings`, `resumed(away:leftKnown:)`, `whenUp`) | after a return from the background: new circuits asked once when three askings in a row go unanswered (`torRebuild`), Tor's network off and on when three more do; an .onion asked while Tor's control link comes back waits 10 s for it; the time away not known on a run launched in the background | **Built (P3).** `torRebuild` → `NetBridge` → `Tor.silentAskings` → `TorMachine.silentAskings`, with `tor/TorReturn.kt`'s `Rebuild` (`SIGNAL NEWNYM` on tor-android's jtorctl link, `JtorctlControl.signal`) and `Restart` (the machine's `nudge`); the count from launch on, Tor asked at most once a minute (build 4, REL-CONN-23), and idle pooled connections let go when it takes the request; `Route.onHostAnswered` for "a host answered"; `NetBridge.moneyInFlight` for money out. The return keeps `returnFindsRouteUp` (with the time since Tor was brought back) and `returnLeavesSetUpAlone` (a set-up under 15 s old still moving). A mint request to an .onion waits up to 10 s for Tor on its way (`onionWhenTorIsBack`, `Tor.whenUp`). Left out, with the reason in `TorReturn.kt`: `leftKnown` (Android never launches the activity in the background), the control-link reconnects (tor-android owns the link), `askAgain` (jtorctl's EXTENDCIRCUIT gives no id). Since build 4 the CIRC/ORCONN events are subscribed and `onDirectDeadline` is ported (REL-CONN-21) |
| `Foxy/Bridge/FoxyBridge+Delivery.swift` `handleHttpsPost` | a payment posted to a request's https address, through the route, never redirected | **Built (P3).** `NetBridge.httpsPost`: iOS's checks and words; one POST of JSON through `Route.start` on a fresh circuit label, `RouteRequest.followRedirects` false, no retry, the page's `timeout` clamped to 3..60 s. **Tor only**, where iOS honours CONTINUE WITHOUT TOR: refused with the refusal, and `RouteRequest.torOnly` keeps the route from the open connection |
| `Foxy/Network/Route.swift` (`warm`, `redirects`), `Foxy/Debug/NetDiary.swift`, `Foxy/Debug/LogRedaction.swift` | a spare circuit's connection kept 30 s for the job that takes it; a request mark for a test mint; one diary line per request; the redaction moved to a file of its own | `redirects` ported (`RouteRequest.followRedirects`, for `httpsPost`); `mintRequest`'s `warm` and `requestId` are taken and ignored (LATER: speed only, and a test mint's mark); no diary; FieldLog's redaction unchanged |
| `Foxy/Bridge/Reminder.swift` | a local notification fifteen days after Foxy was last in front, renewed on every return and every going away | `reminder` answers "Unknown action: reminder", which the page takes as no phone to ask. Android has no scheduled job today (finding 4 below); this one would need an alarm or WorkManager, with no network |
| `Foxy/Bridge/TextExport.swift` | the unclaimed tokens of a full store saved as a file through the share sheet, never the clipboard | **Built (P3, stage 3).** `PlatformBridge` `exportText` with `bridge/TextExport.kt` (iOS's checks, name and refusals, in iOS's order) and `WebHost.exportText` → `MainActivity.createDocument`: the system's save screen (`ActivityResultContracts.CreateDocument`, text/plain) instead of a share sheet; the text written UTF-8 into the one document the person made, off the main thread, nothing written before; no temporary file to remove; never the clipboard. The label is cut to 64 of the characters a name keeps (iOS has no bound); the text to iOS's 16 M characters (and the bridge's 4 M-character message bound is lower still); no second save screen until the write has ended; running out of memory is "The file could not be written.", not a crash; a save screen answered after the activity was made again writes nothing and deletes the empty document where its provider lets it |
| `Foxy/Bridge/NativeSeedBridge.swift` `handleCardOwnerApprove`, `cardOwnerAllows`, `CardMoves`, `CardLifts`; `Foxy/Keychain/NUT13.swift` `CardOwner.approval`, `question`, `Seen` | the keeper's yes, asked in the phone's own alert and with Face ID before a card is held up; every owner's signature but a load held to it; a record's refund key checked to be this phone's | **Built (P3, stage 3).** `keychain/CardOwner.kt` (`approval`, `split`, `Seen`, `limitsSeen`, `isLift`, `Lift`, `putsBack`, `matches`, `useMove`, `signsUnasked`, `question`, `isOwnerKey`), `bridge/CardOwnerGate.kt` (`allows`, `saw`, `sessionBegan`/`Ended`, the yeses, `CardKept.Files` for the moves and lifts in `noBackupFilesDir`), `SeedBridge.cardOwnerApprove` (a `PromptQueue` dialog whose yes takes no tap for 600 ms and whose buttons take no touch through another window, then `DeviceAuth.ownerApproves` on a thread of its own for the four that ask the screen lock; 50 s; one at a time; the 90 s of a yes on `SystemClock.elapsedRealtime()`, which counts sleep where `System.nanoTime()` does not; every yes dropped when the page starts loading, a reload included, as `WebHost` tells the bridge from `onPageStarted`) and `SeedBridge.cardOwnerSign` (the rule on the main thread; `SeedActions.cardOwnerSign` checks the refund key against `P2PK`). `CardBridge` tells the gate of every session and hands it every answer from the session in hand while Foxy's 1.x applet is the one chosen (protocol 2.0's answers are not read, and while it is chosen the rule signs nothing) |
| `Foxy/Bridge/FoxyBridge+Flashcard.swift` `handleCardSendMany`, `CardGate.batch` | a card's LOADs sent as batches of up to 16 | **Built (P3, stage 3).** `CardBridge.sendMany`, `CardGate.batch`/`batchAnswer`/`BATCH_MOST` |
| `Foxy/Flashcard/CardLink.swift` `interrupted` | a sheet ended by the system, Foxy put away among it, says "the session was interrupted" | still "the session was cancelled" |
| `Foxy/Flashcard/CardTapDelivery.swift` `Arrival` | on a first run, what opened Foxy (a card) kept for the end of the set-up and asked of the page (`_arrived`) | the card's tap goes to `_cardTapped` as before |
| `Foxy/Keychain/CashuID.swift`, `Foxy/Bridge/FoxyBridge+CashuID.swift`, `NostrInbox.swift` (asks of many keys, one relay, pages), `Foxy/Debug/LogRedaction.swift` | the Ecash ID: its keys from the words (several IDs, one at each index), the one-time keys' signatures, the payer's tag, the throwaway keys' base, a shop's collection; its inbox on the day's sixteen drop keys of every ID asked and the ANY WALLET keys; a restore's copies; an Ecash ID, an nprofile and a Lightning address kept out of the log | **Built (P3, Ecash ID job)**, from the iOS tree with the Ecash ID build (not yet at a pinned commit): `keychain/CashuID.kt` (the paths for every index, NUT-28's blinding, the one-time key either parity, `sign`, `signUnblinded`, `tag`, `payBase`, `listenAsks`, the drop and ANY WALLET keys; every vector of iOS's `cashu-id-vectors.json` held in `CashuIDTest`), `SeedActions`' `cashuId*` and `SeedBridge`'s checks on the seed executor (the five key actions), `bridge/CashuIdBridge.kt` (`cashuIdInboxOpen` with `ids` or the older page's `days`, `cashuIdCopiesOpen`, `cashuIdInboxClose`, and the pushes `_cashuIdArrived(body, index)`, `_cashuIdHeard`, `_cashuIdAnyHeard`, `_cashuIdCopy`), `nostr/IdInbox.kt` (REQs of 48 keys at one relay picked at random, 16 open at a time, moving on at a failure, a CLOSED, an early NOTICE or 30 s of silence; the ANY WALLET keys at every relay; pages of 500 back to `since`, eight at most), and FieldLog's redaction of `foxyid1…`, `nprofile1…` and Lightning addresses. Every inbox ends when Foxy is put away and when the page goes. `cashuIdShop` is gone, from the page and from iOS, at the pin. Not run on a phone (DEVICE-TESTS.md, "The Ecash ID") |
| `Foxy/Bridge/FoxyBridge+Till.swift` | the till: a Nostr key per cashier code kept in the Keychain for the code's life, its inbox, a cashier's payment pushed | `tillKeyMake` answers "A key for the cashier code could not be made.", `tillInboxOpen` "0", the others "ok" |
| `Foxy/Bridge/FoxyBridge+Tap.swift` `shaken`; `Foxy/Bluetooth/TapLink.swift`, `TapProtocol.swift` (`TapPlace`, `TapOutbox`) | a shake off the receive screen asks about the logs (`_shaken`); a receiver gives its place back to a payer who said nothing; a write batch taken only from the holder; the near threshold -35 dBm | none of these; Android's threshold stays -33 dBm until it is tuned on two phones |
| `Foxy/Bridge/NativeSeedBridge.swift` `handleSeedMigrate` | an older page's words saved as the seed only after the alert and Face ID | `seedMigrate` writes with no question |
| `Foxy/Nostr/NostrDelivery.swift` | answers at the first relay that takes a payment | the three fallbacks are Android's too since this re-pin; it still waits for every relay |
| `Foxy/Network/OnionInbox.swift` `InboxPlaces` | 32 connections at most, 5 s for a request line, the oldest silent one let go | Android's own limit |
| `Foxy/WebStore/WebStore.swift`, `WebSchemeHandler.swift`; `FoxyWebView.swift` (`openStore`, `checkStore`) | the page served at `foxy-app://wallet/index.html` and its store checked before it runs | the origin move is not needed; the native store that came after it is built and wired in `webstore/`, awake and native-only from Build 27 ("Storage" below) |
| `Foxy/FoxyWebView.swift` `keyboardMoving` | how much of the page the keyboard covers (`__foxyKeyboard`), because iOS's web view is not resized for it | the activity is `adjustResize`; whether the page also needs the push is open |
| `Foxy/FoxyWebView.swift` (`-FoxyRequestIdHosts`, `-FoxyFirstDepth`), `Foxy/Keychain/RetiredKeys.swift`, the install marker written before anything is removed | debug launch arguments; three keys of a dropped feature removed; a reinstall check that never removes a seed on a full disk | nothing: Android's debug builds have no such arguments, never had the dropped feature's keys, and need no install marker (the Keystore and app data go with the app) |
| `Foxy/Network/OrbotLink.swift` | an Orbot key from the clipboard held until Orbot confirms it | LATER, as all of Orbot |

### Storage

iOS moved the page from a `file://` URL to `foxy-app://wallet` because its web
view keys a page's localStorage by origin and by a folder name salted from a
file it can lose, and a wallet came up empty after an install when the salt
was unreadable at launch. iOS now checks the store before the page runs and
protects the salt only until the first unlock (`WebStore.swift`,
`protectWebStore`). Android's WebView is not that: the page is served at one
fixed origin, `https://appassets.androidplatform.net` (`WebViewAssetLoader`), so
its storage key never moves with the app's files, and the WebView's data is
app-private and credential-encrypted, readable only after the first unlock,
which an activity in front always is. What Android does need, and does not
have, is iOS's other lesson from Build 26: a store that is full. The page
reports it (`onStorageFull`) and offers the unclaimed tokens through
`exportText`, built in stage 3 of the catch-up: the person saves them as a file
where they choose (the system's save screen).

The native store (iOS `Foxy/WebStore/NativeStore.swift`, `StoreStages.swift`,
`StoreLaunch.swift`, `StoreGate.swift`, `StoreStop.swift`) is built and wired
in `webstore/`: the file `noBackupFilesDir/FoxyStore/wallet.sqlite` on the
platform's own SQLite, its three stages behind `StoreStages.BUILD` (1, as iOS
ships), the launch's decisions, the gate on the bridge, and the stop screen.

- **Awake and native-only from Build 27.** The page of ca41d6c9 cannot run
  without its store: with the app's bridge and no store given, its store
  object refuses to start. So this build wakes the store (`StoreHost.WAKES`)
  for the page that asks (`BuildConfig.PAGE_ASKS_STORE`), and its launch is
  native-only (`StoreStages.NATIVE_ONLY`, `StoreLaunch.afterCheckNative`,
  `StoreStages.decideNativeOnly`): mode 3, the file the wallet's only store.
  On the first launch the WebView's old store, read by the export script in
  the check page, is brought into the new file whole, in the one write that
  makes it the wallet (`reached` 3, `broughtFrom` its print), and is never
  written again. iOS instead stops when an older version's store holds money and
  checks leftovers with each mint; Android's keeper chose an automatic bring-in,
  never a stop (2026-11-12). A launch that must bring the old store in and
  cannot read it waits and, the third time, says it cannot open: never an empty
  file over money. Words an older install kept in the page stop the bring-in.
  An old store written after the bring-in, holding money, stops the launch
  (`twoWallets`): an older build ran on the phone since. The staged rules
  (`StoreStages.decide`, modes 1 and 2) are kept for their tests and run on no
  launch (`StoreNativeOnlyTest`, `StoreAwakeTest`;
  `conformance/test/store-native.test.js`, which also starts the pinned page over
  the file the bring-in makes from a wallet the Build 26 page funded).
- **The launch** (`webstore/StoreHost.kt`, iOS `FoxyWebView.swift` `openStore`).
  A blank check page is loaded first, at the wallet's own address (the one
  URL a WebView of Foxy's ever loads), answered from memory instead of the
  wallet's page while the launch needs it.
  Nothing native can read the WebView's localStorage, so on the launch's own
  thread the file is opened and the old store read and written with iOS's own
  scripts, run in that page by `evaluateJavascript` (`webstore/OldStore.kt`;
  each answer comes back as one JSON string, so a lone surrogate in a value
  crosses as its escape). Then the page loads with its mode script at document
  start and `.store.js` armed for one request from `shouldInterceptRequest`; or
  the launch runs again; or the stop screen shows its one button (CHECK or
  START EMPTY, `webstore/StoreStop.kt`, `web/StoreStopView.kt`). The main
  thread never waits; the launch's thread waits for it at most 20 s for the
  check page and 30 s for a script, and the request thread at most 30 s for
  `.store.js`; each limit ends in a refusal the launch already handles. The
  file's open has 5 s on a phone whose old store is the truth (no hint of 2 or
  more), then the session runs on the old store with no copy; a phone whose
  file is, or may be, the truth waits for it up to 60 s. At stage 1 no file is
  made with less than 64 MB free. A file or a hint at a stage past 3 is a
  newer build's: its own stop, with no button and nothing changed. A stage 1
  copy that holds money while the old store holds none is set aside and kept,
  unless ERASE ran since the last comparison. An old store back without its
  tombstone that holds money or history the file lacks stops the launch with
  both kept. With no seed on the phone and no note, a tagged file's seed is
  "different". The record of words moved to the phone
  (`foxy.seed.v1.toPhone`) is not words.
- **The gate** (`webstore/StoreGate.kt`, `StoreLink.kt`): `storePut` and the
  pushes, BRIDGE.md "The native store".
- **The seed.** A note beside the vault's files, `foxy.store.seedtag` in
  `noBackupFilesDir`, holds the tag of the seed (the first 8 bytes of SHA-256
  over one public key) and a stamp of the seed files (each file's inode and
  modification time from the platform's stat), written with every seed file
  this build writes or deletes, the store awake or asleep (`FoxyServices.seedTag`;
  the counter actions read the seed's tag from it, docs/SEED-ADOPT-ORDER.md).
  The seed actions tell it of every seed read, made, replaced or deleted; once
  the store wakes, they reach the store too (a read refused in the same step
  when the file, the wallet's truth, was made under another seed). iOS keeps
  the same note in its keychain (`StoreSeedTag.swift`).
- **Backups.** The folder, the note and the launch's notes (the shared
  preferences file `foxy.store`) are app-private and excluded from every cloud
  backup and device transfer (`res/xml/data_extraction_rules.xml`).
- **Durable** means what iOS's file means. One connection, opened with
  `OPEN_READWRITE`, `CREATE_IF_NECESSARY` and `NO_LOCALIZED_COLLATORS` and
  never with `ENABLE_WRITE_AHEAD_LOGGING`, then `locking_mode=EXCLUSIVE`,
  `journal_mode=WAL`, `synchronous=FULL`, `secure_delete=ON`,
  `journal_size_limit=4194304`, `temp_store=MEMORY`, `wal_autocheckpoint=0`.
  A commit returns only once the log is written and fsynced; a power cut or a
  kill loses at most the transaction being written, whole. The platform sets
  its own default journal and sync mode at open before ours (in the API 37
  sources: `SQLiteConnection.setJournalFromConfiguration` with
  `db_default_journal_mode`, then `setSyncModeFromConfiguration`); leaving WAL
  for that mode folds the log into the file first, so nothing committed is
  lost, and ours then win. `SqliteDiskTest` asserts the three after open and
  after a reopen.

## Build 27 (iOS ca41d6c9): the Cashu Card 2.3 and the file alone

| iOS | Android | State |
|---|---|---|
| `CardOwner` in `NUT13.swift`: "CashuCard/owner", "CashuCard/" + label; refresh; set-limit's 13/17/18 bytes; set-owner with its anchor and c check; a yes's numbers, unit and rate; `held`, pegs, `rateKept`, `settingsKept` | `keychain/CardOwner.kt` | ported rule for rule; `CardOwnerLimitsTest`, `CardOwnerTest`, `CardOwnerApprovalTest` |
| `CardOwnerC.swift`, `SeedActions.cardOwnerC`, `handleCardOwnerC` | `keychain/CardOwnerC.kt`, `SeedActions.cardOwnerC`, `SeedBridge.cardOwnerC` | ported; held to the card program's vector (`CardOwnerCTest`) |
| `CardSecrets.swift` (keychain, this device only) | `bridge/CardSecrets.kt`, a sealed file per card in noBackupFilesDir under its own Keystore key | ported; the sealed file itself unproven off a phone |
| `cardSaw`: 6200 grant, the rate, the owner, the budget and switch, SET_LIMIT_PIN pegs, a reset lets the set-up and peg go; `CardPegs` | `bridge/CardOwnerGate.kt` (`foxy.card.pegs.json`) | ported (`CardOwnerGateTest`) |
| `CardGate.swift`: CASHUCARD alone, `chosen` (02 03 and later, and since iOS 34c5ee64 software 3.0: 03 at any minor, `majorThree`), 36 instructions (the same for 2.3 and 3.0), KEYSET_KEYS batches, `endMarks` | `flashcard/CardGate.kt` (`MAJOR_THREE`), `bridge/CardBridge.kt`; `CardGateVersionTest` (iOS `CardGateVersionTests`), `CardGate30ReplayTest` (the 3.0 recording, the shared vectors, the 2.3 flows' commands); conformance `lib/card-host.js` | ported; the radio unproven; the page that speaks 3.0 comes with the re-pin |
| `armAfter`, `pausedAfterNo`: every card question | `SeedBridge.cardOwnerApprove` | ported |
| `StoreLaunch.swift` native-only, the old store read from its files, leftovers checked with mints | `webstore/StoreLaunch.kt` `afterCheckNative`, `StoreStages.decideNativeOnly` | Android's own: the WebView's store is read in the check page and brought in whole (see "Differences") |

## iOS d7a00a41 (one commit on Build 27)

| iOS | Android | State |
|---|---|---|
| the page: card set-up secret check, no-PIN change tap, exact payments, another mint's card load, block header floor, OBP design, menu rings, till cashier code with another key | `core/web` at d7a00a41 | carried byte for byte; conformance 101/101 |
| `CardOwner.rateAgreed`, `Peg.rate`, `CardPegs.keep(card:rate:)` (set-up's rate, a yes's rate, the first owner's read) | `keychain/CardOwner.kt`, `bridge/CardOwnerGate.kt` | ported, then moved to the keeper's "10% everywhere" (2026-11-19, ahead of iOS's b19/rate10): every limit signed that carries a rate within 10% of the agreed rate, lifts, put-backs and a yes with no rate included; the agreed rate also taken when the card's key comes after its rate; `CardOwnerLimitsTest`, `CardOwnerGateTest`, `CardRateWalkTest`; closes the Android red team's N1 and, on Android, the iOS red team's F1 |
| `CardTag.swift`, `CardTapDelivery` routes, `CardSecrets.forTag` | `flashcard/RotatingTag.kt` (the NFC `CardTag` interface already had the name), `CardTapDelivery`, `CardTapRoute.TAG_EXTRA`, `CardSecrets.forTag` | ported (`RotatingTagTest`, `CardSecretsTest`); no first-run arrival on Android |
| `FieldLog.keepInTesting`, the banner's build kind and date, "page hash" kept | `debug/FieldLog.kt` | ported; Tor's circuit-line folding not ported (Android writes no such lines) |
| `BetaReports` (`betaStep`, `betaReports`) | the contract's LATER stubs ("dropped", not a beta) | not ported: no Android build is a beta |
| `SeedVault.describe` for three more keychain statuses | none | iOS keychain codes only |
| Tor 0.4.9.17 | tor-android 0.4.9.17 (b1bde18) | done before this |
| `StoreStages.decide`'s damaged rules | `StoreStages.decideNativeOnly` | the red team's N2: a damaged file whose stage cannot be read, and a good one under the hint, stop as on iOS |
| START EMPTY keeps the on-chain address records (ca561957) | `webstore/OnchainCarry.kt`, `StoreLaunch.startEmpty` | ported, and the file's own records carried too (Android's file is the only place addresses made after the bring-in live) |

## iOS b19/integrate (4c4be9c7: main d7a00a41 and the reviewed fix round)

| iOS (branch, commit) | Android | State |
|---|---|---|
| the page: Ecash ID rename (`ecashid1`), store-only sorting, till fixes, the 10% rate, Drop Off (switch off), card app fixes, money fixes | `core/web` at 4c4be9c7 | carried byte for byte; conformance 101/101 + coverage |
| b19/money: `seedAdopt {counters, reach}` checked (`seedAdoptCountersCheck`: an object of at most 4,096, 00/01 ids, safe integers; one per slot, the 256 highest), `RestoreWindow.countersBySlot`, `adoptedCounters(_:proved:)` (1a896855, f913e3e6, 78f609a6, d80131c6) | `SeedBridge.seedAdoptCountersCheck`, `RestoreWindow.kt`, `SeedActions.adopt` | ported (`SeedAdoptCountersTest`, `SeedBridgeP3Test`, `MoneyVectorsTest` on iOS's own vectors) |
| b19/money: the reach file `foxy-reach.json` (`raiseReach` to proved ends capped at the served end, `dropReach` empties a file it cannot delete), `counterSnapshot`'s `reach`, the saved seed's RESTORE window at max(counter, reach) + 1,000 | `CounterStore.reach/reachAll/raiseReach`, `SeedActions.counterSnapshot`, `restoreSecrets` | ported (`SeedAdoptCountersTest`) |
| adopt's set-aside fallback: old counters that cannot be set aside are deleted (`CounterStore.discard`), refused only when neither works (fbce6483, before d7a00a41, not ported then) | `SeedEnvironment.setCountersAside`, `CounterStore.discard` | ported |
| b19/cardapp: no limit signed on a card's "no owner"; a lift alone said once (1a7de815) | `CardOwner.signsUnasked`, `CardOwner.question`; the gate model in `conformance/lib/card-gate.js` | ported; `card-gate-flows.json` recopied at 4c4be9c7 |
| b19/rate10 (6060463c, f54e2b2a) | `CardOwner.kt`, `CardOwnerGate.kt` | already ported (b7a02c6, 083c073); the rate vectors unchanged |
| b18/delivery: `cardMailLook`, `_cardMail` (FoxyBridge+CardMail.swift); NostrInbox's `until`, `relaysWanted`, cut REQs, the first page's one second stepped over | `bridge/CardMailBridge.kt`, `nostr/IdInbox.kt` | ported; asked by the page only with its Drop Off switch on, off as on iOS (`CardMailBridgeTest`, `IdInboxTest`) |
| b19/till: NostrInbox's seen list let go oldest first | `IdInbox.kt`, `NostrInbox.kt` | ported (`NostrInboxTest`) |
| b19/till: one inbox for forty cashier codes, stable fillers, `Remembered`, the event budget, `onPaymentTo` | none | not ported: the till's four actions are LATER on Android |
| b19/store: LEAVE IT THERE, the leftovers check with mints, Build 26's rows, an on-chain address made on a trip back brought in as a round | none | not ported: Android brings the old store in whole and never stops on leftovers (the keeper, 2026-11-12) |
| b19/store: the hint beside the file written again where an earlier write did not land | `NativeStore.writeHint`, `StoreLaunch` (native only) | ported (`StoreNativeOnlyTest`) |
| b19/ecash-id: the two refusals say "Ecash ID" | `SeedActions.NOT_LOCKED`, `NOT_A_PAYMENT` | ported (`CashuIDTest` reads the page's rule) |

## iOS main 2dd2b216 (first run, card speed, cashu-ts 4.13.1, seed order)

| iOS (branch, commit) | Android | State |
|---|---|---|
| the page: the opening screen "Foxy is in beta.", Terms and Privacy in the app (`Web/foxy-legal.js`), Foxy's Bluetooth question at the first RECEIVE or SEND, the card's PIN tap reading and proving in one tap, cashu-ts 4.13.1, the restore's marking of old proofs (MONEY.md §6) | `core/web` at 2dd2b216 | carried byte for byte; conformance 109/109 |
| b19/first-run: `window.__foxyLaunch {beta, betaSeen, bluetooth}`, frozen, before any page script (FoxyWebView.swift `launchFacts`) | `web/LaunchFacts.kt`, added by `WebHost` with the other document-start scripts | ported. `beta` is `BuildConfig.BETA`, false (no TestFlight; the build refuses `-Pfoxy.beta=true` until beta reports are ported, `betaReports` being the contract's stub that says `beta: false`), so no reports paragraph and no "seen". `bluetooth`: restricted with no adapter; allowed on Foxy's yes or an existing grant (API 31+); denied after a system refusal; else notDetermined |
| b19/first-run: `bluetoothAsk` at the first RECEIVE or SEND | `TapBridge.bluetoothAsk`, `TapBluetooth.consent`/`consented` (`AndroidTapBluetooth`: `bluetoothApproved` in its preferences) | ported, and REJECT held harder than on iOS: with no yes and no grant from before, the receiver and the payer start no radio and put up no system question, and say `denied`; the page's TAP then shows BLUETOOTH NOT ALLOWED, whose OPEN SETTINGS is taken as the yes (`TapBridge.consentFromPress`: the system's question, not the settings page); a grant made in Android's settings starts what waited when Foxy is back (`TapBridge.back`). iOS cannot hold it: its own question comes the first time Bluetooth starts |
| ae73065e: beta reports' collector onion | none | not ported: no beta reports on Android (`docs/NEXT-PIN.md`) |
| b19/card-speed: `cardTimes` (CardTimes.swift; `timed` on the links) | `flashcard/CardTimes.kt`, `CardBridge.times`, `CardLink.timed` (NfcCardLink on its io thread, SimCardLink) | ported; a debug build times, a release build answers `off` and sets no measure |
| iOS 94ad8e11: the card sheet's one line in a test build (SheetClock.swift, wired into `NFCCardLink`: shown, card felt, last answer, the tick, gone) | `flashcard/SheetClock.kt`, `NfcCardLink(clocked = BuildConfig.DEBUG)`, `CardSheet.whenGone` (CardSheetView after its hold); `SheetClockTest` | ported. Android's moments: shown = reader mode on (`enableReaderMode` returned) with Foxy's own sheet already drawn, since Android has no system sheet to slide up (iOS: `tagReaderSessionDidBecomeActive`), so it is near 0 ms; card felt = `onTagDiscovered`, before the IsoDep connect (iOS: after `connect`); last answer = each `transceive` returned on the io thread; the tick = `cardEnd`; gone = Foxy's sheet removed after its 1.2 s tick or 2.4 s reason (iOS: `didInvalidateWithError`). The simulator link (CardSim) writes no line, as iOS's SimCardLink |
| FieldLog.swift `keepPrefixes`: `[foxy] network:` and `[foxy] app:` kept across a relaunch in every build | `debug/FieldLog.kt` | ported (Android writes `network:` lines from NetworkKind; no `app:` line yet) |
| b19/card-speed: the owner's c begun at the PIN key (`cardOwnerCAhead`), BEGIN P1 = 3 in the no-PIN tap, one more BEGIN/3 on the re-key path | `cardOwnerC` as before; `CardGate` (the instruction, not its P1) | nothing native to change: the early c is the page asking `cardOwnerC` sooner, used only where the card key, PIN key and signature are the same; the gate carries any P1 of an allowed instruction, as iOS's |
| b19/cashu-ts: 4.13.1 | `core/web/cashu-ts.js` | carried; no native reader of mint answers to change (`mintRequest` hands `"status\nbody"` through untouched) |
| b20/seed-order (rounds 1 to 3): the record of the files, tagged set-asides, bring-back, parked reach, settle first, ERASE never refused, the "replaced, but" answers, `adoptBeforeWrite` | `keychain/CounterStore.kt`, `SeedActions.kt`, `SeedVault.UNKNOWN_OUTCOME`, `SeedBridge.ADOPT_STOPPED`; docs/SEED-ADOPT-ORDER.md | ported exactly (iOS's doc, "What Android must change to match"); `SeedAdoptOrderTest` (42), `SeedOrderSweepTest` (pairs; triples with `-Pfoxy.sweep=triples`) |
| 46263506: `countersBySlot` ties and `raiseReach` at the cap in id order, as Android | `RestoreWindow`, `CounterStore.raiseReach` (unchanged) | `fixtures/money-ties.json` replayed in `MoneyVectorsTest` |
| 39cbd8e2: Drop Off's words after the store settles | page only | carried |
| BridgeTests: the page going closes a card's box and the Ecash ID inboxes | `FoxyBridge.pageGone` | already so (493f87b) |

## iOS b22/ecash-ids (271896e6, 1761fd6b): the Ecash ID's inbox, native half only

| iOS (branch, commit) | Android | State |
|---|---|---|
| NostrInbox `init(asks:)` builds only the REQs that go at once (`mostOpen`, 16), each other one's keys when it is about to go (`built`), the held copies wiped at close | `nostr/IdInbox.kt` (`build`, `reqKeys`, `built`, `unbuilt`) | ported: 2,816 REQs made in 0.03 s on the JVM, 1.76 s before (`IdInboxTest.aListenOfThousandsOfReqsBuildsOnlyTheOnesThatGo`) |
| a relay's CLOSED for a REQ the inbox closed itself, or for one this relay was not sent, and a NOTICE naming one it closed or within 10 s of its last CLOSE there, keep the relay | `IdInbox.took`, `noticeAnswersClose`, `CLOSE_ANSWER_MS` | ported (`theRelaysAnswerToOurOwnCloseKeepsTheRelay`) |
| a REQ whose keys cannot be made goes as filler alone, its end hears nobody, and the listen answers 0 (`everyAskAsked`) | `IdInbox.everyAskAsked`, `CashuIdBridge.listen` | ported (`aReqWhoseKeysCannotBeMadeHearsNobody`) |
| no unwiped copy of ID 0's delivery secret | `CashuIdBridge.readKeys` | already read in place; the drop secrets made before a failing one are now wiped too |
| the page's half (copy timing, the cap's order, ECASH-ID.md) | `core/web` | carried at the build-2 pin (c5754036) |

## iOS build 2 (main c5754036): the pin

| iOS (branch, commit) | Android | State |
|---|---|---|
| the page: card 3.0 and 3.1, the load in two taps and the pickup order (no card held while the mint is asked), NOT ON THE CARD YET, the tap animations, several Ecash IDs and their HISTORY, mint codes | `core/web` at c5754036 | carried; the page asks exactly the contract's actions, and its one new push, `_cashuIdHeard`, was built ahead (`CashuIdBridge`) |
| 09536b0b: the card sheet's line written once for every sheet (`SheetClock.take`), the link kept until iOS says the sheet has gone and "gone not seen" after 6 s, the line of a sheet replaced by a new one written first | `SheetClock.take(seen)`, `NfcCardLink.KEPT_MS` (6 s: written "gone not seen" when Foxy's sheet never says it has gone, its view thrown away with the activity before its hold ended), `begin` writing an unended sheet's line "a new sheet opened"; `SheetClockTest` | ported. Android's link is not let go under its sheet as iOS's was (the line's clock is handed to `CardSheet.whenGone`), so the hole iOS fixed was the sheet view going without its hold ending, not the link |
| 09536b0b: `NFCCardLink.sessionOpen` is the link whose sheet is up (the app-switcher cover) | none | nothing to port: Android has no app-switcher cover tied to the card sheet (`FLAG_SECURE` on the window) |
| the card software 3.1 recording (`tests/fixtures/flashcard-transcript-31.json`) | `CardGate30ReplayTest` | its SELECT answer 03 01 chosen, every command one of the 36 but the card repository's own test commands, every GET_INFO one of the owner key's lengths |

## iOS build 2.1 (b28/build2 69108290): the pin, and the red team of 2026-11-22

| iOS (branch, commit) | Android | State |
|---|---|---|
| the page at 69108290 (the till, units, split bills, card screens, the lock's inert content) | `core/web` at 69108290 | carried; no action or push added or removed |
| `DeliveryRules.swift` (ecc4d0c3, NET-H2): `httpsPost` asks HostApprovals first; `onionPost` one payment's shape; `nostrSend` the page's largest | `bridge/DeliveryRules.kt`; `NetBridge.httpsPost` (`postPayment` after the dialog, Tor checked again); `DeliveryBridge.onionPost`, `nostrSend` | ported |
| `CardOwner.seenAfterSelect`, `pegsAtSetUp(seen:pegs:)`, `loadSigns`, `repegged` (no peg of 0), reset's yes and question (51ad6121, 64b732e3) | `keychain/CardOwner.kt`; `CardOwnerGate.selected`, `loadSigns`, `pageGone`; `CardBridge.send`, `pageGone`; `SeedBridge.cardOwnerSign` | ported |
| `FoxyBridge.closeForBackground`, `PromptQueue.cancelAll`, `QRScannerViewController.cancelForBackground` (a7cf8426) | `PromptQueue.cancelAll` from `WebHost.letGo`; `ScannerActivity.onStop`; `PlatformBridge.letGo` | ported, but for the share and export sheets, which are other apps' screens on Android (NEXT-PIN.md) |
| `TorReturn.secondsAway`, `pageAway`, `coverOffAtOnce` (9c913786, 47cc2b16, LOCK-C1) | `PutAway.pageAway`, `SystemClock.elapsedRealtime()` | ported; no return cover on Android |
| `Route.clearPathProblem` (67acc35c); Tor's sessions ephemeral (7747850a) | `Route.clearPathProblem` in `Route.start`; a TLS context per circuit label (`RouteHttp.Circuit.tls`) | ported |
| WebStore `byEntry`/`offList`, Leftovers' versioned carry, StoreLaunch `carriedOwed` (b492ee6c to 25d0263a) | none | nothing to match: Android brings the old store in whole ("Storage" above) |

## Decisions still open for the architect

1. **Per-job Tor circuits from OkHttp.** iOS passes the circuit label as the
   SOCKS5 username. Java's SOCKS client reads credentials from the process-wide
   `java.net.Authenticator`, which is not per request. **Decided and built
   (ENG-648):** a SOCKS5 `SocketFactory` of Foxy's (`network/Socks5SocketFactory.kt`:
   domain-name CONNECT, username = password = label, 127.0.0.1 by its bytes)
   and a `Dns` that never resolves, one factory and one connection pool per
   label (OkHttp's `Address` does not compare socket factories). Tested against
   a fake SOCKS server that records ATYP 0x03 and the exact name
   (`Socks5SocketFactoryTest`, `RouteClientTest`; ROUTE.md §5).
2. **`setBlockNetworkLoads(true)` with `WebViewAssetLoader`.** Checked on a
   device in P1 (ENG-647, 2026-10-11, Pixel 8 Pro, API 37, the debug build):
   with `setBlockNetworkLoads(true)`, the dead-end proxy (`127.0.0.1:9`, no
   direct fallback, implicit loopback bypass removed) and no `INTERNET`
   permission, the asset loader still serves every file of the page, and the
   unmodified page boots to CANNOT CONNECT TO TOR (`PageBootTest`); the iOS
   net-block set (fetch, WebSocket, preconnect, DNS prefetch, prefetch, `<img>`,
   beacon, a Worker's fetch) reaches nothing (`NetBlockTest`, against a loopback
   listener in the test package's own process). **Decided: kept as the second
   wall.** Found on the way: `addDocumentStartJavaScript` does not reach a
   same-origin `about:blank` or `srcdoc` frame, where WKWebView's
   all-frames user scripts do, so the `noWebRTC` script carries the removal into
   each child frame itself (`web/Scripts.kt`; `PageBootTest` checks a blank frame
   reached through `contentWindow`, through `window[n]` straight after the
   append, and one frame further down). Since 2026-12-04 (the keeper's d6, A)
   Android also has iOS's stricter rule, no frames at all (`Scripts.noFrames`,
   first in every frame; SECURITY-INVARIANTS S17a), so the page can no longer
   make the frames those checks made; the frame guards stay as the second
   layer. The intro video with the network
   blocked is a manual check (`docs/DEVICE-TESTS.md`).
3. **Orbot on Android.** Different API and VPN model from iOS. **Decided
   (ENG-648): not in P2.** Orbot is reported as `none`; `orbotRefresh` and
   `orbotAccess` are LATER in `contract.json` and keep answering their stubs.
   Under Orbot's VPN, Foxy's own Tor runs inside it: Tor over Tor, slower, no
   leak.
4. **`pasteStart`.** **Decided (ENG-649):** a see-through native button over the
   page's rect, as iOS lays its paste control, with the same rectangle checks;
   the clipboard is read only in its tap. **Gone with iOS 36b8a82b (build 4):**
   every PASTE reads through `clipboard`, guarded by `ClipboardAsk`
   (`ClipboardSensitiveTest`, `ClipboardAskTest`).
5. **Screen capture.** `FLAG_SECURE` always; `captured` answers `"no"`;
   `_screenshot` from `Activity.ScreenCaptureCallback` on API 34+ only (built
   in ENG-649, `DETECT_SCREEN_CAPTURE`).
6. **Clipboard sync.** Android has no device-only flag like iOS's `.localOnly`;
   some vendors sync the clipboard across devices. `EXTRA_IS_SENSITIVE` keeps a
   copy out of previews and keyboard suggestions; the 120 s clear is Foxy's own.
7. **The phone's font size and display size (ENG-661).** Android's WebView
   scales page text by the system font scale (`WebSettings.textZoom` starts at
   fontScale × 100); WKWebView does not apply Dynamic Type to the page, so the
   pinned page's fixed-size buttons were only ever laid out at 100 %. At
   font_scale 1.3 the backup sheet's button text overflowed its buttons.
   **Decided: `textZoom = 100`** (`WebHost.PAGE_TEXT_ZOOM`, `TextZoomTest`),
   the page laid out as on iOS. The trade-off: a person who raised the font
   size for legibility gets no larger text in the page, as on iOS today; the
   native screens (SHOW WORDS, ENTER WORDS, the dialogs) still follow it, and
   pinch zoom is not offered by the page. Larger text in the page would be an
   upstream change (a large-text mode in `core/web` whose layout holds it),
   not a host setting. Display size is left alone: it changes the density, and
   a CSS px is one dp, so it narrows the page's viewport as iOS's Display Zoom
   does (the Pixel 8 Pro's 1344 px are 448 CSS px at 480 dpi and about 395 at
   544, inside the widths the page meets on iPhones, 375 to 440); on a phone
   whose largest display size takes the width below 375 CSS px the page lays
   out narrower than on any iPhone. Checked by arithmetic here; the look on a
   phone is DEVICE-TESTS' P3 check 9.

## The seven High audit findings, closed by design

An audit of an earlier iOS build (2026-09) raised seven High findings. Each is
closed on Android by construction, not by a later fix:

1. **The seed and proofs went into backups.** Android: `android:allowBackup="false"`,
   `android:fullBackupContent="false"` (API 28-30) and
   `android:dataExtractionRules` excluding every domain for both `cloud-backup`
   and `device-transfer` (API 31+); the seed ciphertext, counters, P2PK index,
   host approvals and Tor state live in `noBackupFilesDir`; the WebView's
   storage is app-private and covered by the same rules; Keystore keys never
   leave the device. Proved by a manifest test and an instrumented
   `bmgr backupnow` check (SECURITY-INVARIANTS.md S1).
2. **A Lightning-address invoice was paid without checking its amount.** This
   is the JS core's, and it is **already fixed at 5581c96** (and still at 8df0bb1): `payLnurl`
   refuses an invoice whose amount is not exactly the one asked, to the
   millisat, and one whose description hash does not match the metadata
   (`Web/foxy-wallet.js:41997-42022`; iOS REVIEW.md row 64, `tests/run.js`).
   Android ships that code byte for byte (`tools/verify-core.sh`).
3. **A failed Tor check left traffic flowing.** Android: there is no page-side
   switch to forget; `Route.available` is false unless Tor is running or the
   person said yes in a native dialog, and every native request goes through
   `Route` (ROUTE.md §2, §5). When Tor fails, nothing has a route; nothing
   falls back to direct. Conformance proves the page asks for nothing that
   needs a route while Tor is connecting or failed (`flows-p1-p2.test.js`).
4. **Background pollers and the NUT-17 socket were not gated.** At 5581c96 (and 8df0bb1) the
   page opens no socket (`Web/foxy-wallet.js:39966`) and its sweeps check
   `routeOpen()` first (`Web/foxy-wallet.js:40273`); and native refuses every
   request without a route, shuts the door while the app is put away, and runs
   no background job. Android adds no `WorkManager`, alarm or foreground service.
5. **Native price, chart and Tor-check requests had no tunnel precondition.**
   Android has one HTTP client, inside `Route`, and a CI check that fails the
   build on any other (ROUTE.md §5). The Tor check exists only in debug builds.
6. **Tokens were copied to the general pasteboard with no expiry.** Android:
   `copy` with `sensitive: true` sets `ClipDescription.EXTRA_IS_SENSITIVE`
   and clears the clipboard after 120 s if it still holds Foxy's copy
   (`ClipboardManager.clearPrimaryClip`, API 28+).
7. **No navigation policy.** Android: `shouldOverrideUrlLoading` denies every
   navigation, no new windows, and only the asset origin is served
   (ROUTE.md §4).
