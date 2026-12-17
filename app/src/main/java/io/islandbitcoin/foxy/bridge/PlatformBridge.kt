package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import java.util.concurrent.Executor

/**
 * The P3 platform actions (FoxyBridge.swift): the camera (full screen and the
 * live pane), the clipboard (every PASTE reads it through `clipboard`, guarded by
 * [ClipboardAsk]; the native paste button went with iOS 36b8a82b), copy, share, notifications,
 * the PIN lock's biometric, this app's settings and the four company sites, and
 * whether the screen is captured. The first-install Bluetooth screen's
 * APPROVE and the receive screen's TAP, answered "unsupported" in ENG-656, are
 * [TapBridge]'s since tap to pay's receiver (ENG-670). The rules are
 * [PlatformRules] and [ClipboardFilter]; the doors are [PageHost]'s (WebHost on a phone, FakeHost
 * in the tests). Nothing the page writes is shown, opened or notified: it picks
 * from native's fixed lists or gets the default or a refusal (S24), and a
 * native surface it positions must sit where it is allowed (S25).
 */
class PlatformBridge(
    private val host: PageHost,
    private val resolve: (id: String, text: String?, error: String?) -> Unit,
    private val environment: () -> SeedEnvironment,
    private val seedExecutor: Executor,
    private val clock: () -> Long,
) {
    /** OPEN SETTINGS taken as the press a held Bluetooth waited for: true when it was (FoxyBridge wires TapBridge's). */
    var bluetoothPress: () -> Boolean = { false }

    companion object {
        val ACTIONS = setOf(
            "captured", "scan", "previewStart", "previewStop",
            "clipboard", "copy", "share", "notify", "biometric", "openSettings", "openCompany",
            // Build 26: a text kept outside Foxy as a file the person puts where they choose (TextExport)
            "exportText",
            // iOS build 3: NAME CARD's keyboard (NameField: Android raises it for the page's own field)
            "nameFieldStart", "nameFieldStop",
            // iOS Build 34: SOMETHING NEW's switch and the first home screen's one ask (notify/SomethingNew.kt)
            "somethingNew",
        )

        /** SOMETHING NEW's ops (FoxyBridge.swift `handleSomethingNew`); any other is refused. */
        val SOMETHING_NEW_OPS = setOf("first", "on", "off", "status", "lookDrop", "marks")

        /**
         * What `bluetoothAsk` answers on a phone with no Bluetooth Foxy can use
         * (ENG-656; [TapBridge] since ENG-670): one of the contract's states,
         * and the one that asks nothing of the phone.
         */
        const val BLUETOOTH_UNSUPPORTED = "unsupported"

        /** The gate's own global, not a FoxyWallet member: the gate is up before the wallet (FoxyBridge+Tap.swift `handleBluetoothAsk`). */
        fun bluetoothAnswer(state: String): String =
            "window.__foxyBluetoothAnswer && window.__foxyBluetoothAnswer(${FoxyBridge.literal(state)})"

        /** A push into the page, guarded so a page still booting or gone does nothing. */
        fun push(name: String, arg: String?): String =
            "window.FoxyWallet && window.FoxyWallet.$name && window.FoxyWallet.$name(${FoxyBridge.literal(arg)})"

        fun pushNoArgument(name: String): String = "window.FoxyWallet && window.FoxyWallet.$name && window.FoxyWallet.$name()"
    }

    private val throttle = PlatformRules.NotifyThrottle(clock)


    private fun evaluate(js: String) = host.post { host.evaluate(js) }

    private fun wordlist(): List<String>? = try {
        environment().wordlist()
    } catch (e: Exception) {
        null
    }

    /** A screenshot was taken (Activity.ScreenCaptureCallback, API 34+): the page can say what it holds. */
    fun pushScreenshot() = evaluate(pushNoArgument("_screenshot"))

    /** The page went, or Foxy was put away: no camera pane of its stays over what comes next (I7). Main thread. */
    fun letGo() {
        host.previewStop()
    }

    /** The page went (its process ended, or it is loading again): what [letGo] lets go. Main thread. */
    fun pageGone() {
        // what was owed to the page that went (NameField's raise, an export's answer) is not given to the next one
        pageTurn++
        letGo()
        nameAgainOwed = false
        keyboardRaised = false
        // and no clipboard ask held for a page that is gone
        endClipboardWait("the page went")
    }

    // MARK: The clipboard (iOS FoxyBridge.swift `handleClipboard`, PagePasteGuard.swift `ClipboardAsk`)

    /**
     * The page this bridge is talking to, counted: bumped at [pageGone] (WebHost.recreate: a new WebView in the same bridge).
     * An answer or a timer started for one page checks it is still that page's turn before it acts. Main thread.
     */
    private var pageTurn = 0

    /** The one ask held for Foxy's window to have the focus, and its turn: the time-out of an earlier hold ends nothing of a later one. */
    private class HeldAsk(val id: String, val at: Long, val turn: Int)
    private var clipboardWaiting: HeldAsk? = null
    private var clipboardWaitTurn = 0
    /** Until when an ask is answered "" without reading (an empty read a moment ago). Main thread. */
    private var clipboardQuietUntil = Long.MIN_VALUE

    /**
     * Whether Foxy has been in the background since its window last had the focus (the page's lock goes up on that return).
     * True until the window first has the focus: a page made while Foxy is away holds nothing before it is in front.
     */
    private var clipboardAway = true

    /**
     * The biometric prompts of Foxy's out now (`biometric`, the PIN lock's own above all), when one was last answered other
     * than yes, and whether the last answer was that: what the phone knows of Foxy's lock (the PIN pad is the page's alone).
     * After a no the lock may still be up, so no ask is held until a prompt says yes again. Main thread.
     */
    private var faceAsking = 0
    private var faceRefusedAt = Long.MIN_VALUE
    private var faceLastNo = false

    /** Every reason but being in front not to read now (a question or a screen of Foxy's over the page, the quiet time). */
    private fun clipboardOthers(now: Long): String? = ClipboardAsk.refusal(
        active = true, nativeScreenUp = host.alertShowing() || host.nativeScreenUp(),
        // the read is one call on the main thread, answered before the next ask is taken
        reading = false, quietUntil = clipboardQuietUntil, now = now,
    )

    private fun clipboardActive(): Boolean = host.inFront() && host.hasFocus()

    /** `clipboard`: read only now, because the page asked (a tap), never at launch or on focus; never a seed phrase. */
    private fun clipboard(id: String) = host.post {
        val now = clock()
        val step = ClipboardAsk.onAsk(
            active = clipboardActive(), others = clipboardOthers(now), waiting = clipboardWaiting != null,
            background = !host.inFront(), awaySinceFront = clipboardAway, faceAsking = faceAsking > 0 || faceLastNo,
        )
        when (step) {
            ClipboardAsk.Step.Read -> readClipboard(id)
            ClipboardAsk.Step.Wait -> holdClipboard(id, now)
            is ClipboardAsk.Step.Empty -> {
                Log.line("[foxy] clipboard: not read, ${step.why}")
                resolve(id, "", null)
            }
        }
    }

    private fun holdClipboard(id: String, now: Long) {
        clipboardWaitTurn += 1
        val turn = clipboardWaitTurn
        clipboardWaiting = HeldAsk(id, now, turn)
        Log.line("[foxy] clipboard: waiting for Foxy to be in front")
        host.later(ClipboardAsk.FRONT_WAIT_MS, Runnable {
            if (clipboardWaiting?.turn == turn) endClipboardWait("Foxy did not come to the front in time")
        })
    }

    /** The clipboard read, and the quiet time after an empty one. Android asks the person nothing here. Main thread. */
    private fun readClipboard(id: String) {
        val text = ClipboardFilter.forPage(host.clipboardText(), wordlist())
        Log.line(if (text.isEmpty()) "[foxy] clipboard: nothing to read" else "[foxy] clipboard: a read was made")
        if (text.isEmpty()) clipboardQuietUntil = clock() + ClipboardAsk.QUIET_MS
        resolve(id, text, null)
    }

    /** The held ask answered as an empty clipboard (out of time, Foxy away, the page gone, the lock still up). Main thread. */
    private fun endClipboardWait(why: String) {
        val held = clipboardWaiting ?: return
        clipboardWaiting = null
        Log.line("[foxy] clipboard: the wait ended without a read, $why")
        resolve(held.id, "", null)
    }

    /**
     * Foxy's window has the input focus (MainActivity.onWindowFocusChanged): a held ask has the whole guard asked again,
     * then the read, or the empty answer; and Foxy is in front since its trip to the background. Main thread.
     */
    fun windowFocused() {
        val held = clipboardWaiting
        if (held != null) {
            val now = clock()
            val step = ClipboardAsk.onFront(
                active = clipboardActive(), others = clipboardOthers(now), heldAt = held.at, now = now,
                awaySinceFront = clipboardAway, faceAsking = faceAsking > 0, faceRefusedSince = faceLastNo || faceRefusedAt >= held.at,
            )
            if (step is ClipboardAsk.Step.Empty) {
                endClipboardWait(step.why)
            } else if (step == ClipboardAsk.Step.Read) {
                clipboardWaiting = null
                Log.line("[foxy] clipboard: Foxy is in front, the read goes ahead")
                readClipboard(held.id)
            }
        }
        clipboardAway = false
    }

    /** Foxy went to the background (the activity stopped): a held ask is answered empty, and none is held until it is in front again. Main thread. */
    fun away() {
        endClipboardWait("Foxy went to the background")
        clipboardAway = true
        /* and a biometric "no" before it says nothing more: the lock is asked afresh on the way back. Before, the no held
         * every ask off until a yes, past any number of trips away (iOS FaceLockSeen.wentToBackground, the review of
         * b32/paste-active, L2) */
        faceLastNo = false
    }

    /** For a test: whether the last biometric answer was a no that still holds clipboard asks off. */
    internal val faceNoHolds: Boolean get() = faceLastNo

    /** NAME CARD's field was refused because Foxy was not in front: the page is told once it is (`_nameAgain`, iOS 8d8728c7). */
    private var nameAgainOwed = false

    /**
     * The keyboard raised for NAME CARD's field this visit: the page asks again after every refusal (up to 20 times, 0.8 s
     * apart), and the keyboard comes up once, not each time (review 2026-11-24, M1). A new visit raises it again: a
     * nameFieldStop, Foxy coming back, a new page, or an ask after [NameField.NEW_VISIT_MS] with none (the page never
     * says it left NAME CARD while the phone refuses its field).
     */
    private var keyboardRaised = false
    private var lastNameAsk = Long.MIN_VALUE

    /** Foxy is in front again (PutAway's return). Main thread. */
    fun cameBack() {
        keyboardRaised = false
        if (!nameAgainOwed) return
        nameAgainOwed = false
        host.evaluate(pushNoArgument("_nameAgain"))
    }

    private fun nameFieldStart(id: String, body: Map<String, Any?>) = host.post {
        val now = clock()
        if (lastNameAsk == Long.MIN_VALUE || now - lastNameAsk > NameField.NEW_VISIT_MS) keyboardRaised = false
        lastNameAsk = now
        val why = NameField.refusal(body, host.pageSize(), host.inFront(), host.alertShowing())
        if (why == null) {
            // the page focuses its own field on this answer; its keyboard comes up once it has
            if (!keyboardRaised) {
                keyboardRaised = true
                val turn = pageTurn
                host.later(NameField.RAISE_AFTER_MS, Runnable {
                    if (turn == pageTurn && host.inFront() && !host.alertShowing()) host.raiseKeyboard()
                })
            }
            nameAgainOwed = false
            return@post resolve(id, null, NameField.PAGE_FIELD)
        }
        Log.line("[foxy] name field refused: $why")
        nameAgainOwed = why == NameField.NOT_IN_FRONT
        resolve(id, null, why)
    }

    fun handle(action: String, id: String, body: Map<String, Any?>) {
        when (action) {
            "captured" -> host.post { resolve(id, if (host.captured()) "yes" else "no", null) }
            "scan" -> {
                val prompt = PlatformRules.scannerPrompt(body["prompt"])
                host.post {
                    /* asked before a trip to the background: the scanner is not opened over FOXY IS LOCKED after it (outside
                     * audit #3, M8; as share and exportText); the camera's own question checks again (WebHost.scan) */
                    if (!host.inFront()) {
                        Log.line("[scan] the scanner was not opened: Foxy went to the background first")
                        return@post resolve(id, null, PlatformRules.SCAN_CANCELLED)
                    }
                    host.scan(prompt) { text, error -> resolve(id, text, error) }
                }
            }
            "previewStart" -> previewStart(id, PlatformRules.rect(body))
            "previewStop" -> host.post {
                host.previewStop()
                resolve(id, "", null)
            }
            "clipboard" -> clipboard(id)
            "copy" -> {
                val text = body["text"] as? String ?: ""
                val sensitive = body["sensitive"] as? Boolean ?: false
                if (text.isEmpty()) return resolve(id, null, ClipboardFilter.NOTHING_TO_COPY)
                if (text.length > ClipboardFilter.MOST_COPY_CHARS) return resolve(id, null, ClipboardFilter.TOO_LONG_TO_COPY)
                host.post {
                    host.copy(text, sensitive)
                    resolve(id, "ok", null)
                }
            }
            "share" -> {
                val text = body["text"] as? String ?: ""
                if (text.isEmpty()) return resolve(id, null, PlatformRules.NOTHING_TO_SHARE)
                host.post {
                    /* not over FOXY IS LOCKED: a trip to the background between the tap and this turn, and the sheet asked
                     * for before it is not shown after it (iOS 438a52c6, F8) */
                    if (!host.inFront()) {
                        Log.line("[foxy] share sheet not presented: Foxy went to the background first")
                        return@post resolve(id, TextExport.CANCELLED, null)
                    }
                    val refused = host.share(text)
                    if (refused == null) resolve(id, "ok", null) else resolve(id, null, refused)
                }
            }
            "nameFieldStart" -> nameFieldStart(id, body)
            "nameFieldStop" -> host.post {
                nameAgainOwed = false
                keyboardRaised = false
                resolve(id, "", null)
            }
            "exportText" -> exportText(id, body["text"] as? String ?: "", body["label"] as? String ?: "")
            "notify" -> notify(id, body["kind"])
            "biometric" -> biometric(id, PlatformRules.biometricReason(body["reason"]), body["passcode"] as? Boolean ?: false)
            "openSettings" -> host.post {
                // the BLUETOOTH NOT ALLOWED card's button after REJECT is the press REJECT waited for (TapBridge.consentFromPress)
                if (bluetoothPress()) return@post resolve(id, "ok", null)
                val refused = host.openSettings()
                if (refused == null) resolve(id, "ok", null) else resolve(id, null, refused)
            }
            "somethingNew" -> {
                val op = body["op"] as? String ?: ""
                if (op !in SOMETHING_NEW_OPS) return resolve(id, null, "unknown op")
                // the system's question is asked on the main thread, on the activity in front
                host.post { io.islandbitcoin.foxy.notify.SomethingNew.handle(op, body) { answer -> resolve(id, answer, null) } }
            }
            "openCompany" -> {
                val site = PlatformRules.companySite(body["which"]) ?: return resolve(id, null, PlatformRules.NOT_A_COMPANY)
                host.post {
                    val refused = host.openUrl(site)
                    if (refused == null) resolve(id, "ok", null) else resolve(id, null, refused)
                }
            }
            else -> resolve(id, null, "Unknown action: $action")
        }
    }

    /**
     * The live camera over the page's pane (FoxyBridge.swift `startPreview`): a
     * refusal is answered and pushed (`_previewRefused`), so a page that never
     * awaits the answer still hears it; each code read is pushed (`_liveScan`).
     */
    private fun previewStart(id: String, rect: PlatformRules.Rect) = host.post {
        fun refuse(why: String) {
            Log.line("[scan] the camera pane was refused: $why")
            resolve(id, null, why)
            host.evaluate(push("_previewRefused", why))
        }
        // not while Foxy is away (outside audit #3, M8): the page puts the pane back once its lock is down
        if (!host.inFront()) return@post refuse(PlatformRules.NO_CAMERA_VIEW)
        val size = host.pageSize() ?: return@post refuse(PlatformRules.NO_CAMERA_VIEW)
        PlatformRules.previewProblem(rect, size.first, size.second)?.let { return@post refuse(it) }
        val shown = host.previewShow(rect) { code -> evaluate(push("_liveScan", code)) }
        if (!shown) return@post refuse(PlatformRules.NO_CAMERA_VIEW)
        resolve(id, "ok", null)
    }

    /**
     * A text the page hands over, as a file in the system's "save as" screen
     * (FoxyBridge.swift `presentTextExport`, TextExport.swift): the unclaimed tokens a
     * full store lists, which can be the only copy of money. Never the clipboard.
     * "Nothing to save." for an empty or boundless text, before anything is shown;
     * "saved" once the text is in the document the person chose, "cancelled" when they
     * chose none. Logged by its length alone.
     */
    private fun exportText(id: String, text: String, label: String) {
        host.post {
            // iOS's order: nothing to show it on, then nothing to save, then something else open (the host's)
            if (!host.exportReady()) return@post resolve(id, null, TextExport.NO_SHEET)
            if (TextExport.check(text) != null) return@post resolve(id, null, TextExport.NOTHING)
            // asked before a trip to the background: never shown after it (iOS 438a52c6, F8)
            if (!host.inFront()) {
                Log.line("[foxy] export sheet not presented: Foxy went to the background first")
                return@post resolve(id, TextExport.CANCELLED, null)
            }
            val name = TextExport.fileName(label, java.util.Date())
            Log.line("[foxy] offering a text file to save, ${text.length} characters")
            val turn = pageTurn
            host.exportText(name, text) { answer, error ->
                // the page that asked went meanwhile (WebHost.recreate): its id means nothing to the page up now
                if (turn != pageTurn) Log.line("[foxy] export answered after its page went; not passed on")
                else resolve(id, answer, error)
            }
        }
    }

    /** A kind native knows, native's words, at most one every 3 s (FoxyBridge.swift `notify`). */
    private fun notify(id: String, kind: Any?) {
        val text = PlatformRules.notificationText(kind) ?: run {
            Log.line("[foxy] notification refused — unknown kind")
            return resolve(id, null, PlatformRules.UNKNOWN_NOTIFICATION)
        }
        if (!throttle.allow()) {
            Log.line("[foxy] notification dropped — too soon after the last")
            return resolve(id, "throttled", null)
        }
        // the permission, if Android asks it, is asked here; refused, the answer is still ok (iOS: a notification not shown)
        host.post { host.notify(PlatformRules.NOTIFY_TITLE, text) }
        resolve(id, "ok", null)
    }

    /**
     * The PIN lock (FoxyBridge.swift `handleBiometric`): a biometric, or with
     * `passcode` the screen lock too. With the seed behind the screen lock and
     * not yet opened, the prompt is the seed's own, so its yes opens the seed
     * and the read that follows asks nothing more; otherwise a prompt of its own.
     */
    private fun biometric(id: String, reason: String, passcode: Boolean) {
        // and a clipboard read is not held while it is up, nor after a no (ClipboardAsk.onFront): the lock is still up
        host.post { faceAsking += 1 }
        val answered: (String) -> Unit = { answer ->
            // before the page hears the answer (resolve posts to the main thread after this)
            host.post {
                faceAsking = maxOf(0, faceAsking - 1)
                if (answer != "yes") faceRefusedAt = clock()
                faceLastNo = answer != "yes"
            }
            resolve(id, answer, null)
        }
        seedExecutor.execute {
            val opened = try {
                environment().unlock(reason, passcode)
            } catch (e: Throwable) {
                Log.line("[foxy] biometric: the seed's own prompt failed (${e.javaClass.simpleName})")
                null
            }
            if (opened != null) {
                answered(opened)
            } else {
                host.post { host.biometric(reason, passcode) { answered(it) } }
            }
        }
    }
}
