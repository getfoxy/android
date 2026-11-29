package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.TestSupport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * The store's stop screen (StoreStop) over real launches with the stand-in
 * database: which button, what a read of the seed counts as, the read before
 * START EMPTY, and the page going before a session's stop. Ported from the
 * StoreStop tests of FoxyTests/StoreLaunchTests.swift.
 */
class StoreStopTest {
    private lateinit var root: File
    private lateinit var folder: File
    private val notes = object : StoreLaunch.Notes {
        val m = HashMap<String, Any>()
        override fun int(key: String) = m[key] as? Int ?: 0
        override fun string(key: String) = m[key] as? String
        override fun put(key: String, value: Int) { m[key] = value }
        override fun put(key: String, value: String) { m[key] = value }
        override fun remove(key: String) { m.remove(key) }
    }
    private var seedNow: String? = TAG_A
    /** The seed's side as the stop's read leaves it: "none" can be said of no seed at all. */
    private var noneLeft = false
    private val link = StoreSeedLink(
        against = { t -> if (t.isNullOrEmpty()) "none" else if (noneLeft) "different" else if (seedNow == null) "none" else if (t == seedNow) "same" else "different" },
        known = { seedNow },
    )
    private var current: StoreLaunch? = null
    private val old = FakeOldStore(
        "foxy.schema" to "7",
        "foxy.cashu.proofs.https://mint.example.com" to "[{\"secret\":\"s1\",\"amount\":8}]",
        "foxy.intro.seen" to "1",
    )

    companion object {
        const val TAG_A = "00112233aabbccdd"
        const val TAG_B = "99887766ffeeddcc"
    }

    /** The host's side of the stop screen, with every call written down; it answers at once. */
    private inner class Host : StoreStop.Host {
        val shown = ArrayList<Pair<String, String?>>()
        var tap: (() -> Unit)? = null
        val lines = ArrayList<String>()
        val answers = ArrayList<StoreStop.Read>()
        val calls = ArrayList<String>()
        var onFound: () -> Unit = {}
        override fun show(words: String, button: String?, tapped: () -> Unit) { shown.add(words to button); tap = tapped; calls.add("show") }
        override fun line(text: String) { lines.add(text); calls.add("line") }
        override fun readSeed(answer: (StoreStop.Read) -> Unit) {
            calls.add("read")
            val a = if (answers.isEmpty()) StoreStop.Read.FAILED else answers.removeAt(0)
            if (a == StoreStop.Read.FOUND) onFound()
            answer(a)
        }
        override fun noSeed() { calls.add("noSeed"); noneLeft = true }
        override fun markStale(then: () -> Unit) { calls.add("stale"); old.run(OldStore.MARK_STALE, OldStore.arguments()); then() }
        override fun pageGone() { calls.add("pageGone") }
        override fun again() { calls.add("again") }
        override fun work(job: () -> Boolean, then: (Boolean) -> Unit) = then(job())
    }

    @Before
    fun setUp() {
        FakeDisk.reset()
        root = TestSupport.tempDir("storestop")
        folder = File(root, NativeStore.FOLDER_NAME)
    }

    @After
    fun tearDown() {
        current?.closeForSession()
        StoreLaunch.settleOpens()
        FakeDisk.reset()
        root.deleteRecursively()
    }

    private fun launch(): Pair<StoreLaunch, StoreLaunch.Outcome> {
        current?.closeForSession()
        StoreLaunch.settleOpens()
        val l = StoreLaunch(folder, FakeDisk.OPENER, notes, link, true, 2, "test")
        current = l
        l.begin()
        val o = l.afterCheck(old)
        l.writer?.settle()
        return l to o
    }

    private fun reachStageTwo() { repeat(3) { launch() } }

    private fun fileMeta(name: String): String? {
        current?.closeForSession()
        current = null
        StoreLaunch.settleOpens()
        val s = (NativeStore.open(folder, FakeDisk.OPENER) as NativeStore.Opened.Good).store
        return try { s.meta(name) } finally { s.close() }
    }

    private val setAsideWallets: Int get() = NativeStore.setAsideFiles(folder).count { it.first.endsWith(".sqlite") }

    /** A session's read that is not the file's, then the next launch with nothing to say: the CHECK stop. */
    private fun checkStop(): StoreLaunch {
        reachStageTwo()
        val (l, _) = launch()
        l.sessionStopped = {}
        link.fill!!(TAG_B)
        l.writer?.settle()
        StoreLaunch.settleOpens()
        seedNow = null
        val (n, o) = launch()
        assertEquals(StoreLaunch.stopWords("seedUnknown"), (o as StoreLaunch.Outcome.Stop).words)
        return n
    }

    @Test
    fun checkThatFindsNoSeedOffersStartEmptyAndAFailedReadSaysWhy() {
        val n = checkStop()
        val h = Host()
        StoreStop(n, h).show(StoreLaunch.stopWords("seedUnknown"))
        assertEquals(StoreStop.CHECK, h.shown.last().second)
        // the read fails: the line says why and what to do, and nothing else happens
        h.answers.add(StoreStop.Read.FAILED)
        h.tap!!()
        assertEquals(listOf(StoreStop.CHECK_FAILED_LINE), h.lines)
        assertTrue("the line says to set a screen lock", StoreStop.CHECK_FAILED_LINE.contains("screen lock"))
        assertTrue(StoreStop.CHECK_FAILED_LINE.contains("CHECK"))
        assertEquals("a failed read is never taken as no seed", listOf("show", "read", "line"), h.calls)
        // the read answers no seed at all
        h.answers.add(StoreStop.Read.ABSENT)
        h.tap!!()
        assertEquals(listOf("read", "noSeed", "again"), h.calls.takeLast(3))
        val (m, om) = launch()                                   // the launch run again
        assertEquals(StoreLaunch.stopWords("seedChanged"), (om as StoreLaunch.Outcome.Stop).words)
        assertEquals(StoreStop.START_EMPTY, m.stopButton)
        assertEquals(2, m.startEmptyStage)
        // START EMPTY: the read before it finds no seed again, so the new wallet waits for the seed this build makes
        val h2 = Host()
        StoreStop(m, h2).show(StoreLaunch.stopWords("seedChanged"))
        assertEquals(StoreStop.START_EMPTY, h2.shown.last().second)
        assertTrue(m.startEmptyNeedsRead)
        h2.answers.add(StoreStop.Read.ABSENT)
        h2.tap!!()
        assertEquals(listOf("show", "read", "stale", "again"), h2.calls)
        assertEquals("the wallet of the file's words is kept, set aside", 1, setAsideWallets)
        assertNull("no seed: untagged, until the seed this build makes", fileMeta("seedTag")?.ifEmpty { null })
        assertEquals("2", fileMeta("reached"))
    }

    @Test
    fun checkThatReadsTheWordsRunsTheLaunchAgain() {
        val n = checkStop()
        assertEquals(StoreStop.CHECK, n.stopButton)
        val h = Host()
        StoreStop(n, h).show("words")
        h.answers.add(StoreStop.Read.FOUND)
        h.tap!!()
        assertEquals(listOf("show", "read", "again"), h.calls)
    }

    @Test
    fun startEmptyReadsOnlyWhenItMustAndAFailedReadChangesNothing() {
        reachStageTwo()
        seedNow = TAG_B
        val (l, o) = launch()
        assertTrue(o is StoreLaunch.Outcome.Stop)
        // the tag known already: no read at all
        val g = Host()
        StoreStop(l, g).show("words")
        assertFalse(l.startEmptyNeedsRead)
        g.tap!!()
        assertEquals(listOf("show", "stale", "again"), g.calls)
        assertEquals(1, setAsideWallets)
        assertEquals(TAG_B, fileMeta("seedTag"))

        // START EMPTY that cannot be done (the launch has no stop): the line, and the launch is not run again
        val (z, oz) = launch()
        assertTrue(oz is StoreLaunch.Outcome.Load)
        val gz = Host()
        val stopZ = StoreStop(z, gz)
        stopZ.show("words")
        assertNull("a launch with no stop shows no button", gz.shown.last().second)
        stopZ.startEmpty()
        assertEquals(listOf("show", "stale", "line"), gz.calls)
        assertEquals(listOf(StoreStop.START_EMPTY_FAILED_LINE), gz.lines)
    }

    @Test
    fun startEmptyWhoseReadFailsChangesNothingAndSaysSo() {
        val n = checkStop()
        val h = Host()
        StoreStop(n, h).show("words")
        h.answers.add(StoreStop.Read.ABSENT)
        h.tap!!()
        val (m, _) = launch()
        val h2 = Host()
        StoreStop(m, h2).show("words")
        h2.answers.add(StoreStop.Read.FAILED)
        h2.tap!!()
        assertEquals(listOf("show", "read", "line"), h2.calls)
        assertEquals(listOf(StoreStop.START_EMPTY_READ_FAILED_LINE), h2.lines)
        assertEquals(0, setAsideWallets)
    }

    /** The session stop as the host is wired: the page goes first, then the stop with START EMPTY; an older launch's stop changes nothing. */
    @Test
    fun theSessionStopTakesThePageAwayThenShowsTheStop() {
        reachStageTwo()
        for (isCurrent in listOf(true, false)) {
            val (l, o) = launch()
            assertTrue(o is StoreLaunch.Outcome.Load)
            val h = Host()
            StoreStop(l, h).wire { isCurrent }
            link.fill!!(TAG_B)
            l.writer?.settle()
            StoreLaunch.settleOpens()
            if (isCurrent) {
                assertEquals(listOf("pageGone", "show"), h.calls)
                assertEquals(StoreLaunch.stopWords("seedChanged"), h.shown.last().first)
                assertEquals(StoreStop.START_EMPTY, h.shown.last().second)
            } else {
                assertEquals("an older launch's stop", emptyList<String>(), h.calls)
            }
            // the read kept is forgotten before the next pass
            current = null
            val s = (NativeStore.open(folder, FakeDisk.OPENER) as NativeStore.Opened.Good).store
            s.setMeta(mapOf("seedReadOther" to null))
            s.close()
        }
    }
}
