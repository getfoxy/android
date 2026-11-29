package io.islandbitcoin.foxy.webstore

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The native store's launch as the WebView's host runs it (Foxy/FoxyWebView.swift,
 * `openStore`, `afterStoreCheck`, `reloadFromFile` and the stop screen's host),
 * in plain Kotlin over [Page], so the JVM tests run every step, every wait and
 * every timeout.
 *
 * Made only for a page that asks for the store (BuildConfig.PAGE_ASKS_STORE), in a build that wakes it ([WAKES]).
 * For any other page, the pinned one among them, nothing here exists: no
 * thread, no file, no check page, no script.
 *
 * One launch: the check page (a blank page of the wallet's origin, served at
 * the wallet's own address while [servingCheck]) is loaded,
 * and on the launch's own thread the file is opened ([StoreLaunch.begin]), the
 * old store is read and every decision made ([StoreLaunch.afterCheck]) by
 * scripts run in the check page; then, on the main thread, the outcome: the
 * wallet's page with its mode script and `.store.js` armed (Load), the launch
 * again half a second later (Wait), or the stop screen (Stop).
 *
 * Threads, and why nothing can deadlock. The main thread never waits for
 * anything: it posts work to the launch's thread, and its own steps (the
 * check page, evaluateJavascript, the page load) answer through callbacks.
 * The launch's thread waits for the main thread only in [OldStore.run], and
 * every such wait has a time limit with a refusing end: the check page not
 * loaded in [CHECK_PAGE_MS], or a script not answered in [SCRIPT_MS], is a
 * failed read of the old store, which the launch treats as it treats any
 * (the page as before when the old store is the truth; never started on it
 * when the file is). A call of it on the main thread fails at once instead of
 * waiting. The WebView's request thread waits for `.store.js` at most
 * [STORE_SCRIPT_MS], then refuses it ([storeScript]). The launch's thread is
 * one thread, so a launch begun while an older one is still winding down
 * waits for it, bounded by the same limits, and two launches never hold the
 * file at once.
 */
class StoreHost(
    private val page: Page,
    private val factory: (newProcess: Boolean) -> StoreLaunch,
    private val limits: Limits = Limits(),
) {

    /** Every wait's time limit (the tests shorten them). */
    class Limits(
        val checkPageMs: Long = CHECK_PAGE_MS,
        val scriptMs: Long = SCRIPT_MS,
        val storeScriptMs: Long = STORE_SCRIPT_MS,
        val againMs: Long = AGAIN_MS,
    )

    /** What the host is given by the WebView's side. Every call is made on the main thread unless said. */
    interface Page {
        /** Whether the caller is on the main thread. Any thread. */
        fun onMain(): Boolean
        /** Posts to the main thread. Any thread. */
        fun main(work: () -> Unit)
        /** Posts to the main thread after `ms`. */
        fun after(ms: Long, work: () -> Unit)
        /** Loads the check page; [checkLoaded] is called when it has finished. */
        fun loadCheckPage()
        /** evaluateJavascript in the page loaded now; `answer` (on the main thread) with its result, or null. */
        fun evaluate(js: String, answer: (String?) -> Unit)
        /** The wallet's page loaded, with this document-start mode script in place of any earlier one (null: none). */
        fun loadPage(modeScript: String?)
        /** The bridge's gate for the page (null: none, every action runs as it always has). */
        fun attach(link: StoreLink?)
        /** The page is gone (FoxyBridge.pageGone): nothing it held is run or answered. */
        fun pageGone()
        /**
         * The session was stopped with its page still up (FoxyBridge.storeShut): until the next page is loaded a
         * gated action is refused, never run with no gate. [loadPage] lifts it.
         */
        fun shut()
        fun showStop(words: String, button: String?, tapped: () -> Unit)
        fun stopLine(text: String)
        fun hideStop()
        /** One read of the seed, with the person's approval, off the main thread; the answer on the main thread. */
        fun readSeed(answer: (StoreStop.Read) -> Unit)
        /** The read found no seed on the phone at all (StoreSeedTag.seenNone). */
        fun noSeed()
        fun log(line: String)
    }

    companion object {
        /** The check page has this long to load. */
        const val CHECK_PAGE_MS = 20_000L
        /** A script in the check page has this long to answer. */
        const val SCRIPT_MS = 30_000L
        /** `.store.js` has this long to be made before the request is refused. */
        const val STORE_SCRIPT_MS = 30_000L
        /** A launch that must wait (the file could not be read) runs again after this long. */
        const val AGAIN_MS = 500L

        /** `.store.js` as the page at /assets/web/index.html asks for it. */
        const val STORE_SCRIPT_PATH = "/assets/web/.store.js"
        val CHECK_PAGE: ByteArray = "<!doctype html><html><head><meta charset=\"utf-8\"></head><body></body></html>".toByteArray(Charsets.UTF_8)

        /** The tag the page's shell carries when it uses the store (Web/index.html; the pinned page has none). */
        const val ASKS = "<script src=\".store.js\"></script>"

        /** The mode script as the WebView adds it: for the main frame only, as iOS's user script is. */
        fun inPage(modeScript: String): String = "if (window.top === window) $modeScript"

        /** Whether a page asks for the store: its index.html loads `.store.js`. */
        fun asks(indexHtml: ByteArray): Boolean = String(indexHtml, Charsets.UTF_8).contains(ASKS)

        /**
         * Whether this build wakes the store at all. From iOS Build 27 (ca41d6c9) on the page needs it: with the app's
         * bridge and no store given, its store object refuses to start (Web/foxy-store.js). The launch is native-only
         * (StoreStages.NATIVE_ONLY): the WebView's old store is brought into the file once, and never written again.
         */
        const val WAKES = true

        /** Whether the store wakes for this page: only in a build that wakes it ([WAKES]), and only for a page that asks. */
        fun wakes(pageAsks: Boolean): Boolean = WAKES && pageAsks

        private val launched = Any()
        private var processLaunched = false

        /** A launch of a new app process: true for the first launch of this process only (StoreLaunch.swift `processLaunched`). */
        fun newProcess(): Boolean = synchronized(launched) { (!processLaunched).also { processLaunched = true } }

        /** The launch now in charge, for ERASE (the seed deleted): its files set aside go with the wallet. */
        @Volatile var current: StoreLaunch? = null
            private set
    }

    /** The launch's one thread, made with the first launch. */
    private var worker: ExecutorService? = null
    private fun worker(): ExecutorService = worker ?: Executors.newSingleThreadExecutor { r ->
        Thread(r, "foxy-store-launch").also { it.isDaemon = true }
    }.also { worker = it }

    private var run = 0
    var launch: StoreLaunch? = null; private set
    var link: StoreLink? = null; private set
    private var stop: StoreStop? = null
    /** The launch has loaded the wallet's page (Load): a page made again is only loaded again. */
    var loaded = false; private set
    /**
     * The next load of the wallet's address is the check page: the WebView
     * answers it with [CHECK_PAGE] instead of the wallet's page, so no URL but
     * the page's own is ever loaded. Set before the check page loads, cleared
     * before the wallet's page does. Read by the request thread.
     */
    @Volatile var servingCheck = false
        private set

    /** One per load of the check page: counted down when it has finished, or when it can no longer finish. */
    @Volatile private var checkReady = CountDownLatch(1)
    @Volatile private var checkOk = false
    private var closed = false

    /** A launch: the check page, then the file and the old store on the launch's thread. Main thread. */
    fun start() {
        if (closed) return
        run += 1
        val r = run
        loaded = false
        link?.let { page.attach(null) }
        link = null
        launch?.closeForSession()
        val l = factory(newProcess())
        launch = l
        current = l
        l.log = { page.log("[foxy] store: $it") }
        l.callbacks = Executor { work -> page.main { work.run() } }
        l.onReport = { line -> link?.let { k -> page.evaluate(StoreLink.reportScript(k.gate.gen, line)) {} } }
        val st = StoreStop(l, StopHost(r))
        st.wire { r == run }
        stop = st
        loadCheck(r)
        worker().execute {
            val outcome = try {
                l.begin()
                l.afterCheck(oldStore(r))
            } catch (e: Exception) {
                // a step cut off by its own time limit: the file is closed for the session, and decided as on a failed read
                page.log("[foxy] store: the launch could not finish (${e.javaClass.simpleName}: ${e.message})")
                // a native-only launch has no page without the file: the page of Build 27 would refuse to start on none
                val truth = l.nativeOnly || try { l.fileIsTheTruth } catch (_: Exception) { true }
                l.closeForSession()
                if (truth) StoreLaunch.Outcome.Stop(StoreLaunch.stopWords("cannotOpen")) else StoreLaunch.Outcome.Load
            }
            page.main {
                if (r == run) ended(l, outcome)
                // given up while it ran (a newer launch began): what it opened is closed, never left holding the file (iOS 96626139, STR-H15)
                else l.closeForSession()
            }
        }
    }

    /** The check page loaded for run `r`, with its time limit. */
    private fun loadCheck(r: Int) {
        checkReady.countDown()                  // an older run's wait ends now, refused
        checkOk = false
        checkReady = CountDownLatch(1)
        val ready = checkReady
        servingCheck = true
        page.loadCheckPage()
        page.after(limits.checkPageMs) {
            if (r == run && ready.count > 0) {
                page.log("[foxy] store: the check page did not load in ${limits.checkPageMs} ms")
                ready.countDown()
            }
        }
    }

    /** The check page has finished loading. Main thread. */
    fun checkLoaded() {
        checkOk = true
        checkReady.countDown()
    }

    /** The old store of the launch now (the tests). */
    internal fun oldStore(): OldStore = oldStore(run)

    /** The old store, read and written by scripts in the check page of run `r`; blocks the launch's thread, never the main one. */
    private fun oldStore(r: Int) = OldStore { script, args ->
        val ready = checkReady
        when {
            page.onMain() -> Result.failure(IllegalStateException("the old store is never read on the main thread"))
            !ready.await(limits.checkPageMs, TimeUnit.MILLISECONDS) || !checkOk || r != run ->
                Result.failure(IllegalStateException("the check page did not load"))
            else -> {
                val box = AtomicReference<String?>()
                val done = CountDownLatch(1)
                page.main {
                    if (r != run) done.countDown()
                    else page.evaluate(OldStore.evaluated(script, args)) { box.set(it); done.countDown() }
                }
                if (!done.await(limits.scriptMs, TimeUnit.MILLISECONDS)) Result.failure(IllegalStateException("the check page did not answer in ${limits.scriptMs} ms"))
                else if (r != run) Result.failure(IllegalStateException("a newer launch took the check page"))
                else OldStore.answerOfEvaluated(box.get())
            }
        }
    }

    private fun ended(l: StoreLaunch, outcome: StoreLaunch.Outcome) {
        when (outcome) {
            StoreLaunch.Outcome.Load -> {
                val w = l.writer
                val k = if (w == null) null else StoreLink(StoreGate.Mode.of(l.mode), w, { js -> page.evaluate(js) {} }, { page.log("[foxy] store: $it") }) { ms, f -> page.after(ms, f) }
                val r = run
                // only while this launch's store is the bridge's: a session already stopped loads no page
                k?.onBroken = { page.main { if (r == run && k != null && link === k) storeBroke(k) } }
                link = k
                page.attach(k)
                loaded = true
                prepareAndLoad()
            }
            // this launch's retry only: one begun since is not abandoned for it (iOS ab82185b)
            StoreLaunch.Outcome.Wait -> { val r = run; page.after(limits.againMs) { if (r == run) start() } }
            is StoreLaunch.Outcome.Stop -> {
                page.attach(null)
                page.log("[foxy] store: THE PAGE IS NOT STARTED: ${outcome.words.take(80)}")
                stop?.show(outcome.words)
            }
        }
    }

    /** Before each load of the wallet's page: a new `gen`, the mode script and `.store.js` armed (StoreLaunch.preparePage). */
    private fun prepareAndLoad() {
        val l = launch ?: return
        val k = link
        val script = if (k == null) {
            l.preparePage(0)
            null
        } else {
            if (k.gate.down is StoreGate.Down.Broken) k.writer?.resume()
            val gen = k.newPage()
            l.preparePage(gen) { k.stalledNow }?.modeScript
        }
        servingCheck = false
        page.loadPage(script)
    }

    /** Times this app launch loaded the page again or opened the store again after the store broke (P2-M8). */
    private var brokenAgain = 0
    /** When the store last broke: after [StoreLink.QUIET_RESET_MS] of quiet the count starts again. */
    private var brokenLast: Long? = null
    /** The clock the breaks are counted on (the tests move it). */
    internal var clock: () -> Long = { System.currentTimeMillis() }

    /**
     * The store went down broken ([StoreLink.afterBroken], iOS a503fdd2 and 5601f35e): the page loaded again from the
     * file; a file SQLite calls damaged opened again, so the launch finds the damage and shows its stop instead of a page
     * against the same connection; and after [StoreLink.MOST_AGAIN] of either within ten minutes of each other, this
     * launch stops and says so, never loading forever. Main thread.
     */
    private fun storeBroke(k: StoreLink) {
        val now = clock()
        brokenAgain = StoreLink.timesBefore(brokenAgain, brokenLast, now)
        brokenLast = now
        val next = StoreLink.afterBroken(k.brokenByDamage, brokenAgain)
        if (next != StoreLink.AfterBroken.STOP) brokenAgain += 1
        if (next == StoreLink.AfterBroken.RELOAD) return reloadFromFile()
        // the page is still up until the check page replaces it: its gated actions are refused, never run ungated
        page.shut()
        page.attach(null)
        link = null
        loaded = false
        page.pageGone()
        if (next == StoreLink.AfterBroken.REOPEN) {
            page.log("[foxy] store: the file is damaged; the store is opened again")
            start()
            return
        }
        page.log("[foxy] store: THE SESSION IS STOPPED: the store broke again after $brokenAgain reloads")
        run += 1
        launch?.closeForSession()
        loadCheck(run)
        page.showStop(StoreLaunch.stopWords("cannotOpen"), null) {}
    }

    /** Modes 2 and 3: the store went down broken. The page is loaded again from the file, where the wallet's own recovery starts. */
    private fun reloadFromFile() {
        page.pageGone()
        prepareAndLoad()
    }

    /**
     * The WebView started a load of the main frame the app did not start (the page reloaded or refreshed itself; the
     * host has stopped it): the page is loaded again the app's own way, after [Page.pageGone] and with a new `gen`
     * and its store prepared, as the store's own reload does. While no wallet's page of this launch is loaded nothing
     * is loaded. Main thread.
     */
    fun pageStartedByItself() {
        if (closed || !loaded) return
        page.log("[foxy] store: a load the page started itself was stopped; the page is loaded again")
        page.pageGone()
        prepareAndLoad()
    }

    /** The page's process ended and a new WebView was made: the page again, never a whole new launch beside the live store. Main thread. */
    fun pageMadeAgain() {
        if (closed) return
        if (loaded) prepareAndLoad() else start()
    }

    /**
     * `.store.js` for the load asking now, or null to refuse it: answered once
     * per load, made on the store's thread, waited for at most
     * [STORE_SCRIPT_MS]. The WebView's request thread; never the main one.
     */
    fun storeScript(): ByteArray? {
        val make = launch?.door?.take() ?: return null
        if (page.onMain()) return null
        val box = AtomicReference<ByteArray?>()
        val done = CountDownLatch(1)
        make { body -> box.set(body); done.countDown() }
        if (!done.await(limits.storeScriptMs, TimeUnit.MILLISECONDS)) {
            page.log("[foxy] store: .store.js was not made in ${limits.storeScriptMs} ms; refused")
            return null
        }
        return box.get()
    }

    /** Foxy put away: the log folded, and this session's door kept for the next launch's report. Main thread. */
    fun putAway() {
        val k = link ?: return
        launch?.putAway(k.measures())
    }

    /** The WebView is gone for good (the activity finished): nothing of the file this session. Main thread. */
    fun close() {
        closed = true
        run += 1
        checkReady.countDown()
        link?.let { page.attach(null) }
        link = null
        launch?.closeForSession()
        if (current === launch) current = null
        worker?.shutdown()
        worker = null
    }

    /** The stop screen's host for run `r` (StoreStop.Host). */
    private inner class StopHost(private val r: Int) : StoreStop.Host {
        override fun show(words: String, button: String?, tapped: () -> Unit) = page.showStop(words, button, tapped)
        override fun line(text: String) = page.stopLine(text)
        override fun readSeed(answer: (StoreStop.Read) -> Unit) = page.readSeed(answer)
        override fun noSeed() = page.noSeed()
        override fun markStale(then: () -> Unit) {
            // a host closed (its activity gone) starts nothing, nor makes its worker again (audit 2026-11-23)
            if (closed) return
            val l = launch ?: return
            l.log("the spare stops following: START EMPTY")
            worker().execute {
                oldStore(r).run(OldStore.MARK_STALE, OldStore.arguments()).exceptionOrNull()?.let {
                    page.log("[foxy] store: the old store could not be marked stale (${it.message})")
                }
                page.main { then() }
            }
        }
        override fun pageGone() {
            // the page is still up until the check page replaces it: its gated actions are refused, never run ungated
            page.shut()
            // the check page in its place: the old store's origin, where START EMPTY marks the spare stale
            link?.let { page.attach(null) }
            link = null
            loaded = false
            page.pageGone()
            loadCheck(r)
            page.log("[foxy] store: THE SESSION IS STOPPED")
        }
        override fun again() {
            page.hideStop()
            start()
        }
        override fun work(job: () -> Boolean, then: (Boolean) -> Unit) {
            if (closed) return
            worker().execute {
                val ok = try { job() } catch (_: Exception) { false }
                page.main { then(ok) }
            }
        }
    }
}
