package io.islandbitcoin.foxy

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.ProcessLifecycleOwner
import io.islandbitcoin.foxy.network.Route
import io.islandbitcoin.foxy.tor.Tor
import io.islandbitcoin.foxy.tor.TorTransport
import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.flashcard.CardTapDelivery
import io.islandbitcoin.foxy.flashcard.CardTapIntake
import io.islandbitcoin.foxy.flashcard.CardTapRoute
import io.islandbitcoin.foxy.notify.QuestionLeft
import io.islandbitcoin.foxy.notify.QuestionLeft.Question
import io.islandbitcoin.foxy.web.DeepLink
import io.islandbitcoin.foxy.web.PutAway
import io.islandbitcoin.foxy.web.WebHost

/**
 * The page's activity: portrait, FLAG_SECURE before anything is drawn (S19: the
 * Recents thumbnail is blank and capture is refused), Android's splash fading
 * into the intro's still, which stays over the page until it says `covered` or
 * 8 s pass (SplashCover, ENG-665), and the WebView host.
 *
 * P3: the permission and screen-lock launchers the doors use, registered here
 * because a launcher cannot be registered after STARTED; `_screenshot` from
 * Android 14's screen-capture callback while Foxy is in front; the clipboard's
 * 120 s clear looked at again whenever the window has focus (Android 10+ shows
 * an app the clipboard only then); the camera let go on every stop; tap to
 * pay's receiver off the air and the shake and turn sensors let go on every
 * stop, and back on every start (ENG-670); and in debug builds only, the
 * `foxy://` deep link.
 *
 * ENG-668: a Flashcard held to the phone opens Foxy. Its address,
 * `https://getfoxy.io/card`, from Android's tag dispatch or as a link, goes to
 * CardTapActivity, never here: that door starts this activity, hands the page
 * that is on top of its task the tap, or drops it while a seed screen or the
 * scanner is over the page (CardTapRoute), so a card never makes a second
 * page. What comes here is the one-shot [CardTapRoute.EXTRA], in onCreate (a
 * launch from the card) or onNewIntent (singleTop), and the page is told only
 * that a card was tapped, once, when it can take it (CardTapDelivery): the
 * splash cover down, the page loaded, and after a return only once `_resumed`
 * has been told.
 */
class MainActivity : ComponentActivity(), WebHost.Permissions {
    companion object {
        const val SPLASH_BACKSTOP_MS = SplashCover.BACKSTOP_MS
        /** The longest Android's splash waits for the cover's still to be decoded. */
        const val STILL_WAIT_MS = 600L

        /** Debug builds only: start Tor on this transport (direct, obfs4, snowflake), for the device exit test. */
        const val FORCE_TRANSPORT = "FoxyForceTransport"

        /** Debug builds only: do not start Tor in this process (the page stays on SECURING YOUR CONNECTION). */
        const val NO_TOR = "FoxyNoTor"

        /**
         * Debug builds only: leave FLAG_SECURE off this activity's window for this run, so the
         * store screenshots can be taken (docs/DEVICE-TESTS.md "Store screenshots"). The seed
         * screens, the scanner and the native dialogs keep it. A release never reads it
         * (ReleaseBuildTest.aReleaseCannotLiftFlagSecure).
         */
        const val ALLOW_CAPTURE = "FoxyAllowCapture"

        /** The page's activity alive in this process, for CardTapActivity's routing (CardTapRoute). Main thread. */
        private var alive: java.lang.ref.WeakReference<MainActivity>? = null

        /** The live page's activity, or null when there is none or it is going. */
        internal val live: MainActivity?
            get() = alive?.get()?.takeUnless { it.isFinishing || it.isDestroyed }
    }

    private val main = Handler(Looper.getMainLooper())
    private var cover: SplashCover? = null

    /** No seed when Foxy started (read on the seed thread): the splash backstop is a first install's twenty seconds. */
    @Volatile private var firstRun = false
    /** The cover's still is decoded and on it (or will not be): Android's own splash may go. Main thread. */
    @Volatile private var stillShown = false

    /** A card held to the phone, on its way to this activity's page (ENG-668). */
    private val cardTaps = CardTapDelivery(
        now = { SystemClock.elapsedRealtime() },
        wait = { ms, run -> main.postDelayed(run, ms) },
        say = { Log.line("[foxy] card tap: $it") },
        // a card's sealed files read on the seed thread, never the main one (PERF-CARD-11)
        offMain = { task -> (application as FoxyApplication).services.seedExecutor.execute(task) },
        toMain = { task -> main.post(task) },
    )
    private val cardIntake = CardTapIntake(
        cardTaps,
        now = { SystemClock.elapsedRealtime() },
        cardSession = { host?.cardSessionOpen == true },
        say = { Log.line("[foxy] card tap: $it") },
    )

    /** The cover's view while it is up, and whether it is (SplashCoverViewTest). */
    internal var coverView: ImageView? = null
        private set
    internal val coverUp: Boolean get() = cover?.isUp == true

    /** Whether onCreate made a splash cover at all, up or down (SplashCoverViewTest). */
    internal val coverMade: Boolean get() = cover != null

    /* Each of Foxy's system questions (QuestionLeft): asked once for everyone waiting, one on screen at a time (a second
     * request while one is up would come back empty at once, unseen), and an empty result (the question finished under the
     * person) read as unanswered, never as a refusal: Android keeps the permission undecided, so the next step that needs
     * it asks again; nothing asks it by itself. */
    private val asking = QuestionLeft.OneAtATime()

    private fun answered(q: Question, result: Map<String, Boolean>): Boolean? {
        val granted = QuestionLeft.answer(result)
        if (granted == null) Log.line("[foxy] the ${q.key} question went unanswered")
        return granted
    }

    private val cameraAsked = ArrayList<(Boolean?) -> Unit>()
    private val cameraLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        // unanswered: the scan is cancelled and the camera not opened (QuestionLeft.cameraRefusal)
        val granted = answered(Question.CAMERA, result)
        val waiting = cameraAsked.toList()
        cameraAsked.clear()
        waiting.forEach { it(granted) }
        asking.answered(Question.CAMERA)
    }
    private val notificationsAsked = ArrayList<(Boolean) -> Unit>()
    private val notificationsLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        // unanswered: a no for whoever asked (the page's contract, which is iOS's)
        val granted = answered(Question.NOTIFICATIONS, result)
        val waiting = notificationsAsked.toList()
        notificationsAsked.clear()
        waiting.forEach { it(granted == true) }
        asking.answered(Question.NOTIFICATIONS)
    }
    private val bluetoothAsked = ArrayList<(Boolean?) -> Unit>()
    private val bluetoothLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        // unanswered: null, so it is not kept as a refusal (BluetoothRefusal)
        val granted = answered(Question.BLUETOOTH, result)
        val waiting = bluetoothAsked.toList()
        bluetoothAsked.clear()
        waiting.forEach { it(granted) }
        asking.answered(Question.BLUETOOTH)
    }
    /** A text export's "save as" screen (exportText, Build 26): the answer goes to whoever asked, once. */
    private var exportAnswer: ((android.net.Uri?) -> Unit)? = null
    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument(io.islandbitcoin.foxy.bridge.TextExport.MIME)) { uri ->
        val done = exportAnswer
        exportAnswer = null
        if (done != null) return@registerForActivityResult done(uri)
        // no one waiting (this activity was made again while the screen was up): nothing is written, and the
        // empty document the save screen made is removed where its provider lets it be (DEVICE-TESTS, Build 26)
        if (uri != null) {
            val resolver = contentResolver
            Thread({
                try {
                    android.provider.DocumentsContract.deleteDocument(resolver, uri)
                } catch (e: Exception) {
                    io.islandbitcoin.foxy.debug.Log.line("[foxy] export: an empty file was left (${e.javaClass.simpleName})")
                }
            }, "foxy-export").start()
        }
    }
    private var confirmed: ((Boolean) -> Unit)? = null
    private val confirmLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val done = confirmed
        confirmed = null
        done?.invoke(result.resultCode == RESULT_OK)
    }

    /** Android 14+: a screenshot was taken while Foxy was in front (FLAG_SECURE made it blank): the page hears `_screenshot`. */
    private val screenshotTaken: Any? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        Activity.ScreenCaptureCallback { host?.bridge?.pushScreenshot() }
    } else {
        null
    }
    var host: WebHost? = null
        private set

    /**
     * A second page's activity, made while another is alive (red team A1): singleTask makes none, but should one be
     * made all the same it is finished at once and touches nothing (no page, no hooks, no seed screens, and its
     * finish does not shut Route or park Tor under the page that is up).
     */
    private var second = false
    private var putAway: PutAway? = null
    /** The screen going off puts Foxy away at once, not after ProcessLifecycleOwner's 700 ms (FOXY-HIGH-27). */
    private var screenOff: io.islandbitcoin.foxy.web.ScreenOff? = null
    private var confirmAnswered: ((Boolean) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        // in a release BuildConfig.DEBUG is the constant false, and this is an unconditional setFlags
        if (!(BuildConfig.DEBUG && flag(intent, ALLOW_CAPTURE))) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }
        // an intent whose extras cannot be read (another app's Parcelable, a BadParcelableException on API 30-32) is taken
        // as an empty launch, not a crash in onCreate (outside audit #3, M7); safeExtras is what reads it from here on
        intent = readable(intent)
        // after FLAG_SECURE, which nothing may branch before (ReleaseBuildTest)
        val other = live
        if (other != null && other !== this) {
            second = true
            Log.line("[foxy] a second page was asked for: the page that is up is kept, and this one finished")
            finish()
            return
        }
        /* A system question left in this task (QuestionLeft, the keeper's rule of 2026-12-12): any of Foxy's questions (the
         * camera, the notifications, Bluetooth) left as the task's base by a Force stop or a crash costs every launch on top
         * of it ~100 ms, so this one launch starts again in a cleared task; one restored from Recents over this activity is
         * finished at once. */
        when (QuestionLeft.atCreate(
            taskRoot = isTaskRoot,
            restored = savedInstanceState != null,
            questionWasOpen = savedInstanceState?.getBoolean(QuestionLeft.OPEN) == true,
            cleanedAlready = QuestionLeft.cleaned(string(intent, QuestionLeft.CLEANED)),
        )) {
            QuestionLeft.Act.FRESH_TASK -> {
                second = true
                Log.line("[foxy] a question was left under the page: started again in a clean task")
                // a fresh explicit launch with only what Foxy reads of the one it came with (outside audit #3, M7)
                val came = intent
                val carried = QuestionLeft.fresh(
                    debug = BuildConfig.DEBUG,
                    action = came?.action,
                    data = came?.dataString,
                    fromHistory = ((came?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0,
                    // a release names no debug switch at all (ReleaseBuildTest)
                    debugStrings = if (BuildConfig.DEBUG) listOf(FORCE_TRANSPORT) else emptyList(),
                    debugFlags = if (BuildConfig.DEBUG) listOf(ALLOW_CAPTURE, NO_TOR) else emptyList(),
                    string = { string(came, it) },
                    flag = { flag(came, it) },
                )
                val fresh = Intent(this, MainActivity::class.java)
                val link = carried.link
                if (link != null) {
                    fresh.setAction(Intent.ACTION_VIEW).setData(android.net.Uri.parse(link))
                } else {
                    fresh.setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                }
                carried.strings.forEach { (k, v) -> fresh.putExtra(k, v) }
                carried.flags.forEach { (k, v) -> fresh.putExtra(k, v) }
                startActivity(
                    fresh.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        .putExtra(QuestionLeft.CLEANED, QuestionLeft.cleanedPass),
                )
                finish()
                return
            }
            QuestionLeft.Act.CLEAR_ABOVE -> {
                Log.line("[foxy] a question (${savedInstanceState?.getString(QuestionLeft.WHICH) ?: "?"}) came back from Recents: closed, not asked again")
                // singleTask: brought to the front with what is over it finished (the question, unanswered); onNewIntent
                // has nothing to read in it
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            QuestionLeft.Act.NONE -> Unit
        }
        /* Android's own splash stays until the cover's still is decoded (off the main thread, PERF-APP-15: a full-screen
         * PNG decoded in onCreate held the first frame), at most [STILL_WAIT_MS], then goes, fading onto the cover below
         * (SplashCover) */
        splash.setKeepOnScreenCondition { !stillShown }
        main.postDelayed({ stillShown = true }, STILL_WAIT_MS)
        splash.setOnExitAnimationListener { provider ->
            provider.view.animate().alpha(0f).setDuration(SplashCover.SYSTEM_FADE_MS).withEndAction { provider.remove() }
        }

        alive = java.lang.ref.WeakReference(this)
        val container = FrameLayout(this)
        container.setBackgroundColor(getColor(R.color.page))
        setContentView(container)

        // the seed executor is FoxyServices', made with the process and so before the listener
        val services = (application as FoxyApplication).services
        val webHost = WebHost(this, services, container, { main.post { cover?.down() } }, this)
        host = webHost
        webHost.hooks.loaded = { cardTaps.pageLoaded() }
        webHost.hooks.gone = { cardTaps.pageGone() }
        webHost.hooks.readerOff = { cardIntake.readerOff() }
        webHost.hooks.cardTapReady = { cardTaps.pageReady() }
        cardTaps.tell = ::askPageAboutCardTap
        /* For a rotating tag's check (RotatingTag), only when a tagged address arrives: the page says which cards MY CARDS lists
         * as this phone's now, newest seen first, and each one's c is read from its own sealed file by name
         * (CardSecrets.forTag: no directory listed, the seed never touched), and let go when the check is done. */
        cardTaps.ownedKeys = { done ->
            val page = host
            if (page == null) done(CardTapDelivery.OwnedKeys.NotYet)
            else page.read(CardTapDelivery.KEYS_CALL) { done(CardTapDelivery.keysEvaluated(it)) }
        }
        cardTaps.ownedCards = { keys ->
            val found = io.islandbitcoin.foxy.bridge.CardSecrets.forTag(services::cardSecretStore, keys, io.islandbitcoin.foxy.flashcard.RotatingTag.MOST_CARDS)
            io.islandbitcoin.foxy.flashcard.RotatingTag.Mine(found.owned.map { io.islandbitcoin.foxy.flashcard.RotatingTag.Owned(it.first, it.second) }, found.unsure)
        }
        webHost.create()
        cover = addCover(container)
        /* A first run (no seed when Foxy started, read on the seed thread without a prompt) gets twenty seconds, not eight
         * (iOS Build 30): the eight-second backstop gives it the rest. */
        services.seedExecutor.execute { firstRun = services.vault.isThere() == false }
        main.postDelayed({
            if (firstRun) main.postDelayed({ cover?.down() }, SplashCover.backstopMs(true) - SPLASH_BACKSTOP_MS) else cover?.down()
        }, SPLASH_BACKSTOP_MS)

        // Settings' screen-lock confirmation (API 28-29) stops this activity: Foxy's own question, not a put-away
        val away = PutAway(
            { host }, services.vault, ownPrompt = { services.auth.confirming },
            wentAway = { cardTaps.wentToBackground() }, resumedTold = { cardTaps.cameBack() },
            firstStart = { services.prompts.reopen() },
            interactive = { getSystemService(android.os.PowerManager::class.java)?.isInteractive ?: true },
        )
        putAway = away
        PutAway.attach(away)
        // only a yes proves the stop was Foxy's own question; a no or a cancel is a return, and the PIN lock comes back
        val answered: (Boolean) -> Unit = { away.promptAnswered(it) }
        confirmAnswered = answered
        services.auth.confirmAnswered = answered
        ProcessLifecycleOwner.get().lifecycle.addObserver(away)
        screenOff = io.islandbitcoin.foxy.web.ScreenOff { away.screenOff() }.also { it.register(this) }

        // native questions are asked on this activity; Tor starts as iOS starts it, with the web view
        services.inFront(this)
        services.auth.confirmCredential = { intent, done ->
            if (confirmed != null || isFinishing) {
                false
            } else {
                confirmed = done
                confirmLauncher.launch(intent)
                true
            }
        }
        receiveDeepLink(intent)
        receiveCard(intent, restored = savedInstanceState != null)
        val forced = if (BuildConfig.DEBUG) TorTransport.named(string(intent, FORCE_TRANSPORT)) else null
        Tor.install(this, release = !BuildConfig.DEBUG, forced = forced)
        // debug builds can be told not to start Tor, for the leak test's CONTINUE WITHOUT TOR run
        if (!(BuildConfig.DEBUG && flag(intent, NO_TOR))) {
            // a finished activity parked Tor (onDestroy) and no PutAway return will follow: set it up again here
            if (Tor.parked) Tor.resumed(0) else Tor.start()
        }
    }

    /** The intro's still over the web view, at its size, until SplashCover takes it down; touches go through to the page, as iOS's. */
    private fun addCover(container: FrameLayout): SplashCover {
        val image = ImageView(this)
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        image.setBackgroundColor(getColor(R.color.splash))
        image.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // above whatever the web host adds later (the live pane, the card sheet), and casting no shadow
        image.outlineProvider = null
        image.translationZ = 1_000f
        // decoded off the main thread, and shown when it is (Android's splash waits for it: `stillShown`)
        Thread({
            val still = try {
                assets.open(SplashCover.STILL).use { BitmapFactory.decodeStream(it) }
            } catch (e: java.io.IOException) {
                // the page ships byte for byte (AssetsMatchPinTest); black, as iOS's splash colour, if it ever does not
                Log.line("[foxy] splash still not read: ${e.javaClass.simpleName}")
                null
            }
            main.post {
                if (still != null && coverView === image) image.setImageBitmap(still)
                stillShown = true
            }
        }, "foxy-splash").start()
        container.addView(image, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        coverView = image
        // the page is uncovered from now: a card's address that was waiting for it goes (CardTapDelivery)
        return SplashCover(uncovered = { cardTaps.coverChanged(up = false) }) { fadeMs ->
            image.animate().alpha(0f).setDuration(fadeMs).withEndAction {
                container.removeView(image)
                coverView = null
            }
        }
    }

    // MARK: WebHost.Permissions

    override fun camera(done: (Boolean?) -> Unit) {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) return done(true)
        if (isFinishing || isDestroyed) return done(false)
        cameraAsked.add(done)
        if (cameraAsked.size == 1) {
            // a launch that throws answers everyone waiting (unanswered: the scan cancelled) and jams nothing (M7)
            asking.ask(Question.CAMERA, failed = {
                Log.line("[foxy] the camera question could not be put (${it.javaClass.simpleName})")
                val waiting = cameraAsked.toList()
                cameraAsked.clear()
                waiting.forEach { w -> w(null) }
            }) { cameraLauncher.launch(arrayOf(Manifest.permission.CAMERA)) }
        }
    }

    override fun notifications(done: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) {
            return done(true)
        }
        if (isFinishing || isDestroyed) return done(false)
        notificationsAsked.add(done)
        if (notificationsAsked.size == 1) {
            asking.ask(Question.NOTIFICATIONS, failed = {
                Log.line("[foxy] the notifications question could not be put (${it.javaClass.simpleName})")
                val waiting = notificationsAsked.toList()
                notificationsAsked.clear()
                waiting.forEach { w -> w(false) }
            }) { notificationsLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) }
        }
    }

    /**
     * Tap to pay's permissions, asked together in the system's one question: the receiver's two
     * (ENG-670) and the payer's (ENG-671; BLUETOOTH_SCAN and BLUETOOTH_CONNECT, from API 31 only).
     */
    override fun bluetooth(permissions: List<String>, done: (Boolean?) -> Unit) {
        if (permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) return done(true)
        if (isFinishing || isDestroyed) return done(null)
        bluetoothAsked.add(done)
        if (bluetoothAsked.size == 1) {
            // unanswered (null): not kept as a refusal (BluetoothRefusal)
            asking.ask(Question.BLUETOOTH, failed = {
                Log.line("[foxy] the Bluetooth question could not be put (${it.javaClass.simpleName})")
                val waiting = bluetoothAsked.toList()
                bluetoothAsked.clear()
                waiting.forEach { w -> w(null) }
            }) { bluetoothLauncher.launch(permissions.toTypedArray()) }
        }
    }

    override fun createDocument(name: String, done: (android.net.Uri?) -> Unit): Boolean {
        if (isFinishing || isDestroyed || exportAnswer != null) return false
        exportAnswer = done
        return try {
            exportLauncher.launch(name)
            true
        } catch (e: android.content.ActivityNotFoundException) {
            exportAnswer = null
            false
        }
    }

    // MARK: Lifecycle (P3)

    /** Whether one of Foxy's questions is up, and which, for [QuestionLeft.Act.CLEAR_ABOVE] after the process is gone. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val up = QuestionLeft.up(cameraAsked.isNotEmpty(), notificationsAsked.isNotEmpty(), bluetoothAsked.isNotEmpty())
        if (up.isNotEmpty()) {
            outState.putBoolean(QuestionLeft.OPEN, true)
            outState.putString(QuestionLeft.WHICH, QuestionLeft.names(up))
        }
    }

    override fun onStart() {
        super.onStart()
        if (second) return
        // tap to pay goes back on the air, and the sensors come back, only with the page in front (ENG-670)
        host?.foreground(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            registerScreenCaptureCallback(mainExecutor, screenshotTaken as Activity.ScreenCaptureCallback)
        }
    }

    override fun onResume() {
        super.onResume()
        if (second) return
        // back inside the 700 ms after a screen-off's put-away: ProcessLifecycleOwner sends no start, so this is the return
        putAway?.shownAgain()
        host?.resumed()
    }

    override fun onStop() {
        if (second) return super.onStop()
        // a card session is the foreground's only: it ends as Foxy leaves, as iOS's NFC session does (ENG-667)
        host?.cardPutAway()
        // the camera light never stays on behind anything else, Foxy's own screen-lock confirmation included:
        // stopping it touches no seed, screen or door, so it is not skipped for that confirmation (PutAway's away is)
        host?.stopCamera()
        // nothing advertises in the background, and no sensor is listened to (ENG-670)
        host?.foreground(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            unregisterScreenCaptureCallback(screenshotTaken as Activity.ScreenCaptureCallback)
        }
        // stopped with the screen off: put away now, not after ProcessLifecycleOwner's 700 ms (FOXY-HIGH-27, review L1)
        putAway?.activityStopped()
        super.onStop()
    }

    /**
     * Android 10+ lets an app see the clipboard only with focus: a sensitive copy whose 120 s ran out while away is cleared
     * now (S23), and a PASTE asked a moment before the focus came back (the biometric prompt going) is read now (ClipboardAsk).
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (second) return
        if (hasFocus) (application as FoxyApplication).services.clipboard.clearIfExpired()
        host?.focusChanged(hasFocus)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (second) return
        val read = readable(intent)
        receiveDeepLink(read)
        receiveCard(read, restored = false)
    }

    /*
     * safeExtras (outside audit #3, M7): the page's activity is exported (the launcher's), so its intent can carry any app's
     * extras. A Parcelable Foxy has no class for throws BadParcelableException when the extras are read (the whole bundle on
     * API 30-32, the one value from 33); every read here is one that cannot crash Foxy, and an intent that cannot be read
     * at all is an empty one.
     */

    /** [i] if its extras can be read, or an empty intent in its place. */
    private fun readable(i: Intent?): Intent? {
        if (i == null) return null
        return try {
            i.hasExtra(QuestionLeft.CLEANED)
            i
        } catch (e: android.os.BadParcelableException) {
            Log.line("[foxy] a launch whose extras could not be read was taken as an empty one")
            Intent()
        } catch (e: RuntimeException) {
            Log.line("[foxy] a launch whose extras could not be read (${e.javaClass.simpleName}) was taken as an empty one")
            Intent()
        }
    }

    private fun string(i: Intent?, key: String): String? = try {
        i?.getStringExtra(key)
    } catch (e: RuntimeException) {
        null
    }

    private fun flag(i: Intent?, key: String): Boolean = try {
        i?.getBooleanExtra(key, false) == true
    } catch (e: RuntimeException) {
        false
    }

    /**
     * A card tap, in every build, as CardTapActivity hands it: the one-shot
     * [CardTapRoute.EXTRA], already held to CardAddress.isCard there, with nothing
     * of the address (CardTapIntake.tap). The extra is taken off the intent once
     * read; an intent handed back from Recents, or to a restored activity, is not
     * a tap (CardTapIntake.replayed).
     */
    private fun receiveCard(intent: Intent?, restored: Boolean) {
        val i = intent ?: return
        val tapped = string(i, CardTapRoute.EXTRA) ?: return
        // only CardTapActivity's, in this process: another app's extra is no tap (red team A7)
        val fromFoxy = CardTapRoute.fromFoxy(tapped)
        val tag = string(i, CardTapRoute.TAG_EXTRA)
        try {
            i.removeExtra(CardTapRoute.EXTRA)
            i.removeExtra(CardTapRoute.TAG_EXTRA)
        } catch (e: RuntimeException) {
            // nothing more to take off an intent whose extras cannot be read
        }
        if (!fromFoxy) return Log.line("[foxy] card tap: an extra from outside Foxy, not a tap")
        cardIntake.tap(CardTapIntake.replayed(restored, i.flags), CardTapRoute.tagOf(tag))
    }

    /**
     * The question CardTapDelivery asks the page (its pageCall: CardAddress.PAGE_CALL, or a rotating tag's route): true only
     * for the page's own `true`; no page, or a page without the call yet, is a no,
     * and it is asked again. No timer on the answer, as on iOS: a page slow to
     * answer is still thinking, and asking it again would queue a second
     * `_cardTapped()` behind the first. A page whose process died never answers;
     * CardTapDelivery.pageGone forgets the question and the reloaded page is asked.
     */
    private fun askPageAboutCardTap(done: (Boolean) -> Unit) {
        val page = host ?: return done(false)
        page.read(cardTaps.pageCall) { done(it == "true") }
    }

    /**
     * DEBUG BUILDS ONLY (FoxyWebView.swift:492-531): `foxy://receive?amt=50&unit=sat`,
     * rebuilt from a whitelist into the page's hash. A release build registers
     * no foxy scheme (ManifestTest: its only links are the card's address,
     * receiveCard) and reads no deep link here.
     *
     * `foxy://card` is a card tap said by hand (FoxyWebView.swift:497-508): the
     * page is told `_cardTapped` through CardTapDelivery, as for a real card.
     * Any other scheme (the card's https address) is not a deep link.
     */
    private fun receiveDeepLink(intent: Intent?) {
        if (!BuildConfig.DEBUG) return
        if (intent?.action != Intent.ACTION_VIEW) return
        val link = intent.dataString ?: return
        if (!link.startsWith("foxy:", ignoreCase = true)) return
        when (val read = DeepLink.read(link) { Log.line("[deeplink] ignored parameter: ${it.take(32)}") }) {
            null -> Log.line("[deeplink] no such screen")
            DeepLink.Link.CardTap -> {
                Log.line("[deeplink] a card tap")
                cardTaps.cardTapped()
            }
            is DeepLink.Link.Screen -> host?.deepLink(read.hash)
        }
    }

    override fun onDestroy() {
        if (second) return super.onDestroy()
        val services = (application as FoxyApplication).services
        services.gone(this)
        if (services.frontActivity == null) services.auth.confirmCredential = null
        // a confirmation whose answer can no longer come back here is a no (and no longer Foxy's own prompt)
        confirmed?.let {
            confirmed = null
            it(false)
        }
        if (services.auth.confirmAnswered === confirmAnswered) services.auth.confirmAnswered = null
        confirmAnswered = null
        screenOff?.unregister()
        screenOff = null
        putAway?.let {
            it.cancel()
            PutAway.detach(it)
            ProcessLifecycleOwner.get().lifecycle.removeObserver(it)
        }
        putAway = null
        main.removeCallbacksAndMessages(null)
        cardTaps.tell = null
        cardTaps.ownedKeys = null
        if (alive?.get() === this) alive = null
        host?.destroy()
        host = null
        // Back finishing the activity (API 28-30): ProcessLifecycleOwner's stop comes 700 ms later, after
        // the PutAway observer was removed above, so PutAway never parks Tor. The page is gone, so there
        // is no work of leaving to wait for: shut the door and take Tor off the network now
        // (docs/ROUTE.md "The door and backgrounding", S21). After the page went, so the park's
        // _privacy push has no page to go to (WebHost.destroy clears Tor.onChange). A rotation is
        // not a leaving.
        if (isFinishing && !isChangingConfigurations) {
            Route.shutDoor()
            Tor.park()
        }
        super.onDestroy()
    }
}
