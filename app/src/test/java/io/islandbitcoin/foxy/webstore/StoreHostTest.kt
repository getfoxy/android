package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The store's launch as the WebView's host runs it (StoreHost), over a page of
 * the test's own: the check page, the old store's scripts answered by a
 * stand-in localStorage, the outcome, `.store.js`, the stop screen, and every
 * wait's time limit with its refusing end. A thread of the test's own stands
 * for the main thread.
 */
class StoreHostTest {
    private lateinit var root: File
    private lateinit var folder: File
    private val mainThread = Executors.newSingleThreadExecutor { Thread(it, "test-main") }
    private val timers = Executors.newSingleThreadScheduledExecutor { Thread(it, "test-timers") }
    private val notes = object : StoreLaunch.Notes {
        val m = java.util.concurrent.ConcurrentHashMap<String, Any>()
        override fun int(key: String) = m[key] as? Int ?: 0
        override fun string(key: String) = m[key] as? String
        override fun put(key: String, value: Int) { m[key] = value }
        override fun put(key: String, value: String) { m[key] = value }
        override fun remove(key: String) { m.remove(key) }
    }
    @Volatile private var seedNow: String? = TAG_A
    private val seedLink = StoreSeedLink(
        against = { t -> if (t.isNullOrEmpty() || seedNow == null) "none" else if (t == seedNow) "same" else "different" },
        known = { seedNow },
    )
    private var build = 1
    private val hosts = ArrayList<StoreHost>()

    companion object {
        const val TAG_A = "00112233aabbccdd"
        const val TAG_B = "99887766ffeeddcc"
        const val PILE = "foxy.cashu.proofs.https://mint.example.com"
    }

    /** The WebView's side, as StoreHost sees it. */
    private inner class Page(val old: FakeOldStore) : StoreHost.Page {
        lateinit var host: StoreHost
        @Volatile var checkLoads = true
        @Volatile var scriptsAnswer = true
        val checkPages = CopyOnWriteArrayList<String>()
        val loads = CopyOnWriteArrayList<String?>()
        val pushes = CopyOnWriteArrayList<String>()
        val attached = CopyOnWriteArrayList<StoreLink?>()
        val stops = CopyOnWriteArrayList<Pair<String, String?>>()
        val lines = CopyOnWriteArrayList<String>()
        val logs = CopyOnWriteArrayList<String>()
        var tap: (() -> Unit)? = null
        var gone = 0
        var hidden = 0
        var read = StoreStop.Read.FOUND

        override fun onMain() = Thread.currentThread().name == "test-main"
        override fun main(work: () -> Unit) { mainThread.execute(work) }
        override fun after(ms: Long, work: () -> Unit) { timers.schedule({ mainThread.execute(work) }, ms, TimeUnit.MILLISECONDS) }
        override fun loadCheckPage() {
            checkPages.add("check")
            if (checkLoads) mainThread.execute { host.checkLoaded() }
        }
        override fun evaluate(js: String, answer: (String?) -> Unit) {
            check(onMain())
            if (!js.startsWith("JSON.stringify(")) { pushes.add(js); return answer(null) }
            if (!scriptsAnswer) return
            val script = listOf(OldStore.EXPORT, OldStore.OFFER, OldStore.REFOLLOW, OldStore.CLEAR, OldStore.SPARE_STALE, OldStore.MARK_STALE)
                .first { js.contains(it) }
            val args = LinkedHashMap<String, Any?>()
            for (line in js.substringBefore("return (function () {").lines()) {
                if (!line.startsWith("var ")) continue
                args[line.removePrefix("var ").substringBefore(" = ")] = Json.parse(line.substringAfter(" = ").removeSuffix(";"))
            }
            val result = old.run(script, args).getOrThrow()
            answer(Json.quote(Json.write(result)))
        }
        /** What the bridge was told, in order: "shut", "attach", "detach", "gone", "load". */
        val told = CopyOnWriteArrayList<String>()
        override fun loadPage(modeScript: String?) { loads.add(modeScript); told.add("load") }
        override fun attach(link: StoreLink?) { attached.add(link); told.add(if (link == null) "detach" else "attach") }
        override fun pageGone() { gone += 1; told.add("gone") }
        override fun shut() { told.add("shut") }
        override fun showStop(words: String, button: String?, tapped: () -> Unit) { stops.add(words to button); tap = tapped }
        override fun stopLine(text: String) { lines.add(text) }
        override fun hideStop() { hidden += 1 }
        override fun readSeed(answer: (StoreStop.Read) -> Unit) { mainThread.execute { answer(read) } }
        override fun noSeed() {}
        override fun log(line: String) { logs.add(line) }
    }

    @Before
    fun setUp() {
        FakeDisk.reset()
        root = TestSupport.tempDir("storehost")
        folder = File(root, NativeStore.FOLDER_NAME)
    }

    @After
    fun tearDown() {
        hosts.forEach { h -> onMain { h.close() } }
        StoreLaunch.settleOpens()
        mainThread.shutdownNow()
        timers.shutdownNow()
        FakeDisk.reset()
        root.deleteRecursively()
    }

    private fun <T> onMain(work: () -> T): T = mainThread.submit(work).get(10, TimeUnit.SECONDS)

    private fun until(seconds: Long = 10, what: String = "never happened", done: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000
        while (!onMain(done)) {
            if (System.nanoTime() > end) fail(what)
            Thread.sleep(5)
        }
    }

    private fun wallet() = FakeOldStore(
        "foxy.schema" to "7",
        PILE to "[{\"secret\":\"s1\",\"amount\":8}]",
        "foxy.cashu.log" to "[]",
        "foxy.intro.seen" to "1",
    )

    private fun host(page: Page, limits: StoreHost.Limits = StoreHost.Limits(1_000, 1_000, 1_000, 50)): StoreHost {
        // each host stands for a new process here (StoreHost.newProcess is the JVM's, shared by every test)
        val h = StoreHost(page, { _ -> StoreLaunch(folder, FakeDisk.OPENER, notes, seedLink, true, build, "test") }, limits)
        page.host = h
        hosts.add(h)
        return h
    }

    /** A host whose launches are native-only (Build 27). */
    private fun nativeHost(page: Page, limits: StoreHost.Limits = StoreHost.Limits(1_000, 1_000, 1_000, 50)): StoreHost {
        val h = StoreHost(page, { _ -> StoreLaunch(folder, FakeDisk.OPENER, notes, seedLink, true, build, "test", nativeOnly = true) }, limits)
        page.host = h
        hosts.add(h)
        return h
    }

    /** One launch to the page: the number of page loads it should reach. */
    private fun launchTo(page: Page, h: StoreHost, loads: Int) {
        onMain { h.start() }
        until(what = "the page was not loaded") { page.loads.size >= loads || page.stops.isNotEmpty() }
    }

    @Test
    fun aStageOneLaunchLoadsThePageWithItsModeScriptAndServesTheStoreOnce() {
        val page = Page(wallet())
        val h = host(page)
        launchTo(page, h, 1)
        assertEquals(listOf("check"), page.checkPages)
        assertEquals("the export ran in the check page, and nothing else at stage 1", listOf("export"), page.old.ran)
        val link = page.attached.last()
        assertNotNull("a store this session: the bridge has its gate", link)
        assertEquals(StoreGate.Mode.ONE, link!!.gate.mode)
        assertEquals(StoreScript.modeScript(1, 1), page.loads.single())
        // the request thread: served once a load, then refused
        val first = timers.submit<ByteArray?> { h.storeScript() }.get(5, TimeUnit.SECONDS)
        assertTrue(String(first!!, Charsets.US_ASCII).startsWith("window.__foxyStore={\"mode\":1,\"gen\":1,"))
        assertNull("a second request in one load is refused", timers.submit<ByteArray?> { h.storeScript() }.get(5, TimeUnit.SECONDS))
        // the file follows the old store
        h.launch!!.writer!!.settle()
        var rows: Map<String, String> = emptyMap()
        h.launch!!.writer!!.onThread { rows = it.readAll().toMap() }
        h.launch!!.writer!!.settle()
        assertEquals("[{\"secret\":\"s1\",\"amount\":8}]", rows[PILE])
    }

    /** Build 27: a native-only launch loads the page in mode 3 with the old store brought in, and serves its store once. */
    @Test
    fun aNativeOnlyLaunchLoadsThePageInModeThree() {
        val page = Page(wallet())
        val h = nativeHost(page)
        launchTo(page, h, 1)
        assertEquals(StoreScript.modeScript(3, 1), page.loads.single())
        assertEquals(StoreGate.Mode.THREE, page.attached.last()!!.gate.mode)
        assertEquals("the old store only read", listOf("export"), page.old.ran)
        val first = timers.submit<ByteArray?> { h.storeScript() }.get(5, TimeUnit.SECONDS)
        assertTrue(String(first!!, Charsets.US_ASCII).startsWith("window.__foxyStore={\"mode\":3,\"gen\":1,"))
    }

    /** Build 27: a native-only launch never loads the page without its store, whatever cuts it short. */
    @Test
    fun aNativeOnlyLaunchThatFailsLoadsNoPage() {
        // the old store never read (its page never loads): never a page with no store, the stop after three tries
        val page = Page(wallet()).also { it.checkLoads = false }
        val h = nativeHost(page, StoreHost.Limits(checkPageMs = 100, scriptMs = 100, storeScriptMs = 1_000, againMs = 20))
        onMain { h.start() }
        until(what = "the stop") { page.stops.isNotEmpty() }
        assertTrue("no page was loaded", page.loads.isEmpty())
        assertEquals(StoreLaunch.stopWords("cannotOpen"), page.stops.single().first)
        // a launch cut short by a failure of its own: the stop, not a page with no store
        val other = Page(wallet())
        val h2 = nativeHost(other)
        StoreLaunch.openPause = { throw IllegalStateException("the disk went away") }
        try {
            onMain { h2.start() }
            until(what = "the stop") { other.stops.isNotEmpty() }
        } finally {
            StoreLaunch.openPause = null
        }
        assertTrue(other.loads.isEmpty())
        assertEquals(StoreLaunch.stopWords("cannotOpen"), other.stops.single().first)
    }

    @Test
    fun aPageMadeAgainIsLoadedAgainWithANewGenAndNoNewLaunch() {
        val page = Page(wallet())
        val h = host(page)
        launchTo(page, h, 1)
        timers.submit<ByteArray?> { h.storeScript() }.get(5, TimeUnit.SECONDS)
        onMain { h.pageMadeAgain() }
        assertEquals(listOf(StoreScript.modeScript(1, 1), StoreScript.modeScript(1, 2)), page.loads)
        assertEquals("no second check page", 1, page.checkPages.size)
        assertNotNull("armed again for the new load", timers.submit<ByteArray?> { h.storeScript() }.get(5, TimeUnit.SECONDS))
    }

    @Test
    fun aCheckPageThatNeverLoadsIsAFailedReadWithinItsLimit() {
        val page = Page(wallet()).also { it.checkLoads = false }
        val h = host(page, StoreHost.Limits(checkPageMs = 200, scriptMs = 1_000, storeScriptMs = 1_000, againMs = 50))
        val started = System.nanoTime()
        launchTo(page, h, 1)
        assertTrue("within the limit", (System.nanoTime() - started) / 1_000_000 < 5_000)
        // stage 1: the old store is the truth, so the page loads as before, with no copy and no mode script
        assertEquals(listOf<String?>(null), page.loads)
        assertNull(page.attached.lastOrNull())
        assertNull("nothing armed: .store.js is refused", timers.submit<ByteArray?> { h.storeScript() }.get(5, TimeUnit.SECONDS))
        assertTrue(page.logs.any { it.contains("the check page did not load") })
    }

    @Test
    fun aScriptThatNeverAnswersIsAFailedReadWithinItsLimit() {
        val page = Page(wallet()).also { it.scriptsAnswer = false }
        val h = host(page, StoreHost.Limits(checkPageMs = 1_000, scriptMs = 200, storeScriptMs = 1_000, againMs = 50))
        launchTo(page, h, 1)
        assertEquals(listOf<String?>(null), page.loads)
        assertTrue(page.logs.any { it.contains("could not be read for the comparison") })
    }

    @Test
    fun theOldStoreIsNeverReadOnTheMainThread() {
        val page = Page(wallet())
        val h = host(page)
        launchTo(page, h, 1)
        val started = System.nanoTime()
        val r = onMain { h.oldStore().run(OldStore.EXPORT, OldStore.arguments()) }
        assertTrue(r.isFailure)
        assertTrue("at once, not after a wait", (System.nanoTime() - started) / 1_000_000 < 500)
    }

    @Test
    fun aStoreScriptNeverMadeIsRefusedWithinItsLimit() {
        val page = Page(wallet())
        val h = host(page, StoreHost.Limits(checkPageMs = 1_000, scriptMs = 1_000, storeScriptMs = 200, againMs = 50))
        launchTo(page, h, 1)
        h.launch!!.door.arm { _ -> }                       // a maker that never answers
        val started = System.nanoTime()
        assertNull(timers.submit<ByteArray?> { h.storeScript() }.get(5, TimeUnit.SECONDS))
        assertTrue((System.nanoTime() - started) / 1_000_000 in 150..3_000)
        // and never waited for on the main thread
        h.launch!!.door.arm { done -> done(ByteArray(1)) }
        assertNull(onMain { h.storeScript() })
    }

    @Test
    fun aFileThatCannotBeReadWaitsAndTheLaunchRunsAgain() {
        // a file there, that the disk will not open
        val page0 = Page(wallet())
        val h0 = host(page0)
        launchTo(page0, h0, 1)
        onMain { h0.close() }
        StoreLaunch.settleOpens()
        FakeDisk.openFails.add(NativeStore.file(folder).path)
        val page = Page(wallet())
        val h = host(page)
        launchTo(page, h, 1)
        assertEquals("the first launch waited, the second ran", 2, page.checkPages.size)
        assertEquals("no file this session", listOf<String?>(null), page.loads)
    }

    /**
     * Stage 2 under one seed, then a launch with another: the stop screen with
     * START EMPTY; its tap marks the spare stale in the check page, sets the
     * file aside, makes a new one, and runs the launch again to the page.
     */
    @Test
    fun aStopShowsItsButtonAndStartEmptyRunsTheLaunchAgain() {
        build = 2
        val old = wallet()
        repeat(3) {
            val p = Page(old)
            val h = host(p)
            launchTo(p, h, 1)
            onMain { h.close() }
            StoreLaunch.settleOpens()
        }
        seedNow = TAG_B
        val page = Page(old)
        val h = host(page)
        onMain { h.start() }
        until(what = "no stop") { page.stops.isNotEmpty() }
        assertEquals(StoreStop.START_EMPTY, page.stops.single().second)
        assertTrue(page.loads.isEmpty())
        onMain { page.tap!!() }
        until(what = "the launch did not run again to the page") { page.loads.isNotEmpty() }
        assertEquals(1, page.hidden)
        assertTrue("the spare was marked stale first", page.old.ran.contains("markStale"))
        assertTrue("the file was set aside, never deleted", NativeStore.setAsideFiles(folder).isNotEmpty())
    }

    /** Reached 2 under TAG_A, through three launches each a process of its own. */
    private fun stageTwo(old: FakeOldStore) {
        build = 2
        repeat(3) {
            val p = Page(old)
            val h = host(p)
            launchTo(p, h, 1)
            onMain { h.close() }
            StoreLaunch.settleOpens()
        }
    }

    /**
     * A session stopped with its page still up: the bridge is shut before its store is taken away, so no gated action
     * of that page runs with no gate; and a store that goes down broken after the stop loads no page.
     */
    @Test
    fun aStoppedSessionShutsTheBridgeAndLoadsNoPage() {
        val old = wallet()
        stageTwo(old)
        val page = Page(old)
        val h = host(page)
        launchTo(page, h, 1)
        val link = page.attached.last()!!
        assertEquals(StoreGate.Mode.TWO, link.gate.mode)
        page.told.clear()
        // a seed read in the session that is not the file's
        seedLink.fill!!(TAG_B)
        until(what = "the session was not stopped") { page.stops.isNotEmpty() }
        val told = page.told.toList()
        assertTrue("$told", told.indexOf("shut") in 0 until told.indexOf("detach"))
        assertTrue("$told", told.indexOf("shut") < told.indexOf("gone"))
        // the store, gone down broken after the stop, loads nothing
        val loads = page.loads.size
        onMain { link.onBroken!!("a commit failed") }
        onMain { }
        assertEquals("no page after the session stopped", loads, page.loads.size)
        assertFalse(h.loaded)
    }

    /**
     * A load the page started itself (a reload): the page is loaded again the app's own way, after pageGone and with
     * a new gen and its store armed; before the wallet's page is loaded nothing is loaded.
     */
    @Test
    fun aLoadThePageStartedItselfIsLoadedAgainTheAppsWay() {
        val page = Page(wallet())
        val h = host(page)
        launchTo(page, h, 1)
        timers.submit<ByteArray?> { h.storeScript() }.get(5, TimeUnit.SECONDS)
        page.told.clear()
        onMain { h.pageStartedByItself() }
        assertEquals(listOf("gone", "load"), page.told.toList())
        assertEquals(listOf(StoreScript.modeScript(1, 1), StoreScript.modeScript(1, 2)), page.loads)
        assertEquals("no second check page", 1, page.checkPages.size)
        assertNotNull("armed again for the app's own load", timers.submit<ByteArray?> { h.storeScript() }.get(5, TimeUnit.SECONDS))
        // a stopped launch: nothing of the wallet's is loaded
        onMain { h.close() }
        StoreLaunch.settleOpens()
        val stopped = Page(wallet())
        val s = host(stopped)
        onMain { s.pageStartedByItself() }
        assertEquals(emptyList<String>(), stopped.told.toList())
    }

    @Test
    fun putAwayAndCloseLeaveNothingRunning() {
        val page = Page(wallet())
        val h = host(page)
        launchTo(page, h, 1)
        val l = h.launch!!
        onMain { h.putAway() }
        l.writer!!.settle()
        var quiet: String? = null
        l.writer!!.onThread { quiet = it.meta("quiet") }
        l.writer!!.settle()
        assertEquals("1", quiet)
        onMain { h.close() }
        StoreLaunch.settleOpens()
        assertNull(l.writer)
        assertNull(StoreHost.current)
        onMain { h.checkLoaded(); h.pageMadeAgain() }
        assertEquals("closed: nothing more is loaded", 1, page.loads.size)
        assertFalse(h.loaded && page.checkPages.size > 1)
    }

    /**
     * iOS a503fdd2 and 5601f35e (P2-M8): a store that keeps breaking is loaded again at most three times, then the
     * cannot-open stop, never loading forever; ten quiet minutes start the count again; a damaged file opens the store
     * again instead of a page against the same connection.
     */
    @Test
    fun aStoreThatKeepsBreakingStopsAfterThreeReloadsAndQuietStartsTheCountAgain() {
        val old = wallet()
        stageTwo(old)
        val page = Page(old)
        val h = host(page)
        var now = 1_000_000L
        h.clock = { now }
        launchTo(page, h, 1)
        val link = page.attached.last()!!
        // far apart: never stops
        repeat(5) { n ->
            now += StoreLink.QUIET_RESET_MS
            onMain { link.onBroken!!("a commit failed") }
            // the page is loaded again off the main thread: waited for, one at a time
            until(what = "load ${n + 2}") { page.loads.size >= n + 2 }
        }
        assertEquals("loaded again each time", 6, page.loads.size)
        assertTrue(page.stops.isEmpty())
        // close together: with the last far one, three loads again, then the stop
        repeat(2) { n ->
            now += 1_000
            onMain { link.onBroken!!("a commit failed") }
            until(what = "load ${n + 7}") { page.loads.size >= n + 7 }
        }
        assertEquals(8, page.loads.size)
        assertTrue(page.stops.isEmpty())
        now += 1_000
        page.told.clear()
        onMain { link.onBroken!!("a commit failed") }
        onMain { }
        assertEquals("no page loaded for the fourth", 8, page.loads.size)
        assertEquals(StoreLaunch.stopWords("cannotOpen"), page.stops.single().first)
        val told = page.told.toList()
        assertTrue("$told", told.indexOf("shut") in 0 until told.indexOf("detach"))
        assertFalse(h.loaded)
        // the stopped session's store breaking again does nothing
        onMain { link.onBroken!!("a commit failed") }
        onMain { }
        assertEquals(1, page.stops.size)
    }

    @Test
    fun aDamagedFileOpensTheStoreAgain() {
        val old = wallet()
        stageTwo(old)
        val page = Page(old)
        val h = host(page)
        launchTo(page, h, 1)
        val link = page.attached.last()!!
        val checks = page.checkPages.size
        page.told.clear()
        link.brokenByDamage = true
        onMain { link.onBroken!!("database disk image is malformed") }
        until(what = "the store was not opened again") { page.checkPages.size > checks }
        assertTrue(page.told.toList().take(3).containsAll(listOf("shut", "detach", "gone")))
        assertTrue(StoreLink.afterBroken(damaged = true, times = 0) == StoreLink.AfterBroken.REOPEN)
        assertTrue(StoreLink.afterBroken(damaged = true, times = 3) == StoreLink.AfterBroken.STOP)
        assertEquals(2, StoreLink.timesBefore(2, last = 0L, now = StoreLink.QUIET_RESET_MS - 1))
        assertEquals(0, StoreLink.timesBefore(2, last = 0L, now = StoreLink.QUIET_RESET_MS))
        assertEquals("a clock that went back counts from none", 0, StoreLink.timesBefore(2, last = 10L, now = 5L))
    }
}
