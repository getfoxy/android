package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.TestSupport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * The launch, from the file and the old store to what the page is given
 * (StoreLaunch), across launches of new "processes" over the same folder,
 * with the stand-in database and a stand-in localStorage. Ported, as far as
 * they reach without a WebView, from FoxyTests/StoreLaunchTests.swift.
 */
class StoreLaunchTest {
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
    private val link = StoreSeedLink(
        against = { t -> if (t.isNullOrEmpty() || seedNow == null) "none" else if (t == seedNow) "same" else "different" },
        known = { seedNow },
    )
    private val logs = ArrayList<String>()
    private var current: StoreLaunch? = null

    companion object {
        const val TAG_A = "00112233aabbccdd"
        const val TAG_B = "99887766ffeeddcc"
        const val PILE = "foxy.cashu.proofs.https://mint.example.com"
    }

    @Before
    fun setUp() {
        FakeDisk.reset()
        root = TestSupport.tempDir("launch")
        folder = File(root, NativeStore.FOLDER_NAME)
    }

    @After
    fun tearDown() {
        current?.closeForSession()
        StoreLaunch.settleOpens()
        FakeDisk.reset()
        root.deleteRecursively()
    }

    private fun wallet() = FakeOldStore(
        "foxy.schema" to "7",
        PILE to "[{\"secret\":\"s1\",\"amount\":8}]",
        "foxy.cashu.log" to "[]",
        "foxy.intro.seen" to "1",
        "foxy.store.reserve" to "rrrr",
    )

    /** One launch of a new process: L1, the old store read, the decisions, the writer's first items done. */
    private fun launch(old: FakeOldStore, build: Int = 1, newProcess: Boolean = true, unlocked: Boolean = true): Pair<StoreLaunch, StoreLaunch.Outcome> {
        current?.closeForSession()
        StoreLaunch.settleOpens()
        val l = StoreLaunch(folder, FakeDisk.OPENER, notes, link, newProcess, build, "test")
        l.log = { logs.add(it) }
        l.unlocked = { unlocked }
        current = l
        l.begin()
        val o = l.afterCheck(old)
        l.writer?.settle()
        return l to o
    }

    private fun fileRows(): Map<String, String> {
        current?.closeForSession()
        current = null
        StoreLaunch.settleOpens()
        val s = (NativeStore.open(folder, FakeDisk.OPENER) as NativeStore.Opened.Good).store
        return try { s.readAll().toMap() } finally { s.close() }
    }

    private fun fileMeta(name: String): String? {
        current?.closeForSession()
        current = null
        StoreLaunch.settleOpens()
        val s = (NativeStore.open(folder, FakeDisk.OPENER) as NativeStore.Opened.Good).store
        return try { s.meta(name) } finally { s.close() }
    }

    private fun lastReport(l: StoreLaunch): String {
        var r = ""
        l.writer!!.onThread { r = it.reports().last() }
        l.writer!!.settle()
        return r
    }

    private fun walletView(old: FakeOldStore): Map<String, String> =
        (old.run(OldStore.EXPORT, OldStore.arguments()).getOrThrow()["items"] as List<*>).associate { (it as List<*>)[0] as String to it[1] as String }

    @Test
    fun aStageOneLaunchCopiesTheOldStoreAndThenFindsTheStoresAgree() {
        val old = wallet()
        old.ls["foxy.seed.v1.toPhone"] = "{\"answer\":\"migrated\"}"
        val (l, o) = launch(old)
        assertTrue(o is StoreLaunch.Outcome.Load)
        assertEquals(1, l.mode)
        assertTrue(lastReport(l).contains("\"said\":\"first copy made\""))
        assertEquals("1", fileMeta("reached"))
        val rows = fileRows()
        assertEquals(walletView(old), rows)
        assertFalse("the words' mark is never copied", rows.containsKey("foxy.seed.v1.toPhone"))
        assertEquals(TAG_A, fileMeta("seedTag"))
        val (again, _) = launch(old)
        assertTrue(lastReport(again).contains("\"said\":\"stores agree\""))
    }

    @Test
    fun aWriteTheFileMissedIsReportedAndCorrectedFromTheOldStore() {
        val old = wallet()
        launch(old)
        old.ls[PILE] = "[{\"secret\":\"s2\",\"amount\":8}]"
        old.ls["foxy.till.sales"] = "[]"
        old.ls.remove("foxy.intro.seen")
        val (l, _) = launch(old)
        val line = lastReport(l)
        assertTrue(line, line.contains("\"said\":\"3 keys differed after a stop mid-write\""))
        assertTrue(line.contains("\"differ\":1") && line.contains("\"onlyOld\":1") && line.contains("\"onlyFile\":1"))
        for (secret in listOf("mint.example.com", "s1", "s2", "secret")) assertFalse("the report holds $secret", line.contains(secret))
        assertEquals(walletView(old), fileRows())
    }

    @Test
    fun aStageOneBuildNeverOffersAndNeverWritesTheOldStore() {
        val old = wallet()
        repeat(3) {
            val (l, _) = launch(old)
            assertEquals("none", l.plan!!.handover)
            assertFalse(l.offered)
        }
        assertEquals(emptyList<String>(), old.writes)
        assertFalse(old.tomb())
    }

    @Test
    fun theHandOverAcrossTwoLaunchesThenModeTwo() {
        val old = wallet()
        launch(old, build = 2)                                  // the first copy: reached 1
        val (offer, _) = launch(old, build = 2)
        assertEquals("offer", offer.plan!!.handover)
        assertTrue(offer.offered)
        assertEquals(1, offer.mode)
        assertTrue(old.tomb())
        assertEquals(StoreStages.LIVE, old.ls[StoreStages.FOLLOW_KEY])
        assertEquals("7", old.ls[StoreStages.SCHEMA_KEPT_KEY])
        assertNull("the reserve moved with the tombstone", old.ls[StoreStages.RESERVE_KEY])
        val (confirm, _) = launch(old, build = 2)
        assertEquals("confirm", confirm.plan!!.handover)
        assertEquals(2, confirm.mode)
        assertEquals(TAG_A, link.truthTag)
        assertEquals("2", fileMeta("reached"))
        assertEquals(2, NativeStore.readHint(folder))
        val (two, _) = launch(old, build = 2)
        assertEquals(2, two.mode)
        assertEquals("spare", two.plan!!.check)
        val page = two.preparePage(gen = 1)!!
        assertEquals("window.__foxyStoreMode={\"mode\":2,\"gen\":1};", page.modeScript)
        var js: ByteArray? = null
        val got = java.util.concurrent.CountDownLatch(1)
        two.door.take()!!.invoke { js = it; got.countDown() }
        got.await(5, java.util.concurrent.TimeUnit.SECONDS)
        val text = String(js!!)
        assertTrue(text, text.contains("\"mode\":2") && text.contains("\"data\":[") && text.contains("foxy.intro.seen"))
        assertTrue("the schema is the wallet's own, read from its kept name", text.contains("[\"foxy.schema\",\"7\"]"))
        assertNull("one request in one load", two.door.take())
    }

    /**
     * The record that words were moved to the phone (`foxy.seed.v1.toPhone`, kept for good) is not words: the
     * hand-over is offered. Words still in the page are: it is not.
     */
    @Test
    fun theRecordOfAMoveIsNotWordsAndTheHandOverIsOffered() {
        for (words in listOf(false, true)) {
            val old = wallet()
            old.ls["foxy.seed.v1.toPhone"] = "{\"answer\":\"migrated\"}"
            if (words) old.ls["foxy.seed.v1"] = "abandon abandon"
            launch(old, build = 2)                              // the first copy
            val (l, _) = launch(old, build = 2)                 // the offer
            assertEquals("words $words", if (words) "none" else "offer", l.plan!!.handover)
            assertEquals("words $words", !words, old.tomb())
            assertEquals("words $words", !words, l.offered)
            current?.closeForSession(); StoreLaunch.settleOpens(); current = null
            FakeDisk.reset()
            folder.deleteRecursively()
        }
    }

    @Test
    fun aHandOverIsNotConfirmedOnACommitThatFailed() {
        val old = wallet()
        launch(old, build = 2)
        launch(old, build = 2)
        // the next launch's confirmation cannot be written
        current?.closeForSession(); StoreLaunch.settleOpens()
        val l = StoreLaunch(folder, FakeDisk.OPENER, notes, link, true, 2, "test")
        current = l
        l.begin()
        FakeDisk.refuseWrites.add(NativeStore.file(folder).path)
        l.afterCheck(old)
        l.writer?.settle()
        assertEquals("a commit that failed is never acted on", 1, l.mode)
        assertNull(link.truthTag)
        FakeDisk.refuseWrites.clear()
        assertEquals("1", fileMeta("reached"))
    }

    @Test
    fun aHandOverWithoutTheSeedsWordWaits() {
        val old = wallet()
        launch(old, build = 2)                                  // the file takes the seed's tag as it is made
        seedNow = null                                          // from here the seed's side cannot vouch, and no seed is read
        launch(old, build = 2)                                  // the offer forgets any read from before it
        val (l, _) = launch(old, build = 2)
        assertEquals("confirm", l.plan!!.handover)
        assertEquals(1, l.mode)
        assertEquals("1", fileMeta("reached"))
    }

    @Test
    fun aPhoneLockedDuringTheOpenWaitsAndDecidesNothing() {
        val old = wallet()
        launch(old)
        val (l, o) = launch(old, unlocked = false)
        assertTrue(o is StoreLaunch.Outcome.Wait)
        assertNull(l.writer)
        assertEquals(walletView(old), fileRows())
    }

    @Test
    fun aFileThatCannotBeReadTwiceRunsTheSessionWithoutIt() {
        val old = wallet()
        launch(old)
        FakeDisk.openFails.add(NativeStore.file(folder).path)
        val (_, first) = launch(old)
        assertTrue(first is StoreLaunch.Outcome.Wait)
        val (l, second) = launch(old)
        assertTrue(second is StoreLaunch.Outcome.Load)
        assertTrue(l.plan!!.noFile)
        assertNull(l.writer)
        assertNull("nothing is served to a page with no store", l.preparePage(gen = 1))
        FakeDisk.openFails.clear()
        assertTrue("the file is left as it is", NativeStore.file(folder).exists())
    }

    @Test
    fun aDamagedFileAtStageOneIsSetAsideAndANewOneFilledFromTheOldStore() {
        val old = wallet()
        launch(old)
        current?.closeForSession(); StoreLaunch.settleOpens()
        FakeDisk.edit(NativeStore.file(folder)) { it.meta["fold"] = ByteArray(8) }
        val (l, o) = launch(old)
        assertTrue(o is StoreLaunch.Outcome.Load)
        assertTrue(l.plan!!.setAside && l.plan!!.newFile)
        assertTrue(lastReport(l).contains("first copy made"))
        assertEquals(1, NativeStore.setAsideFiles(folder).count { it.first.endsWith(".sqlite") })
        assertEquals(walletView(old), fileRows())
    }

    @Test
    fun anOldStoreThatCannotBeReadNeverStartsThePageWithoutTheFile() {
        val old = wallet()
        launch(old, build = 2); launch(old, build = 2); launch(old, build = 2)          // reached 2
        old.failExport = true
        val outcomes = (1..3).map { launch(old, build = 2).second }
        assertTrue(outcomes[0] is StoreLaunch.Outcome.Wait)
        assertTrue(outcomes[1] is StoreLaunch.Outcome.Wait)
        assertTrue(outcomes[2] is StoreLaunch.Outcome.Stop)
        old.failExport = false
        val (l, o) = launch(old, build = 2)
        assertTrue(o is StoreLaunch.Outcome.Load)
        assertEquals(2, l.mode)
    }

    @Test
    fun anOldStoreThatCannotBeReadAtStageOneLoadsWithNoCopy() {
        val old = wallet()
        old.failExport = true
        val (l, o) = launch(old)
        assertTrue(o is StoreLaunch.Outcome.Load)
        assertNull(l.writer)
    }

    @Test
    fun theSeedDecidesAndStartEmptyKeepsTheOtherWalletAside() {
        val old = wallet()
        launch(old, build = 2); launch(old, build = 2); launch(old, build = 2)          // reached 2 under TAG_A
        seedNow = TAG_B
        val (l, o) = launch(old, build = 2)
        assertTrue(o is StoreLaunch.Outcome.Stop)
        assertEquals("seedChanged", l.stopKind)
        assertEquals("START EMPTY", l.stopButton)
        assertFalse(l.startEmptyNeedsRead)
        assertTrue(l.startEmpty())
        assertEquals(1, NativeStore.setAsideFiles(folder).count { it.first.endsWith(".sqlite") })
        assertEquals("2", fileMeta("reached"))
        assertEquals(TAG_B, fileMeta("seedTag"))
        assertEquals("1", fileMeta("startedEmpty"))
        // the old store holds the wallet left behind: never this file's spare
        val (next, o2) = launch(old, build = 2)
        assertTrue(o2 is StoreLaunch.Outcome.Load)
        assertTrue(next.plan!!.spareStale)
        assertEquals(2, next.mode)
        assertEquals(StoreStages.STALE, old.ls[StoreStages.FOLLOW_KEY])
    }

    @Test
    fun startEmptyCutShortIsFinishedByTheNextLaunch() {
        val old = wallet()
        launch(old, build = 2); launch(old, build = 2); launch(old, build = 2)
        seedNow = TAG_B
        val (l, _) = launch(old, build = 2)
        assertFalse(l.startEmpty(stopAfter = 1))
        assertTrue(File(folder, StoreLaunch.STARTING_EMPTY_NAME).exists())
        val (_, o) = launch(old, build = 2)
        assertTrue(o is StoreLaunch.Outcome.Load)
        assertFalse(File(folder, StoreLaunch.STARTING_EMPTY_NAME).exists())
        assertEquals("1", fileMeta("startedEmpty"))
        assertEquals(TAG_B, fileMeta("seedTag"))
    }

    @Test
    fun stageThreeCommitsReachedThreeThenClearsTheOldStore() {
        val old = wallet()
        launch(old, build = 2); launch(old, build = 2); launch(old, build = 2)
        val (l, _) = launch(old, build = 3)
        assertEquals("advance", l.plan!!.stage3)
        assertEquals(3, l.mode)
        assertEquals(StoreStages.GONE, old.ls[StoreStages.FOLLOW_KEY])
        assertEquals(setOf(StoreStages.TOMBSTONE_KEY, StoreStages.FOLLOW_KEY), old.ls.keys)
        assertEquals("3", fileMeta("reached"))
        val (seen, _) = launch(old, build = 3)
        assertTrue(seen.plan!!.noteCleared)
        val (after, _) = launch(old, build = 1)
        assertEquals("a lower build runs the phone's mode", 3, after.mode)
        assertEquals("none", after.plan!!.check)
        val page = after.preparePage(gen = 4)!!
        assertEquals(3, page.mode)
    }

    @Test
    fun theHintAloneKeepsAStageTwoPhoneFromStartingAsANewOne() {
        val old = wallet()
        launch(old, build = 2); launch(old, build = 2); launch(old, build = 2)
        current?.closeForSession(); StoreLaunch.settleOpens(); current = null
        assertTrue(NativeStore.file(folder).delete())
        old.ls.remove(StoreStages.TOMBSTONE_KEY)
        val (l, o) = launch(old, build = 2)
        assertTrue(o is StoreLaunch.Outcome.Stop)
        assertEquals("damaged", l.stopKind)
    }

    @Test
    fun aSeedReadInTheSessionThatIsNotTheFilesStopsItAndTheNextLaunch() {
        val old = wallet()
        launch(old, build = 2); launch(old, build = 2)
        val (l, _) = launch(old, build = 2)
        assertEquals(2, l.mode)
        var said: String? = null
        l.sessionStopped = { said = it }
        val fill = link.fill!!
        fill(TAG_B)
        l.writer?.settle()
        StoreLaunch.settleOpens()
        assertNotNull(said)
        assertEquals(StoreLaunch.stopWords("seedChanged"), said)
        assertEquals(StoreSeedLink.REFUSE_EVERY, link.truthTag)
        assertNull(l.writer)
        seedNow = null                                          // the next process cannot say without a read
        val (next, o) = launch(old, build = 2)
        assertTrue(o is StoreLaunch.Outcome.Stop)
        assertEquals("seedUnknown", next.stopKind)
        assertEquals("CHECK", next.stopButton)
        assertNull("the next launch begins by lifting the session's refusal", link.truthTag)
    }

    @Test
    fun aSeedChangedByThisBuildIsFollowedByTheFile() {
        val old = wallet()
        val (l, _) = launch(old)
        link.sink!!(TAG_B)
        l.writer!!.settle()
        assertEquals(TAG_B, fileMeta("seedTag"))
        assertNull("the tag is no longer pending once the file has it", notes.string(StoreLaunch.PENDING_TAG_KEY))
    }

    @Test
    fun theStoreScriptInModeOneCarriesNoDataAndIsServedOnce() {
        val old = wallet()
        val (l, _) = launch(old)
        val page = l.preparePage(gen = 1)!!
        assertEquals(1, page.mode)
        var js: ByteArray? = null
        l.door.take()!!.invoke { js = it }
        assertNotNull("made at once", js)
        val text = String(js!!)
        assertTrue(text.startsWith("window.__foxyStore={\"mode\":1,\"gen\":1,"))
        assertFalse(text.contains("\"data\""))
        assertNull(l.door.take())
    }

    @Test
    fun aRowToldAfterThePageLoadedReachesIt() {
        val told = ArrayList<String>()
        val old = wallet()
        current?.closeForSession(); StoreLaunch.settleOpens()
        val l = StoreLaunch(folder, FakeDisk.OPENER, notes, link, true, 1, "test")
        l.onReport = { told.add(it) }
        current = l
        l.begin()
        l.afterCheck(old)
        l.writer!!.settle()
        assertEquals(1, told.size)
        assertTrue(told.single().contains("first copy made"))
    }

    @Test
    fun putAwayRecordsAQuietStop() {
        val old = wallet()
        val (l, _) = launch(old)
        val done = java.util.concurrent.CountDownLatch(1)
        l.putAway(mapOf("holds" to emptyMap<String, Any>())) { done.countDown() }
        assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals("1", fileMeta("quiet"))
        val (next, _) = launch(old)
        assertTrue(lastReport(next).contains("\"quietBefore\":true"))
    }
}
