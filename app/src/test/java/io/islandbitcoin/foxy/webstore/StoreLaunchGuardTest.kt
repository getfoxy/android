package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.NUT13
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * The launch's guards around money in one store and not the other, a store a newer build wrote, an open that does
 * not answer, the free space a first copy needs, and the order of the seed's items at an offer
 * (FoxyTests/StoreLaunchGuardTests.swift), over the stand-in database and a stand-in localStorage.
 */
class StoreLaunchGuardTest {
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
    /** The tag of the seed on the phone, as the seed's side would know it without a prompt. */
    private var seedNow: String? = TAG_A
    private var link = StoreSeedLink(
        against = { t -> if (t.isNullOrEmpty() || seedNow == null) "none" else if (t == seedNow) "same" else "different" },
        known = { seedNow },
    )
    private val logs = java.util.concurrent.CopyOnWriteArrayList<String>()
    private var current: StoreLaunch? = null

    companion object {
        const val TAG_A = "00112233aabbccdd"
        const val PILE = "foxy.cashu.proofs.https://mint.example.com"
        fun proofs(vararg amounts: Int) = amounts.joinToString(",", "[", "]") { "{\"secret\":\"s$it\",\"amount\":$it}" }
    }

    @Before
    fun setUp() {
        notes.m.clear()
        logs.clear()
        FakeDisk.reset()
        root = TestSupport.tempDir("launchguard")
        folder = File(root, NativeStore.FOLDER_NAME)
    }

    @After
    fun tearDown() {
        StoreLaunch.openPause = null
        StoreLaunch.openDeadlineMs = 5_000
        current?.closeForSession()
        StoreLaunch.settleOpens()
        FakeDisk.reset()
        root.deleteRecursively()
    }

    private fun wallet() = FakeOldStore(
        "foxy.schema" to "7",
        PILE to proofs(8),
        "foxy.cashu.log" to "[]",
        "foxy.intro.seen" to "1",
        "foxy.store.reserve" to "rrrr",
    )

    private fun launch(old: FakeOldStore, build: Int = 1, configure: (StoreLaunch) -> Unit = {}): Pair<StoreLaunch, StoreLaunch.Outcome> {
        current?.closeForSession()
        StoreLaunch.settleOpens()
        val l = StoreLaunch(folder, FakeDisk.OPENER, notes, link, true, build, "test")
        l.log = { logs.add(it) }
        configure(l)
        current = l
        l.begin()
        val o = l.afterCheck(old)
        l.writer?.settle()
        return l to o
    }

    private fun close() {
        current?.closeForSession()
        current = null
        StoreLaunch.settleOpens()
    }

    private fun <T> file(read: (NativeStore) -> T): T {
        close()
        val s = (NativeStore.open(folder, FakeDisk.OPENER) as NativeStore.Opened.Good).store
        return try { read(s) } finally { s.close() }
    }

    private fun fileRows(): Map<String, String> = file { it.readAll().toMap() }
    private fun fileMeta(name: String): String? = file { it.meta(name) }

    /** A file set aside, read as it is on disk. */
    private fun rowsOf(name: String): Map<String, String> =
        FakeDisk.state(File(folder, name)).kv.values.associate {
            StoreText.utf8(it.key)!! to StoreText.decode(StoreText.Stored(it.form, it.value))!!
        }

    private fun asideNames(): List<String> = NativeStore.setAsideFiles(folder).map { it.first }.filter { it.endsWith(".sqlite") }

    private fun kind(l: StoreLaunch, o: StoreLaunch.Outcome): String = when (o) {
        StoreLaunch.Outcome.Load -> "load"
        StoreLaunch.Outcome.Wait -> "wait"
        is StoreLaunch.Outcome.Stop -> l.stopKind ?: "stop"
    }

    /** Reached 2, through the hand-over: the first copy, the offer, the confirmation. */
    private fun stageTwo(old: FakeOldStore) {
        repeat(3) { launch(old, build = 2) }
        assertEquals("2", fileMeta("reached"))
    }

    /** An older build ran on the old store: its ERASE removed every key, and the same words restored took money there. */
    private fun olderBuildEraseThenTheSameWords(old: FakeOldStore) {
        old.ls.clear()
        old.ls["foxy.schema"] = "7"
        old.ls[PILE] = proofs(8, 100)
        old.ls["foxy.req.unclaimed"] = "[{\"token\":\"cashuBx\"}]"
    }

    // an old store back without its tombstone, holding what the file lacks

    /** The stop for two wallets at every launch, and nothing written to either store: never the rollback road. */
    @Test
    fun anOldStoreBackWithoutItsTombstoneHoldingMoneyTheFileLacksIsNeverWrittenOver() {
        for (stage in listOf(2, 3)) {
            if (stage == 3) { tearDown(); setUp() }
            val old = wallet()
            stageTwo(old)
            if (stage == 3) {
                launch(old, build = 3)                          // reached 3, the old store cleared
                launch(old, build = 3)                          // seen cleared
            }
            val fileBefore = fileRows()
            olderBuildEraseThenTheSameWords(old)
            val before = LinkedHashMap(old.ls)
            for (n in 1..2) {
                val (l, o) = launch(old, build = stage)
                assertEquals("stage $stage, launch $n: $logs", "twoWallets", kind(l, o))
                assertNull(l.writer)
                assertEquals("stage $stage, launch $n: the old store is left exactly as it is", before, old.ls)
                assertEquals(proofs(8, 100), old.ls[PILE])
                assertNull(old.ls[StoreStages.FOLLOW_KEY])
                assertEquals("and the file too", fileBefore, fileRows())
                assertEquals(stage.toString(), fileMeta("reached"))
            }
        }
    }

    /** The rollback road stays for an old store back that holds nothing the file lacks: the tombstone is written again. */
    @Test
    fun anOldStoreBackHoldingNothingTheFileLacksIsTheRollbackRoad() {
        val old = wallet()
        stageTwo(old)
        old.ls.clear()
        old.ls.putAll(wallet().ls)
        old.ls["foxy.price.last"] = "{\"usd\":1}"
        old.ls["foxy.store.reserve"] = "r".repeat(150)
        val (l, o) = launch(old, build = 2)
        assertEquals("$logs", "load", kind(l, o))
        assertEquals(2, l.mode)
        assertTrue(old.tomb())
        assertEquals(StoreStages.STALE, old.ls[StoreStages.FOLLOW_KEY])
        // and a pile of the old store that is not the file's is something the file lacks
        old.ls.clear()
        old.ls.putAll(wallet().ls)
        old.ls[PILE] = proofs(8, 100)
        val (s, so) = launch(old, build = 2)
        assertEquals("$logs", "twoWallets", kind(s, so))
    }

    // a store on a phone without its seed

    /** The phone's seed storage as the note sees it. */
    private class Phone : StoreSeedTag.Keychain {
        var stamp: StoreSeedTag.Stamp = StoreSeedTag.Stamp.NoSeed
        var note: StoreSeedTag.Note? = null
        var clock = 1_000
        override fun stamp() = stamp
        override fun read() = note
        override fun write(note: StoreSeedTag.Note): Boolean { this.note = note; return true }
    }

    /**
     * The file and the old store reach a phone with no seed and no note: the stop for a seed that is not the file's,
     * at every launch. The page never starts, so no seed is made and the file keeps its tag.
     */
    @Test
    fun aStoreOnAPhoneWithoutItsSeedStopsAndKeepsItsTag() {
        val phone = Phone()
        var tags = StoreSeedTag(phone)
        val tagA = StoreSeedTag.tag(NUT13.seed(TestSupport.ABANDON_ABOUT))!!
        phone.clock += 1
        phone.stamp = StoreSeedTag.Stamp.At("seed@${phone.clock}")
        tags.written(tagA)
        link = StoreSeedLink.of(tags)
        val old = wallet()
        stageTwo(old)
        assertEquals(tagA, fileMeta("seedTag"))
        // the seed's storage stays behind
        phone.stamp = StoreSeedTag.Stamp.NoSeed
        phone.note = null
        repeat(2) {
            tags = StoreSeedTag(phone)
            link = StoreSeedLink.of(tags)
            assertEquals("no note and no seed: the file's seed is not here", "different", tags.against(tagA))
            val (l, o) = launch(old, build = 2)
            assertEquals("$logs", "seedChanged", kind(l, o))
            assertNull(l.writer)
            assertNull("nothing follows a seed made now", link.sink)
            assertEquals(tagA, fileMeta("seedTag"))
            assertEquals(proofs(8), fileRows()[PILE])
        }
    }

    // stage 1, the old store lost

    /**
     * The old store (the truth at stage 1) comes back with no money or history while the file holds the copy: the
     * file is set aside and kept, the report says so, and the session runs on the old store as before.
     */
    @Test
    fun atStageOneACopyHoldingMoneyTheOldStoreLostIsKept() {
        val old = FakeOldStore("foxy.schema" to "2", PILE to proofs(8, 100), "foxy.req.unclaimed" to "[{\"token\":\"cashuBx\"}]")
        launch(old)
        launch(old)
        old.ls.clear()
        val (l, o) = launch(old)
        assertEquals("load", kind(l, o))
        assertEquals(1, l.mode)
        assertNotNull("the copy goes on, from the old store", l.writer)
        val line = l.writer!!.let { w -> var r = ""; w.onThread { r = it.reports().last() }; w.settle(); r }
        val aside = asideNames()
        assertEquals("the copy is kept: $logs", 1, aside.size)
        assertEquals("with the money in it", proofs(8, 100), rowsOf(aside[0])[PILE])
        assertNull("the new copy follows the old store, the truth", fileRows()[PILE])
        assertTrue("said in the report: $line", line.contains("it is kept as " + aside[0]))
        assertEquals("the old store is not written at stage 1", emptyList<String>(), old.writes)
    }

    /** The same after ERASE: nothing is kept, the file is corrected to empty as the person asked, and ERASE's mark is used once. */
    @Test
    fun atStageOneAfterEraseACopyHoldingMoneyIsCorrected() {
        val old = FakeOldStore("foxy.schema" to "2", PILE to proofs(8, 100))
        val (a, _) = launch(old)
        old.ls.clear()
        a.erased()
        a.writer?.settle()
        assertEquals(1, notes.int(StoreLaunch.ERASED_KEY))
        close()
        launch(old)
        assertEquals("$logs", 0, asideNames().size)
        assertNull(fileRows()[PILE])
        assertEquals("used once", 0, notes.int(StoreLaunch.ERASED_KEY))
    }

    // a store a newer build wrote

    /** A file or a hint past 3 is a newer build's: its own stop with no button, nothing set aside, no hint written. */
    @Test
    fun aStoreANewerBuildWroteStopsWithNoButton() {
        val old = wallet()
        launch(old)
        close()
        FakeDisk.edit(NativeStore.file(folder)) { it.meta["reached"] = "4" }
        repeat(2) {
            val (l, o) = launch(old)
            assertEquals("$logs", "newer", kind(l, o))
            assertEquals(StoreLaunch.stopWords("newer"), (o as StoreLaunch.Outcome.Stop).words)
            assertNull("no button: START EMPTY would make a file the newer build cannot read", l.stopButton)
        }
        close()
        assertEquals(0, asideNames().size)
        assertNull(NativeStore.readHint(folder))
        // the hint alone past 3, the file gone
        for (side in listOf("") + NativeStore.SIDE_FILES) File(folder, NativeStore.FILE_NAME + side).delete()
        NativeStore.writeHint(folder, 5)
        val (h, ho) = launch(old)
        assertEquals("$logs", "newer", kind(h, ho))
        assertNull(h.stopButton)
        close()
        assertFalse("no file is made", NativeStore.exists(folder))
        // the hint never takes a stage this build does not know
        assertTrue(File(folder, NativeStore.HINT_NAME).delete())
        val s = (NativeStore.open(folder, FakeDisk.OPENER) as NativeStore.Opened.Good).store
        try {
            s.setMeta(mapOf("reached" to "4"))
            assertNull(NativeStore.readHint(folder))
            s.setMeta(mapOf("reached" to "3"))
            assertEquals(3, NativeStore.readHint(folder))
        } finally {
            s.close()
        }
    }

    // the open's deadline

    /**
     * An open that does not answer: a phone whose old store is the truth goes on without the file after the deadline;
     * a phone whose hint says the file is the truth waits for the open.
     */
    @Test
    fun anOpenThatDoesNotAnswerRunsAStageOnePhoneWithoutTheFile() {
        val old = wallet()
        launch(old)
        close()
        StoreLaunch.openDeadlineMs = 300
        StoreLaunch.openPause = { Thread.sleep(1_500) }
        val closesBefore = FakeDisk.closes
        val started = System.nanoTime()
        val (l, o) = launch(old)
        assertTrue("the launch did not wait for the open", (System.nanoTime() - started) / 1_000_000 < 1_400)
        assertEquals("load", kind(l, o))
        assertNull("no copy this session", l.writer)
        assertNull(l.store)
        assertTrue("$logs", logs.any { it.contains("DID NOT ANSWER IN TIME") })
        assertNull("nothing is served to a page with no store", l.preparePage(gen = 1))
        StoreLaunch.openPause = null
        StoreLaunch.settleOpens()
        assertEquals("the open that landed late is closed where it landed", closesBefore + 1, FakeDisk.closes)
        assertEquals("the file is left as it is", proofs(8), fileRows()[PILE])
        assertEquals("not counted as unreadable", 0, notes.int(StoreLaunch.STREAK_KEY))
        // the open that landed late was closed where it landed: the next launch opens the file
        val (n, no) = launch(old)
        assertEquals("load", kind(n, no))
        assertNotNull(n.writer)
        // the hint says the file is the truth: the launch waits for the open
        close()
        NativeStore.writeHint(folder, 2)
        logs.clear()
        StoreLaunch.openPause = { Thread.sleep(800) }
        val (w, wo) = launch(old)
        assertFalse("$logs", logs.any { it.contains("DID NOT ANSWER IN TIME") })
        assertNotEquals("a good file at reached 1 under a hint of 2 is never run without", "load", kind(w, wo))
    }

    /** An offered phone (the old store handed over) never runs a session without the file: back to the lock screen. */
    @Test
    fun anOpenThatDoesNotAnswerOnAnOfferedPhoneWaits() {
        val old = wallet()
        launch(old, build = 2)
        launch(old, build = 2)                                  // the offer: the tombstone
        assertTrue(old.tomb())
        close()
        StoreLaunch.openDeadlineMs = 300
        StoreLaunch.openPause = { Thread.sleep(1_000) }
        val (l, o) = launch(old, build = 2)
        assertEquals("$logs", "wait", kind(l, o))
        assertNull(l.writer)
    }

    // the free-space floor

    /** At stage 1 no file is made under the floor: the session runs as before, and the first copy made later says so. */
    @Test
    fun atStageOneNoFileIsMadeUnderTheFreeSpaceFloor() {
        val old = wallet()
        for (n in 1..2) {
            val (l, o) = launch(old) { it.freeBytes = { 10L * 1024 * 1024 } }
            assertEquals("load", kind(l, o))
            assertNull(l.writer)
            assertTrue("$logs", logs.any { it.contains("too little free space") })
            close()
            assertFalse("no file made", NativeStore.exists(folder))
            assertEquals(n, notes.int(StoreLaunch.LOW_SPACE_KEY))
        }
        val (l, _) = launch(old) { it.freeBytes = { 10L * 1024 * 1024 * 1024 } }
        assertNotNull(l.writer)
        val line = file { it.reports().last() }
        assertTrue(line, line.contains("\"lowSpaceBefore\":2"))
        assertEquals(0, notes.int(StoreLaunch.LOW_SPACE_KEY))
        // a phone that will not say goes on as before
        val (q, _) = launch(old) { it.freeBytes = { null } }
        assertNotNull(q.writer)
        // and a phone whose file is the truth is never held to the floor
        close()
        val two = wallet()
        stageTwo(two)
        val (t, to) = launch(two, build = 2) { it.freeBytes = { 1L } }
        assertEquals("load", kind(t, to))
        assertEquals(2, t.mode)
        assertNotNull(t.writer)
    }

    // before stage 2: the offer's order

    /**
     * At the offer launch the tag the seed's note vouches for (no person approved it) is given to the file before the
     * step that forgets every read from before the offer: the file holds no read since the offer.
     */
    @Test
    fun theOfferLaunchKeepsNoReadSinceTheOffer() {
        val old = wallet()
        launch(old, build = 2)                                  // the first copy
        val (l, _) = launch(old, build = 2)                     // the offer
        assertTrue("$logs", l.offered)
        assertNull("a read since the offer that no one made", fileMeta(StoreLaunch.READ_SINCE_OFFER_KEY))
        assertEquals(TAG_A, fileMeta("seedTag"))
    }
}
