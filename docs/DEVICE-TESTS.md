# DEVICE-TESTS.md: what is checked on a phone, by hand or by instrumentation

Some of the host's claims (`SECURITY-INVARIANTS.md`) can only be shown on a real
phone. This is the list: the instrumented tests that run on one, the checks a
person makes by hand, the P2 device exit, and the P2 leak test (on an emulator,
where every packet can be captured). CI builds the debug APK and the test APK
but has no phone, so none of this runs there; each pull request says which of
these it ran, on which phone, and what each answered.

## Real money

Android is tested on **real mints with real ecash** (the person's decision,
2026-10-12, ENG-662). testnut.cashu.space (fake money) is no longer the test
mint. The default is the page's own default mint,
`https://mint.minibits.cash/Bitcoin`. Every mint or melt in this document moves
real sats, so these rules hold for every leg, by hand or scripted:

1. **The person's explicit go, every run.** No real-money leg runs without the
   person saying go for that run. `DeviceExitTest` refuses without
   `-e realMoney yes`, and `tools/leak-test.sh` without `REAL_MONEY=yes`. No
   agent runs a real-money leg: the person and the architect do.
2. **Small amounts: 100 sats or less a leg by default.** A leg names its cap
   (`-e maxSats <n>`, `MAX_SATS=<n>`) and anything above it is refused. A cap
   above 100 needs the person to raise it by name for that run
   (`-e overDefaultCap yes`, `OVER_DEFAULT_CAP=yes`).
3. **The person pays the mint quotes from their own wallet.** The leg prints
   the mint's invoice (in `am instrument`'s output and logcat tag `foxy-exit`,
   or on the leak test's stderr), waits for it to be paid (`payTimeoutSeconds`,
   default 600) and stops, melting nothing, if it is not. On a phone the
   quote stays in Foxy; on the leak test's emulator, which is wiped on every
   start, the run leaves the emulator running instead (see "Leftover sats"
   under the leak test).
4. **Melts pay only an invoice the person supplies** from their own wallet
   (`-e invoice <bolt11>`, `INVOICE=<bolt11>`). It is read before anything
   starts: a mainnet BOLT11 with an amount, a whole number of sats, at most the
   cap, and leaving room under the amount minted for the mint's Lightning fee
   reserve (Foxy's melt owes the amount and the reserve): the invoice plus 2
   sats, or plus 1% of the amount minted rounded up when that is more, is at
   most the amount minted. 64 sats minted pays an invoice of at most 62.
   Anything else is refused.
5. **No fake invoices on real mints.** `tools/fake-invoice.js` makes an invoice
   that pays no one: it is for the scanner check below (scanned, never paid)
   and the tools' own tests, never a melt.

The rules are code as well as words: `RealMoney`
(`app/src/sharedTest/java/io/islandbitcoin/foxy/RealMoney.kt`, tested on the
JVM by `RealMoneyTest`, applied by `DeviceExitTest`) and `tools/real-money.js`
(tested by `tools/real-money.test.js`, applied by `tools/leak-test.sh`).

The rest of the instrumented suite moves no money: `TorRouteTest` reads the
real mint's `GET /v1/info` (its description) over Tor, nothing else.

## The package name

Debug and release builds install as `io.islandbitcoin.getfoxy`, the Google Play
app's package (ENG-680), and the test APK as `io.islandbitcoin.getfoxy.test`.
Class names keep the Kotlin namespace, so an explicit component is
`io.islandbitcoin.getfoxy/io.islandbitcoin.foxy.MainActivity` (the short
`/.MainActivity` would look for `io.islandbitcoin.getfoxy.MainActivity`, which
does not exist), and `-e class` takes `io.islandbitcoin.foxy.<Test>`. A phone
with an older dev build installed as `io.islandbitcoin.foxy` keeps it as a
separate app with its own wallet: restore the wallet from its words in the new
app, then `adb uninstall io.islandbitcoin.foxy`. Rows in the results table
below from before ENG-680 ran the old package.

## Instrumented (`app/src/androidTest`)

Install both APKs and run them on an unlocked phone with nothing else of Foxy's
on it:

```sh
./gradlew assembleDebug assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -r io.islandbitcoin.getfoxy.test/androidx.test.runner.AndroidJUnitRunner
```

(`./gradlew connectedDebugAndroidTest` does the same in one step.)

| Test | Proves | Invariant |
|---|---|---|
| `PageBootTest` | the unmodified page, served by the asset loader with `setBlockNetworkLoads(true)` and the dead-end proxy on, boots to CANNOT CONNECT TO TOR / PROCEED OFFLINE; the shim is in place and locked; `__foxyPageHash` is `core/PIN`'s; no action the page asked was unknown; `location.href` and `window.open` go nowhere; `RTCPeerConnection` is undefined in the page and in blank child frames however they are reached; a subframe's message is not answered while the main frame's is | S8, S14, S15, S16, S17, S26 |
| `NetBlockTest` | the iOS `-FoxyNetBlockTest` set (fetch, WebSocket, preconnect, DNS prefetch, prefetch, `<img>`, beacon, a Worker's fetch) reaches nothing: a loopback listener in the test package's own process, which first counts a connection of its own, counts none from the page | S8 |
| `AssetsMatchPinTest` | every `SHA256SUMS` line matches the bytes the APK serves, nothing under `assets/web/` is missing or extra, and `sha256(SHA256SUMS)` is `core/PIN`'s page hash and `BuildConfig.PAGE_HASH` | S26 |
| `KeystoreTest` | the seed's key is AES-256 in StrongBox (or the TEE where the phone has none) and needs no user authentication (protection `none`); the vault round-trips through the Keystore from a second vault object, the file is not the words, and a file whose key is gone reads as failed and is never written over; on a locked phone nothing is written and nothing is left behind | S3, S4 |
| `NUT13OnDeviceTest` | the NUT-13 spec vectors and a P2PK key derive on the phone, through the APK's own libsecp256k1 | S6, S7 |
| `CounterCrashTest` | a `counterReserve` cut off after its range is written and before it is answered leaves the counter past the range for the next launch, and its secrets never left | S6 |
| `FlagSecureTest` | the window is `FLAG_SECURE` | S19 |
| `PutAwayTest` | putting Foxy away shuts the door; coming back opens it and pushes `__foxyUptime`; a reply and a push after the WebView is gone are dropped by `WebHost.evaluate`'s guard (the test's own two scripts, counted by the guard's test hook so a late reply of the page's own can land meanwhile, ENG-652; one `DROPPED_LINE` in the field log for every script dropped) and nothing throws; finishing the activity (Back on API 28-30, where PutAway's stop never comes) parks Tor and takes it off the network (needs the phone online, skips saying so otherwise) | S21 |
| `SeedForgottenTest` | a seed kept for the visit is gone the moment the activity is finished (Back), inside ProcessLifecycleOwner's 700 ms hold, when `PutAway` never runs; it stays gone after the hold. Needs no Keystore, so it runs on a locked phone too | S20 |
| `TorRouteTest` | CONTINUE WITHOUT TOR is the native dialog's: Stay protected answers `unprotected: false`, Continue sets it, off clears it; a `mintRequest` to a host Foxy has not used shows the Allow dialog and Don't Allow answers "You did not allow Foxy to contact …" with nothing sent; the approvals are sealed in `noBackupFilesDir`; a request answered over Tor, then Tor taken off the network mid-request fails it and the next is refused. The last needs the phone online (it is skipped, saying so, when Tor does not connect in 3 minutes) | S9, S11, S13 |
| `DeviceExitTest` | the opt-out leg of the device exit, below, on a real mint: runs only with `-e foxyExit true`, and then only under the money rules above (refused, before anything is launched, without `-e realMoney yes` or with an invoice above `-e maxSats`) | S11 |
| `DeviceExitRefusalTest` | `DeviceExitTest`'s money rules read from instrumentation arguments: no money without `realMoney yes`, no invoice above `maxSats`. Launches nothing, contacts nothing; `RealMoneyTest` has the rules in full on the JVM. ENG-662; compiled, not yet run on a phone | ENG-662 |
| `QrDecodeTest` | the scanner's decode path without the camera: a cashu token and a lightning invoice drawn as QR codes (straight, at an angle in a larger frame, upside down) read back through zxing-cpp, the APK's own native decoder; every frame of the iOS animated-QR fixture read back and gathered into its token | P3 |
| `ClipboardSensitiveTest` | a sensitive copy carries `IS_SENSITIVE` and Foxy's label and is cleared once its 120 s are up (an injected clock), a plain one is not; the clipboard is read only when the page asks (`clipboard`), with Foxy's window focused | S23 |
| `SeedScreenStopTest` | SHOW WORDS is `FLAG_SECURE`; HOME with it open finishes it, answered as closed; a screen closed before it opened is answered and shows nothing | S19, S20 |
| `CameraUnbindTest` | the live pane binds the camera, and the activity stopping unbinds it at once; a second stop does nothing (grants CAMERA) | S25 |
| `SeedProtectTest` | the `device` key needs the person for every use (API 30+; on API 28-29 it refuses at `Cipher.init` outside the 10 s after a confirmation) and survives a new fingerprint; a move to `device` the person does not approve leaves the `none` seed readable and the protection unchanged. Needs a screen lock | S3, S5 |
| `OwnPromptTest` | API 28-29 only, with `-e foxyPin <pin>` (skipped otherwise; it types the PIN with `input`): Settings' screen-lock confirmation stops MainActivity, and that stop is not a put-away. The vault's epoch does not move, the seed read under it is kept, the door stays open, and PutAway logs that it put nothing away; taking the guard off within 10 s of that yes still asks (`fresh`); Back on the confirmation after 2.5 s is not a yes, so the skipped put-away runs (the epoch moves) and PutAway logs a return. With a WebView that loads the page, a `seedShow` of a `device` seed opens SHOW WORDS once the PIN is given (skipped on an image whose WebView cannot load the page) | S3, S20, S21 |
| `BluetoothApproveTest` | what the first-install Bluetooth screen's APPROVE posts (`bluetoothAsk`) comes back through the real shim twice, in iOS's order: `window.__foxyBluetoothAnswer(state)`, which closes the screen, then the reply `state` on its id; and the gate's own screen, launched with `FOXY_SHOW_WARNING` (debug builds) and raised through the banner's `leaveOffline` on a phone with a wallet, closes after PROCEED then APPROVE with `foxy.bt.asked` = `approved, iOS said <state>` (the two keys are put back). Since ENG-670 the state is the phone's: BLUETOOTH_ADVERTISE and BLUETOOTH_CONNECT are granted to the app first (API 31+, so no dialog comes up), and the answer must be what `BluetoothAnswer` reads from this phone's adapter: `allowed` with Bluetooth on, `off` with it off, `unsupported` on a phone that cannot advertise. Run it once with Bluetooth on and once off. The ENG-656 form (`unsupported` on every phone) passed on a Pixel 8 Pro (Android 17) 2026-10-12; the ENG-670 form is compiled, not yet run on a phone | ENG-656, ENG-670 |
| `TapGattOnDeviceTest` | the receiver's GATT service as Android's own objects (`AndroidTapPeripheral.service`): one primary service, the four doors in iOS's order with iOS's properties and permissions, a CCCD (read, write, no encryption) on each notify door and none on the in door; and Android's `BluetoothGattCharacteristic`/`BluetoothGatt`/`BluetoothGattDescriptor` constants equal to the ones `TapGatt` spells out for the JVM tests; and the advertisement (`AndroidTapPeripheral.advertiseData`, `advertiseSettings`) as the iPhone payer accepts it (TapLink.swift 1154-1157): exactly one service UUID, the service's, no device name, no TX power level, no manufacturer or service data, connectable, no timeout. Opens no GATT server and needs no permission. ENG-670; compiled, not yet run on a phone | ENG-670 |
| `TapCentralOnDeviceTest` | the payer's scan as Android's own objects (`AndroidTapCentral.scanFilters`, `scanSettings`): no hardware filter at all (ENG-679: the per-invoice UUID cannot be named before it is heard, and the all-zero-mask "any service UUID" filter of ENG-671 matched nothing on the Pixel 8 Pro's controller); low latency, every advertisement reported, no batching; and Bluetooth's Device Information UUIDs and the MTU asked for. Opens no scanner and needs no permission. ENG-671, ENG-679; compiled, not yet run on a phone | ENG-671, ENG-679 |
| `TapCryptoOnDeviceTest` | tap to pay's crypto through the phone's own providers: Tink's X25519 in the APK and Conscrypt's ChaCha20-Poly1305 (which the desk JVM does not have) give iOS's bytes from `fixtures/tap-vectors.json` (the keys, the code, every seal, and the first conversation's handshake and offer); the JVM's `TapVectorsTest` checks the whole file. ENG-669; passed on the Pixel 8 Pro (Android 17) 2026-10-12 at main `d856d3b`, `OK (3 tests)`, recorded under "Runs": the gate below is met for ENG-670 | ENG-669 |
| `TextZoomTest` | with the system font scale set to 1.3 through the shell (the phone's value put back afterwards), a WebView the activity makes and leaves alone starts at `textZoom` 130 (the control), and Foxy's is `WebHost.PAGE_TEXT_ZOOM`, 100: the page is laid out as WKWebView lays it out on iOS, whatever the font size. Skipped, saying why, when the scale cannot be set or a plain WebView does not follow it. ENG-661; compiled, not yet run on a phone | ENG-661 |
| `NotifyChannelTest` | the payments channel `payments_heads_up` is `IMPORTANCE_HIGH` (heads-up, as iOS's foreground banner), and a phone holding the default-importance `payments` an earlier build made loses it when the channel is made (ENG-665). A channel the person turned off or down in Settings fails the first test: turn it back on | none |
| `SplashCoverViewTest` | MainActivity's splash cover: the intro's still is an `ImageView` (`CENTER_CROP`, the still read from the APK) as the container's last child, drawn above every sibling (its `translationZ`), a view added after it included; the page's `covered` takes it down and it is out of the view tree within `SplashCover.FADE_MS` plus 1 s; a second `covered` is no news. Fails when MainActivity made no cover; skipped, saying why, only when the cover was made and the page said `covered` before the test could look. ENG-665; compiled, not yet run on a phone | ENG-665 |

**A hard gate for tap to pay's radio (ENG-670, ENG-671).** `TapCryptoOnDeviceTest`
must pass on a phone, and the run be recorded under "Runs" below, before any
radio code that depends on `TapCrypto`'s seal and open merges. CI and the desk
JVM never run the branch Android takes: the JDK has no
`ChaCha20/Poly1305/NoPadding`, so `TapCrypto.cipher()` falls back to the JDK's
`ChaCha20-Poly1305`, and Conscrypt's handling (the `IvParameterSpec`,
`updateAAD` before `doFinal`, `AEADBadTagException` on a bad tag) is checked
nowhere else. If it differed from the JDK's, every sealed message from M4 on
would fail on a phone while every JVM test stayed green. Putting Conscrypt on
the JVM test classpath (`org.conscrypt:conscrypt-openjdk-uber`) would move the
check into CI, but it is a new pin and needs the person's supply-chain sign-off
first, as Tink did; until then this run is the gate (ENG-669 review).
**Met 2026-10-12**: `TapCryptoOnDeviceTest` passed on the Pixel 8 Pro
(42201FDJG00048, Android 17) at main `d856d3b`, whose `TapCrypto` and
`TapCryptoOnDeviceTest` ENG-670 leaves unchanged; the row is under "Runs". A
change to `TapCrypto` or its providers needs the run again.

P2 starts Tor with the page, so `PageBootTest`, `PutAwayTest` and
`NetBlockTest` wait for the page to boot in whatever state Tor is in
(`Page.STARTED`) rather than on P1's CANNOT CONNECT TO TOR; what they assert is
unchanged, and `NetBlockTest` now also asserts the app holds INTERNET: the
walls hold with the permission granted. Every instrumented run with the phone
online contacts mint.minibits.cash (the page's default, a real-money mint) over
Tor: the page's own connect, and `TorRouteTest`'s `GET /v1/info`. Neither
moves money.

**A phone where the network is a permission** (GrapheneOS: the Network toggle):
an app updated from a build without INTERNET (P1) to one with it (P2) keeps the
toggle off, and Tor fails with `Socket creation failed: Operation not
permitted` in logcat; the gate says CANNOT CONNECT TO TOR, which is the fail
closed it should be. Uninstall and install (or turn Network on) before a run.

The seed's key is `setUnlockedDeviceRequired(true)`, so on a locked phone it
cannot be used; that is the point of it. The tests that need it
(`KeystoreTest.theVaultRoundTrips…`, and `PutAwayTest`'s return, which needs
the activity in front) are skipped with "the phone is locked: unlock it and run
again" rather than passing on a phone that proved nothing, and
`KeystoreTest.onALockedPhone…` runs only then. Run the suite once unlocked.

## By hand

On the debug build, then (when there is one) the release build:

1. **Recents shows no wallet, and a screenshot is refused.** Open Foxy, go to
   Recents: the card is blank. Press power + volume down: Android says the app
   does not allow screenshots. (S19)
2. **No backup.** `adb shell bmgr backupnow io.islandbitcoin.getfoxy` reports the
   package is not eligible; `adb backup` of the app is empty. (S1)
3. **A reinstall starts empty.** With a seed made, uninstall and install again:
   the first `seedStatus` answers `{"exists":false}` and a new seed is made; the
   old one is gone with the Keystore key. (S22)
4. **A release build says nothing.** `adb logcat --pid=$(adb shell pidof io.islandbitcoin.getfoxy)`
   while using a release build shows no line from Foxy. (S18)
5. **The intro video plays with the network blocked.** A fresh install shows
   the launch intro (`foxy-intro.mp4`) through to the gate. (ANDROID-MAPPING
   decision 2)
6. **Nothing reaches the network but Tor.** P1 checked this with PCAPdroid;
   from P2 it is the leak test below, on an emulator, which captures every
   packet without a third-party app on the phone. (S8, S9, S10)
7. **The seed outlives a restart.** On an unlocked phone: let the page make a
   seed (`seedCreate`), `adb shell am force-stop io.islandbitcoin.getfoxy`, launch
   again: `seedStatus` answers `{"exists":true}` and the page shows the same
   wallet. (S3, S4; the ENG-647 device exit.) Wiping the seed is not checkable
   in P1: `seedWipe` is P3 (BRIDGE.md, `seedWipe`, phase P3; S5).

## The P3 checks a person makes (ENG-649)

The agent cannot point the camera, touch the fingerprint sensor or read the
screen lock; these are the person's, on the debug build, phone unlocked.
Grant the camera when asked (or `adb shell pm grant io.islandbitcoin.getfoxy android.permission.CAMERA`).

**Real money.** These checks run on the page's default mint,
mint.minibits.cash, with real sats, under the rules in "Real money" above: the
person's go, 100 sats or less a leg, quotes and invoices from the person's own
wallet. (This replaces ENG-661's advice to use testnut.cashu.space.)

1. **Scan a cashu token, a lightning invoice and an animated token.** On the
   Mac: `node tools/fake-invoice.js 8` for an invoice (scan it only: it pays
   no one and is never paid on a real mint), or an invoice of a few sats from
   the person's own wallet; a token of a few sats from the person's own wallet
   on mint.minibits.cash; an animated token from cashu.me (Receive →
   a long token shows as a loop) or the frames of a case in
   `app/src/test/resources/fixtures/animated-qr.json` shown one after another.
   Display each as a QR code on the Mac's screen. In Foxy: SEND → the camera
   pane, and the full-screen scanner (Receive → paste/scan a token). Each fills
   the page; the animated one shows `SCANNING n%` and then the token. A hand's
   width from the screen is the close-focus case.
2. **The deep link (debug only).** `adb shell "am start -a android.intent.action.VIEW -d 'foxy://receive?amt=50&unit=sat'"`:
   Foxy opens on RECEIVE with 50 sat. A release build does not answer the link.
   The command goes to the phone's shell as one string, so the inner quotes
   reach it: without the outer double quotes the phone's shell sees a bare
   `&`, runs the link without `&unit=sat` and Foxy opens on 50 in another unit
   (USD 50.00 in the 2026-10-12 check).
3. **Share a token.** SEND → a token → SHARE: Android's share sheet with the
   token as plain text, no link preview. A second SHARE while the sheet is up
   does nothing.
4. **Haptics.** A payment received (success), a wrong PIN (error), the long
   buzz of a tap: each is felt.
5. **"Payment received".** With notifications allowed (asked on the first one),
   a receive shows a notification titled Foxy saying "Payment received", and on
   the lock screen only "Foxy".
6. **The seed's protection.** SECURE FOXY → turn the screen lock on: Android
   asks for the fingerprint or the screen lock once; `adb shell run-as
   io.islandbitcoin.getfoxy ls -l no_backup` (debug builds only; a plain
   `adb shell ls /data/data/io.islandbitcoin.getfoxy/no_backup` is
   `Permission denied`) shows `foxy-seed.device.v1.bin` and no
   `foxy-seed.v1.bin`. Force-stop and open:
   the wallet asks for the finger before it opens. Turn it off again: asked
   once more, and the files are back the other way. Since the pin to
   getfoxy/iOS `e35eacf7f9941f9a00b611d0a580d08d6defb426` the menu's switch
   reads FACE / FINGER LOCK; the page's other labels still say Face ID on
   Android (core/web, ENG-663). The system prompt is what this checks.
7. **SHOW WORDS and RESTORE.** BACKUP → SHOW WORDS: the native screen ("On this
   phone · not the web page"), the words behind TAP TO REVEAL, VERIFY with the
   quiz; HOME while it is up and back: the screen is gone. RESTORE: type twelve
   words; a phrase copied inside Foxy is refused when pasted.

8. **The receive screen's TAP (ENG-656). Pending: the architect's on-device
   check; no phone was used for this change.** Since ENG-670 this is what a
   phone *without* a Bluetooth LE peripheral shows (an emulator without
   Bluetooth will do); on the Pixel the receive screen goes on the air, which
   is the check *Tap to pay: the Pixel receives* below. RECEIVE → an amount → NEXT, and
   press TAP on the invoice screen: the TAP HERE card says HOLD A PHONE HERE,
   never UNKNOWN ACTION: TAPRECEIVESTART, and the TAP button keeps the accent
   colour (not greyed). On a debug build,
   `adb logcat --pid=$(adb shell pidof io.islandbitcoin.getfoxy)` shows
   `[tap] receive: no tap to pay on Android yet; telling the page unsupported`
   once as the receive screen arms itself (again after leaving it, but not
   after putting Foxy away and coming back, which keeps the receiver as iOS
   does), and never the page's `tap: not advertising` warning.
   Nothing asks for a Bluetooth permission. The conformance flow *P3: the
   receive screen's TAP …* and `TapReceiveTest` cover the same in jsdom and the
   JVM; this is the check on the real WebView.
   The 2026-10-12 run was inconclusive for this check ("not sure what
   happened"): the field log or logcat for `[tap] receive:` and
   `tap: not advertising` is still to be read, so there is no result yet.
9. **Large text (ENG-661). Pending: the architect's on-device check; no phone
   was used for this change.** With the phone's font size raised (Settings →
   Display → Font size; the Pixel 8 Pro of the report ran font_scale 1.3 with
   display size at 544 dpi) and display size raised too: BACKUP's sheet that
   rises from the bottom, the receive screen and the send screen show every
   button's text inside its button, as on iOS. Foxy's text does not grow with
   the font size (`WebHost.PAGE_TEXT_ZOOM`, ANDROID-MAPPING decision 7);
   native screens (SHOW WORDS, the dialogs) still do.
10. **A card's owner key from the same words (ENG-666). Pending: the
    architect's on-device check; no phone was used for this change.** The JVM
    tests hold the Kotlin to iOS's vectors (`CardOwnerTest`,
    `SeedActionsTest`, `CardBridgeTest`); `CardOwnerOnDeviceTest`
    (`./gradlew connectedDebugAndroidTest`) checks the same keys through the
    phone's own providers (Conscrypt, not the desk JVM's). Then by hand: on the
    Pixel restored from the iPhone's twelve words, and on the iPhone, post
    `cardOwnerKey` with the key of a card the iPhone set up, as the page's
    `cardOwnerPub` does (WebView debugging and `tools/cdp-eval.js` on the
    Pixel, Safari's Web Inspector on the iPhone): the two `pub` answers are the
    same 130 characters. `cardTime` is gone since the Build 26 catch-up: it
    answers "Unknown action: cardTime". No card is needed and nothing moves; the card itself is A5 (the NFC link).

## Tap to pay: the Pixel receives (ENG-670)

**Pending: the person's, with two phones. No phone was used for this change,
and nothing here moves money unless the person chooses to (step 6).** The JVM
tests run the receiver against a paying `TapPayerLink` over a fake GATT stack
(`TapGattServerTest`, `TapBridgeTest`): every message, long write, CCCD and
wait. Only two phones prove that CoreBluetooth on an iPhone and Android's GATT
server agree. **The hard gate above holds first**: `TapCryptoOnDeviceTest`
must have passed on the Pixel and be recorded under "Runs", or every sealed
message from M4 on may fail on the phone while the JVM stays green. It has:
2026-10-12, `OK (3 tests)` (the row under "Runs"). Still pending, the
person's: `TapGattOnDeviceTest`, `BluetoothApproveTest`'s ENG-670 form, and
every two-phone step below.

The phones: the iPhone **Max** with Foxy (getfoxy/iOS at `core/PIN`'s commit
or later, a debug build so its diary prints the `[tap] pay:` lines), funded
with a few sats at the mint the Pixel's Foxy uses; the **Pixel 8 Pro** with the
debug build of this branch. Both unlocked, Bluetooth on, Foxy in front on each.
On the Pixel, follow the diary with
`adb logcat --pid=$(adb shell pidof io.islandbitcoin.getfoxy) | grep '\[tap\]'`.

1. **The question.** On a fresh install of the Pixel build, PROCEED, then
   APPROVE on the Bluetooth screen: Android's own dialog asks for "Nearby
   devices" (API 31+). Allow: the screen closes, and `foxy.bt.asked` (read over
   WebView debugging, `tools/cdp-eval.js`) is `approved, iOS said allowed`. A
   second install where the dialog is refused: `approved, iOS said denied`, and
   the receive screen's TAP button is greyed (the page took `denied`). With
   Bluetooth off before APPROVE: `approved, iOS said off`.
2. **On the air, and nothing else.** RECEIVE → an amount → NEXT on the Pixel.
   The diary says `[tap] receive: on the air as <UUID>`. With a BLE scanner on a
   third device (nRF Connect, or the iPhone's own scan in step 3), the Pixel's
   advertisement carries that 128-bit service UUID and nothing else: no name, no
   TX power, no manufacturer data, connectable. Leave the screen: the
   advertisement stops (`tapReceiveStop`). Put Foxy away on the invoice screen
   (HOME): it stops within a second (`Foxy was put away; off the air`), and
   comes back with a **new** UUID when Foxy is in front again.
3. **The iPhone finds the Pixel.** Pixel on the invoice screen, on the air.
   Bring the iPhone, Foxy on its home screen, towards it: the iPhone's diary
   says `[tap] pay: something at <n> dBm, not close enough` as it nears, then
   TAP TO PAY on its screen, and the Pixel's TAP card shows CONNECT TO PAY at
   the edge the iPhone chose (`nearby` with `left` or `right`). A filter line
   `[tap] pay: the filter passed by …` that counts the Pixel as not Foxy is a
   failure: the advertisement is not what iOS expects.
4. **The link.** Touch the phones (back to back, tops together, as two iPhones
   are held): both screens show the same four digits (the Pixel's page heard
   `connecting`, then `code`), the Pixel's diary says `a phone is listening;
   its first word takes the place`, and the iPhone shows the Pixel's offer. The iPhone's writes are 512 bytes, so the Pixel's
   GATT server took prepared writes (Android logs nothing for them: a link that
   reaches the four digits has carried M1 and M3 that way).
5. **A payment, only with the person's go (docs/DEVICE-TESTS.md "Real money":
   at most 100 sats, the person's own mint).** The iPhone pays the Pixel's
   invoice screen for a small amount with change due (the iPhone's ecash larger
   than the amount): PAYMENT RECEIVED on the Pixel, the iPhone's change
   written down (`tapChange` answered `ok`, not the 7 s "did not say it kept
   the change"), and both balances agree with what was paid.
6. **Shake and turn.** On the Pixel's invoice screen with something to offer,
   shake the phone twice, sharply: TAP is pressed (`[foxy] tap: shaken; pressing
   TAP`). Off that screen a shake does nothing. Turn the Pixel upside down and
   back: the invoice screen turns round and back (`_turned`).

**The near threshold on the Pixel (for the upstream table, A12).** iOS takes a
payer as touching at a median of **−33 dBm** (`nearDbm`,
`Foxy/Bluetooth/TapProtocol.swift:278`), measured between two iPhones; the
Pixel advertises at `AndroidTapPeripheral.TX_POWER` (`ADVERTISE_TX_POWER_HIGH`)
through its own antenna, so the same distance reads differently. Measure it and
record the method with the numbers:

- Receiver: the Pixel on its invoice screen, on the air, lying face up on a
  wooden table, nothing metal within 30 cm, Wi-Fi left as it is (note it).
- Payer: the iPhone Max, Foxy on its home screen, its diary followed (Xcode's
  console or the LOGS screen), reading the `[tap] pay: something at <n> dBm`
  and `a receiver at <n> dBm (needs …)` lines, which are the medians the
  proximity rule decides on.
- Positions, each held still for 10 s, three times, phones swapped round
  between runs: back to back touching; touching, tops together, the iPhone's
  top edge over the Pixel's camera bar; 1, 2, 5, 10 and 20 cm apart, faces
  parallel; the iPhone in a case and without.
- Record per position the median and the spread of the readings, and the
  closest position that reaches −33 dBm. Repeat once with the Pixel on
  `ADVERTISE_TX_POWER_MEDIUM` (a debug build with `TX_POWER` changed; do not
  commit it) so the table says what the setting buys.
- Write the table under "Runs" below with the date, both phones' OS versions,
  the commit, and whether each position counted as touching on the iPhone
  (TAP TO PAY taken without pressing it). It feeds the edge and threshold
  table upstream (`TapEdges`, `TapProximity` thresholds per receiver model):
  the iPhone has to learn the Pixel as a receiver, which is an upstream
  change, not this one.

## Tap to pay: the Pixel pays (ENG-671)

**Pending: the person's, with two phones (three for Pixel to Pixel). No phone
was used for this change, and nothing here moves money unless the person
chooses to (the payment steps, under "Real money": at most 100 sats, the
person's own mint).** The JVM tests run Android's payer (`TapPayer` over a fake
GATT client, `TapPayerTest`, `TapPayBridgeTest`) against Android's own
receiver at the ATT level: the scan rules, the RSSI gates, the quiet link, the
near doors, every message (M1 to M12, a payment in many parts as long writes,
change and M8), and every way a link ends. Only phones prove that Android's
GATT client and CoreBluetooth's peripheral agree, and that the thresholds mean
touching on a Pixel. **The hard gate above holds** (`TapCryptoOnDeviceTest`,
met 2026-10-12). Also pending, the person's: `TapCentralOnDeviceTest` (the scan
filter and settings as Android builds them; compiled, not yet run). ENG-679:
the ENG-671 build's scan heard nothing on the Pixel 8 Pro (its all-zero
service filter matched no advertisement); since then the scan has no hardware
filter, and the JVM's fake controller matches nothing with an all-zero mask.
The same build then heard the iPhone Max and had its first word refused
(ATT error 8, iOS's answer to a write from a phone that does not hold the
place). Bluetooth's own log on the Pixel showed why: on every connect Android
17's stack runs its own service discovery (about 2.4 s) and holds the app's
MTU question, discovery and signal reading behind it, so the quiet link looked
silent about its strength, warming went off, the payer never subscribed to a
near door, never heard that the iPhone was still on its amount screen, and
spoke to it anyway. Since then the silence is counted from when the services
are found, and a late GATT answer (the MTU's `onMtuChanged`, 0.3 s after it
was given up on) is never taken for the operation in flight. The JVM air
models the slow discovery (`TapPayerTest.aSlowDiscovery…`, which reproduced
the Pixel's diary line for line before the change). Step 4 below is still the
person's: a touch with the Max on its amount screen shows `that phone is still
on its amount screen; no card yet` and no `ATT error`, and after NEXT the tap
goes through.

The phones: the **Pixel 8 Pro** with the debug build of this branch, the
iPhone **Max** with Foxy (getfoxy/iOS at `core/PIN`'s commit or later, a debug
build so its diary prints `[tap] receive:` lines), and, for Pixel to Pixel, a
second Android phone (API 31+; one at 28-30 checks only that it does not pay)
with the same build. Both unlocked, Bluetooth on, Foxy in front on each, each funded
with a few sats at the mint the other uses. Follow the Pixel's diary with
`adb logcat --pid=$(adb shell pidof io.islandbitcoin.getfoxy) | grep '\[tap\]'`.

1. **The question, once (API 31+).** On a fresh install, PROCEED, then APPROVE
   on the Bluetooth screen: one Android dialog, "Nearby devices". Allow. Then in
   Settings › Apps › Foxy › Permissions, "Nearby devices" is allowed and
   **Location is not listed at all** (BLUETOOTH_SCAN is `neverForLocation`).
   Fund the wallet and go home: no second dialog. On a phone at API 28-30 (if
   one is at hand) APPROVE puts up **no** dialog at all (the receiver's
   permissions are install-time there, and the payer does not run below 31,
   `BluetoothAnswer.pays`, because a scan there needs location), Settings lists
   no Location permission for Foxy, and the home screen's listen says
   `this Android cannot pay by tap (API 31+)` and is `_tap` `unsupported` on
   the pay side, once. Refused at APPROVE on API 31+ and then allowed in
   Settings › Apps › Foxy › Permissions: back in Foxy the diary says `Foxy is
   back and the Bluetooth permissions are granted now` and the listen scans,
   with no second `tapPayStart`.
2. **ENG-658: one listen, not a re-ask loop.** Home screen of a funded wallet,
   Bluetooth **off**: the diary says `[tap] pay:` nothing, the page shows
   Bluetooth off, and over two minutes `adb logcat | grep -c tapPayStart` (with
   the bridge's debug log) or the field log shows **one** `tapPayStart`, not
   one every few seconds. Turn Bluetooth on: the same listen starts scanning
   (`dumpsys bluetooth_manager | grep -A3 -i "le scan"` lists Foxy's scan),
   still with no second `tapPayStart`.
3. **Nothing scans while Foxy is away.** Home screen, listening. HOME: within a
   second the diary says `Foxy was put away; not listening` and
   `dumpsys bluetooth_manager` no longer lists Foxy's scan. Back to Foxy:
   `Foxy is back; listening again`, and the scan is listed again.
4. **The Pixel pays the iPhone Max.** The Max on RECEIVE → an amount → NEXT
   (on the air). Bring the Pixel, Foxy on its home screen, towards it: the
   Pixel's diary says `something at <n> dBm, not close enough (…)` as it nears;
   a hand apart, TAP TO PAY on the Pixel and CONNECT TO PAY on the Max, the
   Max's mark on the edge the Pixel chose (the Pixel reads the Max's model,
   `that phone is a iPhone…; this one's <edge> edge to its <edge>`). A line
   `the filter passed by …` at the end of a listen that counts nothing as Foxy
   while the Max was on the air is a failure (its advertisement was refused).
   Touch the phones: `a receiver at <n> dBm (needs -33, advertised), already
   linked`, then both screens show the same four digits and the Pixel's
   confirmation opens with the Max's amount. Pay only with the person's go: a
   small amount with change due, PAYMENT RECEIVED on the Max, the change kept on
   the Pixel (`change written down; telling the receiver`, and the Max's
   `tapChange` answered `ok`), balances agree. Then TAP TO PAY pressed from a
   hand apart (not touching) takes the Max within five seconds.
5. **The iPhone Max pays the Pixel.** As *Tap to pay: the Pixel receives*
   steps 3 to 5 above, which this change leaves as they were: the Pixel on
   the air, the Max listening from its home screen.
6. **Pixel to Pixel** (a second Android at hand). One receives, the other
   pays, then swap: the four digits match, a payment with change crosses, and
   each diary shows the other's service UUID. With no Device Information
   service on an Android receiver the edges are the default (payer left,
   receiver right) until A12 gives Pixels their own.
7. **The receiver backs out while the Pixel's card is up.** The Max on its
   invoice screen, the Pixel a hand apart until TAP TO PAY is up on it and
   CONNECT TO PAY on the Max. Back out on the Max (BACK to its amount
   screen): within a second the Pixel's diary says `the receiver went off the
   air; the card comes down`, its TAP TO PAY goes (`far`), and it does not come
   back while the Max stays off its invoice screen (Android's
   `onServiceChanged`, API 31+, which is every API the payer runs on). A card
   that stays up is a failure: say so with the diary from both phones, since
   it means Android never told the payer the Max's service went.
8. **A link that goes.** Mid-tap, before the four digits, pull the phones
   apart and put the receiver away: the payer's screen goes back (`gone`, then
   `searching`) and the next touch links afresh. With a payment handed over,
   put the payer away for ten seconds and bring it back: `back in front with a
   payment handed over; asking the receiver to say it again` and the answer
   comes (M12).

**The payer's near threshold and the Pixel's edges (for the upstream table,
A12).** The thresholds Android uses are iOS's as they are
(`tap/TapProximity.kt`: touching at a median of **−33 dBm** advertised,
TAP TO PAY from **−54**, a quiet link from **−64**, the open link's **−60**),
and the edge table is iOS's (`tap/TapProtocol.kt` `TapEdges`: only iPhone 17
Pro and later receivers are held on their left edge). Both were measured
iPhone to iPhone; **the Pixel's values are to be measured**, with the Pixel as
the payer this time:

- Payer: the Pixel 8 Pro, Foxy on its home screen, its diary followed: the
  `something at <n> dBm` lines (the advertised median the verdict decides on)
  and, once a quiet link is open, `the open link answers at <n> dBm (its
  advertisement said <m>)`, which is the two scales side by side.
- Receivers, one at a time: the iPhone Max on its invoice screen, and a second
  Pixel on its invoice screen (`ADVERTISE_TX_POWER_HIGH`), each face up on a
  wooden table, nothing metal within 30 cm.
- Positions, each held still for 10 s, three times, phones swapped round
  between runs: back to back touching; touching tops together; touching with
  the Pixel's camera bar over the receiver's top edge, then over its bottom
  edge, then over its left and its right edges; 1, 2, 5, 10 and 20 cm apart;
  the Pixel in its case and without.
- Record per position the median and the spread, the closest position that
  reaches −33 dBm (and whether any 20 cm reading does, which would be a
  stranger's phone across a counter), the open link's reading beside the
  advertised one, and which edge pairing reads strongest (that is where the
  Pixel's antenna is, for `TapEdges`).
- Write the table under "Runs" with the date, both phones' OS versions, the
  commit, and, per position, whether the Pixel connected without TAP TO PAY.
  Thresholds per payer model, and Pixel models in `TapEdges`, are an upstream
  change (getfoxy/iOS `TapProtocol.swift`) that Android then follows; nothing
  here changes the numbers.

## The card (ENG-667)

**Pending: the person's and the architect's on-device check; no phone and no
card were used for this change.** What runs without them: `CardGateTest`,
`NfcCardLinkTest`, `CardSessionTest`, `CardSheetModelTest` and
`SimCardLinkTest` (JVM); `tools/cardsim-test.sh`, the bridge and the debug
build's `SimCardLink` against getfoxy/card's own applet in jCardSim (a card
set up, loaded, read, paid from, pulled away and found again), and against
cashu-javacard's 2.0 applet (ENG-682); and the
conformance flows *P3 (ENG-667) …*, the page's own card code against iOS's
model of the card. What only a phone, a radio and a hand can show is below.

**Card protocol 2.0 (ENG-682).** A card set up by Flash or on cashu-javacard
2.0 (applet `F0 43 41 53 48 55 43 41 52 44 01`, CASHUCARD) does not read in
this build: the page at the pin chooses Foxy 1.x's applet, which a 2.0 card
answers `6A82`, and the page says "That is not a Foxy card." The native gate
already carries 2.0 (`CardGateTest`, and `tools/cardsim-test.sh` against
cashu-javacard at `tools/cardsim-2.PIN`). A 2.0 card reads only after the
v0.1.3 re-pin to the getfoxy/iOS page that chooses CASHUCARD; these steps then
take a 2.0 card, and the simulator in step 0 is cashu-javacard's
(`sh tools/cardsim/run.sh` in a clone of lnflash/cashu-javacard, the same line
protocol on the same port). ANDROID-MAPPING.md, "Card protocol 2.0", has the
plan.

Needs the debug build on the Pixel 8 Pro (`./gradlew assembleDebug`, `adb
install -r app/build/outputs/apk/debug/app-debug.apk`), NFC on (Settings →
Connected devices → Connection preferences → NFC), the person's provisioned
Flashcard, and for step 7 the iPhone. **Real money:** ADD FUNDS and a payment
move real sats on the page's default mint, so the rules of "Real money" above
hold: the person's go for the run, 100 sats or less a leg, the mint's quote
paid from the person's own wallet. Steps 1 and 2 move nothing. Read the field
log or `adb logcat --pid=$(adb shell pidof io.islandbitcoin.getfoxy)` for the
`[card] sheet:` lines; no command, answer or PIN is ever logged.

0. **The simulator first, on the Pixel, with no card (optional, moves
   nothing).** On the Mac: `git clone https://github.com/getfoxy/card`,
   `sh tools/cardsim/run.sh` in it (port 47431), then
   `adb reverse tcp:47431 tcp:47431` and
   `adb shell am start -n io.islandbitcoin.getfoxy/io.islandbitcoin.foxy.MainActivity --ez FoxyCardSim true`.
   The menu → FLASHCARD → TAP CARD. **Pass:** no sheet (the simulator stands in
   for the radio only, as on iOS's Simulator), the FLASHCARD screen shows a
   new card with SET UP THIS CARD; the simulator's terminal prints each
   instruction and status, never data. Force-stop Foxy before step 1, so the
   next start has no extra.
1. **The sheet, and a card read.** The menu → FLASHCARD → TAP CARD. **Pass:**
   Foxy's own sheet rises from the bottom over a dimmed page: "Ready to Scan",
   the page's line, a phone-and-card mark, Cancel. Hold the Flashcard flat to
   the back of the phone, near the middle (the Pixel's antenna). The line
   changes to "Reading the card" as it connects, then the sheet shows a tick
   and its word and goes by itself after about a second; the FLASHCARD screen
   shows the card as the iPhone does (its balance, its limits, its owner's
   buttons if this phone's words are its owner's). Note how long the read took
   from the card touching the phone to the tick (the iPhone's 23a note to
   compare with), and whether the phone buzzed or chimed on contact.
2. **Cancel, Back, the minute, put away (moves nothing).** (a) TAP CARD, then
   Cancel on the sheet: the sheet goes at once and the page says the card was
   not tapped. (b) TAP CARD, then the phone's Back: the same. (c) TAP CARD and
   hold nothing for a minute: the sheet goes and the page says no card was
   tapped (`[card] sheet: ended, nobody held a card up`). (d) TAP CARD, then
   Home while the sheet waits, and come back: the sheet is gone and the page
   is not waiting on it (`Foxy was put away`). (e) Hold a bank card or a
   transit card to the phone with the sheet up: the sheet does not take it
   (the line says "Hold one card to the back of the phone" if the card is not
   one that speaks commands, or the page refuses it as NOT A FOXY CARD), and no
   other app or browser opens. (f) With the sheet down and Foxy in front, hold
   the Flashcard to the phone: Foxy opens its Flashcard screen and the card
   sheet (ENG-668; the full checks are in "A card held to the phone" below).
3. **ADD FUNDS (real money: the person's go, 100 sats or less).** With the
   card on the FLASHCARD screen: ADD FUNDS, an amount of 100 or less, the PIN
   if the card has one, TAP CARD, hold the card until the tick. **Pass:** the
   balance in the pill counts up by the amount; the phone's balance is down by
   it and the mint's fee; HISTORY has one To card entry. A card of software
   1.20 says `Verified At <time>` afterwards (the mint's proof kept with each
   piece, iOS 23f).
4. **A payment from the card (real money).** On the iPhone at the same mint
   (or on the Pixel itself, RECEIVE → an amount of 50 or less → CARD): the
   card's PIN if asked, TAP CARD, hold the card to the Pixel. **Pass:** the
   sheet says what the page says as it signs, the tick, and the payment lands;
   the card's balance is down by what left it. Note the time from contact to
   the tick (the signing on the card).
5. **The card pulled away part way.** Start a WITHDRAW or a payment and lift
   the card while the sheet counts. **Pass:** the sheet stays up and asks for
   the card again (TAP THE CARD AGAIN on the page behind it); hold it back:
   the session goes on and finishes; nothing is on the card twice and nothing
   is lost (the page's own accounting, as on iOS 23b step 6). Then lift it
   again and leave it away a minute: the sheet goes, and the page says what is
   left to finish on the next tap.
6. **A system dialog over a tap.** With the sheet up waiting for a card, pull
   the notification shade down and push it back up. **Pass:** the sheet is
   still there and still finds the card (reader mode comes back on with Foxy
   in front: `ReaderModeRadio.resumed`).
7. **A card set up on the iPhone, operated from the Pixel.** With the Pixel
   restored from the iPhone's twelve words (ENG-666): TAP CARD on the Pixel.
   **Pass:** the Pixel shows the card as its owner's (the owner's buttons), and
   LIMITS → a change with the owner's proof goes through on the Pixel's tap.
   Read it on the iPhone afterwards: the same card, the same limits.
8. **NFC off.** Settings → NFC off, then TAP CARD. **Pass:** no sheet; the
   page says this phone cannot read a card (NO CARD READER). Turn NFC back on.

Report each step's pass or fail, the read and signing times, the phone, the
card's software (`01 14` is 1.20) and the build's commit.

## A card held to the phone (ENG-668)

**Pending: the person's on-device check; no phone and no card were used for
this change, and nothing here moves money.** What runs without them:
`CardAddressTest` and `CardTapDeliveryTest` (iOS's `CardAddressTests` and
`CardTapDeliveryTests`, case for case, plus a question out across a dead page
and a slow answer never asked twice), `CardTapIntakeTest` (the two intent
actions, a replayed intent, no tap while a card is being read),
`CardTapRouteTest` (a new page, the page on top of its task, or dropped with a
seed screen or the scanner over it), `ReaderModeRadioTest` (reader mode off is
said once per look ended), `PageHooksTest` (the reload order and the wiring),
`PutAwayCardTapTest` (`_resumed` before the delivery hears of the return),
`ManifestTest` (the two filters on `CardTapActivity` only, exactly
`https://getfoxy.io/card`; MainActivity takes neither), and the
conformance flows *the card tap (`_cardTapped`, P3) …* (the page's answer and
`cardTapRule`). What only a phone, a card and a hand can show is below.

Needs the debug build on the Pixel 8 Pro (`./gradlew assembleDebug`, `adb
install -r app/build/outputs/apk/debug/app-debug.apk`), NFC on, the person's
provisioned Flashcard of software 1.19 or later with its tag switched on (the
default; FLASHCARD → the owner's settings if it was switched off), a wallet
already set up on the Pixel, and the field log or `adb logcat
--pid=$(adb shell pidof io.islandbitcoin.getfoxy)` open for the `[foxy] card tap:`
lines (`a card's address arrived`, `told the page`, `given up …`, `… not a
tap`; the address itself is never logged). Hold the card flat to the back of
the phone near the middle, for about a second, and lift it, unless a step
says to leave it. Read the page's own `[foxy] card tap:` console lines (the
page's `cardTapRule`) in the field log too.

1. **Foxy closed (cold start).** Force-stop Foxy (Settings → Apps → Foxy →
   Force stop), the screen on and unlocked on the home screen. Hold the card.
   **Pass:** Foxy starts by itself (no browser, no chooser; if Android shows a
   chooser, another installed app also claims the address: note which), the
   splash and the PIN lock if one is set, and once unlocked the FLASHCARD
   screen opens with the card sheet up, as MENU → FLASHCARD → TAP CARD would.
   The log has `a card's address arrived` then `told the page` once.
2. **Foxy in the background.** Open Foxy, go Home, wait ten seconds, hold the
   card. **Pass:** Foxy comes to the front (the same activity: no second
   splash), the PIN lock comes up first if one is set (the page heard
   `_resumed` before the tap), then the Flashcard screen and the sheet. One
   `told the page` line.
3. **Foxy open on HOME.** Hold the card with Foxy in front on HOME. **Pass:**
   the Flashcard screen and the sheet at once; the card on the phone is then
   read by the sheet (lift and hold again if it is not), and the screen shows
   the card.
4. **Foxy open on a send or a payment in progress (ignored).** Start a SEND
   (or RECEIVE with an amount) and hold the card at the confirmation. **Pass:**
   nothing moves on screen; the page logs that it ignored the tap; the send
   goes on as before.
5. **A card being read never re-opens the screen.** MENU → FLASHCARD → TAP
   CARD, hold the card until the tick and **leave it on the phone** for ten
   seconds after the sheet goes. **Pass:** the sheet does not come back and
   the Flashcard screen stays as it is; the log may show `… not a tap` (the
   card found again as reader mode went off). Lift the card, wait five
   seconds, hold it again: a tap again (the screen acts as in step 3).
6. **Locked.** Lock the phone (screen off), wake it to the lock screen
   without unlocking, hold the card. Note what Android does: with "Require
   device unlock for NFC" on (the default on Android 12+), nothing until
   unlock. Then unlock within a minute and hold it again. **Pass:** nothing
   opens on the lock screen, and the tap after unlocking opens Foxy as in
   step 1 or 2. Separately: hold the card while unlocked, then lock the phone
   at once before Foxy is up, and unlock within a minute: the kept tap opens
   the Flashcard screen; after more than a minute it does not (`given up`).
7. **Twice quickly.** On HOME, hold the card, lift, hold again within a
   second. **Pass:** one Flashcard screen and one sheet (the page treats the
   second as the same tap or as a card for the sheet already up).
8. **Recents does not replay it.** After step 1, Back out of Foxy (the
   activity finishes), then open Foxy from Recents. **Pass:** Foxy opens on
   HOME, not the Flashcard screen; no `a card's address arrived` line.
9. **The address in a browser.** On the Pixel, open
   `https://getfoxy.io/card` in Chrome from a note or a message. On the debug
   build the App Link is never verified (debug key), so Chrome stays on the
   page; Settings → Apps → Foxy → Open by default → add `getfoxy.io` and try
   again: Foxy opens as in step 3. On a Play install, Foxy opens straight
   away with no chooser ("The App Link" below).
10. **foxy://card (debug only).** `adb shell am start -a
   android.intent.action.VIEW -d foxy://card` with Foxy on HOME. **Pass:** as
   step 3, and the log has `[deeplink] a card tap`.
11. **A card held while the seed words or the scanner is up (dropped, never a
   second page).** a) MENU → the seed words (SHOW WORDS, past the screen
   lock), and with the twelve words on screen hold the card. b) Start a scan
   (SEND → SCAN), and with the camera up hold the card. **Pass:** in both, the
   screen in front stays exactly as it is: no splash, no second Foxy over it,
   no Flashcard screen; the log has `[foxy] card tap: dropped`. Close the
   screen (Back): Foxy's page is under it, as it was, and Recents shows one
   Foxy. Then on HOME hold the card: a tap as in step 3 (`delivered`).
   `dropped` holds only while the words are live on screen (the hold in a).
   Then repeat a) with the card left resting on the phone, turn the screen
   off and on and unlock. **Pass:** the seed screen closed when the screen
   went off (S20, the log has `[foxy] a seed screen was left; closed`), so on
   unlock the words are gone, the tap is `delivered` and handled as in step
   3, and Recents still shows one Foxy. A seed screen still up after unlock
   is a fail (S20), and so is a second Foxy.
12. **A card resting on the phone while another app is in front.** Put the card
   in the phone's case (or tape it to the back) so it rests on the reader. Open
   Foxy on HOME, then open another app (Settings or Chrome) so Foxy is in the
   background. Lock the phone, wake it and unlock with that app in front; do it
   three times. **Record what Android does**: whether Foxy jumps to the front
   over the other app on each unlock (expected: Android's tag dispatch finds
   the card on every wake and `CardTapActivity` brings the page back,
   `delivered`), whether a chooser shows, and what the page then does
   (Flashcard screen, or nothing). Repeat with Foxy force-stopped
   (`launched`). On iOS a background read only raises a banner the person must
   tap, so Foxy never comes over another app by itself; the spec
   (sandbox/plans/foxy-card-android.md) says nothing about a resting card. If
   Foxy does jump to the front, raise it with the iOS team (Mike Greff) as a
   parity decision, with this step's notes: keep it, or ask before opening
   (a notification the person taps, as iOS's banner). Do not leave it
   undecided.

Report each step's pass or fail, the phone, the Android version, the card's
software and the build's commit.

### The App Link (0.1.2)

The link filter is `autoVerify="true"` (`ManifestTest`). Android verifies it
against `https://getfoxy.io/.well-known/assetlinks.json`, live since
2026-10-13 (200, `application/json`, no redirect), which lists the package
`io.islandbitcoin.getfoxy` with two SHA-256 fingerprints:

- the Play **app signing** certificate (`docs/RELEASE.md` §4), which signs what
  Play installs:
  `13:FE:CE:6E:F5:84:B3:7D:35:A6:95:7D:2C:16:27:0B:41:93:21:56:5B:A0:A6:77:64:EC:81:9B:43:B4:01:D1`
- the **upload key** (`docs/RELEASE.md` §1), for a build signed on the release
  machine and installed by hand:
  `61:08:F8:6D:DE:5D:94:9C:CE:66:07:1B:DA:D9:CA:5A:69:D8:45:9B:DA:B7:CB:A5:44:DE:DB:4F:A8:78:00:53`

A debug build is signed with the debug keystore, which the file does not name,
so it never verifies; that is expected, and step 9 above covers it by hand.
To check a Play install or an upload-key build: `adb shell pm verify-app-links
--re-verify io.islandbitcoin.getfoxy`, then `adb shell pm get-app-links
io.islandbitcoin.getfoxy` shows `getfoxy.io: verified`. Then open
`https://getfoxy.io/card` from a note: Foxy opens with no chooser, as in step 3.
**Pending: no phone was used for this change.** Verification only skips the
chooser. The NDEF filter never depended on it, and either way only
`CardAddress.isCard`'s exact address is acted on.

## The native design checks (ENG-665)

Foxy's windows are FLAG_SECURE, so a screenshot or a screen recording of them
is black: these are looked at by the person, on the debug build, with the iOS
app (getfoxy/iOS at `core/PIN`'s commit) beside it where one is to hand. The
art is the iOS art (`app/art/NOTICE.md`); `ArtTest`, `NotifierTest`,
`SplashCoverTest`, `SeedTypeTest`, `SeedColoursTest` and `PromptQueueTest` check the files and the
numbers; what follows is what only eyes can check. **Pending: no phone was used
for this change.**

1. **The launcher icon.** On the home screen and in the app drawer: the white
   fox head of the iOS icon on black, ears whole (no tip cut by the launcher's
   circle or squircle), the neck running off the bottom edge with no line or
   grey band across it. Long-press and drag it a little: the fox moves over the
   black (the two layers), and nothing white shows outside the mask.
2. **The themed icon (Android 13+).** Settings → Wallpaper & style → Themed
   icons on: Foxy's icon is the same fox in the theme's colours, its eyes, nose
   and mouth open (drawn in the theme's background colour), not a plain blob and
   not the old two-eared placeholder.
3. **The cold start (the splash).** Force-stop Foxy (`adb shell am force-stop
   io.islandbitcoin.getfoxy`), then tap the icon. Android's splash is black with
   the sleeping white fox in the middle (the intro's fox, smaller); it fades in
   about a fifth of a second into the same fox full size, filling the screen as
   the iOS launch screen does. From there to the intro there is **no jump**: the
   fox does not move, resize or flash when the intro starts playing (on iOS the
   same). On a launch with no intro (it has played already), the still holds
   until the page is up (CONNECTING, the PIN lock or the home screen), then
   fades out in about a third of a second. Never the old orange two-eared fox,
   never a white or grey frame. Repeat with the phone in dark and light mode:
   the same.
4. **The cold start on Android 9-11 (API 28-30), if a phone or an emulator is to
   hand.** The splash is AndroidX's: the same fox on black, then the same fade.
5. **"Payment received" as a heads-up.** With notifications allowed, Foxy open,
   receive a payment (under "Real money" above, as in P3 check 5): a
   banner drops from the top of the screen over Foxy for a few seconds, with
   the default sound, as iOS's banner does; its small icon in the status bar
   and on the banner is the white fox head (not a lightning bolt), tinted the
   page's orange where Android tints it. Settings → Apps → Foxy →
   Notifications lists one category, "Payments", set to make sound and pop on
   screen. On a phone that had an earlier build installed (update with
   `adb install -r`, do not uninstall): still one category, not two.
6. **The native dialogs.** BACKUP → SHOW WORDS → RESTORE A WALLET → paste or
   type a different phrase → the replace question; and the allow-a-new-host
   question (a mint the page has not used). Each dialog is a near-black card
   with rounded corners and a faint light edge, over a dimmed page; the title in
   heavy, slightly spaced white; the message in a softer white; the buttons in
   heavy spaced capitals, the no on the left in the orange, the yes on the right
   in the orange, or in red when it replaces or deletes the seed. No teal or
   pink (Android's Material default) anywhere.
7. **The seed screens' type.** SHOW WORDS, VERIFY and RESTORE beside the iOS
   app's: the titles (YOUR SEED PHRASE, VERIFY, BACKED UP, RESTORE A WALLET) in
   the heaviest weight, letters spaced a little wider than before; the body in
   a semibold, lighter than the titles; the twelve words and their numbers bold;
   the orange button's label heavy and spaced; TAP TO REVEAL and HOLD TO DELETE
   ALL DATA heavy and spaced. On RESTORE the typed words are in the phone's own
   font (no longer a typewriter one). Then with font_scale 1.3
   (`adb shell settings put system font_scale 1.3`; back with `1.0`): every
   title and button label still fits its line or wraps cleanly inside its
   button, nothing clipped.

## The onion inbox and post between two phones (ENG-672)

Payment requests paid phone to phone over Tor, between the iPhone "Max"
(Foxy for iOS at `core/PIN`'s commit or later) and the Pixel 8 Pro (this
branch's debug build). The JVM tests hold Android to iOS's bytes
(`OnionHttpTest`, `OnionInboxTest`, `OnionPostTest`, `DeliveryBridgeTest`,
`TorOnionWireTest`) and the conformance flow *P3 two phones* pays one page
from another through the Android host; only two real phones and the real Tor
network show that an iPhone and an Android phone find each other's addresses
and read each other's answers. **Pending: written for the person, not run. No
phone was used for this change.**

These checks move real ecash between the person's own two wallets, under
"Real money" above: the person's go for the run, 100 sats or less a payment,
both phones on the same mint (the default,
`https://mint.minibits.cash/Bitcoin`), each funded beforehand with a mint of
its own (P3 check 5) paid from the person's wallet. Nothing is melted. The
Pixel's log is the debug build's LOGS screen (or `adb logcat -s foxy` from the
person's machine); the iPhone's is its own LOGS screen.

Before each: both phones show CONNECTED (Tor up), the Pixel's Foxy has been
open for a minute (so its warm spare is published), and neither is on Orbot.

1. **iPhone pays a Pixel request over the onion.** Pixel: RECEIVE, 21 sats,
   the ecash request (the QR that is a `creqA…`). Its log says
   `onion inbox handed the spare, already published` (or, the first time
   after Tor came up, `onion inbox open — for the request on screen`), and
   never `Unknown action: inboxOpen`; leave the screen up for 30 s and the log
   shows no new `inboxOpen` (it is not asked again). iPhone: SEND, scan the
   Pixel's QR, confirm. Expected: within about ten seconds (a live rendezvous
   measured about three on iOS) the iPhone says the payment was delivered and
   the Pixel says 21 sats received; the Pixel's log has
   `onion inbox: a payment arrived (<n> bytes)` and no `504`; the iPhone's has
   no `onion http:` failure. Both balances move by 21 (the iPhone's by 21 plus
   any mint fee).
2. **Pixel pays an iPhone request over the onion.** iPhone: RECEIVE, 21 sats,
   the ecash request (it names a Nostr key first and the onion second). Pixel:
   SEND, scan it, confirm. Expected: delivered within about ten seconds; the
   Pixel posts to the onion, not to Nostr (its page prefers the onion,
   `deliveryFor`, whatever the order the request lists them in); the Pixel's
   log has no `onion post failed` and no `nostr:` line; the iPhone shows 21
   received.
3. **The hold after the screen closes.** Pixel: RECEIVE, 13 sats, the ecash
   request. iPhone: scan it and confirm, and **at once** on the Pixel tap back
   to the home screen. Expected: the Pixel's log says
   `onion inbox kept answering for 90s: a payment may be on its way`, the
   payment still arrives (the Pixel's balance moves by 13), and about
   ninety seconds later the log says `onion inbox closed — for the request on
   screen`. Repeat 3 the other way round (iPhone receiving, Pixel paying,
   iPhone back to home at once): the same.
4. **Put away ends the address.** Pixel: RECEIVE, 8 sats, the ecash request.
   iPhone: SEND, scan it and stop at the confirmation (do not confirm yet).
   Pixel: press Home. Expected in the Pixel's log, before
   `tor: off the network while Foxy is in the background`: `onion inbox
   closing: Foxy is leaving the foreground` and an `onion inbox closed` for the
   request's address and for the spare. Wait ten seconds, then confirm on the
   iPhone: it fails with "Their phone could not be reached over Tor." (or
   "That request is no longer open on their phone."), within about thirty
   seconds, and the 8 sats stay in the iPhone's history as a token (the money
   is never lost; claim it back on the iPhone). Back on the Pixel: the receive screen draws a new QR naming a
   new address (the log: a new `onion inbox open` after `back after <n>s`);
   pay that one from the iPhone: delivered.
5. **No Tor, no address.** Pixel in airplane mode, then RECEIVE, 8 sats, the
   ecash request: the QR still appears (a request with no address in it: the
   payer shows a token to scan instead), the log has no `onion inbox open`,
   and the screen does not ask `inboxOpen` more than once every four seconds
   (no burst of `onion inbox closed` lines). Airplane mode off: within a
   minute the screen's request names an address again.
6. **Nostr, both ways:** see the next section (ENG-677).

## Payment requests over Nostr between two phones (ENG-677)

The Nostr transport between the iPhone "Max" (Foxy for iOS at `core/PIN`'s
commit or later) and the Pixel 8 Pro (this branch's debug build): a request
that names a Nostr key (NIP-17 over NIP-59 gift wraps, NIP-44 v2), paid by
publishing to relays over Tor, and the key's inbox listening on them. The JVM
tests hold Android to iOS's code and the specs' own vectors (`NostrCryptoTest`
replays iOS's `NostrCryptoTests`, RFC 8439 and the official NIP-44 v2 vectors
byte for byte; `NostrInboxTest`, `NostrDeliveryTest`, `DeliveryNostrTest`,
`RouteSocketTest`), and the conformance flows of `flows-nostr.test.js` pay one
page from another through the Android host; only two real phones, real relays
and the real Tor network show that an iPhone opens what a Pixel wraps and the
other way round. **Pending: written for the person, not run. No phone was used
for this change.**

Under "Real money" above, as the onion checks: the person's go for the run,
100 sats or less a payment, both phones on the default mint
(`https://mint.minibits.cash/Bitcoin`), each funded beforehand. Nothing is
melted. Both phones CONNECTED (Tor up), neither on Orbot. The Pixel's log is
the debug build's LOGS screen (or `adb logcat -s foxy` from the person's
machine); the iPhone's is its own LOGS screen.

A request paid over Nostr needs its onion out of the way, because a Foxy payer
always prefers the onion (`deliveryFor`). Two ways, either is fine: pay from a
wallet that cannot reach an onion (cashu.me in the phone's browser, which pays
the first transport it knows, and the request lists Nostr first), or spoil the
onion by hand: decode the request (`creqA…`) on a computer with cashu-ts,
replace the `post` transport's target with another valid v3 address (or drop
that transport), re-encode it and show it as a QR.

1. **The Pixel's request names a Nostr key.** Pixel: RECEIVE, 21 sats, the
   ecash request. Its log says `nostr inbox open, a key made for this request
   only` (after the onion's line). Decode the QR (on the iPhone, or with
   cashu-ts): two transports, `nostr` first with the tag `["n","17"]` and an
   `nprofile1…` target naming three relays (`wss://relay.damus.io`,
   `wss://relay.primal.net`, `wss://relay.minibits.cash`; nos.lol left with
   the Build 26 re-pin),
   then `post` with the onion. Back out and RECEIVE again: the nprofile is a
   different one (a key per request).
2. **iPhone pays a Pixel request over Nostr.** Pixel: RECEIVE, 21 sats, the
   ecash request with its onion spoiled as above (or pay it from cashu.me).
   iPhone: SEND, scan it, confirm. Expected: the iPhone's log says how many
   relays took the payment (at least one); within about half a minute the
   Pixel's log says `nostr inbox: a payment arrived` and the Pixel shows 21
   sats received, with no `a wrap did not open` line. The page's answer to it
   is told nothing waits (nobody does: the payer published and walked away),
   which the log may show as an `inboxAnswer` refusal and is expected. The
   iPhone's history shows the payment as claimed once its claim watch sees the
   proofs spent.
3. **Pixel pays an iPhone request over Nostr.** iPhone: RECEIVE, 21 sats, the
   ecash request, its onion spoiled the same way. Pixel: SEND, scan it,
   confirm. Expected: the Pixel's log says `nostr: <n> relay(s) took the
   payment, <m> did not` with n at least 1, and no `could not be wrapped`; the
   iPhone shows 21 received (its log: `nostr inbox: a payment arrived`).
   Both balances move by 21 (the payer's by 21 plus any mint fee).
4. **A relay that refuses, and one that does not answer.** As 3, with the
   iPhone's request naming, before the four usual relays, one that is not a
   relay (edit the nprofile with cashu-ts or nak to list `wss://example.com`
   first). Expected: the Pixel still pays (n at least 1); the log counts the
   bad relay among those that did not take it, and the whole send ends within
   about 25 s of the confirmation.
5. **The key ends with the request, and when Foxy is put away.** Pixel:
   RECEIVE, 8 sats, the ecash request (spoiled onion); note its nprofile. Back
   out of the screen. Pay that request from the iPhone: the iPhone says relays
   took it, but the Pixel's balance does not move and its log has no `nostr
   inbox: a payment arrived` (the key was thrown away with the request; the 8
   sats stay in the iPhone's history as a token: claim them back there). Then
   Pixel: RECEIVE again, press Home: its log says `nostr inbox closed` before
   `tor: off the network while Foxy is in the background`, and no relay is
   contacted while Foxy is away (the leak test below shows no flow while it is
   in the background). Back on the Pixel, the screen's request names a new
   nprofile.
6. **Over Tor only.** Run the leak test (`tools/leak-test.sh`, below) with a
   Nostr leg: the Pixel receiving one Nostr payment and paying one. Every flow
   to a relay goes through Tor (the relays are never contacted from the
   phone's own address, and no DNS query names one), on each transport; with
   CONTINUE WITHOUT TOR on and Tor off, a Nostr payment from the Pixel fails
   with "No relay took the payment: Foxy is not connected to Tor." and
   nothing is sent.

## Build 26: the return and a website's payment

Not run: no Android phone was at hand when these were built (the Build 26
catch-up's network stage). The JVM tests (`TorReturnTest`, `TorMachineTest`,
`TorRebuildTest`, `HttpsPostTest`, `RouteTest`, `RouteClientTest`) and the
conformance flows `P3 (Android)` in `flows-build26.test.js` hold the rules;
these steps check them against tor-android and a real network. A debug build,
WebView debugging (`tools/cdp-eval.js`), `adb logcat --pid=$(adb shell pidof io.islandbitcoin.getfoxy)` beside it. An
action is posted as the page posts it, with its reply read from the page's own
table:

```sh
node tools/cdp-eval.js 9333 'return await new Promise(function (ok, no) { var id = "s" + Date.now();
  FoxyWallet._scans[id] = { ok: ok, no: function (e) { no(String(e && e.message || e)); } };
  webkit.messageHandlers.foxy.postMessage({ action: "torRebuild", id: id, silent: 3 }); })'
```

1. **New circuits once, nothing else.** Tor up. Before any return,
   `torRebuild {silent: 3}` answers `not after a return` (until build 4; since
   REL-CONN-23 it answers `rebuilding` there too, see "Build 4" below). Put Foxy away for
   more than 30 s (the log says Tor is off the network), come back, wait for
   up. `silent: 2` answers `counted`; `silent: 3` answers `rebuilding`, and the
   log says `asking Tor for new circuits (NEWNYM)` and then `Tor took the
   request for new circuits`. Nothing else in the log: no `retrying`, no
   `setting up a private connection`, the SOCKS port line unchanged, and a
   mint request straight after it answers. `silent: 3` again answers
   `counted after new circuits` (the second stage counting).
2. **A minute apart.** Put away and back again within the minute: `silent: 3`
   answers `asked a moment ago`. A minute after the first: `rebuilding`.
3. **The second stage.** After a `rebuilding`, three more asks within 20 s
   with no mint answering in between (the phone on a network that drops Tor's traffic after it connects,
   or a mint that does not answer): the third answers `restarting`, the log
   says `starting Tor's connections again (network off and on)`, and Tor
   comes back up by itself. A fourth answers `already restarted on this
   return`. On another return, with any mint answering first (the balance
   refreshed), the third answers `a host answered since the return`. With a
   swap out (a payment being made), `money in flight`.
4. **The return left alone.** Put away and come back within a few seconds
   while Tor is still connecting after launch: the log says `with a set-up
   already running, begun Ns ago and still moving; left alone` and the launch
   does not start over.
5. **An onion while Tor comes back.** Put away for a minute, come back and at
   once ask a block header from the explorer's onion (open a card's screen,
   or post `mintRequest` to `http://explorerzydxu5ecjrkwceayqybizmpjjznk5izmitf2modhcusuqlid.onion/api/blocks/tip/hash`):
   the log says `waits for Tor, on its way back, before it is asked`, and the
   answer comes once Tor is up, within 10 s, instead of `An .onion address
   needs Tor`.
6. **A website's payment, over Tor only.** A payment request whose `post`
   target is an https address the person controls (a test endpoint that
   prints what it gets and answers 200): pay it from the Pixel. The endpoint
   sees one POST of `application/json` from a Tor exit (not the phone's
   address, checked against the endpoint's log and the leak test's capture),
   with Tor Browser's User-Agent and no cookie. Make it answer 302 to another
   path: the Pixel says the payment was not taken and nothing asks the other
   path. Make it hang past the page's time: the Pixel says the payment may
   have reached them and the token's claim watch settles it. Then RESTART
   TOR, turn on CONTINUE WITHOUT TOR while Tor is off, and pay again: it fails
   with "Foxy is not connected to Tor." and the endpoint sees nothing.

## Build 4: Tor across networks (needs phone)

Not run on a phone. `TorResilienceTest`, `TorMachineTest`, `TorReturnTest` and
the conformance flows in `flows-build26.test.js` hold the rules with a fake
control link and clock; these steps check tor-android and real radios. A debug
build on the Pixel, test money only, and beside it:

```sh
adb logcat --pid=$(adb shell pidof io.islandbitcoin.getfoxy) | grep -E 'tor:|network:'
```

Before each step: Foxy open on the home screen, the banner saying the
connection is secure (Tor up).

1. **Wi-Fi off mid-payment (REL-CONN-08).** Start RECEIVE for 21 sats with a
   Lightning invoice, or pay a 21-sat invoice from Foxy. While the screen says it
   is waiting, turn Wi-Fi off in Quick Settings (cellular on). **Pass:** within
   2 s `network: cellular`, then either `the phone moved to another network;
   starting Tor's connections again on it` and `circuit established` within
   about 5 s, or, with the payment's request out, `waiting for the money out
   before Tor's connections start again` and the restart only after the payment
   settles. The payment settles or says it is still checking; it is never shown
   failed while the mint took it. Turn Wi-Fi back on and repeat the other way.
2. **Airplane mode on and off (REL-CONN-19, -08).** Tor up through a bridge
   (a debug build started with the `FoxyForceTransport` extra set to `obfs4`,
   `adb shell am start -n io.islandbitcoin.getfoxy/io.islandbitcoin.foxy.MainActivity --es FoxyForceTransport obfs4`,
   or a network that blocks direct). Turn
   airplane mode on for 30 s. **Pass:** `network: none`, `off the network while
   the phone has none`; no `obfs4`/`snowflake` traffic in `adb shell
   dumpsys netstats` for the app's uid while off. Airplane off: `the network is
   back`, `circuit established`.
3. **A captive portal (REL-CONN-08).** Join a Wi-Fi with a sign-in page (a
   hotel or a phone hotspot set to need one) without signing in. **Pass:** the
   log says `network: none` while Android shows "Sign in to network"; Tor says
   `off the network while the phone has none`, and no `trying obfs4` or
   `trying snowflake` appears. Sign in: `network: wifi`, `circuit established`.
4. **A VPN on and off (REL-CONN-08).** With Tor up on Wi-Fi, turn on any VPN
   app (or Orbot in VPN mode), then off. **Pass:** each time `network: wifi, a
   VPN on` / `a VPN off` and `the phone moved to another network; starting
   Tor's connections again on it`; the page's privacy shows the VPN flag at
   once (VPN DETECTED appears and goes); the next payment goes through within
   10 s of the change.
5. **Orbot.** Orbot running in VPN mode, Foxy launched. **Pass:** as step 4
   while Orbot starts and stops; no `trying snowflake` after Orbot stops.
6. **A relaunch is not killed by the old Tor (REL-CONN-06).** A relaunch
   happens only after Tor stopped or its control link was given up, so watch for
   it through the steps above and on any CANNOT CONNECT: whenever the log says
   `starting Tor again`, press RETRY once more a second later. **Pass:** never
   `stopped (tor-android said STOPPING)` or `(… said OFF)` within 3 s of
   `starting Tor again`; the launch reaches `circuit established`.
7. **A slow first answer (REL-CONN-21).** Cold start the app with the phone
   under load (a 4K video recording running). **Pass:** no `the control link is
   not answering`; if `did not answer in 4s; asking once more` appears, it is
   followed by the set-up going on, not `could not connect`.
8. **Return speed (PERF-APP-07).** Put Foxy away for 60 s and back. **Pass:**
   `off the network since Foxy was put away; straight to its settings`, then
   `circuit established`; note the time between `back after` and `circuit
   established`, and compare with the same step on a Build 26 install.

## Build 26: the keeper's yes, the batch, a saved file

Not run: no Android phone or card was at hand when these were built (stage 3
of the Build 26 catch-up). The JVM tests (`CardOwnerApprovalTest`,
`CardOwnerGateTest` with iOS's `card-gate-flows.json`, `CardOwnerApproveTest`,
`CardSendManyTest`, `TextExportTest`, `SeedActionsTest`) and the conformance
flows `P3 (Android, stage 3)` in `flows-build26.test.js` hold the rules; these
steps check them on a phone, with a card of this wallet's, a debug build and
`adb logcat --pid=$(adb shell pidof io.islandbitcoin.getfoxy)` beside it. A
phone with a screen lock set.

1. **CHANGE PIN.** Open the card's CHANGE PIN and type a new PIN. Before any
   card is asked for, Foxy's own dialog asks "Change this card's PIN?" with
   "Change PIN" in red and Cancel; the PIN is nowhere in it. Cancel: the page
   says nothing was changed, and no card sheet comes up. Again, "Change PIN":
   the screen lock is asked (its own prompt, even if the phone was just
   unlocked or the seed just opened). Wrong or cancelled: nothing changed, no
   sheet. Right: the card sheet comes up, hold the card: the new PIN works and
   the old one does not. The log says `card: change-pin signed against the
   keeper's yes before the tap`.
2. **Fifty seconds.** Start CHANGE PIN and leave the dialog up: after 50 s it
   goes by itself and the page says nothing was changed. A tap on it as it
   goes counts for nothing.
3. **A limit.** Set a daily limit: the dialog "Change this card's limits?"
   names "its daily limit", asks no screen lock, and the card takes it.
4. **WITHDRAW from a card with a limit.** One dialog, "Lift this card's
   limit?"; then one tap: everything comes off, and the card shows its limit as
   it was. Take the card away halfway through a two-currency withdrawal: the
   next tap of the card puts its limit back with no question (log: `its limit
   put back as it was before it was lifted`).
5. **RESET, SWAP, RENEW, TRANSFER.** Each asks its one dialog (and the screen
   lock where the dialog said so) before the sheet, then completes in its tap.
   A TRANSFER whose card leaves before its new mint is written: the next tap
   writes it with no question (log: `a move the keeper said yes to earlier is
   written now`), and once the card takes it, a third tap asks again.
6. **Nothing unasked.** With `tools/cdp-eval.js` on a debug build (as above),
   post `cardOwnerSign` for `change-pin` while a card is held and no yes was
   given: "Nothing was changed on the card.", and the log says `not signed:
   the keeper said yes to nothing like it`.
7. **Kept across a restart.** Give a TRANSFER's yes, take the card away
   before the move is written, force-stop Foxy, open it again and tap the
   card: the move is written (it was kept in `noBackupFilesDir`).
8. **A card's first load in batches.** Set up a new card and load it: the
   load takes no more than five seconds in contact, and logcat shows the
   LOADs going in batches (`cardSendMany`), not one round trip each.
9. **A text saved as a file.** Fill the store (a debug build's store-full
   test) so the page lists the unclaimed tokens and offers to save them: the
   system's save screen opens with "Foxy unclaimed tokens <date>.txt". Pick a
   folder: the page says saved, and the file there holds the tokens. Back out
   of the save screen instead: the page says cancelled, and no file is left.
   Save to a cloud folder with the network off: either saved later by the
   provider or "The file could not be written.", never a half file left
   where the provider can delete it. Nothing in logcat but the length.
10. **A yes across a sleep.** Start RESET, say yes (and the screen lock), and
    when the card sheet comes up cancel it before holding the card. Lock the
    phone and leave it 5 minutes. Unlock, open the card's screen and hold the
    card up for anything but a reset: then post `cardOwnerSign` for `reset`
    with `tools/cdp-eval.js`. "Nothing was changed on the card." (the yes's
    90 s were counted while the phone slept).
11. **The yes takes no tap at once.** Start CHANGE PIN and tap where "Change
    PIN" will appear, fast, as the dialog comes up: the tap does nothing; a
    tap after about half a second works. With an app that draws over other
    apps (any screen-filter app, its overlay on) covering the dialog, neither
    button answers a tap; turn the overlay off and they do. Back, and a tap
    outside the dialog, each answer Cancel.
12. **A reload drops the yeses.** Give a CHANGE PIN yes, cancel the card
    sheet, run `location.reload()` with `tools/cdp-eval.js`, then post the
    change-pin `cardOwnerSign` with a card held: "Nothing was changed on the
    card." Also ask a question, reload while the dialog is up, then say yes:
    no yes is kept.
13. **A lift with a full disk.** Fill the phone's storage to the last few
    kilobytes (`adb shell dd if=/dev/zero of=/sdcard/fill bs=1m` until it
    fails), then WITHDRAW from a card with a limit: the lift is refused
    (`its limit not lifted: what it was could not be kept on the phone`),
    and the card keeps its limit. A TRANSFER's yes answers "Nothing was
    changed on the card." Free the space (`adb shell rm /sdcard/fill`) and
    both work.
14. **A protocol 2.0 card.** Hold a CASHUCARD card (cashu-javacard) up where
    the page sends SELECT CASHUCARD with `tools/cdp-eval.js`: every
    `cardOwnerSign` but load answers "Nothing was changed on the card."
    (`the applet chosen is not Foxy's 1.x one`); a load signs.
15. **A batch stopped part way.** During a card's first load, take the card
    away and hold it up again at once: logcat shows no LOAD sent after the
    `cardAgain` from the batch that was running.
16. **The save screen across a recreation.** Turn on Developer options >
    "Don't keep activities", start a text save (item 9), and save from the
    save screen: Foxy's activity was destroyed under it and is made again. No
    file is left where the provider deletes (the phone's own storage); on a
    provider that does not delete, an empty file is left and logcat says
    `export: an empty file was left`. A save with a label of hundreds of
    characters is named with the first 64 the name keeps.

## The Ecash ID

Not run: no Android phone was at hand when the Ecash ID was built, and nothing
here has been tried on one. The JVM tests (`CashuIDTest` with iOS's
`cashu-id-vectors.json`, `CashuIdChecksTest`, `IdInboxTest`,
`CashuIdBridgeTest`, `FieldLogTest`) and the conformance flow
`P3 (Android, Ecash ID)` in `flows-build26.test.js` hold the rules; these steps
check them on a phone, with Tor up, a debug build and
`adb logcat --pid=$(adb shell pidof io.islandbitcoin.getfoxy)` beside it. The
page in `core/web` is Build 26's until the pin moves; its screens ask one ID.
Use test ecash only.

1. **The ID shown.** Open the Ecash ID screen. The ID string appears; the same
   words in the iOS app show the same string. logcat shows
   `ecash id inbox: 11 REQ(s) of the day's keys, for 1 ID(s)` and then
   `every REQ answered; listening`, and no `foxyid1`, `nprofile1` or 64-hex
   key in the field log (LOGS).
2. **Paid while open.** From a second wallet that knows the ID, pay it a few
   sats of test ecash. The payment arrives within a minute; logcat shows
   `ecash id: a delivery arrived`.
3. **Paid while away.** Put Foxy away (logcat: `ecash id: closing the inbox`),
   pay the ID from the second wallet, and bring Foxy back. The page listens
   again on its wake and the payment arrives.
4. **A relay that will not.** With the phone's network on a connection that
   blocks one of the three relays, open the ID screen a few times: when the
   blocked relay is the one picked, logcat shows it let go and the next one
   asked, and the listen still ends `listening`.
5. **ANY WALLET.** Make an ANY WALLET request and pay it from a wallet that
   cannot work out the day's keys. 3 to 30 s after the day's listen, logcat
   shows `ecash id any wallet: listening`; the payment arrives.
6. **A restore's copies.** Pay a contact's ID from this phone, then wipe it
   and restore the same words: the page asks for its copies, logcat shows
   `ecash id copies: listening` and the payment is rebuilt where it was not
   collected.
7. **The screen lock in front of the seed.** With the seed's protection on, the
   ID screen's first read asks the phone's biometric or screen lock, as every
   seed read does; a no shows no ID and opens no inbox.

## The native store

Run on an emulator on 2026-11-11 (the results are under the steps). Not run
on a phone: no Android phone was at hand. The JVM tests (`StoreGateTest`,
`StoreLinkTest`, `StoreBridgeTest`, `StorePageTest`, `StoreHostTest`,
`StoreStopTest`, `StoreSeedHooksTest`, `StoreAwakeTest`, `StoreNativeOnlyTest` and
stage A's) and `conformance/test/store-page.test.js`, `store-native.test.js` hold the
rules. From Build 27 the store is awake and native-only: step 1 below is now the
upgrade from Build 26 (the bring-in), and the steps after it run on the shipped
build. Nothing of this has run on a phone or an emulator since Build 27. Use test ecash only, and `adb logcat --pid=$(adb shell
pidof io.islandbitcoin.getfoxy)` beside it.

1. **The bring-in (Build 27).** The build from this branch, installed over the
   Build 26 build holding test ecash: launch; logcat says `launch (native only):
   file missing … the old store brought in (N keys)` and `reached 3`; the balance
   is the one before; send and take back; put it away and bring it back; force
   stop and open again: the balance holds, and logcat says the file is opened
   with nothing brought in. `run-as … ls -R` shows `FoxyStore/wallet.sqlite` and
   `FoxyStore/hint` (3). The WebView's own store is left exactly as Build 26 left
   it. Then install Build 26 again, spend there, and install this build again:
   the launch stops with the "Another version of Foxy used this phone" words.
2. **The first launch.** With a page that asks, on a phone holding a wallet
   from the pinned page: `[foxy] store: launch: build 1, file missing, plan
   mode 1`, then `L4: first copy made`. The wallet is the same. `run-as … ls
   no_backup/FoxyStore` shows `wallet.sqlite` and `wallet.sqlite-wal`, and no
   `-shm` file.
3. **The pragmas on the phone.** `adb shell run-as io.islandbitcoin.getfoxy
   sqlite3 no_backup/FoxyStore/wallet.sqlite 'PRAGMA journal_mode'` while Foxy
   is closed answers `wal`. Run `SqliteDiskTest` on the phone:
   `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=io.islandbitcoin.foxy.SqliteDiskTest`.
   On an API 28 or 29 phone too, if one is at hand.
4. **Stores agree.** Make a payment, kill Foxy (`am force-stop`), launch:
   `L4: stores agree`.
5. **A kill mid-write.** Start a payment and `am kill` Foxy within a second of
   tapping SEND; launch: the report says how many keys differed and corrects
   the file from the old store; the wallet shows the same balance as before.
6. **`.store.js` once.** In a debug build, Chrome's remote inspector on the
   page: `fetch('.store.js')` after the page loaded is refused (403).
7. **Put away.** Put Foxy away for ten seconds: `-wal` shrinks to empty or
   to a few frames (the log folded, and a write after the fold starts it
   again), and the next launch's report row carries `last` with the session's
   holds.
8. **A page process that ends.** On an emulator with root, end the WebView's
   renderer (`adb shell ps -A | grep sandboxed_process`, then `adb shell kill`
   on it): Foxy loads the page again with a new `gen` and no second check page
   (`[foxy] webview: the page's process ended; loading it again`, then no
   `launch:` line).
9. **A reload the page starts.** In a debug build with a page that asks,
   run `location.reload()` with `tools/cdp-eval.js`: logcat says `[foxy]
   webview: a load the page started itself was stopped`, then the page loads
   again with a new `gen` (`window.__foxyStoreMode`), no second check page,
   and the wallet is the same. `location.href` carries `?load=` and the page's
   files still load (the asset loader reads the path alone).
10. **The stop screen.** Only with a stage-2 debug build: reach mode 2, then
    replace the seed's words with another seed's (ERASE and new words in an
    older build of Foxy) and launch: the stop with CHECK or START EMPTY; START
    EMPTY asks first, sets the file aside (`wallet-*.sqlite` beside it) and
    opens as a new phone.

### The run on an emulator, 2026-11-11

AVD `foxy1`: the Android 16 (API 36) arm64 image with root, WebView
133.0.6943.137, a PIN set with `locksettings set-pin`. The app was this
branch's working tree. Step 1 used its own debug build. Steps 2 to 8 used
debug builds made from a copy of the tree with `core/web` replaced by a page
that asks for the store and `StoreStages.BUILD` at 1, then 2, then 3; none of
them is shipped. All money was test ecash at testnut.cashu.space. The page
was driven through the WebView's remote inspector (`tools/cdp-eval.js`).

| Step | Stage 1 (`BUILD = 1`) |
|---|---|
| 1 | pass: no `store:` line, one load of the page, no `FoxyStore` folder |
| 2 | pass: `launch: build 1, file missing, plan mode 1`, then `L4: first copy made (15 only in the old store, 0 only in the file, 0 differ)`; `wallet.sqlite` and `-wal`, no `-shm` |
| 3 | pass: `journal_mode` answers `wal`; `SqliteDiskTest` `OK (7 tests)` |
| 4 | pass: a receive of 64 and a send of 20, a kill and a launch after each: `L4: stores agree` |
| 5 | pass: five kills between 0.15 s and 2.5 s into a receive. Each launch corrected the file from the old store. Where the kill fell before the old store had written, the wallet brought the 32 back from the mint by its counters. Balance 224 as expected, the audit off by 0 |
| 6 | pass: `fetch('.store.js')` after the page loaded answers 403 with no body |
| 7 | pass: `-wal` 156,592 bytes to 8,272; the next report row carries `last` with the holds |
| 8 | pass: the same app process, `gen` 1 to 2, `the page's process ended; loading it again`, no second `launch:` line, the balance the same |
| 9 | not run yet (added after this run). `PageLoadsTest` and `StoreHostTest` hold the rule; the WebView's own start of a reload needs this step |
| 10 | not run: no way to change the seed under a kept file on this emulator. `StoreStopTest` holds it |

Stage 2 (`BUILD = 2`, installed over the stage 1 wallet): the first launch
offers the hand-over (`plan mode 1, hand-over offer`), the second confirms it
(`the hand-over is confirmed: the file is the truth from this launch (reached
2)`). A receive, then five kills during receives: every launch reads `build
2, file good, plan mode 2, seed same`, and the balance ends at 273 + 5 × 32 =
433 with the audit off by 0. The older build (this branch's own, with the
pinned page) installed over it logs `storage is at version 1000 and this
build knows 2 — leaving it untouched and refusing writes`, shows the balance
from the spare, and refuses an invoice with "This wallet was last used by a
newer version of Foxy." The stage 2 build put back opens in mode 2 with the
same balance.

Stage 3 (`BUILD = 3`, installed over the stage 2 wallet): `launch: build 3,
file good, plan mode 3, stage 3 advance`, then `the old store cleared:
{removed=22, left=2}`; the two left are the marker and its follower. The
balance is the same over three launches. A receive, then five kills during
receives: the balance ends at 465 + 5 × 32 = 625, the audit off by 0. Put
away: `-wal` 234,872 bytes to 24,752. The page's process ended: `gen` 1 to 2,
the same balance. The older build installed over it shows no balance, refuses
an invoice with the same sentence and leaves `wallet.sqlite` byte for byte the
same size; the stage 3 build put back shows the balance again.

Still to run on a real phone: steps 2 to 8 on an API 28 or 29 phone and on
one with StrongBox, steps 9 and 10, and a tap between two phones with the store on.

## The P2 device exit (ENG-648)

On the phone, debug build, unlocked, online, with the person's go for the run
(see "Real money": these legs move real sats). The page is driven over WebView
debugging (`tools/cdp-eval.js`); the mint is the page's default,
`https://mint.minibits.cash/Bitcoin`. Each leg mints a few sats (the person pays
the mint's invoice from their own wallet) and melts to an invoice the person
made in their own wallet, for less than the mint and at most the leg's cap.

```sh
export ANDROID_SERIAL=<the phone>
adb shell pm clear io.islandbitcoin.getfoxy
adb shell am start -n io.islandbitcoin.getfoxy/io.islandbitcoin.foxy.MainActivity --es FoxyForceTransport direct   # then obfs4, then snowflake (force-stop between)
adb forward tcp:9333 localabstract:webview_devtools_remote_$(adb shell pidof io.islandbitcoin.getfoxy)
node tools/cdp-eval.js 9333 'for (var i = 0; i < 1200; i++) { if (FoxyWallet.privacy().tor === "up") return FoxyWallet.privacy(); await new Promise(function (r) { setTimeout(r, 500); }); }'
# the leg's invoice, checked against the cap before anything moves (refused: exit 3)
REAL_MONEY=yes MAX_SATS=64 INVOICE=<the person's invoice, at most 62 sats> node tools/real-money.js leg
node tools/cdp-eval.js 9333 'await FoxyWallet.connect("https://mint.minibits.cash/Bitcoin");
  var a = await FoxyWallet.invoice(64, "exit"); return a'          # the person pays a.bolt11 from their own wallet
node tools/cdp-eval.js 9333 'return await FoxyWallet.claim("<a.hash>")'   # again until it is claimed
node tools/cdp-eval.js 9333 'return await FoxyWallet.pay("<the invoice, as checked>")'
# the opt-out: the dialog is pressed by instrumentation, then a mint and a melt without Tor
adb shell am instrument -w -e class io.islandbitcoin.foxy.DeviceExitTest -e foxyExit true \
  -e realMoney yes -e maxSats 64 -e invoice <the person's invoice, at most 62 sats> \
  io.islandbitcoin.getfoxy.test/androidx.test.runner.AndroidJUnitRunner
```

`DeviceExitTest` takes `-e mint <url>` (default minibits), `-e mintSats <n>`
(default `maxSats`) and `-e payTimeoutSeconds <n>` (default 600); it prints the
mint's invoice as `foxy-exit: PAY THIS …` and waits for the person to pay it.
Unpaid in time, it fails saying so, having melted nothing; a quote paid later
is claimed by Foxy's sweep on its next connect to that mint. Sats minted and
not melted stay in the phone's Foxy wallet. A melt the mint answers PENDING
(or with no state) fails the test, saying the melt is still pending: Foxy
holds its ecash until it settles, so it is not recorded as a melt that went
through.

Then the instrumented suite, with nothing skipped but
`KeystoreTest.onALockedPhone…`.

## The P2 leak test (an emulator)

Every non-loopback flow of Foxy's must go to a Tor relay (direct), one of the
seven obfs4 bridges (obfs4), Snowflake's CDN front, a STUN server or a
volunteer over UDP (Snowflake: outside Tor by design, ROUTE.md §3), or, only
after the person chose CONTINUE WITHOUT TOR, the phone's resolver and Foxy's
own hosts. No DNS query for any of Foxy's names in a Tor mode, and never one for
an onion.

```sh
avdmanager create avd -n foxy_leak -k "system-images;android-35;google_apis;arm64-v8a" -d pixel_6
./gradlew assembleDebug
for m in direct obfs4 snowflake; do tools/leak-test.sh $m out/; done
tools/leak-test.sh unprotected out/ out/direct.consensus
# with the person's go, a mint and a melt in the capture too (one invoice of the person's per run):
REAL_MONEY=yes MAX_SATS=64 INVOICE=<the person's invoice, at most 62 sats> tools/leak-test.sh direct out/
```

Leftover sats: the AVD is wiped on every start, so ecash left in it would be
lost on the next run. Once the mint's quote is printed, `tools/leak-test.sh`
never stops the emulator holding money. After a melt that paid, it exports
what is left (the change, less the mint's fee on the send) as a cashu token,
prints it on stderr and writes it to `<out>/<mode>.leftover.token` for the
person to receive in their own wallet (the file is ecash: `.gitignore` keeps
`*.leftover.token` out of git), then stops the emulator. A melt the mint
answers PENDING, or answers with no state, has not gone through: `FoxyWallet.pay`
resolves with `pending: true` and its ecash stays held in the emulator until
the mint settles it (the fee reserve's change if it pays, all of it if it
fails), so the script counts it as a failed melt. If the quote is not paid in
time, the melt fails or is still pending, the export fails, or anything else
stops the run after the quote was printed, it exits non-zero and leaves the
emulator running, printing the mint, the quote id and the commands to claim
and drain it by hand; a quote paid later is claimed only there. While an
emulator is up on the script's serial (`emulator-5580`), the next run refuses
to start (exit 4) instead of wiping it, or driving and stopping it undrained:
drain it and stop it first.
Before it prints the quote, it also writes a held-money marker next to the AVD
(`~/.android/avd/<AVD>.avd/foxy-money-held`, under `ANDROID_AVD_HOME` when set:
the mint, the quote id and the time) and deletes it only once the change is
out. While the marker exists the next run refuses too (exit 4), even with no
emulator up (it died, the terminal closed, the Mac rebooted): the ecash is in the
AVD's userdata and `-wipe-data` would destroy it. If the emulator is still up
(the usual case: the run left it running), claim and drain it by hand as above,
stop it, then delete the marker. If it is not, start the AVD again without
`-wipe-data` first; the refusal prints which of the two applies.

`tools/leak-test.sh` starts the AVD wiped and headless with `-tcpdump`, turns
private DNS and the virtual Wi-Fi off (the capture sees the emulated cellular
path; Wi-Fi bypasses it), installs the debug APK, samples the app's sockets by
uid from `/proc/net` every 0.2 s (as root, which a google_apis image allows),
launches Foxy on the transport (`FoxyForceTransport`) or without Tor
(`FoxyNoTor`, debug builds only), waits for Tor, connects to the mint (`MINT`,
default `https://mint.minibits.cash/Bitcoin`: its keys and info, no money), and
only with `REAL_MONEY=yes` and the rest of the money rules above (checked by
`tools/real-money.js` before the emulator starts) mints `MINT_SATS` (printed
for the person to pay from their own wallet) and melts to the person's
`INVOICE`; then it runs `tools/leak-check.js` on the capture, the sockets and the
consensus Tor downloaded. A socket's local port is Foxy's only on the outside
address it held (a loopback port reused by another process is that process's).
The emulator stamps the capture with a clock of its own, so the opt-out's moment
is a marker lookup made just before the tap, read from the capture. The
captures are not committed.

Snowflake's WebRTC sends ICE checks to every candidate address its volunteer
offers, private ones included (192.168.x, 10.x on the volunteer's side); that is
Snowflake's, outside Tor by design, and the leak check accepts any UDP in
snowflake mode for it.

## Store screenshots (an emulator)

Foxy's windows are FLAG_SECURE (S19), so a screenshot of them is black. A debug
build launched with the `FoxyAllowCapture` extra leaves FLAG_SECURE off the
page's window (`MainActivity`) for that run, so the Play listing's screenshots
(`docs/store/screenshots/`) can be taken. The seed screens, the scanner and the
native dialogs keep FLAG_SECURE: they show black, and no seed word can be
captured. A release build never reads the extra (`MainActivity.onCreate` sets
FLAG_SECURE before any branch), and `ReleaseBuildTest.aReleaseCannotLiftFlagSecure`
reads the release classes to prove it: FLAG_SECURE set on all four windows, set
first thing in `MainActivity.onCreate` with no branch or intent read before it,
never cleared, and the extra's name loaded by no release class.

```sh
avdmanager create avd -n foxy_store -k "system-images;android-35;google_apis;arm64-v8a" -d pixel_2   # 1080 x 1920, 9:16
emulator -avd foxy_store -no-snapshot -no-audio -port 5580 -gpu host &   # -gpu host: the default left stale WebView tiles
./gradlew assembleDebug
export ANDROID_SERIAL=emulator-5580   # never the phone
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n io.islandbitcoin.getfoxy/io.islandbitcoin.foxy.MainActivity --ez FoxyAllowCapture true
# a clean status bar: System UI demo mode
adb shell settings put global sysui_demo_allowed 1
adb shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 0941
adb shell am broadcast -a com.android.systemui.demo -e command network -e mobile hide
adb exec-out screencap -p > docs/store/screenshots/phone-NN-<name>.png
adb emu kill
```

The 2026-10-13 set was taken this way on a fresh wallet with Tor up: the home
screen, a receive amount and its Lightning invoice (a quote from the default
mint, never paid), the tap to pay card, the send screen (camera refused, so its
pane is empty), the Tor sheet, the Flashcard screen and the mint notice. No
money moved and no seed word was on screen.

## Build 4: PASTE through the phone, and the card sheet's languages (needs phone)

iOS 36b8a82b and 0ca5c88d; Android's see-through paste button is gone and every PASTE reads through `clipboard`
(`ClipboardAsk`, `PagePasteGuard`). Android asks nothing before a read: there is no Allow Paste.

1. Copy a token in another app, open Foxy, tap home's PASTE: the token arrives. On Android 12 and later the system shows
   its own "Foxy pasted from your clipboard" note; Foxy shows nothing of its own.
2. Set a PIN with the biometric on. Put Foxy away, come back, pass the biometric and tap PASTE the moment the prompt goes:
   the token arrives on that first tap (the ask waits for the window's focus, 3 s at most). The log says
   `clipboard: waiting for Foxy to be in front`, then `clipboard: Foxy is in front, the read goes ahead`.
3. Pull the notification shade down over Foxy and, within three seconds, let it go: nothing is read while it is down.
   Cancel the biometric instead: PASTE under the PIN pad reads nothing (`not read`).
4. Copy twelve words in two numbered columns (or ten of them, or their four-letter prefixes) and tap PASTE: "Nothing on
   the clipboard.". Long-press NAME CARD's field and Paste the same: the field stays empty. A note or a token pastes.
   With Gboard, tap the copied words' chip in the suggestion strip, and paste them from its clipboard panel, into
   NAME CARD's field: nothing goes in (`keyboard: text holding a recovery phrase was not put into the page`); ordinary
   typing, swiping and corrections work as before. Copy ten 20,000-letter nonsense words and tap PASTE: answered at once.
   In a debug build, from the page's console (WebView debugging), replace `Event.prototype.preventDefault` and
   `String.prototype.normalize` with functions that do nothing, then add an `about:blank` iframe holding an input and
   long-press Paste the copied words into it: nothing goes in, and a token pastes (the frame's guard is the first
   window's, its built-ins taken at document start, used on the frame's events; iOS B4-H15).
5. Set the phone to Spanish (then Arabic): pay with a card; the sheet says the page's steps in that language, "Hold to
   pay" with the amount (in Arabic the amount keeps its own direction).

## Runs

Each run: the commit, the phone, and what each test answered. The rows are
history: they record what ran then, and runs before 2026-10-12 minted and
melted on testnut.cashu.space (fake money), with `tools/fake-invoice.js`
invoices. A skipped test
is not a pass; the device exit needs a run with nothing skipped but
`KeystoreTest.onALockedPhone…` (which runs only on a locked phone), plus check 7.

| Date | Commit | Phone | Instrumented | Check 7 |
|---|---|---|---|---|
| 2026-10-11 | review fixes on `jabariennis/eng-647-shell` | Pixel 8 Pro (42201FDJG00048), **locked** | 13 run: 11 passed, 2 skipped as locked (`KeystoreTest.theVaultRoundTrips…`, `PutAwayTest.puttingAway…`); `onALockedPhone…` passed | not run: needs the phone unlocked |
| 2026-10-11 | `3de3f577e3844799e2946a7fc58323476b332cc7` | Pixel 8 Pro (42201FDJG00048), **locked** (keyguard showing; the agent cannot unlock it) | 13 run: 11 passed, 2 skipped as locked (`KeystoreTest.theVaultRoundTrips…`, `PutAwayTest.puttingAway…`); `onALockedPhone…` passed; debug build with the `foxy-seed` thread check, no check tripped | not run: needs the phone unlocked |
| 2026-10-11 | `1344bd476f0af6c31f8ff0034ffd9ee545639044` | Pixel 8 Pro (42201FDJG00048), **unlocked** | `OK (13 tests)`: 12 passed, `KeystoreTest.onALockedPhone…` skipped as designed (phone unlocked) | pass: `pm clear` → launch → `[foxy] seed: made on the phone and saved` (`no_backup/foxy-seed.v1.bin`, 101 B) → `am force-stop` → launch: no second seed made, file sha256 `61468bcc…18eb` unchanged, and the live page asked over WebView debugging answered `seedStatus` `{"exists":true}` |
| 2026-10-11 | ENG-648 (`cb0c6b2`, the app as pushed) | Pixel 8 Pro (42201FDJG00048), **unlocked**, Android 17, a build where the network is a permission (2026100601) | `OK (18 tests)`: 16 passed; `DeviceExitTest` skipped without `-e foxyExit true`, `KeystoreTest.onALockedPhone…` skipped as designed (phone unlocked). `DeviceExitTest -e foxyExit true`: `OK (1 test)` | not run (P1's) |
| 2026-10-11 | ENG-648 review fixes (on `fb0444f`) | Pixel 8 Pro (42201FDJG00048), **unlocked**, Android 17 | 19 run: 17 passed (the new `PutAwayTest.finishingTheActivityParksTor…` among them; with `Tor.park()` taken out of `onDestroy` it fails, "Tor is parked once the activity finished"); `DeviceExitTest` skipped without `-e foxyExit true`, `KeystoreTest.onALockedPhone…` skipped as designed (phone unlocked) | not run (P1's) |
| 2026-10-11 | ENG-648 (`80d2be1`; the app changed after it, see `5f40e90` below) | Pixel 8 Pro (42201FDJG00048), **unlocked**, Android 17, APKs uninstalled and installed fresh (INTERNET granted) | first full run on the fresh install: 19 run, 2 failed (`PutAwayTest.aReplyAfterTheWebViewIsGoneDoesNothing`: 3 `DROPPED_LINE`s where 2 were expected; `TorRouteTest.torLeavingTheNetworkMidRequest…`: the first request answered "Foxy is not connected to Tor." just after `Tor.isRunning`); both classes alone: `OK (4 tests)`, `OK (3 tests)`; the full suite again: `OK (19 tests)`. `DeviceExitTest -e foxyExit true`: `OK (1 test)`. The direct, obfs4 and Snowflake legs: pass (below) | not run (P1's) |
| 2026-10-11 | ENG-648 (`5f40e90`, the app as pushed) | Pixel 8 Pro (42201FDJG00048), **unlocked**, Android 17, APKs uninstalled and installed fresh (INTERNET granted) | first full run on the fresh install: 19 run, 1 failed (`TorRouteTest.torLeavingTheNetworkMidRequest…`, "answered over Tor: Foxy is not connected to Tor.": the test's `Tor.restart` landed on a set-up already running, the SOCKS port moved, `circuit established` came, then every SOCKS handshake timed out for 30 s; ENG-652, logcat kept). The second fresh-install run in a row to hit it (`80d2be1` above). `TorRouteTest` alone: `OK (4 tests)`; the full suite again: `OK (19 tests)`. `DeviceExitTest -e foxyExit true`: `OK (1 test)`. The direct, obfs4 and Snowflake legs and the put-away check: pass (below) | not run (P1's) |
| 2026-10-11 | ENG-652 diagnosis: `61bc4b7` (main) with Tor at `Log info` (not committed) | Pixel 8 Pro (42201FDJG00048), **unlocked**, Android 17, APKs uninstalled and installed fresh before each run | three runs: `OK (19 tests)`, then twice 19 run, 2 failed (`PutAwayTest.aReplyAfterTheWebViewIsGoneDoesNothing` 3 `DROPPED_LINE`s for 2; `TorRouteTest.torLeavingTheNetworkMidRequest…` "answered over Tor: Foxy is not connected to Tor."). Tor's info log: each set-up's `DisableNetwork 1` killed circuits being built ("died before the first hop with no connection"), Tor recorded a failure against each one's guard, and with the primaries "not reachable" every new stream sat "waiting for circuit" (12 SOCKS handshake timeouts in each failing run, 0 in the passing one) | not run |
| 2026-10-11 | ENG-652 (`jabariennis/eng-652-tor-setup-overlap`) | Pixel 8 Pro (42201FDJG00048), **unlocked** (home screen before each run), Android 17, APKs uninstalled and installed fresh before each run | three full runs in a row: `OK (19 tests)` ×3; `DeviceExitTest` skipped without `-e foxyExit true`, `KeystoreTest.onALockedPhone…` skipped as designed (phone unlocked). 5-7 retries or restarts joined a running set-up per run (12-13 set-ups where main made 19-20); no SOCKS handshake timed out in any run | not run |
| 2026-10-11 | ENG-649 (the branch as pushed) | Pixel 8 Pro (42201FDJG00048), **unlocked**, Android 17, APKs uninstalled and installed fresh | the P3 classes (`QrDecodeTest`, `ClipboardSensitiveTest`, `SeedScreenStopTest`, `CameraUnbindTest`, `SeedProtectTest`, `FlagSecureTest`): `OK (10 tests)`. The full suite: 28 run, 1 failed, `PutAwayTest.aReplyAfterTheWebViewIsGoneDoesNothing` (3 `DROPPED_LINE`s where 2 were expected, the fresh-install flake of the `80d2be1` row); `PutAwayTest` alone: `OK (3 tests)`; `DeviceExitTest` and `KeystoreTest.onALockedPhone…` skipped as designed. Over WebView debugging: `foxy://receive?amt=50&unit=sat` opened SET AMOUNT with ₿ 50 (`[deeplink] #foxy=receive&amt=50&unit=sat`); `scan` opened the camera (`closest focus 105mm, zoom 1.00`), HOME answered `Cancelled.` and let the camera go; SHOW WORDS opened and HOME closed it, answered `{"verified":false}`; `captured` no, `notify` ok, `seedProtection` none. The by-hand P3 checks above are the person's | not run (P1's) |
| 2026-10-11 | ENG-649 review fixes (on `f856566`) | AVD `foxy_api29` (API 29 `default` arm64-v8a, emulator; PIN 1234 by `locksettings set-pin`) | `OwnPromptTest -e foxyPin 1234`: `theConfirmationIsNotAPutAway…` passed, `seedShowUnderTheScreenLock…` skipped (the image's AOSP WebView lacks a feature Foxy needs, `[foxy] this phone's WebView lacks a feature Foxy needs; the page is not loaded`). With `ownPrompt = { false }` (the fix taken out) it fails: "the epoch did not move expected:<3> but was:<4>". `SeedProtectTest` alone: `OK (2 tests)`; before its fix it failed on API 29 (`UserNotAuthenticatedException` at `Cipher.init`, outside its `runCatching`), and run straight after `OwnPromptTest` it fails because the 10 s of that confirmation still open a new time-bound key. `PutAwayTest`: 3 failed, the page never loads on this image (`Page.STARTED`). SHOW WORDS under `device` on API 28-29 is still to be run on an image or phone whose WebView loads the page | not run (P1's) |
| 2026-10-11 | ENG-649 review round 2 (yes-only confirmation rule) | AVD `foxy_api29` (API 29 `default` arm64-v8a), `/product/app/webview/webview.apk` replaced (`-writable-system`, `adb remount`) with Chromium snapshot 1716552's `SystemWebView.apk` (`com.android.webview` 157.0.8101.0; `dumpsys webviewupdate` shows it current); PIN 1234 | **SHOW WORDS under `device` on API 28-29: still no passing run.** With WebView 157 the page loads on this image (`seedShowUnderTheScreenLock…` got past its `Page.STARTED` assumption for the first time) but the run did not complete: its `guardOn` confirmation never came up (state left by an earlier interrupted run; `pm clear` afterwards), and every later `ActivityScenario.launch` hung in `Instrumentation.startActivitySync` with the main thread drawing frames without end (`-gpu host`, `-no-window` and `swiftshader_indirect` alike), so the main looper never went idle. `theConfirmationIsNotAPutAway…` and the new `aCancelledConfirmationIsAReturnAndPutsAway` hung the same way. The yes-only rule is covered by the unit tests in `PutAwayLeavingTest` and `ScreenLockConfirmationTest` only. **The API 28-29 screen-lock confirmation path (`DeviceAuth.confirm`, PutAway's yes-only rule, MainActivity's ActivityResult launcher) is unproven on a device: it has never run on an Android 9 or 10 phone. Tracked in Linear ENG-654 (High; blocks the store release, not this PR): run `OwnPromptTest -e foxyPin <pin>` on a physical Android 9/10 phone and record it here.** |
| 2026-10-11 | ENG-649 rebased on main `43dc3e5` (ENG-652), app at `39938f6` | Pixel 8 Pro (42201FDJG00048), **unlocked**, Android 17, APKs uninstalled and installed fresh, CAMERA and POST_NOTIFICATIONS granted | first full run on the fresh install: 31 run, 1 failed, `TorRouteTest.torLeavingTheNetworkMidRequest…` ("answered over Tor: Foxy is not connected to Tor."): the retry and the test's restart joined the running set-up (one SOCKS listener, `circuit established`), the page's first requests went through, then every SOCKS handshake timed out (7 `SocketTimeoutException`s) until the test's own deadline; logcat kept. The full suite again: `OK (31 tests)`, no SOCKS timeout. Skipped as designed both times: `DeviceExitTest` (no `-e foxyExit true`), `KeystoreTest.onALockedPhone…` (phone unlocked), the three `OwnPromptTest`s (API 28-29 only). Then `pm clear` and a launch: Tor up (`transport: "direct"`) 11 s after `SOCKS on`, and a mint of 8 on testnut.cashu.space over Tor claimed (`8`, after one `Quote not paid` retry) | not run |
| 2026-10-12 | main `d856d3b78456fe69a891135363bab3d25f70787c` (ENG-669's `TapCrypto` and `TapCryptoOnDeviceTest`, unchanged on ENG-670), run by the architect | Pixel 8 Pro (42201FDJG00048), Android 17 | `am instrument -e class io.islandbitcoin.foxy.TapCryptoOnDeviceTest`: `OK (3 tests)`. Tink's X25519 and Conscrypt's ChaCha20-Poly1305 give iOS's bytes from `fixtures/tap-vectors.json`: the tap to pay hard gate (ENG-670, ENG-671) is met. `TapGattOnDeviceTest`, `BluetoothApproveTest`'s ENG-670 form and the two-phone steps: pending, the person's | not run |
| 2026-10-12 | ENG-679 (`jabariennis/eng-679-scan-filter` on main `916411d`; the scan with no hardware filter) | Pixel 8 Pro (42201FDJG00048), **unlocked** (no keyguard), Android 17, debug build installed over the person's (`install -r`, wallet kept) | not run (no instrumentation). The payer's scan, `dumpsys bluetooth_manager`, Foxy's scanner: **before** (main `916411d`, Foxy on its home screen 595 s): LowLatency, filter `[ ServiceUuid=00000000-… ServiceUuidMask=00000000-… ]`, **Number of results 0 / 0 / 0**. **After** (this build, `force-stop`, launched, home screen 37 s): LowLatency, ALL_MATCHES, **no filter line**, **Number of results 0 / 924 / 924** (1273 a minute later). The iPhone Max that was on the air beside it was heard at once: `[tap] pay: a receiver at -26 dBm (needs -33, advertised), connecting`, `that phone is a iPhone14,3`, `handshake: promising a key`, then **`a piece would not go — ATT error 8`** (the first write to the iPhone's in door refused, Insufficient Authorization) and the link let go, twice. Nothing was paid; that write is the next thing the two-phone test (`Tap to pay: the Pixel pays`, step 4) has to get past | not run |
| 2026-10-12 | ENG-679 second change (the quiet link's silence counted from its services; late GATT answers dropped), `jabariennis/eng-679-scan-filter` | Pixel 8 Pro (42201FDJG00048), **unlocked** (no keyguard), Android 17, debug build installed over the person's (`install -r`, wallet kept) | not run (no instrumentation). Foxy on its home screen for 1 min 45 s after `force-stop` and launch: the scan unfiltered (no filter line), Number of results 0 / 2413 / 2413 in its first two minutes; **no `[tap]` line at all**: no Foxy receiver was on the air near the Pixel (the iPhone Max was not receiving), so whether the payer now gets past `handshake: promising a key` is the person's two-phone test (step 4 of "Tap to pay: the Pixel pays"). Nothing paid | not run |

### P2 device exit, 2026-10-11 (Pixel 8 Pro 42201FDJG00048, debug builds of ENG-648)

Every leg ran on `5f40e90`, the app as pushed, with the phone unlocked
throughout (the keyguard checked before each leg). The direct leg started
from `pm clear`; obfs4 and Snowflake followed with `am force-stop` between,
so the balance carries over.

| Leg | Result |
|---|---|
| direct (`pm clear`, then launch) | Tor up 7.1 s after the page asked (`transport: "direct"`); a mint of 64 sats claimed and a melt of 8 paid on testnut.cashu.space over Tor (`{"claimed":true,"paid":true}`, balance 0 → 64 → 53) |
| obfs4 (`FoxyForceTransport obfs4`) | up in 19.2 s through obfs4 (`transport: "obfs4"`); mint and melt over Tor (53 → 117 → 106) |
| Snowflake (`FoxyForceTransport snowflake`) | up in 18.6 s through Snowflake (`transport: "snowflake"`); mint and melt over Tor (106 → 170 → 159) |
| CONTINUE WITHOUT TOR | `DeviceExitTest -e foxyExit true`: `OK (1 test)`: Tor parked, the dialog's Continue pressed, a mint and a melt over the open connection, then off again |
| put away with Tor up | Tor up (direct), then `input keyevent KEYCODE_HOME`: `[foxy] tor: off the network while Foxy is in the background` 5.8 s later; 30 s away, then `am start` brought the task back: `setting up a private connection (back after 29s)`, a new SOCKS port, `circuit established` and the page's `tor: "up"` 1.5 s after the return; a mint of 8 claimed over Tor (212 → 220) |
| a Tor that stops while away | not triggerable on the phone with the allowed actions (ending Tor's thread without ending the app needs more than `am`/`pm`/`input`): covered by unit tests only (`TorMachineTest`: `aStoppedTorPutAwayIsLaunchedAgainByTheNextActivity`, `aRetryWhileAwayLaunchesAStoppedTorOffTheNetwork`, `aStartWhileAwayLaunchesAStoppedTorOffTheNetwork`, `aRetryWhileAwayLaunchesATorThatStoppedWhileParkedOffTheNetwork`, `aTorLaunchedWhileAwayBootsOffTheNetwork`) |
| instrumented suite | `OK (19 tests)` above (the second full run; the first run's failure is in the row above) |

### P2 leak test, 2026-10-11 (AVD foxy_leak: API 35 google_apis arm64, emulator 37.1.11; the debug build of ENG-648)

| Mode | Capture | Foxy's flows | Result |
|---|---|---|---|
| direct | 65,508 packets, 48 DNS queries (the OS's) | 4: Tor relays (guards and directory) | no leak; Tor up in 13 s, mint and melt over Tor |
| obfs4 | 70,291 packets, 52 DNS queries | 16: the seven obfs4 bridges, nothing else | no leak; up in 23 s, mint and melt |
| Snowflake | 77,765 packets, 69 DNS queries | 71: the CDN front (TCP 443, by the front's name), STUN (UDP 3478, by the servers' names), the volunteer's ICE candidates (UDP) | no leak; up in 78 s, mint and melt |
| CONTINUE WITHOUT TOR | 13,325 packets, 51 DNS queries | 10, every one after the opt-out marker: the resolver, minibits (the page's default mint), Kraken and Bitstamp (the price), testnut | no leak; nothing before the opt-out; mint and melt over the open connection |

No Tor-mode run looked up any of Foxy's names or any onion.

## The 2dd2b216 pin (first run, card speed, seed order)

Not provable off a phone; run on a real device before a release:

1. **Bluetooth after the opening screen** (API 31+ and an API 28-30 phone): a fresh install shows no system Bluetooth
   question at launch, nor on home; the first RECEIVE asks Foxy's question; APPROVE puts up Android's "Nearby devices"
   question once; REJECT leaves the radio off (no advertising seen from a second phone's scanner, no system question)
   on RECEIVE, home and SEND; TAP then shows BLUETOOTH NOT ALLOWED, and its OPEN SETTINGS puts up Android's question
   (API 31+) and goes on the air; allowing "Nearby devices" in Android's settings and coming back goes on the air with
   no question. An upgrade from a build whose permissions were granted asks nothing.
2. **ERASE asks once**: with FACE / FINGER LOCK on, ERASE asks for the biometric or the screen lock exactly once (the
   settle before the delete reads no seed); the log does not say the counters were not settled first, the store asleep
   or awake (the tag comes from `foxy.store.seedtag`, written at the seed's first read or write by this build).
3. **The counter record's time on real storage**: after a reserve, `foxy-counters-seed.json` names the counter file with
   nine digits of nanoseconds that are not all zeros (`Os.lstat` `st_mtim` on f2fs/ext4), and a second process reserving
   on finds the record matching (no "set aside" in the log). A kill (`adb shell am kill`) between a seed write and its
   set-aside, then a restart, gives the new seed counters from 0 (the log: "counted for another seed; set aside").
4. **Card command times**: a debug build's card tap logs "[foxy] card: commands this sheet: …" with the card's time per
   command (`cardTimes`); a release build logs none. Compare the work times with the iPhone's for the same card.

## The c5754036 pin (build 2)

Not provable off a phone; run on a real device before a release:

1. **The card sheet's line, once a sheet**: a debug build writes exactly one "[foxy] card sheet: …" line for every sheet,
   whichever way it ends: the tick, the "!", Cancel, the minute's wait, Foxy put away mid-sheet, and a load's second
   sheet ("Tap the card again.") opened right after the first. Putting Foxy away (or turning the screen off) during the
   tick's 1.2 s hold writes the line "gone not seen" about six seconds later with "[card] sheet: Foxy's sheet said
   nothing of its end in 6 s" before it; a release build writes neither.
2. **A load is two taps**: ADD FUNDS onto a card reads it on one sheet, lets it go, and writes on a second sheet
   ("Tap the card again."); the first sheet is gone before the wait for the mint (no sheet stays up through the
   mint's answer), on a 2.3 card and on a 3.0 or 3.1 card where one is at hand.


## The 69108290 pin (build 2.1)

Not provable off a phone; run on a real device before a release:

1. **Any trip away locks**: with a PIN set, go to Recents and straight back (under a second), and again after a few
   seconds: each trip that put Foxy away (Tor parked or not) comes back to FOXY IS LOCKED (`_resumed(1)` at least). Note
   how short a trip Android still reports as no stop at all (ProcessLifecycleOwner waits 700 ms): such a trip lets
   nothing go and locks nothing.
2. **Nothing native over the lock**: with a host dialog ("Allow Foxy to contact …?"), a card's question or the screen-lock
   question's dialog up, put Foxy away and come back: the dialog is gone and was answered no; the scanner is gone
   (cancelled) and its camera off.
3. **A new website asks first**: pay a payment request whose post target is an https website Foxy has not contacted:
   the host dialog comes up before anything is sent; Don't Allow says "You did not allow Foxy to contact …"; Allow pays.
4. **TLS per circuit**: over Tor, two mints on two circuit labels; a debug build's network logs show no TLS session
   resumed across labels, and requests on one label still resume.
5. **A card chosen twice**: an owner's tap where the page chooses the applet again mid-tap (a lost card found again):
   a top-up after it still signs for the card held; nothing about limits is signed unasked.

## Captive Wi-Fi hint, in the price pill (b32/captive)

Needs phone, and the page re-pinned to a build that carries the pill (iOS b32/captive-pill): until then the pinned page drops
the `captive` field and shows nothing. `CaptiveHintTest` proves the rule and its transitions, `TorConfigTest` that the `_privacy`
snapshot carries `captive` as a boolean; these steps prove Android's own flag reaches the pill.

1. **A sign-in Wi-Fi shows it in the pill.** Join a Wi-Fi that wants a sign-in (a hotel or airport network, or a test access
   point with a portal) with Foxy open and not yet connected. The price pill, where CONNECTING / OFFLINE / MINT NOT ANSWERING
   show, reads SIGN IN TO WI-FI in the same amber, and the debug log has `network: captive portal reported`. No separate strip
   is drawn. Nothing else is sent: the log shows no new request.
2. **Tapping it** opens the connection card, whose line reads "This Wi-Fi may need you to sign in. Open your browser." and
   does not try Tor again.
3. **Signing in clears it.** Open the browser, sign in. The pill goes back to CONNECTING (then to the price) as soon as Android
   marks the network validated (`network: captive portal cleared`), without leaving Foxy.
4. **Changing network clears it.** With the pill up, switch to mobile data or another Wi-Fi: it goes at once, and comes back
   only if the new network is itself a portal.
5. **An ordinary Wi-Fi never shows it**, and neither does mobile data or a VPN, and once Tor is up the pill never says it.
6. **Words in other languages** are still English until translated (the line is the page's, not an Android string).

## Connections that drop (build 4, 2026-11-26; needs phone)

Tested in the JVM only (ReconnectTest, B4ConnOnionPostTest, OnionInboxTest, TorMachineTest, NostrDeliveryTest). Over real Tor:

1. **A relay that goes is asked again** (REL-CONN-03): with RECEIVE open, airplane mode for 20 s and back: "a relay is asked
   again in Ns" lines, and a Nostr payment to the same code still arrives.
2. **An onion payment whose receiver is slow** (REL-CONN-29): a receiver whose mint takes over 30 s: the payer waits and shows
   paid, with no Nostr send in its log.
3. **Thirty-two places** (REL-CONN-30): pay a request while another app holds four idle connections to the inbox's loopback
   port (where the unix socket could not be had): the payment is taken.
4. **An onion address's end** (REL-CONN-31): close RECEIVE while Tor is not answering its control link: on the next address
   made, "onion address(es) left up are ended", and the old address no longer answers.
5. **Nostr quorum** (REL-CONN-28): one relay unreachable: SENT within a few seconds, not 25 s.

## Instant pay: the mint's NUT-17 socket (build 4; needs phone, after the re-pin)

Built ahead of the next pin (iOS 439258b6): the pinned page does not ask for a socket yet, so this runs once the page is
iOS build 4's. Tested in the JVM only (MintPushTest, MintPushesTest, MintPushWireTest over the fake Tor, MintPushBridgeTest:
every poll as with no socket, whatever the socket does). On the emulator or a phone, over real Tor, at Forge (sat) or
Minibits, with the payer's phone beside it; read this one's `watch: invoice paid, seen by socket` (or `by poll`) line:

1. **Paid at once:** an invoice paid within ten seconds. **Pass:** PAID within about a second of the payer's "paid",
   `socket`; nothing but Tor's in a capture (the leak test's).
2. **Left open two minutes, then paid:** **Pass:** as 1; a `poll` that took over 5 s is a fail.
3. **Airplane mode 20 s while waiting, then paid:** **Pass:** `the mint's socket ended; polling goes on at its own pace`,
   polls every one or two seconds throughout, a new `socket is open` within about twenty seconds of the return, PAID
   within a second or one poll.
4. **Foxy put away 40 s and back while waiting, then paid:** **Pass:** the socket ended on the way out (told CLOSED),
   polls resume at once on the return, PAID as in 3.
5. **CONTINUE WITHOUT TOR on, Tor off:** **Pass:** no socket (`could not be opened`), and PAID by poll as before.

## b4/radio: the radio when it is having a bad day

Not provable off a phone; each is **needs phone**, the keeper's, on the **Pixel 8 Pro** (the debug build of `b4/radio`)
paired with the **iPhone** (Foxy at the same round, a debug build so its diary prints `[tap] receive:` lines). Nothing
here moves money unless the keeper chooses to (the payment steps fall under "Real money": at most 100 sats, the
keeper's own mint). Follow the Pixel with
`adb logcat --pid=$(adb shell pidof io.islandbitcoin.getfoxy) | grep -E '\[tap\]|\[card\]'`. The JVM covers the
logic (`TapRadioReliabilityTest`, `NfcCardLinkTest`, `CardBatchTest`, `CardKeptCacheTest`, `CardTapDeliveryTest`); these
show the phones agree.

1. **Android GATT 133: connects that fail are rested, then the tap goes through** (needs phone; REL-CONN-40). Crowd
   Bluetooth: a pair of earbuds playing and a watch connected to the Pixel. The iPhone on RECEIVE → an amount → NEXT.
   Hold the Pixel (home screen) to it, then toggle the iPhone's Bluetooth off and on twice in Control Center while it
   is held there. **Pass:** the Pixel's diary shows `that phone is not connected to again for 0.4 s`, then `1.0 s`,
   `2.5 s` as failures repeat (never a connect every 100 ms), and after a `GATT 133` once, `the scan rests while this
   link is made`; with the iPhone's Bluetooth on and left on, the tap goes through (the four digits on both screens)
   within about 6 s, with no ANR and no `could not stop the scan`. Run `adb shell dumpsys bluetooth_manager | grep -c
   'App is scanning too frequently'` after: 0.
2. **Bluetooth turned off mid-tap on the Pixel as payer** (needs phone). The four digits on both screens, the payment
   not yet sent: turn the Pixel's Bluetooth off from Quick Settings. **Pass:** the Pixel's page says the other phone is
   no longer connected within a second; the iPhone shows the payer gone and goes back on the air; turning Bluetooth on
   again on the Pixel starts the listen with no second `tapPayStart` (the diary's `listening again`), and a fresh tap
   goes through. Then the same with the payment handed over (SEND pressed): the Pixel says what became of it or that
   it does not know, never a payment shown sent with no answer.
3. **Bluetooth turned off mid-tap on the Pixel as receiver** (needs phone). The Pixel on RECEIVE → an amount → NEXT,
   the iPhone paying: at the four digits, turn the Pixel's Bluetooth off. **Pass:** the Pixel's page shows the radio off
   at once; turned on again, TAP puts it back on the air (`on the air as …`) and the iPhone's next tap goes through. With
   the payment crossing, the Pixel's page answers it or says it did not hear it whole; the diary never shows `the rest
   of that message` followed by a payment shown paid.
4. **Two payers on one receiver** (needs phone; three phones: the Pixel receiving, the iPhone and a second phone
   paying). Both payers held to the Pixel at once. **Pass:** one of them gets the four digits; the other's diary says
   it was not the one (its first word refused, ATT error 8 on an iPhone) and it does not pay; the Pixel's diary shows
   `another phone tried to join; ignored`. Neither payer is left with half a message: if the Pixel's diary says `the
   payer has part of that message; the link is let go`, that payer's page says the link was lost and a fresh tap works.
5. **The MTU and the priority** (needs phone; PERF-APP-10). A Pixel-to-iPhone tap with a payment of 10 or more pieces.
   **Pass:** the Pixel's diary has no `an MTU of 517 was never answered`; `adb shell dumpsys bluetooth_manager` during
   the tap shows the connection interval at 7.5 to 15 ms (high), and 10 s after the tap ends back at 30 to 50 ms
   (balanced); the payment crosses in under 2 s from SEND to the answer for a 4 KB payment. With the Pixel as payer to a
   second Android receiver (which serves no model number), TAP TO PAY shows within half a second of holding the phones
   together, not after 1.5 s.
6. **A card pulled mid-command** (needs phone; REL-CONN-43). The keeper's card, ADD FUNDS or a read: pull the card
   away while the sheet says "Reading the card". **Pass:** the sheet says the card left (or the page asks to hold it
   again) within about a second, never after 10 s; holding the card back once (one lift and one tap, not two) reads it.
   Then hold the card still against the phone, slightly off the antenna, until `a card that would not connect; still
   looking` shows in the diary: the card is found again within half a second without lifting it (`reader mode` off and
   on, at most twice).
7. **A batch of reads** (needs phone; PERF-CARD-08). A debug build's card tap logs `[foxy] card: commands this sheet:
   …`: a card's read (GET_INFO, GET_KEY, the record, the pieces) and a payment's proofs show their commands with no
   gap of more than a few milliseconds between them where they were one `cardSendMany`. Compare the sheet's whole time
   with the same card on the build before; a 21-piece withdraw should be at least 200 ms shorter. Nothing a batch does
   is refused that the card would take one at a time.
8. **NDEF cold launch: from the unlock to the card screen** (needs phone; PERF-CARD-13). Force-stop Foxy and lock the
   phone. Tap the card to the back of the locked Pixel; unlock (PIN or fingerprint) when Android asks. Time from the
   unlock to the card's screen in Foxy (a screen recording, frame by frame). **Pass:** under the previous build's time by
   at least 200 ms once the page sends `cardTapReady` (the iOS round's page; this pin's page does not send it, so until
   the re-pin the time is the same as before, and the 300 ms asks are the fallback); Foxy's PIN lock still comes first
   when one is set, and the card's screen only after it. The same with Foxy left in the background (not force-stopped):
   the card's screen after FOXY IS LOCKED, never over it.
9. **Away before the answer** (needs phone; M1 of the b4/radio review). Pay the iPhone by tap from the Pixel and, the
   moment SENDING shows on the Pixel, press Home (or lock it) before the answer comes. Wait 40 s, then come back to Foxy.
   **Pass:** the Pixel shows SENT within a few seconds of coming back (`no answer to the payment yet, and Foxy is away`
   and then `asking the receiver to say it again` in the log), never NOT PAID, and nothing goes over the onion for it.
   Repeat with two minutes away.

## The Build 31 catch-up (android-b31, iOS ab276d8b; needs phone)

1. **No system Paste, no drop.** Long-press any text field of the page (the amount, SEND's address, NAME CARD's name):
   **Pass:** the selection menu shows no Paste; the keyboard's own Paste key puts nothing in; text dragged in from another
   app (split screen) is refused. PASTE on SEND still reads the clipboard through Foxy (`clipboard`).
2. **A Nostr secret key or a long text on the clipboard.** Copy an `nsec1…` (and the same split by a line break), then a
   200 KB text, and press PASTE on SEND each time. **Pass:** nothing is pasted, the log says "the clipboard held a Nostr
   secret key" or "longer than 262144 characters".
3. **A Cashu Card 3.3's printed code** (needs a 3.3 card; no money beyond a test amount). Set it up on this phone with
   the PIN, pay its printed code from another phone, then open MY CARDS. **Pass:** the deposit is found (MONEY FOUND)
   without a tap; a reset or a hand-over of the card wipes its viewing key (`cardViewKey wipe` in the log), and so does
   a new or restored seed.
4. **A melt held PENDING.** Pay an invoice whose route takes a while. **Pass:** the pending screen settles within seconds
   of the mint saying PAID (the melt socket's nudge, `_meltPushed`), or at its 30 s / 150 s sweeps as before.
5. **First install.** Uninstall, install, open. **Pass:** the splash stays up while the page unpacks (up to 20 s), never
   a blank page.

## No frames in the page (iOS Build 30's rule), the red team on an emulator, 2026-12-05

AVD `foxy1` (Android 16, API 36, arm64), WebView 133.0.6943.137, a debug build of
branch `android-frame-guard`, the page driven through its remote inspector:

```
adb forward tcp:9333 localabstract:webview_devtools_remote_$(adb shell pidof io.islandbitcoin.getfoxy)
node tools/no-frames-redteam.js 9333
```

All 29 attacks of `conformance/lib/no-frames.js` kept no frame and had no frame's
window, run one after another in the live page (createElement and createElementNS
by every name, prefix and namespace; a name that changes between reads; every
parser into the page and into closed shadow roots; srcdoc, about:blank, data:,
blob:, object and embed frames by markup with their window read at once; frames
from timers, microtasks and animation frames; the streaming markup methods; XSLT;
document.write/open; execCommand insertHTML; window.open; mutation events; a page
that replaced the guard's built-ins). Also tried by hand: insertAdjacentHTML
called on a shadow root, document.write called on another document, a table
caption, noscript/xmp/plaintext markup, `is="iframe"`, a `javascript:` URL, a
paste: none made a frame. `fetch('index.html')` answers 403 and the field log says
`a frame's document refused` (the native backstop). Cold launch, 8 runs each, the
same emulator: DOMContentLoaded median 579 ms with the guard, 595 ms without;
load 1,785 ms with, 1,872 ms without (no slowdown seen). Headless desktop
Chromium 158: the bundle unpacked 6 to 14 ms later with the guard (2-4 %).

Second run, 2026-12-05, after the review's L1/L2 fixes: the red team again 29/29
ok on the same emulator; `PageBootTest` 2/2 pass with `Page.eval` posted to the
main thread (it no longer waits for an idle that the Tor gate's endless CSS
animations never give). The run is slow: `ActivityScenario` itself still waits
for that idle when it launches and closes the activity (test 1 took 9 minutes,
test 2 three).
