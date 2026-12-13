# Foxy for Android

A Cashu ecash and Lightning wallet for Android that reaches the mint only
through its own Tor. The Android port of [Foxy for iOS](https://github.com/getfoxy/iOS).

- **Ecash and Lightning.** Holds ecash from a mint you choose, and pays and is
  paid over Lightning or as ecash.
- **Tor built in.** Every request goes through Foxy's own Tor or is refused,
  unless you choose, in an Android dialog, to continue without it until Tor
  connects or the app closes.
- **Tap to pay.** Ecash handed from one phone to another over Bluetooth,
  between Android phones and iPhones. Paying by tap needs Android 12 or later.
- **Twelve words.** The seed is sealed with a key in the Android Keystore and
  is in no backup.

**Status.** The page is iOS Build 34's. This version has been tested on
emulators, not yet on a phone with a card or a second phone; earlier ones were
run on a phone too ([docs/DEVICE-TESTS.md](docs/DEVICE-TESTS.md)). An earlier version (0.1.2) is on
Google Play **internal testing**; this one is not released yet. It has had no formal audit. **Do not
hold in it what you would not carry in cash.**

## How it is built

Foxy's wallet is a web page (cashu-ts underneath) hosted by a thin native shell
that does what a page cannot: Tor, the seed, the camera, Bluetooth, NFC,
notifications. The iOS page ships here **byte for byte**, at getfoxy/iOS
`803dbb05` (Build 34, [core/PIN](core/PIN)); the Android app is a Kotlin host
and an Android System WebView that answer the same bridge.

## What is in

- Lightning: invoices, Lightning addresses and LNURL; ecash sent and received;
  bitcoin on chain through a mint that offers it; the price and its chart.
- Tor with obfs4 and Snowflake bridges, separate circuits, and a question
  before a new host is contacted.
- The seed screens, restore from the words, a PIN, and the screen lock.
- The scanner (animated codes too), the guarded clipboard and share.
- Tap to pay, both sides, and payment requests paid phone to phone over an
  onion address, over Nostr relays, or to a website.
- The Ecash ID: a name you give out to be paid at.
- The Foxy Card / Cashu Card over NFC, protocol 2.3 and later: set up, load,
  read, pay, limits and PIN. Older cards are refused.
- SOMETHING NEW, a check about every six hours for a payment waiting (off until
  you turn it on).
- ASK FOXY, FIND LOST MONEY and REPORT A PROBLEM.

## What is not

- **Diagnostics.** iOS can send anonymous timings if you allow it; Android
  sends none and has no switch for it.
- **Orbot.** Foxy uses its own Tor only.
- **Cashier codes** for a shop's till cannot be made.
- The fifteen-day reminder, and a shake of the phone to copy the logs.

Each of these is marked LATER in `conformance/contract.json`, with what the
page is told instead.

## Build and test

JDK 17 and the Android SDK, platform 37.1:

```sh
git clone https://github.com/getfoxy/android.git && cd android
./gradlew assembleDebug
```

```sh
# the app: unit tests, lint, and no network code outside network/
./gradlew testDebugUnitTest lintDebug
tools/check-no-network.sh

# the page is the pinned one, and it runs against the bridge's contract (Node 22)
tools/verify-core.sh
cd conformance && npm ci && npm test

# the card, end to end: the Cashu Card's own applet (protocol 3.2, the commit
# in tools/cardsim.PIN) in a card simulator; needs Maven
tools/cardsim-test.sh

# on a phone or an emulator
./gradlew connectedDebugAndroidTest
```

With `FOXY_IOS_REF=/path/to/ios-clone`, the conformance suite also checks every
iOS `file:line` the contract and the docs cite. CI
([.github/workflows/ci.yml](.github/workflows/ci.yml)) runs all but the last on
every push and pull request.

Dependencies are pinned by version (`gradle/libs.versions.toml`) and by SHA-256
(`gradle/verification-metadata.xml`), checked on every build. After changing
one, write the hashes again on macOS and on Linux:
`./gradlew --write-verification-metadata sha256 help testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest`.
Tor is Guardian Project's `tor-android`, whose signature
`tools/verify-tor-android.sh` checks; after moving that pin, run it with
`--fetch` and commit the new signatures.

## Where things are

| Path | What |
|---|---|
| `app/` | the Kotlin app; JVM tests in `app/src/test` and `app/src/testDebug`, tests for a phone in `app/src/androidTest` |
| `core/` | the iOS page and its pin, never edited here; `tools/sync-core.sh <commit>` moves it |
| `conformance/` | the bridge's contract, and a suite that runs the page against it |
| `tools/` | the checks above, the Tor leak test, and the scripts that make vectors and art |

## Documents

- [The bridge](docs/BRIDGE.md): every message between the page and the app.
- [The network](docs/ROUTE.md): how requests leave, and every host.
- [Security claims](docs/SECURITY-INVARIANTS.md): each one, with the test that proves it.
- [From iOS to Android](docs/ANDROID-MAPPING.md): what each iOS part became.
- [Device tests](docs/DEVICE-TESTS.md): what is checked on a phone.
- [Release](docs/RELEASE.md) and [the Play listing](docs/store/README.md).
- [Privacy policy](docs/PRIVACY.md).

## Licence

MIT for the code ([LICENSE](LICENSE)). The page and the art come from Foxy for
iOS under its own terms ([core/UPSTREAM-LICENSE](core/UPSTREAM-LICENSE),
[app/art/NOTICE.md](app/art/NOTICE.md)).
