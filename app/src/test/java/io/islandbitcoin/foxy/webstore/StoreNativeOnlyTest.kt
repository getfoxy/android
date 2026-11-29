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
 * The native-only launch (iOS Build 27's file alone, with Android's bring-in): StoreStages.decideNativeOnly and
 * StoreLaunch with `nativeOnly`, across launches of new "processes" over the same folder, with the stand-in database
 * and a stand-in localStorage. The page of ca41d6c9 knows mode 3 alone, so every launch that loads the page loads it
 * in mode 3 with the file under it; the WebView's old store is brought in once, whole, and never written.
 */
class StoreNativeOnlyTest {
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
        root = TestSupport.tempDir("native-only")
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
        "foxy.lone" to "x\uD800",
    )

    private fun launch(old: FakeOldStore, nativeOnly: Boolean = true): Pair<StoreLaunch, StoreLaunch.Outcome> {
        current?.closeForSession()
        StoreLaunch.settleOpens()
        val l = StoreLaunch(folder, FakeDisk.OPENER, notes, link, true, StoreStages.BUILD, "test", nativeOnly = nativeOnly)
        l.log = { logs.add(it) }
        current = l
        l.begin()
        val o = l.afterCheck(old)
        l.writer?.settle()
        return l to o
    }

    private fun <T> file(read: (NativeStore) -> T): T {
        current?.closeForSession()
        current = null
        StoreLaunch.settleOpens()
        val s = (NativeStore.open(folder, FakeDisk.OPENER) as NativeStore.Opened.Good).store
        return try { read(s) } finally { s.close() }
    }

    private fun walletView(old: FakeOldStore): Map<String, String> =
        (old.run(OldStore.EXPORT, OldStore.arguments()).getOrThrow()["items"] as List<*>).associate { (it as List<*>)[0] as String to it[1] as String }

    @Test
    fun theFirstLaunchBringsTheOldStoreInWholeAndNeverWritesIt() {
        val old = wallet()
        val before = LinkedHashMap(old.ls)
        val (l, o) = launch(old)
        val ran = old.ran.toList()
        assertTrue(o is StoreLaunch.Outcome.Load)
        assertEquals("mode 3, the only mode the page knows", 3, l.mode)
        val page = l.preparePage(1)!!
        assertEquals(StoreScript.modeScript(3, 1), page.modeScript)
        assertTrue("and .store.js is armed for it", l.door.armed)
        val view = walletView(old)
        assertEquals("every key of the old store, the lone surrogate as its code unit", view, file { it.readAll().toMap() })
        assertEquals("3", file { it.meta("reached") })
        assertEquals(StoreStages.oldPrint(view.toList()), file { it.meta(StoreLaunch.BROUGHT_FROM_KEY) })
        assertEquals(view.size.toString(), file { it.meta(StoreLaunch.BROUGHT_IN_KEY) })
        assertEquals(TAG_A, file { it.seedTag })
        assertEquals("the old store is only read", listOf("export"), ran)
        assertEquals("and not one byte of it changed", before, old.ls)
    }

    @Test
    fun aLaterLaunchOpensTheFileAndBringsNothingInAgain() {
        val old = wallet()
        launch(old)
        // the page spends: the file moves on, the old store stays as it was
        file { it.put(listOf(NativeStore.Change(PILE, "[]"))) }
        val (l, o) = launch(old)
        assertTrue(o is StoreLaunch.Outcome.Load)
        assertEquals(3, l.mode)
        assertEquals("the file's own, not the old store's", "[]", file { it.readAll().toMap()[PILE] })
        assertEquals(listOf("export", "export"), old.ran)
        // and with the old store unreadable, the file still opens: it is the wallet
        old.failExport = true
        val (l2, o2) = launch(old)
        assertTrue(o2 is StoreLaunch.Outcome.Load)
        assertEquals(3, l2.mode)
    }

    /** The hint beside the file is written with no retry: a launch over the wallet's file finds it behind and writes it again (iOS b19/store ca95ad46). */
    @Test
    fun aHintThatDidNotLandIsWrittenAgainAtTheNextLaunch() {
        val old = wallet()
        launch(old)
        assertEquals(3, NativeStore.readHint(folder))
        File(folder, NativeStore.HINT_NAME).delete()
        current?.closeForSession()
        current = null
        StoreLaunch.settleOpens()
        assertEquals(null, NativeStore.readHint(folder))
        val (_, o) = launch(old)
        assertTrue(o is StoreLaunch.Outcome.Load)
        assertEquals("written again", 3, NativeStore.readHint(folder))
        File(folder, NativeStore.HINT_NAME).writeText("2")
        launch(old)
        assertEquals("and raised where it says less", 3, NativeStore.readHint(folder))
    }

    /**
     * An old store with no pile, log or words, brought in; an older build then made an on-chain address in it (a
     * downgrade): its record holds the only copy of the NUT-20 key the mint wants a claim signed with, so the launch
     * stops rather than open the file and leave the address behind (review 2026-11-20 (e); OldStore.isMoney).
     */
    @Test
    fun anOnChainAddressMadeInTheOldStoreAfterTheBringInStopsTheLaunch() {
        val old = FakeOldStore("foxy.schema" to "7", "foxy.intro.seen" to "1")
        val (_, first) = launch(old)
        assertTrue(first is StoreLaunch.Outcome.Load)
        old.ls[OnchainCarry.KEY] = "[{\"quote\":\"q1\",\"address\":\"bc1qexample\",\"key\":\"${"ab".repeat(32)}\"}]"
        val (_, o) = launch(old)
        assertTrue("$o", o is StoreLaunch.Outcome.Stop)
        assertEquals(StoreLaunch.stopWords("twoWallets"), (o as StoreLaunch.Outcome.Stop).words)
        assertTrue(OldStore.isMoney(OnchainCarry.KEY))
    }

    @Test
    fun anOldStoreWrittenAfterTheBringInStopsTheLaunch() {
        val old = wallet()
        launch(old)
        // an older build ran on this phone since (a downgrade): its store took money the file never saw
        old.ls[PILE] = "[{\"secret\":\"s1\",\"amount\":8},{\"secret\":\"s9\",\"amount\":64}]"
        val (_, o) = launch(old)
        assertTrue(o is StoreLaunch.Outcome.Stop)
        assertEquals(StoreLaunch.stopWords("twoWallets"), (o as StoreLaunch.Outcome.Stop).words)
        assertEquals("nothing was brought in over the file", "[{\"secret\":\"s1\",\"amount\":8}]", file { it.readAll().toMap()[PILE] })
    }

    @Test
    fun aBringInThatCannotReadTheOldStoreWaitsAndNeverStartsEmpty() {
        val old = wallet()
        old.failExport = true
        for (n in 1 until StoreStages.UNREADABLE_BEFORE_MESSAGE) {
            val (l, o) = launch(old)
            assertTrue("launch $n waits", o is StoreLaunch.Outcome.Wait)
            assertNull(l.writer)
        }
        val (_, o) = launch(old)
        assertTrue(o is StoreLaunch.Outcome.Stop)
        assertEquals(StoreLaunch.stopWords("cannotOpen"), (o as StoreLaunch.Outcome.Stop).words)
        assertFalse("no file was made over the old store's money", NativeStore.exists(folder))
        // once it can be read, it comes in
        old.failExport = false
        val (l, o2) = launch(old)
        assertTrue(o2 is StoreLaunch.Outcome.Load)
        assertEquals(3, l.mode)
        assertEquals(walletView(old), file { it.readAll().toMap() })
    }

    @Test
    fun wordsAnOlderInstallKeptInThePageStopTheBringIn() {
        val old = wallet()
        old.ls["foxy.seed.v1"] = "abandon about"
        val (_, o) = launch(old)
        assertTrue(o is StoreLaunch.Outcome.Stop)
        assertEquals(StoreLaunch.stopWords("oldWords"), (o as StoreLaunch.Outcome.Stop).words)
        assertFalse(NativeStore.exists(folder))
        assertTrue(StoreLaunch.stopWords("oldWords").contains("Nothing was moved, sent or changed."))
    }

    @Test
    fun aFileMadeUnderAnotherSeedStops() {
        launch(wallet())
        seedNow = TAG_B
        val (_, o) = launch(wallet())
        assertEquals(StoreLaunch.stopWords("seedChanged"), (o as StoreLaunch.Outcome.Stop).words)
    }

    @Test
    fun aFileThatWasTheWalletAndIsGoneIsNeverRefilledFromTheOldStore() {
        launch(wallet())
        current?.closeForSession()
        StoreLaunch.settleOpens()
        // the hint beside the file says it was the wallet; the file itself is gone
        assertEquals(3, NativeStore.readHint(folder))
        assertTrue(NativeStore.file(folder).delete())
        File(folder, NativeStore.FILE_NAME + "-wal").delete()
        val (_, o) = launch(wallet())
        assertTrue(o is StoreLaunch.Outcome.Stop)
        assertEquals(StoreLaunch.stopWords("damaged"), (o as StoreLaunch.Outcome.Stop).words)
    }

    @Test
    fun theDecisionsAreModeThreeOrNoPage() {
        fun f(file: StoreStages.FileState, reached: Int? = null, hint: Int? = null, old: StoreStages.Old = StoreStages.Old(), seed: String = "same",
              changed: Boolean = false, streak: Int = 0) =
            StoreStages.decideNativeOnly(StoreStages.Found(build = StoreStages.BUILD, file = file, reached = reached, hint = hint, old = old,
                seedTag = seed, oldChanged = changed, unreadableStreak = streak))
        val missing = f(StoreStages.FileState.MISSING)
        assertTrue(missing.bringIn && missing.newFile && missing.mode == 3)
        assertEquals("stop", f(StoreStages.FileState.MISSING, hint = 3).open)
        assertEquals("oldWords", f(StoreStages.FileState.MISSING, old = StoreStages.Old(legacyWords = true)).stop)
        assertEquals("wait", f(StoreStages.FileState.UNREADABLE, streak = 1).open)
        assertEquals("cannotOpen", f(StoreStages.FileState.UNREADABLE, streak = 3).open)
        assertEquals("newer", f(StoreStages.FileState.GOOD, reached = 4).stop)
        val good = f(StoreStages.FileState.GOOD, reached = 3)
        assertTrue(good.open == "go" && good.mode == 3 && !good.bringIn && good.commitReached == null)
        assertEquals(3, f(StoreStages.FileState.GOOD, reached = 2).commitReached)
        val copy = f(StoreStages.FileState.GOOD, reached = 1)
        assertTrue("a copy from a build before is set aside and the old store brought in", copy.setAside && copy.bringIn)
        assertEquals("seedChanged", f(StoreStages.FileState.GOOD, reached = 3, seed = "different").stop)
        assertEquals("seedUnknown", f(StoreStages.FileState.GOOD, reached = 3, seed = "unknown").stop)
        assertEquals("twoWallets", f(StoreStages.FileState.GOOD, reached = 3, changed = true).stop)
        assertEquals("damaged", f(StoreStages.FileState.BAD, reached = 3).stop)
        assertTrue(f(StoreStages.FileState.BAD, reached = 1).bringIn)
        // never a mode the page does not know
        for (plan in listOf(missing, good, copy)) assertEquals(3, plan.mode)
        // the print: order does not matter, any change does, a lone surrogate counts as itself
        val a = listOf("a" to "1", "b" to "x\uD800")
        assertEquals(StoreStages.oldPrint(a), StoreStages.oldPrint(a.reversed()))
        assertFalse(StoreStages.oldPrint(a) == StoreStages.oldPrint(listOf("a" to "1", "b" to "x\uD801")))
        assertFalse(StoreStages.oldPrint(listOf("ab" to "c")) == StoreStages.oldPrint(listOf("a" to "bc")))
    }

    /**
     * The gap the 2026-11-18 catch-up named (iOS ca561957): START EMPTY's new file keeps the on-chain address records,
     * whose keys are in them alone. After a changed seed, from the old store and from the file's own (the addresses made
     * since the bring-in), each record once, without the counter ranges another seed reserved; after a file that was the
     * wallet went missing, from the old store; and a START EMPTY cut short is finished with them.
     */
    @Test
    fun startEmptyKeepsTheOnchainAddressRecords() {
        val oldRecord = "{\"quote\":\"q1\",\"mint\":\"https://mint.example.com\",\"privkey\":\"k1\",\"address\":\"bc1qold\",\"issued\":0,\"outputs\":[1,5],\"outputsMint\":\"https://mint.example.com\"}"
        val newRecord = "{\"quote\":\"q2\",\"mint\":\"https://mint.example.com/\",\"privkey\":\"k2\",\"address\":\"bc1qnew\",\"issued\":0}"
        val old = FakeOldStore(*(wallet().ls.toList() + (OnchainCarry.KEY to "[$oldRecord]")).toTypedArray())
        launch(old)
        // the page made a new address after the bring-in: in the file alone
        file { it.put(listOf(NativeStore.Change(OnchainCarry.KEY, "[$oldRecord,$newRecord]"))) }
        seedNow = TAG_B
        val (l, o) = launch(old)
        assertEquals(StoreLaunch.stopWords("seedChanged"), (o as StoreLaunch.Outcome.Stop).words)
        assertEquals("START EMPTY", l.stopButton)
        assertTrue(l.startEmpty())
        val kept = file { it.readAll().toMap() }
        val records = OnchainCarry.recordTexts(kept[OnchainCarry.KEY]!!)!!
        assertEquals("each record once, the old store's and the file's own", 2, records.size)
        assertTrue(records.any { it.contains("bc1qold") } && records.any { it.contains("bc1qnew") })
        assertFalse("another seed's counter ranges are left out", kept[OnchainCarry.KEY]!!.contains("outputs"))
        assertTrue("and every key kept", records.any { it.contains("\"k1\"") } && records.any { it.contains("\"k2\"") })
        assertEquals("nothing else: the new file is empty", setOf(OnchainCarry.KEY), kept.keys)
        assertEquals(OnchainCarry.given(listOf(kept[OnchainCarry.KEY]!!)), file { it.meta(OnchainCarry.META_KEY) })
        assertEquals("3", file { it.meta("reached") })
    }

    @Test
    fun aStartEmptyCutShortIsFinishedWithTheOnchainRecords() {
        val record = "{\"quote\":\"q1\",\"mint\":\"https://mint.example.com\",\"privkey\":\"k1\",\"outputs\":[1,5]}"
        val old = FakeOldStore(*(wallet().ls.toList() + (OnchainCarry.KEY to "[$record]")).toTypedArray())
        launch(old)
        current?.closeForSession()
        StoreLaunch.settleOpens()
        assertTrue(NativeStore.file(folder).delete())
        File(folder, NativeStore.FILE_NAME + "-wal").delete()
        val (l, o) = launch(old)
        assertEquals(StoreLaunch.stopWords("damaged"), (o as StoreLaunch.Outcome.Stop).words)
        // killed right after the mark: the next launch finishes it, with the records the mark holds
        assertFalse(l.startEmpty(stopAfter = 0))
        val (_, again) = launch(old)
        assertTrue(again is StoreLaunch.Outcome.Load)
        val kept = file { it.readAll().toMap() }
        assertEquals("the old store's record, its ranges kept (the seed did not change)", "[$record]", kept[OnchainCarry.KEY])
        assertEquals(setOf(OnchainCarry.KEY), kept.keys)
    }

    @Test
    fun theCarryJoinsCopiesOfOneRecord() {
        val a = "{\"quote\":\"q\",\"mint\":\"https://m.example\",\"privkey\":\"k\",\"issued\":0}"
        val b = "{\"quote\":\"q\",\"mint\":\"https://m.example/\",\"privkey\":\"k\",\"issued\":21}"
        val c = "{\"quote\":\"q\",\"mint\":\"https://m.example\",\"privkey\":\"other\"}"
        assertEquals("one list comes as it is", "[$a]" to 1, OnchainCarry.carry(listOf("[$a]")))
        assertEquals("a null in it is nothing of a record", "[$a]" to 1, OnchainCarry.carry(listOf("[$a, null]")))
        assertEquals("the copy that says the most was issued, once", "[$b,$c]" to 2, OnchainCarry.carry(listOf("[$a]", "[$b,$c]")))
        assertEquals("[$b,$c]" to 2, OnchainCarry.carry(listOf("[$b]", "[$a,$c]")))
        assertNull(OnchainCarry.carry(listOf("[]", "not json", "[null]")))
        assertEquals(listOf("[{\"quote\":\"q\"}]"), OnchainCarry.withoutRanges(listOf("[{\"outputs\":[1],\"quote\":\"q\"}]")))
        assertEquals(OnchainCarry.given(listOf("[$a]")), OnchainCarry.given(listOf("[" + a.replace("\"issued\":0", "\"issued\":0,\"checked\":5") + "]")))
    }

    /**
     * FOXY-MED-74 (iOS StoreLaunch "could not be set aside; nothing was made"): a copy from a build before, set aside so the
     * old store can be brought in, whose set-aside fails, makes nothing and stops with "cannot open"; the file is as it was.
     */
    @Test
    fun aSetAsideThatFailsMakesNothing() {
        val old = wallet()
        launch(old)
        current?.closeForSession()
        current = null
        StoreLaunch.settleOpens()
        // a copy from a build before: reached 1, no hint beside it
        FakeDisk.edit(NativeStore.file(folder)) { it.meta["reached"] = "1" }
        File(folder, NativeStore.HINT_NAME).delete()
        val l = StoreLaunch(folder, FakeDisk.OPENER, notes, link, true, StoreStages.BUILD, "test", nativeOnly = true)
        l.log = { logs.add(it) }
        current = l
        l.begin()
        StoreLaunch.settleOpens()
        // the set-aside's mark cannot be written: something that is no file holds its name
        val mark = File(folder, NativeStore.SETTING_ASIDE_NAME)
        assertTrue(mark.mkdir())
        val o = l.afterCheck(old)
        assertTrue("stopped: $o", o is StoreLaunch.Outcome.Stop)
        assertEquals(StoreLaunch.stopWords("cannotOpen"), (o as StoreLaunch.Outcome.Stop).words)
        assertTrue(logs.any { it.contains("nothing was made") })
        assertTrue(mark.delete())
        assertEquals("the file is as it was", "1", file { it.meta("reached") })
    }
}
