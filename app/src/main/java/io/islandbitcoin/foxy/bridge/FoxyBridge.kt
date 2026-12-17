package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.debug.FieldLog
import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.flashcard.CardLink

/**
 * What the bridge needs from the WebView's side: everything here runs on the
 * main thread, and [evaluate] does nothing once the WebView is gone.
 */
interface PageHost {
    /** Posts to the main looper. */
    fun post(action: Runnable)

    /** evaluateJavascript in the page's main frame; a no-op once the WebView is destroyed. */
    fun evaluate(js: String)

    /**
     * evaluateJavascript with its result, as JSON text (WebHost). A host that
     * cannot read one evaluates and answers "true", so what waits on the answer
     * runs once rather than again on every call.
     */
    fun read(js: String, answer: (String?) -> Unit) {
        evaluate(js)
        answer("true")
    }

    /** The page has the screen covered: the splash can come down. */
    fun covered()

    /** Keep the screen lit while a screen is looked at (FLAG_KEEP_SCREEN_ON). */
    fun keepAwake(on: Boolean)

    fun haptic(kind: String)

    // MARK: The platform's doors (P3). Main thread unless said; each has a
    // default that refuses or does nothing, which is what a host with nothing
    // to show them on answers.

    /** Posts to the main looper after `ms`. */
    fun later(ms: Long, action: Runnable) {}

    /** The page's size in CSS px, for the rectangle checks; null with no page. */
    fun pageSize(): Pair<Double, Double>? = null

    /** The full-screen scanner: `done(text, null)` or `done(null, error)`, once. */
    fun scan(prompt: String, done: (text: String?, error: String?) -> Unit) = done(null, PlatformRules.NO_SCANNER_VIEW)

    /** The camera laid over the page at `rect` (checked), each code to `onCode`; false with nothing to show it in. */
    fun previewShow(rect: PlatformRules.Rect, onCode: (String) -> Unit): Boolean = false

    /** The camera pane down and the camera let go; nothing when there is none. */
    fun previewStop() {}

    /** The clipboard's text, read now, because the page asked on a tap; "" for none. */
    fun clipboardText(): String = ""

    /** Whether Foxy's window has the input focus now: Android 10+ hands the clipboard only to the focused app (ClipboardAsk). */
    fun hasFocus(): Boolean = true

    /** Whether a screen of Foxy's own is over the page (a seed screen, the scanner, the share or save screen asked for). */
    fun nativeScreenUp(): Boolean = false

    /** Copies `text`; `sensitive`: marked so, and cleared after 120 s if it is still Foxy's. */
    fun copy(text: String, sensitive: Boolean) {}

    /**
     * Whether Foxy is in front now (the activity started). A share or export sheet asked for just before Foxy went to
     * the background is never shown after it, over FOXY IS LOCKED (iOS 438a52c6, F8).
     */
    fun inFront(): Boolean = true

    /** The soft keyboard raised for the field the page has focused (NAME CARD, [NameField]). Main thread. */
    fun raiseKeyboard() {}

    /** The share sheet with `text` as plain text: null when it went up, else why not. */
    fun share(text: String): String? = PlatformRules.ALREADY_OPEN

    /**
     * The system's "save as" screen for a text file named `name` (exportText, Build 26):
     * the person chooses where it goes, and only then is `text` written there.
     * `done(answer, null)` with "saved" or "cancelled", or `done(null, why)`; once.
     */
    fun exportText(name: String, text: String, done: (text: String?, error: String?) -> Unit) = done(null, TextExport.NO_SHEET)

    /** Whether there is a screen to show the "save as" screen from (iOS: a presenter). */
    fun exportReady(): Boolean = false

    /** A local notification with native's words. */
    fun notify(title: String, text: String) {}

    /** A biometric (with `passcode`, or the screen lock) asked with `reason`: "yes", "no" or "unavailable". */
    fun biometric(reason: String, passcode: Boolean, done: (String) -> Unit) = done("unavailable")

    /** This app's own settings page: null when it opened, else why not. */
    fun openSettings(): String? = PlatformRules.NO_SETTINGS

    /** `url`, one of [PlatformRules.COMPANY_SITES], in the phone's browser: null when it opened, else why not. */
    fun openUrl(url: String): String? = PlatformRules.BROWSER_WOULD_NOT_OPEN

    /** Whether the screen is being recorded or mirrored now. FLAG_SECURE keeps Foxy out of any capture, so Android says no. */
    fun captured(): Boolean = false

    /** A native yes-or-no, in the one queue (PromptQueue): `done` once; the function returned cancels it (a no). */
    fun ask(prompt: Prompt, done: (Boolean) -> Unit): () -> Unit {
        done(false)
        return {}
    }

    /** A native question is on screen. */
    fun alertShowing(): Boolean = false

    /** The device owner, asked by Android after a seed alert's yes (M8); true on a phone with no screen lock. Blocks: never on the main thread. */
    fun deviceOwnerApproves(reason: String): Boolean = false

    /** Foxy's SHOW WORDS screen; `done(verified, revealed)` once it is gone. False with nothing to present it from. */
    fun showWords(words: List<String>, verify: Boolean, done: (Boolean, Boolean) -> Unit): Boolean = false

    /** Foxy's ENTER WORDS screen; `done(phrase)` (null when closed) once it is gone. False with nothing to present it from. */
    fun enterWords(wordlist: List<String>, done: (String?) -> Unit): Boolean = false

    /** The seed screen up now, if any, closes with the answer its back button gives. */
    fun closeSeedScreen() {}

    /**
     * A new card link for one session (ENG-667): the radio and Foxy's card sheet
     * on a phone with NFC, the card simulator over loopback in a debug build
     * that asks for it or has no NFC, null with neither (the page is told NFC
     * is not available). Main thread.
     */
    fun cardLink(): CardLink? = null

    /** The page has put its card-tap door up (`cardTapReady`, PERF-CARD-13): a card tap waiting for it is told now. Main thread. */
    fun cardTapReady() {}

    /**
     * The phone's Bluetooth for tap to pay (ENG-670), or null on a phone with
     * none Foxy can use, which answers every Bluetooth question `unsupported`
     * (ENG-656). Asked once, on the main thread.
     */
    fun bluetooth(): io.islandbitcoin.foxy.tap.TapBluetooth? = null

    /** The accelerometer's shake while [on] (shake to TAP), [onShake] on the main thread; off lets the sensor go. */
    fun shakeSense(on: Boolean, onShake: () -> Unit) {}

    /** This phone's model (`Build.MODEL`), for which edges a payer holds to a receiver (TapEdges, ENG-671); "" when unknown. */
    fun deviceModel(): String = ""
}

/**
 * The page ↔ native contract (docs/BRIDGE.md), as P3 serves it: a port of
 * Foxy/Bridge/FoxyBridge.swift's dispatch and reply path.
 *
 * One table: the 18 P1 actions, the 7 P2 actions ([NetBridge]: Tor's snapshot,
 * RETRY, CONTINUE WITHOUT TOR, and the three requests that leave through
 * Route), the 47 P3 actions ([SeedBridge]'s screens, adopting, wiping and
 * protection, and a card's owner key; the card's signed time; [CardBridge]'s
 * card session (ENG-667); [PlatformBridge]'s camera, clipboard, share, notifications,
 * biometric and the rest; [TapBridge]'s Bluetooth question, the receive
 * screen's TAP and tap to pay's receiving side, ENG-670, and its paying side,
 * ENG-671; [DeliveryBridge]'s onion inbox and post, ENG-672, and its Nostr key and
 * `nostrSend`, ENG-677, whose payments are answered from the same registry as the
 * tap's, [InboxAnswers]), and the `p1` stubs of conformance/contract.json
 * for the LATER phase ([ContractStubs], generated from it), which answer the
 * actions the page asks before anything else. A P3 action's stub is never put in the table: every P3
 * action is answered by its real handler. Every other action is answered
 * "Unknown action: <name>"; `{haptic}` buzzes and answers nothing; anything
 * else, `{username}` included, is ignored (S15). Only the staged page's main
 * frame at the asset origin is heard (S14).
 *
 * With the native store awake for a page that asks for it ([store]), every
 * action but `storePut` passes the store's gate on its way to its handler
 * (webstore/StoreGate, S38); with none, every action runs as before, unless
 * the store's session was stopped with its page still up ([storeShut]): then a
 * gated action is refused until the next page is loaded.
 */
class FoxyBridge(
    private val host: PageHost,
    seedEnvironment: () -> io.islandbitcoin.foxy.keychain.SeedEnvironment,
    seedExecutor: java.util.concurrent.Executor,
    private val isDebug: Boolean,
    netEnvironment: NetEnvironment = NetEnvironment.noRoute(),
    /** A monotonic clock in ms: the notification throttle's and the words screen's pause. */
    clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** The onion inbox and post (ENG-672): Tor's onion services, the inboxes, the post. */
    deliveryEnvironment: DeliveryEnvironment = DeliveryEnvironment.none(),
    /** Where a card's kept moves and lifts live between taps (CardOwnerGate): files in noBackupFilesDir on a phone. */
    cardKept: CardKept = CardKept.Memory(),
    /** Where the screen lock is asked after a card question's yes; a thread of its own unless a test gives one. */
    cardOwnerExecutor: java.util.concurrent.Executor? = null,
    /**
     * The clock a card yes's 90 seconds are counted on (CardOwnerGate), in ms: one that
     * keeps counting while the phone sleeps, `SystemClock.elapsedRealtime()` on a phone
     * (WebHost). The JVM tests drive it.
     */
    cardClock: () -> Long = clock,
    /**
     * Where a card's secrets c are kept (CardSecrets), one list per card by its key: a sealed file in
     * noBackupFilesDir on a phone (WebHost), memory in the JVM tests.
     */
    cardSecretStore: (card: String) -> io.islandbitcoin.foxy.keychain.TextStore = CardSecrets.memory(),
    /** Where the card secrets' one request at a time runs: the seed executor, one thread, unless a test gives another. */
    cardSecretExecutor: java.util.concurrent.Executor? = null,
    /**
     * Where a 3.3 card's viewing key is kept (CardViewKeys), one {V, v} per card by its key, and how it is wiped: a sealed
     * file in noBackupFilesDir on a phone (WebHost), memory in the JVM tests.
     */
    cardViewStore: Pair<(card: String) -> io.islandbitcoin.foxy.keychain.TextStore, (card: String) -> Boolean> = CardViewKeys.memory(),
    /** Where a printed-code note's work is ground (QrBoxBridge): a thread of its own unless a test gives another. */
    qrWorker: java.util.concurrent.Executor? = null,
    /** REPORT A PROBLEM's Tor post, Tor's control link and the phone's facts (ProblemBridge, iOS Builds 33 and 34). */
    problemEnvironment: ProblemEnvironment = ProblemEnvironment.none(),
    /** Diagnostics (formerly beta reports, keeper D5 override): `betaStep` and `betaReports`. */
    private val diagnostics: () -> io.islandbitcoin.foxy.debug.Diagnostics? = { io.islandbitcoin.foxy.debug.DiagnosticsApp.shared },
    /** Where `betaStep` writes run off the main thread. */
    private val diagnosticsExecutor: java.util.concurrent.Executor = java.util.concurrent.Executor { io.islandbitcoin.foxy.debug.DiagnosticsApp.flushQueue.execute(it) },
) {
    companion object {
        /** Payments sent to another wallet: counted in [moneyInFlight] until answered, as a mint's swap is. */
        val MONEY_DELIVERIES = setOf("onionPost", "nostrSend", "httpsPost", "qrNotePost")

        /** The page's `_newCircuits` push, as iOS evaluates it (FoxyBridge.swift `TorService.newCircuits`). */
        const val NEW_CIRCUITS_JS = "window.FoxyWallet && window.FoxyWallet._newCircuits && window.FoxyWallet._newCircuits()"

        /** The asset loader's origin, the only one the bridge answers. */
        const val ORIGIN = "https://appassets.androidplatform.net"

        /** No page message is this long; a longer one is dropped unread. */
        const val MOST_MESSAGE_CHARS = 4 * 1024 * 1024

        /**
         * With the native store awake a batch of writes may be longer (mode 3
         * holds up to 36 MiB): up to this many characters are read. A longer
         * message is still dropped unread, and the store is told it could not
         * follow the page, so nothing is sent on a gap.
         */
        const val MOST_STORE_MESSAGE_CHARS = 64 * 1024 * 1024

        /**
         * The native store's own action (webstore/StoreLink): served only while
         * the store is awake for a page that asked for it, never posted by the
         * pinned page. Phase STORE in conformance/contract.json.
         */
        val STORE_ACTIONS: Set<String> = setOf("storePut")

        /** The P1 actions: docs/BRIDGE.md, phase P1, kind action. */
        val P1_ACTIONS: Set<String> = setOf(
            "covered", "log", "fieldLog", "fieldLogClear", "isDebug", "awake",
        ) + SeedBridge.ACTIONS

        /** The P2 actions: docs/BRIDGE.md, phase P2, kind action. */
        val P2_ACTIONS: Set<String> = NetBridge.ACTIONS

        /**
         * The P3 actions: docs/BRIDGE.md, phase P3, kind action. ENG-666 adds the
         * card's owner key ([SeedBridge.CARD_ACTIONS]), which needs no NFC (the card's
         * signed time, `cardTime`, went with Build 26, as on iOS); ENG-667 the card session ([CardBridge.ACTIONS]:
         * `cardBegin`, `cardSend`, `cardSay`, `cardAgain`, `cardEnd`) over the NFC link; ENG-670 tap to pay's receiving side and
         * ENG-671 its paying side ([TapBridge.ACTIONS]); ENG-672 the onion inbox and post, and ENG-677 `nostrSend` ([DeliveryBridge.ACTIONS]); Build 26's `torRebuild` and `httpsPost`
         * ([NetBridge.P3_ACTIONS]); the Ecash ID's keys and signatures ([SeedBridge.CASHU_ID_ACTIONS]) and its
         * inboxes ([CashuIdBridge.ACTIONS]).
         */
        val P3_ACTIONS: Set<String> =
            SeedBridge.P3_ACTIONS + PlatformBridge.ACTIONS + SeedBridge.CARD_ACTIONS + CardBridge.ACTIONS + TapBridge.ACTIONS +
                DeliveryBridge.ACTIONS + NetBridge.P3_ACTIONS + SeedBridge.CASHU_ID_ACTIONS + CashuIdBridge.ACTIONS +
                CardSecrets.ACTIONS + CardMailBridge.ACTIONS + MintPushBridge.ACTIONS + CardViewKeys.ACTIONS + QrBoxBridge.ACTIONS +
                setOf(ProblemBridge.ACTION, "betaStep", "betaReports")

        /** Main frame, asset origin, nothing else (FoxyBridge.swift `answers`). */
        fun answers(isMainFrame: Boolean, origin: String?): Boolean = isMainFrame && origin == ORIGIN

        /** A JavaScript literal for a reply argument: a quoted JSON string, or `null`. */
        fun literal(value: String?): String = if (value == null) "null" else Json.quote(value)

        fun replyScript(id: String, text: String?, error: String?): String =
            "window.FoxyWallet && window.FoxyWallet._scanResult(${literal(id)}, ${literal(text)}, ${literal(error)})"
    }

    /** What a message asks for, decided before anything runs. */
    sealed class Dispatch {
        object Ignored : Dispatch()
        data class Haptic(val kind: String) : Dispatch()
        data class Unknown(val action: String, val id: String) : Dispatch()
        data class Run(val action: String, val id: String, val body: Map<String, Any?>) : Dispatch()
    }

    /** The keeper's yeses and the card's own answers, shared by the owner key's actions and the card session (Build 26). */
    private val cardGate = CardOwnerGate(cardKept, cardClock)
    private val seeds = if (cardOwnerExecutor == null) {
        SeedBridge(seedEnvironment, seedExecutor, ::resolve, host, clock, cardGate)
    } else {
        SeedBridge(seedEnvironment, seedExecutor, ::resolve, host, clock, cardGate, cardOwnerExecutor)
    }
    private val net = NetBridge(netEnvironment, host, ::resolve)
    /** A mint quote's NUT-17 sockets (instant pay, FoxyBridge+MintPush.swift). */
    private val mintPush = MintPushBridge(netEnvironment, host, ::resolve)
    private val platform = PlatformBridge(host, ::resolve, seedEnvironment, seedExecutor, clock)
    /** The answers the page owes for payments it was handed, the onion's and the tap's (FoxyBridge.swift `inboxAnswers`). */
    private val inboxAnswers = InboxAnswers(host, ::resolve)
    private val tap = TapBridge(host, ::resolve, inboxAnswers).also { t -> platform.bluetoothPress = { t.consentFromPress() } }
    private val cards = CardBridge(host, ::resolve, cardGate, timedBuild = isDebug)
    private val cardSecrets = CardSecrets(cardSecretStore, cardSecretExecutor ?: seedExecutor, ::resolve)
    /** A 3.3 card's viewing key (FoxyBridge+QrBox.swift `cardViewKey`), kept as c is, on the same one thread. */
    /** A 3.3 card's printed code: its daily mailbox and the notes payers post (FoxyBridge+QrBox.swift, Build 31). */
    private val qrBox = QrBoxBridge(host, ::resolve, deliveryEnvironment.relays, deliveryEnvironment.after,
        qrWorker ?: java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "foxy-qr-note").apply { isDaemon = true } })
    private val cardViews = CardViewKeys(cardViewStore.first, cardViewStore.second, cardSecretExecutor ?: seedExecutor, ::resolve)
    private val delivery = DeliveryBridge(deliveryEnvironment, host, ::resolve, inboxAnswers)
    private val ids = CashuIdBridge(seedEnvironment, seedExecutor, host, ::resolve, deliveryEnvironment.relays, deliveryEnvironment.after)
    /** REPORT A PROBLEM and the help threads' answers (FoxyBridge+Problem.swift): money out and a card sheet up stop a watch's lookup. */
    private val problems = ProblemBridge(problemEnvironment, host, ::resolve, { net.moneyInFlight.isNotEmpty() }, { cards.open })
    /** A Cashu Card's boxes (FoxyBridge+CardMail.swift), behind the page's Drop Off switch, off as Foxy ships. */
    private val cardMail = CardMailBridge(host, ::resolve, deliveryEnvironment.relays, deliveryEnvironment.after)

    init {
        netEnvironment.approvals?.onAskingChange = { up ->
            val flag = if (up) "true" else "false"
            host.post { host.evaluate("window.FoxyWallet && window.FoxyWallet._hostPrompt && window.FoxyWallet._hostPrompt($flag)") }
        }
    }

    /**
     * The native store's gate and writer for this page (webstore/StoreLink), set
     * by the host while the store is awake; null, and every action runs as it
     * always has. Main thread.
     */
    var store: io.islandbitcoin.foxy.webstore.StoreLink? = null

    /**
     * The store's session was stopped with its page still up, and [store] taken away: until the next page is loaded
     * a gated action is refused (StoreGate.runsWithoutStore), never run with no gate. Main thread.
     */
    var storeShut = false

    /** Whether a card session is open (the tests). */
    val cardSessionOpen: Boolean get() = cards.open

    /** Swaps, melts, mints and restores not yet answered: putting Foxy away waits for them. */
    val moneyInFlight: Int get() = net.moneyInFlight.size

    /** The route changed: the page hears it (`_privacy`), through the one evaluate path. */
    fun pushPrivacy() = net.pushPrivacy()

    /**
     * Tor took NEWNYM: the page's spare, kept on a circuit Tor has just retired, is let go (`_newCircuits`, its `dropSpare`;
     * iOS Build 34 FoxyBridge `TorService.newCircuits`, outside review of Build 31, M3). Through the one evaluate path.
     */
    fun pushNewCircuits() {
        host.post { host.evaluate(NEW_CIRCUITS_JS) }
    }

    /**
     * Tor or the network changed (Tor.onChange): the page hears it, and with
     * Tor up an onion address starts warming for the next request
     * (FoxyBridge.swift `startTor`'s onChange → `warmSpare`). Main thread.
     */
    fun torChanged() {
        /* (Build 34) Not while SOMETHING NEW looks in the background (SomethingNewWake): the page is not told the route is open,
         * so it starts nothing of its own, no warm onion address either (review M4); it is told the route once the run ends. */
        if (io.islandbitcoin.foxy.notify.SomethingNewWake.quietPage) return
        pushPrivacy()
        delivery.torChanged()
    }

    /**
     * (Build 34) SOMETHING NEW's run has ended: the page told the route as it is now (SomethingNewWake), parked in the
     * background, or up where Foxy came to the front during the run. Main thread.
     */
    fun routeToPageAfterRun() = pushPrivacy()

    /** Foxy is back from being put away: an onion address may be made again (`torResumed` → `warmSpare`). Main thread. */
    fun cameBack() {
        delivery.cameBack()
        platform.cameBack()
    }

    /** A screenshot was taken (API 34+): `_screenshot`. */
    fun pushScreenshot() = platform.pushScreenshot()

    /**
     * The page went (its process ended, or it is loading again) or Foxy was put
     * away: no camera pane or seed screen of its is left over
     * whatever comes next (FoxyBridge.swift `pageGone`, I7). Main thread.
     */
    fun letGo() {
        platform.letGo()
        seeds.closeScreens()
        cards.putAway()
        cards.letGo()
        // and no onion address of this phone's outlives the foreground (FoxyWebView.swift `closeInboxForBackground`)
        delivery.closeForBackground()
        // nor an Ecash ID's inbox: the page opens it again when it wakes
        ids.close()
        // and a card's box being looked in; the page looks again at the card's next read (`cardMailLook`)
        cardMail.close()
        // and every mint's quote socket, each told CLOSED: the watch polls on, and may try one again once Foxy is back
        mintPush.putAway()
        // (outside audit #3, AND-H3) and every screen's reply watch: its lookups stopped (the page told), its circuits closed
        problems.closeAll(tellPage = true)
    }

    /**
     * Foxy left the foreground (the activity stopped): a card session ends now,
     * as iOS's NFC session ends when the app goes to the background, not when
     * [letGo] comes 700 ms later. Main thread.
     */
    fun cardPutAway() = cards.putAway()

    /**
     * The page went (its process ended, or it is loading again): what [letGo]
     * lets go, and the tap receiver it held, shake to TAP and the answers owed
     * (FoxyBridge.swift `pageGone` → `stopTap`). Putting Foxy away is [letGo]
     * and [tapAway]. Main thread.
     */
    fun pageGone() {
        forgetDeliveries()
        // the next page has not been given the route yet (NetBridge.tellPageTheRoute)
        net.pageStarted()
        platform.pageGone()
        tap.pageGone()
        seeds.closeScreens()
        cards.pageGone()
        // the bridge goes with the page on Android, and nothing of its stays published
        delivery.pageGone()
        ids.close()
        // and a card's box it was looking in, as letGo closes it (review 2026-11-20 (c); iOS closes neither yet)
        cardMail.close()
        // and no answer is owed to a page that is gone, the tap's included
        inboxAnswers.clear()
        // and nothing it had held at the store's door is run or answered
        store?.pageGone()
        // and no mint's quote socket for a page that is gone (instant pay): the next page's watches open their own
        mintPush.pageGone()
        // (iOS dd1cdc61, outside audit #3 AND-H3) and no reply lookup of a screen's watch, nor its circuit, for a page that is gone
        problems.closeAll(tellPage = false)
    }

    /**
     * The page has started loading in the main frame (the first load, or a reload,
     * which keeps this bridge): the card yeses given to the page before go
     * (CardOwnerGate.pageStarted). Main thread.
     */
    fun pageStarted() {
        forgetDeliveries()
        cardGate.pageStarted()
        // and a reload is a page that has not been given the route yet
        net.pageStarted()
        // and a page loaded again holds no quote socket of the page before (iOS's reloadFromFile reaches pageGone)
        mintPush.pageGone()
        // (outside audit #3, AND-H3) nor any reply watch of the page before, its lookups stopped and its circuits closed
        problems.closeAll(tellPage = false)
    }

    /** Foxy's page left the screen (the activity stopped): nothing is advertised while it is away (ENG-670). Main thread. */
    fun tapAway() = tap.away()

    /** Foxy's page is in front again: what the receive screen had on the air goes back on it. Main thread. */
    fun tapBack() = tap.back()

    /** Foxy's window has the input focus: a clipboard ask held for it is read now (iOS b32/paste-active). Main thread. */
    fun windowFocused() = platform.windowFocused()

    /** Foxy left the foreground (the activity stopped): a clipboard ask held for the focus is answered empty. Main thread. */
    fun clipboardAway() = platform.away()

    /** The phone came to portrait (false) or upside down (true): `_turned`. Main thread. */
    fun turned(upsideDown: Boolean) = tap.turned(upsideDown)

    /**
     * The saved seed was written or deleted: no seed screen shows words from before (L4), and the card lists held in memory
     * are read from the store afresh (PERF-CARD-11). Main thread.
     */
    fun seedChanged() {
        seeds.closeScreens()
        cardGate.forgetKept()
        delivery.closeRequestSavedInbox()
    }

    /** Every action the bridge answers, and the one function that answers it. */
    val handlers: Map<String, (id: String, body: Map<String, Any?>) -> Unit> = buildMap {
        put("covered") { id, _ ->
            host.post { host.covered() }
            // and the route, once a page, for a page that started after it last changed
            net.tellPageTheRoute()
            resolve(id, "ok", null)
        }
        put("awake") { id, body ->
            val on = body["on"] as? Boolean ?: false
            host.post { host.keepAwake(on) }
            resolve(id, "ok", null)
        }
        put("log") { id, body ->
            Log.line("[foxy-js] " + (body["text"] as? String ?: ""))
            resolve(id, "ok", null)
        }
        put("fieldLog") { id, body ->
            resolve(id, FieldLog.json(body["bad"] as? Boolean ?: false), null)
        }
        put("fieldLogClear") { id, _ ->
            FieldLog.clear()
            Log.line("[foxy] the log was cleared from the LOGS screen")
            resolve(id, "ok", null)
        }
        put("isDebug") { id, _ -> resolve(id, if (isDebug) "yes" else "no", null) }
        // a batch of the page's writes for the native store: answered to nobody (the page hears _durable, _stalled, _down)
        put("storePut") { _, body -> store?.storePut(body) }
        for (action in SeedBridge.ACTIONS) {
            put(action) { id, body -> seeds.handle(action, id, body) }
        }
        for (action in NetBridge.ACTIONS) {
            put(action) { id, body -> net.handle(action, id, body) }
        }
        // Build 26's network doors, served from P3: torRebuild and httpsPost (FoxyBridge.swift:438, :460)
        for (action in NetBridge.P3_ACTIONS) {
            put(action) { id, body -> net.handle(action, id, body) }
        }
        // P3, before the stubs: a stub never takes the place of a real handler
        for (action in SeedBridge.P3_ACTIONS) {
            put(action) { id, body -> seeds.handle(action, id, body) }
        }
        for (action in PlatformBridge.ACTIONS) {
            put(action) { id, body -> platform.handle(action, id, body) }
        }
        // tap to pay's receiving side, the Bluetooth question, shake to TAP, and the answer to a payment handed over (ENG-670)
        for (action in TapBridge.ACTIONS) {
            put(action) { id, body -> tap.handle(action, id, body) }
        }
        // a card's owner key: seed actions, on the seed executor (NativeSeedBridge.swift:402-417)
        for (action in SeedBridge.CARD_ACTIONS) {
            put(action) { id, body -> seeds.handle(action, id, body) }
        }
        // a card's session over the NFC link (FoxyBridge+Flashcard.swift:27-145), ENG-667
        for (action in CardBridge.ACTIONS) {
            put(action) { id, body -> cards.handle(action, id, body) }
        }
        // a card's secret c, kept beside its card (FoxyBridge+Flashcard.swift, Build 27)
        for (action in CardSecrets.ACTIONS) {
            put(action) { id, body -> cardSecrets.handle(action, id, body) }
        }
        // a 3.3 card's viewing key, kept beside its card (FoxyBridge+QrBox.swift, Build 31)
        put(CardViewKeys.ACTION) { id, body -> cardViews.handle(id, body) }
        for (action in QrBoxBridge.ACTIONS) {
            put(action) { id, body -> qrBox.handle(action, id, body) }
        }
        // the onion inbox and post (ENG-672): FoxyBridge+Delivery.swift's onion half
        // (`inboxAnswer` is in both sets; either way it lands in the one registry, InboxAnswers)
        for (action in DeliveryBridge.ACTIONS) {
            put(action) { id, body -> delivery.handle(action, id, body) }
        }
        // the Ecash ID: its keys and signatures on the seed executor (NativeSeedBridge.swift), its inboxes (FoxyBridge+CashuID.swift)
        for (action in SeedBridge.CASHU_ID_ACTIONS) {
            put(action) { id, body -> seeds.handle(action, id, body) }
        }
        for (action in CashuIdBridge.ACTIONS) {
            put(action) { id, body -> ids.handle(action, id, body) }
        }
        // a Cashu Card's boxes (FoxyBridge+CardMail.swift)
        for (action in CardMailBridge.ACTIONS) {
            put(action) { id, body -> cardMail.handle(action, id, body) }
        }
        // a mint quote's NUT-17 socket, instant pay (FoxyBridge+MintPush.swift)
        for (action in MintPushBridge.ACTIONS) {
            put(action) { id, body -> mintPush.handle(action, id, body) }
        }
        // REPORT A PROBLEM (FoxyBridge+Problem.swift, iOS Builds 33 and 34)
        put(ProblemBridge.ACTION) { id, body -> problems.handle(id, body) }
        // Diagnostics (formerly beta reports, keeper D5 override: FoxyBridge.swift `handleDiagStep`/`handleDiagnostics`)
        put("betaStep") { id, body ->
            resolve(id, "queued", null)
            diagnostics()?.let { d -> diagnosticsExecutor.execute { d.record(body) } }
        }
        put("betaReports") { id, body ->
            val d = diagnostics()
            if (d == null) {
                resolve(id, "{\"beta\":false,\"on\":false,\"seen\":false,\"count\":0,\"addressed\":false,\"envelope\":\"\",\"waiting\":[]}", null)
            } else {
                when (body["op"] as? String) {
                    "seen" -> d.markSeen()
                    "on" -> d.setOn(true)
                    "off" -> d.setOn(false)
                    "clear" -> d.clear()
                }
                resolve(id, d.pageState(), null)
            }
        }
        // the later phase's actions the page asks first, answered as the contract's p1 stubs say
        for ((action, stub) in ContractStubs.p1) {
            if (action in P3_ACTIONS) continue
            check(action !in P1_ACTIONS && action !in P2_ACTIONS) { "$action is both a served action and a stub" }
            put(action) { id, _ -> resolve(id, stub.text, stub.error) }
        }
    }

    fun dispatch(message: Any?): Dispatch {
        val body = message as? Map<*, *> ?: return Dispatch.Ignored
        // { haptic: kind }: no action, no id, handled before the guard
        (body["haptic"] as? String)?.let { return Dispatch.Haptic(it) }
        val action = body["action"] as? String ?: return Dispatch.Ignored
        val id = body["id"] as? String ?: return Dispatch.Ignored
        if (action !in handlers) return Dispatch.Unknown(action, id)
        @Suppress("UNCHECKED_CAST")
        return Dispatch.Run(action, id, body as Map<String, Any?>)
    }

    /** A message from the page, as the WebMessageListener hands it over. */
    fun onMessage(data: String?, isMainFrame: Boolean, origin: String?) {
        if (!answers(isMainFrame, origin)) {
            Log.line("[foxy] bridge message refused: ${origin ?: "no origin"} ${if (isMainFrame) "main frame" else "subframe"}")
            return
        }
        if (data == null) return
        val link = store
        if (data.length > (if (link != null) MOST_STORE_MESSAGE_CHARS else MOST_MESSAGE_CHARS)) {
            link?.unreadable("a message too long to read")
            return
        }
        val message = try {
            Json.parse(data)
        } catch (e: Json.Malformed) {
            return
        }
        when (val d = dispatch(message)) {
            Dispatch.Ignored -> {}
            is Dispatch.Haptic -> host.post { host.haptic(d.kind) }
            is Dispatch.Unknown -> {
                Log.line("[foxy] bridge: Unknown action: ${d.action.take(64)}")
                resolve(d.id, null, "Unknown action: ${d.action}")
            }
            is Dispatch.Run -> {
                /* A payment handed to another wallet (onion post, Nostr DM, a request's https address) is money in flight
                 * until it is answered, as a mint's swap or melt is: put away mid-send, Tor is not parked under it (audit
                 * 2026-11-23); `resolve` takes it out. Counted as it runs, past the store's gate: one the gate holds and
                 * then drops (the page gone) is never answered, and would be counted for good (review of 2026-11-23). */
                val run = {
                    if (d.action in MONEY_DELIVERIES) {
                        deliveries.add(d.id)
                        net.moneyInFlight.add(d.id)
                    }
                    handlers.getValue(d.action)(d.id, d.body)
                }
                // through the store's gate: held until the writes made before it are durable (StoreGate)
                val gate = store
                val refuse = { resolve(d.id, null, io.islandbitcoin.foxy.webstore.StoreGate.REFUSAL) }
                if (d.action in STORE_ACTIONS) run()
                else if (gate == null) {
                    if (io.islandbitcoin.foxy.webstore.StoreGate.runsWithoutStore(d.action, storeShut)) run() else refuse()
                } else gate.arrive(d.action, d.id, d.body, run, refuse)
            }
        }
    }

    /** The deliveries counted in money in flight (MONEY_DELIVERIES), by id: let go with the page that sent them. */
    private val deliveries: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** The page went or loads again: a payment it sent is no longer waited for by a put-away (its answer has nobody to reach). */
    private fun forgetDeliveries() {
        for (id in deliveries.toList()) {
            deliveries.remove(id)
            net.moneyInFlight.remove(id)
        }
    }

    /** The one reply path: `_scanResult(id, text, error)`, on the main thread, from any thread. */
    fun resolve(id: String, text: String?, error: String?) {
        val js = replyScript(id, text, error)
        host.post {
            host.evaluate(js)
            /* answered: no longer money in flight (FoxyBridge.swift `resolve`); (outside audit #3 AND-H6) only once the answer is
             * on its way to the page, on the main thread: removed before, a put-away or a SOMETHING NEW run reading the count
             * from the main thread meanwhile parked Tor with the answer not yet in the page */
            net.moneyInFlight.remove(id)
            deliveries.remove(id)
        }
    }
}
