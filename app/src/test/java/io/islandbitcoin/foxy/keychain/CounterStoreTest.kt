package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.TestSupport.ALIASES
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The counter store, in a folder of its own for each test: counters never go
 * down, a range is written before it is handed out, one entry per derivation
 * path, moves are capped, and the files go aside when the seed changes (S6).
 * Ported from CounterStoreTests.swift.
 */
class CounterStoreTest {
    private val folder = TestSupport.tempDir("counters")
    private val v00 = "009a1f293253e41e"
    private val v01 = "01" + "ab".repeat(32)

    @After
    fun clean() {
        AtomicWrite.afterRename = null
        folder.setWritable(true)
        folder.deleteRecursively()
    }

    private fun store(now: Long = 1_800_000_000) = CounterStore(folder) { now }
    private fun onDisk() = CounterStore.parse(File(folder, CounterStore.FILE_NAME).readBytes())!!
    private fun indexOnDisk() = CounterStore.parseP2PK(File(folder, CounterStore.P2PK_FILE_NAME).readBytes())!!

    private inline fun <reified F : CounterStore.Failure> fails(block: () -> Unit): F {
        try {
            block()
        } catch (e: CounterStore.Failure) {
            if (e is F) return e
            fail("threw ${e::class.simpleName}, not ${F::class.simpleName}")
        }
        fail("did not throw ${F::class.simpleName}")
        throw AssertionError()
    }

    @Test
    fun reservesFollowOneAnotherAndAreWrittenFirst() {
        val s = store()
        assertEquals(emptyMap<String, Long>(), s.snapshot())
        AtomicWrite.afterRename = { assertEquals("on disk before the range is returned", mapOf(v00 to 3L), onDisk()) }
        assertEquals(0L, s.reserve(v00, 0, 3))
        AtomicWrite.afterRename = null
        assertEquals(3L, s.reserve(v00, 0, 10))
        assertEquals(0L, s.reserve(v01, 1, 1))
        assertEquals(mapOf(v00 to 13L, v01 to 1L), s.snapshot())
        assertEquals("a fresh store reads the same file", mapOf(v00 to 13L, v01 to 1L), store().snapshot())
    }

    @Test
    fun aCountOfZeroOnlyReads() {
        val s = store()
        assertEquals(0L, s.reserve(v00, 0, 0))
        assertFalse(File(folder, CounterStore.FILE_NAME).exists())
        s.reserve(v00, 0, 4)
        assertEquals(4L, s.reserve(v00, 0, 0))
        assertEquals(4L, s.next(v00))
    }

    @Test
    fun keysetIdsAreOneKeysetWhateverTheirCase() {
        val s = store()
        s.reserve(v00.uppercase(), 0, 5)
        assertEquals(5L, s.next(v00))
        assertEquals(5L, s.reserve(v00, 0, 1))
    }

    @Test
    fun reservingIsAtomicAcrossThreads() {
        val s = store()
        val starts = Collections.synchronizedList(ArrayList<Long>())
        val pool = Executors.newFixedThreadPool(16)
        repeat(64) { pool.execute { starts.add(s.reserve(v00, 0, 7)) } }
        pool.shutdown()
        assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS))
        assertEquals(64, starts.size)
        assertEquals("every range distinct, none skipped", (0 until 64).map { it * 7L }, starts.sorted())
        assertEquals(448L, s.next(v00))
        assertEquals(mapOf(v00 to 448L), onDisk())
    }

    @Test
    fun theKeysetsLastCounterIsTheLimit() {
        val s = store()
        assertEquals(mapOf(v00 to 0x7FFF_FFFEL), s.importMax(mapOf(v00 to 0x7FFF_FFFEL)))
        fails<CounterStore.Failure.OutOfRange> { s.reserve(v00, 0, 3) }
        assertEquals("a refused reserve moves nothing", 0x7FFF_FFFEL, s.next(v00))
        assertEquals(0x7FFF_FFFEL, s.reserve(v00, 0, 2))
        fails<CounterStore.Failure.OutOfRange> { s.reserve(v00, 0, 1) }
        fails<CounterStore.Failure.TooFarAhead> { s.advance(v00, (1L shl 31) + 1) }
        s.importMax(mapOf(v01 to (1L shl 53) - 1))
        assertEquals((1L shl 53) - 1, s.reserve(v01, 1, 1))
        assertEquals(1L shl 53, s.next(v01))
        assertEquals("one past the last is stored and read back", 1L shl 53, store().next(v01))
    }

    @Test
    fun reserveAtRefusesAnIssuedRangeAndBurnsUpToItsStart() {
        val s = store()
        s.reserve(v00, 0, 10)
        for (start in listOf(0L, 5L, 9L)) {
            val e = fails<CounterStore.Failure.AlreadyIssued> { s.reserveAt(v00, 0, start, 1) }
            assertEquals("range already issued", e.text)
        }
        assertEquals(10L, s.next(v00))
        s.reserveAt(v00, 0, 10, 2)
        assertEquals(12L, s.next(v00))
        s.reserveAt(v00, 0, 100, 5)
        assertEquals("the counters below 100 are burnt", 105L, s.next(v00))
        fails<CounterStore.Failure.AlreadyIssued> { s.reserveAt(v00, 0, 104, 1) }
        assertEquals(105L, s.next(v00))
    }

    @Test
    fun reserveAtMoreThanAHundredAheadIsRefused() {
        val s = store()
        s.reserve(v00, 0, 10)
        assertEquals("too far ahead", fails<CounterStore.Failure.TooFarAhead> { s.reserveAt(v00, 0, 111, 1) }.text)
        fails<CounterStore.Failure.TooFarAhead> { s.reserveAt(v00, 0, 0x7FFF_FFFFL, 2) }
        assertEquals(10L, s.next(v00))
        s.reserveAt(v00, 0, 110, 1)
        assertEquals(111L, s.next(v00))
        s.importMax(mapOf(v01 to (1L shl 53) - 10))
        fails<CounterStore.Failure.OutOfRange> { s.reserveAt(v01, 1, (1L shl 53) - 5, 10) }
    }

    @Test
    fun advanceNeverLowers() {
        val s = store()
        assertEquals(50L, s.advance(v00, 50))
        assertEquals(50L, s.advance(v00, 20))
        assertEquals(50L, s.advance(v00, 0))
        assertEquals(51L, s.advance(v00, 51))
        assertEquals(mapOf(v00 to 51L), onDisk())
        assertEquals("an unknown keyset at zero", 0L, s.advance(v01, 0))
        assertEquals("and nothing written for it", mapOf(v00 to 51L), s.snapshot())
    }

    @Test
    fun advanceGoesAHundredOrToWhatARestoreServed() {
        val s = store()
        assertEquals("too far ahead", fails<CounterStore.Failure.TooFarAhead> { s.advance(v00, 10_000) }.text)
        assertEquals("a refused move writes nothing", emptyMap<String, Long>(), s.snapshot())
        assertEquals(100L, s.advance(v00, 100))
        s.noteServed(ALIASES[2], 400)
        assertEquals("served through an alias counts for the entry", 400L, s.highestServed(v00))
        assertEquals(400L, s.advance(v00, 400))
        fails<CounterStore.Failure.TooFarAhead> { s.advance(v00, 501) }
        assertEquals(500L, s.advance(ALIASES[1], 500))
        assertEquals(mapOf(v00 to 500L), s.snapshot())
        s.noteServed(v00, 50)
        assertEquals("never lower", 400L, s.highestServed(v00))
    }

    @Test
    fun importTakesTheLargerOfEach() {
        val s = store()
        s.reserve(v00, 0, 30)
        assertEquals(mapOf(v00 to 30L, v01 to 44L), s.importMax(mapOf(v00 to 10L, v01 to 44L)))
        assertEquals(mapOf(v00 to 31L, v01 to 44L), s.importMax(mapOf(v00 to 31L, v01 to 2L)))
        assertEquals(mapOf(v00 to 31L, v01 to 44L), onDisk())
        assertEquals("the next reserve starts after the import", 44L, s.reserve(v01, 1, 1))
        assertEquals("cut to the 00 ceiling", mapOf(v00 to (1L shl 31), v01 to 45L), s.importMax(mapOf(v00 to 9_007_199_254_740_991)))
    }

    @Test
    fun importOnceAnswersOncePerInstall() {
        val flags = Flags(folder)
        val s = store()
        assertEquals(mapOf(v00 to 12L), s.importOnce(mapOf(v00 to 12L), flags))
        assertTrue(flags.isSet(CounterStore.IMPORTED_FLAG))
        assertEquals("counters were already imported", fails<CounterStore.Failure.AlreadyImported> { s.importOnce(mapOf(v00 to 40L), flags) }.text)
        assertEquals(12L, s.next(v00))
    }

    @Test
    fun raiseLiftsEachEntryAndLowersNone() {
        val s = store()
        s.reserve(v00, 0, 700)
        assertEquals("aliases raise the one entry; a zero adds nothing", mapOf(v00 to 900L, v01 to 250L),
            s.raise(mapOf(ALIASES[1] to 500L, ALIASES[2] to 900L, v01 to 250L, "00b4cd27d8861a44" to 0L)))
        assertEquals(mapOf(v00 to 900L, v01 to 250L), s.raise(mapOf(v01 to 100L)))
        assertEquals(mapOf(v00 to (1L shl 31), v01 to 250L), s.raise(mapOf(v00 to 9_000_000_000L)))
        assertEquals(mapOf(v00 to (1L shl 31), v01 to 250L), onDisk())
    }

    @Test
    fun everyAliasReachesTheFirstIdsEntry() {
        val s = store()
        assertEquals(0L, s.reserve(ALIASES[0], 0, 40))
        for (alias in ALIASES) {
            assertEquals(alias, 40L, s.next(alias))
            assertEquals("a peek", 40L, s.reserve(alias, 0, 0))
            fails<CounterStore.Failure.AlreadyIssued> { s.reserveAt(alias, 0, 39, 1) }
        }
        assertEquals(40L, s.reserve(ALIASES[3], 0, 5))
        s.reserveAt(ALIASES[2], 0, 50, 10)
        assertEquals(80L, s.advance(ALIASES[1], 80))
        assertEquals(mapOf(ALIASES[0] to 81L), s.importMax(mapOf(ALIASES[3] to 70L, ALIASES[2].uppercase() to 81L)))
        assertEquals("the snapshot keeps the first id", mapOf(ALIASES[0] to 81L), s.snapshot())
        assertEquals(mapOf(ALIASES[0] to 81L), store().snapshot())
    }

    @Test
    fun anImportOfAliasesIsOneEntry() {
        assertEquals("the smallest id of a new slot, at the largest value", mapOf(ALIASES[1] to 60L),
            store().importMax(mapOf(ALIASES[3] to 5L, ALIASES[1] to 60L, ALIASES[2] to 9L)))
    }

    @Test
    fun anOldFileWithAliasesIsMergedWhenRead() {
        File(folder, CounterStore.FILE_NAME).writeText("{\"${ALIASES[0]}\": 40, \"${ALIASES[2]}\": 90, \"$v01\": 3}")
        val s = store()
        assertEquals(mapOf(ALIASES[2] to 90L, v01 to 3L), s.snapshot())
        assertEquals(90L, s.next(ALIASES[0]))
        assertEquals(90L, s.reserve(ALIASES[1], 0, 1))
        assertEquals("written back merged with the next change", mapOf(ALIASES[2] to 91L, v01 to 3L), onDisk())
    }

    @Test
    fun theFileHoldsAtMost256Keysets() {
        val s = store()
        val many = (0 until 256).associate { "00%014x".format(it) to 1L }
        assertEquals(256, s.importMax(many).size)
        val extra = "00%014x".format(256)
        assertEquals("too many keysets", fails<CounterStore.Failure.TooManyKeysets> { s.reserve(extra, 0, 1) }.text)
        fails<CounterStore.Failure.TooManyKeysets> { s.advance(extra, 1) }
        fails<CounterStore.Failure.TooManyKeysets> { s.importMax(mapOf(extra to 1L)) }
        fails<CounterStore.Failure.TooManyKeysets> { s.raise(mapOf(v01 to 1L)) }
        assertEquals("a peek adds nothing, and is answered", 0L, s.reserve(extra, 0, 0))
        // an alias of a stored keyset is not a new one: index 5 + (2^31 − 1)
        val alias = "00%014x".format(5L + 0x7FFF_FFFFL)
        assertEquals(CounterRules.slot("00%014x".format(5)), CounterRules.slot(alias))
        assertEquals(1L, s.reserve(alias, 0, 1))
        assertEquals(256, s.snapshot().size)
    }

    @Test
    fun theLockIndexReservesForwardAndIsWrittenFirst() {
        val s = store()
        val file = File(folder, CounterStore.P2PK_FILE_NAME)
        assertEquals(0L, s.p2pkNext())
        assertFalse("reading writes nothing", file.exists())
        assertEquals("a peek", 0L, s.p2pkReserve(0))
        assertFalse(file.exists())
        AtomicWrite.afterRename = { assertEquals("on disk before the range is returned", 8L, indexOnDisk()) }
        assertEquals(0L, s.p2pkReserve(8))
        AtomicWrite.afterRename = null
        assertEquals(8L, s.p2pkReserve(1))
        assertEquals(9L, s.p2pkNext())
        assertEquals("a fresh store reads the same file", 9L, store().p2pkNext())
    }

    @Test
    fun theLockIndexIsNotInTheCounterFile() {
        val s = store()
        s.p2pkReserve(4)
        s.reserve(v00, 0, 2)
        assertEquals(mapOf(v00 to 2L), s.snapshot())
        val counters = File(folder, CounterStore.FILE_NAME).readText()
        assertFalse(counters.contains("p2pk"))
        assertNotNull(CounterStore.parse(counters.toByteArray()))
    }

    @Test
    fun theLockIndexStopsAtTheLastNormalChild() {
        File(folder, CounterStore.P2PK_FILE_NAME).writeText("{\"next\": 2147483646}")
        val fresh = store()
        assertEquals(0x7FFF_FFFEL, fresh.p2pkNext())
        fails<CounterStore.Failure.OutOfRange> { fresh.p2pkReserve(3) }
        assertEquals("a refused reserve moves nothing", 0x7FFF_FFFEL, fresh.p2pkNext())
        // an index already past what a restore walks hands out nothing more, out loud (FOXY-HIGH-19, iOS pastLockKeys)
        fails<CounterStore.Failure.PastLockKeys> { fresh.p2pkReserve(2) }
        assertEquals(0x7FFF_FFFEL, fresh.p2pkNext())
    }

    @Test
    fun anUnreadableLockIndexHandsOutNothing() {
        val file = File(folder, CounterStore.P2PK_FILE_NAME)
        for (bad in listOf("not json", "[1,2]", "{}", "{\"next\": -1}", "{\"next\": 1.5}", "{\"next\": true}",
            "{\"next\": \"4\"}", "{\"next\": 2147483649}", "{\"nxt\": 1}")) {
            file.writeText(bad)
            val s = store()
            fails<CounterStore.Failure.Unreadable> { s.p2pkNext() }
            fails<CounterStore.Failure.Unreadable> { s.p2pkReserve(1) }
            assertEquals("not overwritten", bad, file.readText())
        }
        file.writeText("{\"next\": 5, \"somethingNewer\": 1}")
        assertEquals("a key this build does not know is kept, not refused", 5L, store().p2pkNext())
    }

    @Test
    fun whatAScanServedIsRememberedAndNeverLowered() {
        val s = store()
        assertEquals(0L, s.highestP2PKServed())
        s.noteP2PKServed(300)
        assertEquals(300L, s.highestP2PKServed())
        s.noteP2PKServed(100)
        assertEquals("never lower", 300L, s.highestP2PKServed())
        s.noteP2PKServed(900)
        assertEquals(900L, s.highestP2PKServed())
        assertEquals("a new process has served nothing", 0L, store().highestP2PKServed())
    }

    @Test
    fun anUnreadableFileHandsOutNothingAndIsLeftAlone() {
        val file = File(folder, CounterStore.FILE_NAME)
        for (bad in listOf("not json", "[1,2]", "{\"$v00\": -1}", "{\"$v00\": 1.5}", "{\"$v00\": true}",
            "{\"$v00\": \"4\"}", "{\"00ZZ\": 4}", "{\"${v00.uppercase()}\": 4}", "{\"$v00\": 1e300}")) {
            file.writeText(bad)
            val s = store()
            assertEquals("the counters could not be read", fails<CounterStore.Failure.Unreadable> { s.reserve(v00, 0, 1) }.text)
            fails<CounterStore.Failure.Unreadable> { s.snapshot() }
            fails<CounterStore.Failure.Unreadable> { s.importMax(mapOf(v00 to 1L)) }
            assertEquals("a file that could not be read is not overwritten", bad, file.readText())
        }
    }

    @Test
    fun movedAsideOnAChangeOfSeedAndStartsEmpty() {
        val s = store(1_800_000_123)
        assertNull("no file, nothing to move", s.moveAside())
        s.reserve(v00, 0, 9)
        val aside = s.moveAside()!!
        assertEquals("foxy-counters.replaced.1800000123.unknown.json", aside.name)
        assertEquals("kept as it was", mapOf(v00 to 9L), CounterStore.parse(aside.readBytes()))
        assertFalse(File(folder, CounterStore.FILE_NAME).exists())
        assertEquals(emptyMap<String, Long>(), s.snapshot())
        assertEquals("the new seed's counters start at zero", 0L, s.reserve(v00, 0, 1))
        val again = s.moveAside()!!
        assertEquals("a second change in the same second does not overwrite the first", "foxy-counters.replaced.1800000124.unknown.json", again.name)
        assertEquals(mapOf(v00 to 9L), CounterStore.parse(aside.readBytes()))
        assertEquals(emptyMap<String, Long>(), store().snapshot())
    }

    @Test
    fun theLockIndexGoesAsideWithTheCountersUnderOneStamp() {
        val s = store(1_800_000_500)
        s.reserve(v00, 0, 3)
        s.p2pkReserve(6)
        assertEquals("foxy-counters.replaced.1800000500.unknown.json", s.moveAside()!!.name)
        assertEquals(6L, CounterStore.parseP2PK(File(folder, "foxy-p2pk.replaced.1800000500.unknown.json").readBytes()))
        assertFalse(File(folder, CounterStore.P2PK_FILE_NAME).exists())
        assertEquals(0L, s.p2pkNext())
        assertEquals(0L, s.highestP2PKServed())
        assertEquals(0L, store().p2pkNext())
    }

    // MARK: The quote keys' index (iOS Build 33, CounterStoreTests.swift; review of b33/receive-keys H2)

    /** A quote key takes an index of its own count, never the lock keys': their 20,000 and their pace are left alone. */
    @Test
    fun quoteKeysHaveTheirOwnIndexAndLeaveTheLockKeysBudgetAlone() {
        val s = store()
        assertEquals(0L, s.p2pkReserve(2))
        // none written yet: the lock keys' next stands for it
        assertEquals(2L, s.p2pkQuoteReserve(0))
        assertEquals(2L, s.p2pkQuoteReserve(1))
        assertEquals("the lock keys' index did not move", 2L, s.p2pkNext())
        assertEquals(3L, s.p2pkQuoteNext())
        assertEquals("and a lock key still takes the lock keys' next", 2L, s.p2pkReserve(1))
        // 64,000 quote keys: past the lock keys' 20,000 and far past a day's 2,000, with no pace
        repeat(1_000) { s.p2pkQuoteReserve(64) }
        assertEquals(3L + 64_000, s.p2pkQuoteNext())
        assertEquals("the lock keys' index untouched", 3L, s.p2pkNext())
        // the lock keys' pace untouched: the burst is all there (256, three taken)
        repeat(3) { s.p2pkReserve(64) }
        assertEquals(3L + 192, s.p2pkNext())
        // on disk beside next (and the day's count), and an older build reads next alone as it always did
        val data = File(folder, CounterStore.P2PK_FILE_NAME).readBytes()
        assertEquals(3L + 192, CounterStore.parseP2PK(data))
        assertEquals(3L + 64_000, CounterStore.parseP2PKQuote(data))
        assertEquals("the day's count kept beside it", 1_800_000_000L / 86_400 to 195, CounterStore.parseP2PKDay(data))
        val fresh = store()
        assertEquals("a fresh store reads it back", 3L + 64_000, fresh.p2pkQuoteNext())
        // a lock key written after keeps the quote keys' count, and a quote key written after keeps the day's
        fresh.p2pkReserve(1)
        assertEquals(3L + 64_000, store().p2pkQuoteNext())
        store().p2pkQuoteReserve(1)
        assertEquals(1_800_000_000L / 86_400 to 196, CounterStore.parseP2PKDay(File(folder, CounterStore.P2PK_FILE_NAME).readBytes()))
        assertEquals(3L + 193, store().p2pkNext())
        // at most 64 a call, as a lock key's
        fails<CounterStore.Failure.OutOfRange> { s.p2pkQuoteReserve(65) }
    }

    /** The last normal child: refused (the page then makes a random key), never past it, never a lock key. */
    @Test
    fun theQuoteIndexStopsAtTheLastNormalChild() {
        File(folder, CounterStore.P2PK_FILE_NAME).writeText("""{"next": 7, "quote": 2147483646}""")
        val s = store()
        fails<CounterStore.Failure.PastQuoteKeys> { s.p2pkQuoteReserve(3) }
        assertEquals("the last two normal children", 0x7FFF_FFFEL, s.p2pkQuoteReserve(2))
        assertEquals(0x8000_0000L, s.p2pkQuoteNext())
        fails<CounterStore.Failure.PastQuoteKeys> { s.p2pkQuoteReserve(1) }
        assertEquals("a peek still answers", 0x8000_0000L, s.p2pkQuoteReserve(0))
        assertEquals("the lock keys untouched", 7L, s.p2pkNext())
        assertEquals("past the last quote key", CounterStore.Failure.PastQuoteKeys().text)
        /* a quote this build cannot read is never reserved from (outside audit #3, M3: the lock keys' next in its place
         * handed quote keys out a second time); a peek reads the lock keys' next as a hint, and the lock keys still answer */
        for (bad in listOf("""{"next": 9, "quote": -1}""", """{"next": 9, "quote": "4"}""", """{"next": 9, "quote": true}""",
            """{"next": 9, "quote": 4.5}""", """{"next": 9, "quote": 2147483649}""", """{"next": 9, "quote": null}""")) {
            File(folder, CounterStore.P2PK_FILE_NAME).writeText(bad)
            assertEquals(bad, 9L, store().p2pkQuoteNext())
            fails<CounterStore.Failure.Unreadable> { store().p2pkQuoteReserve(1) }
            assertEquals(bad, 9L, store().p2pkNext())
        }
        // one past the last is still read (every index used), and refuses
        File(folder, CounterStore.P2PK_FILE_NAME).writeText("""{"next": 9, "quote": 2147483648}""")
        fails<CounterStore.Failure.PastQuoteKeys> { store().p2pkQuoteReserve(1) }
    }

    /** A key a walk found moves the quote index past it (L5), only inside what a walk served, by at most QUOTE_CONFIRM_MOST. */
    @Test
    fun aQuoteKeyAWalkFoundMovesTheQuoteIndexPastIt() {
        val s = store()
        assertFalse("nothing walked", s.p2pkQuoteConfirm(10))
        assertEquals(0L, s.p2pkQuoteNext())
        s.noteQuoteServed(60_300)
        assertTrue(s.p2pkQuoteConfirm(60_000))
        assertEquals(60_001L, s.p2pkQuoteNext())
        assertEquals("the lock keys untouched", 0L, s.p2pkNext())
        assertEquals("a quote walk opens no lock key", 0L, s.highestP2PKServed())
        assertTrue("below next: already past it", s.p2pkQuoteConfirm(5))
        assertEquals("never lowered", 60_001L, s.p2pkQuoteNext())
        s.noteQuoteServed(400_000)
        assertFalse("farther than a confirm may move it", s.p2pkQuoteConfirm(60_001 + P2PK.QUOTE_CONFIRM_MOST))
        assertEquals(60_001L, s.p2pkQuoteNext())
        assertTrue("exactly as far as it may", s.p2pkQuoteConfirm(60_000 + P2PK.QUOTE_CONFIRM_MOST))
        assertEquals(60_001L + P2PK.QUOTE_CONFIRM_MOST, s.p2pkQuoteNext())
        assertFalse("outside what was walked", s.p2pkQuoteConfirm(400_000))
        // during a restore the person started: however far (the old phone's keys may be far on)
        val t = store()
        t.noteQuoteServed(400_000)
        t.restoreStarted()
        assertTrue(t.p2pkQuoteConfirm(300_000))
        assertEquals(300_001L, t.p2pkQuoteNext())
        // and the lock keys' confirm is not widened by a quote walk
        assertFalse(t.p2pkConfirm(10))
        assertEquals(0L, t.p2pkNext())
        // the last normal child is never confirmed past
        val u = store()
        u.noteQuoteServed(P2PK.LARGEST_NEXT)
        u.restoreStarted()
        assertFalse(u.p2pkQuoteConfirm(P2PK.LAST_INDEX))
    }

    /** The quote index belongs to the seed, as the lock index does: set aside with it, and the new seed starts again. */
    @Test
    fun theQuoteIndexGoesAsideWithTheLockIndex() {
        val s = store(1_800_000_700)
        s.p2pkReserve(4)
        s.p2pkQuoteReserve(9)
        s.noteQuoteServed(500)
        s.moveAside()
        val aside = File(folder, "foxy-p2pk.replaced.1800000700.unknown.json")
        assertEquals("kept with the lock index, under one stamp", 13L, CounterStore.parseP2PKQuote(aside.readBytes()))
        assertEquals(4L, CounterStore.parseP2PK(aside.readBytes()))
        assertEquals(0L, s.p2pkQuoteNext())
        assertEquals(0L, s.highestQuoteServed())
        assertEquals(0L, store().p2pkQuoteNext())
        // a discard clears it too
        s.p2pkQuoteReserve(5)
        s.noteQuoteServed(50)
        assertTrue(s.discard())
        assertEquals(0L, s.p2pkQuoteNext())
        assertEquals(0L, s.highestQuoteServed())
    }

    @Test
    fun anIndexAloneIsStillMovedAside() {
        val s = store(1_800_000_600)
        s.p2pkReserve(2)
        assertNull("there was no counter file to return", s.moveAside())
        assertEquals(2L, CounterStore.parseP2PK(File(folder, "foxy-p2pk.replaced.1800000600.unknown.json").readBytes()))
        assertEquals(0L, s.p2pkNext())
    }

    @Test
    fun anUnreadableFileCanStillBeMovedAside() {
        File(folder, CounterStore.FILE_NAME).writeText("garbage")
        val s = store()
        fails<CounterStore.Failure.Unreadable> { s.snapshot() }
        assertNotNull(s.moveAside())
        assertEquals(emptyMap<String, Long>(), s.snapshot())
    }

    @Test
    fun aStoreWithNoFolderStartsEmptyAndMakesItOnItsFirstWrite() {
        val fresh = File(folder, "not yet")
        val counters = CounterStore(fresh)
        assertEquals(emptyMap<String, Long>(), counters.snapshot())
        assertEquals(0L, counters.next(v00))
        assertEquals(0L, counters.reserve(v00, 0, 0))
        assertEquals(emptyMap<String, Long>(), counters.importMax(emptyMap()))
        assertFalse("reading writes nothing", fresh.exists())
        assertEquals(mapOf(v00 to 4L), counters.importMax(mapOf(v00 to 4L)))
        assertEquals(mapOf(v00 to 4L), CounterStore.parse(File(fresh, CounterStore.FILE_NAME).readBytes()))
        assertEquals("a new store, as after a relaunch, reads what the first wrote", 4L, CounterStore(fresh).reserve(v00, 0, 2))
    }

    @Test
    fun theFileIsSortedJson() {
        val s = store()
        s.reserve(v01, 1, 2)
        s.reserve(v00, 0, 1)
        assertEquals("{\"$v00\":1,\"$v01\":2}", File(folder, CounterStore.FILE_NAME).readText())
    }

    @Test
    fun eachWriteIsARenameOfAFlushedTemporaryFileAndAFailedWriteChangesNothing() {
        val s = store()
        for (n in 1..20) s.reserve(v00, 0, n)
        assertEquals("no temporary file is left", listOf(CounterStore.FILE_NAME), folder.list()!!.toList())
        assertEquals(mapOf(v00 to 210L), onDisk())
        // a folder that cannot be written: the write fails and the file is as it was
        TestSupport.makeUnwritable(folder)
        try {
            assertEquals("the counters could not be saved", fails<CounterStore.Failure.Unwritable> { s.reserve(v00, 0, 1) }.text)
        } finally {
            folder.setWritable(true)
        }
        assertEquals(mapOf(v00 to 210L), onDisk())
        assertEquals("memory changes only once the file has", 210L, s.next(v00))
    }

    // MARK: The record goes ahead of every write (review 2026-11-20 android-2 M2, iOS b21/seed-claim 1da57312)

    private val tagA = "aaaaaaaaaaaaaaaa"
    private fun record(): Map<*, *> = io.islandbitcoin.foxy.bridge.Json.parse(File(folder, CounterStore.SEED_FILE_NAME).readText()) as Map<*, *>
    private fun named(name: String) = (record()["files"] as Map<*, *>)[name] as String?

    @Test
    fun theRecordNamesEachFileAsItLandsBeforeItLands() {
        val s = store()
        s.markSeed(tagA)
        var seenAhead: String? = null
        AtomicWrite.afterRename = { f ->
            // the record is renamed before the file it names: when the counter file lands, it already names it
            if (f.name == CounterStore.FILE_NAME) seenAhead = named(CounterStore.FILE_NAME)
        }
        assertEquals(0L, s.reserve(v00, 0, 3))
        AtomicWrite.afterRename = null
        val landed = CounterStore.fingerprint(File(folder, CounterStore.FILE_NAME))
        assertEquals("named before it landed, by the fingerprint it landed with", landed, seenAhead)
        assertEquals(landed, named(CounterStore.FILE_NAME))
        assertEquals(0L, s.p2pkReserve(1))
        assertEquals(CounterStore.fingerprint(File(folder, CounterStore.P2PK_FILE_NAME)), named(CounterStore.P2PK_FILE_NAME))
        assertEquals("the other file as it is", landed, named(CounterStore.FILE_NAME))
        assertEquals(tagA, record()["seed"])
    }

    @Test
    fun aKillBetweenTheRecordAndTheRenameLeavesTheFileBeforeAndARecordOfTheSameSeed() {
        val s = store()
        s.markSeed(tagA)
        s.reserve(v00, 0, 3)
        val before = File(folder, CounterStore.FILE_NAME).readBytes()
        s.fileOp = { op -> if (op == "renamed ${CounterStore.SEED_FILE_NAME}") throw Error("killed") }
        try { s.reserve(v00, 0, 5); fail("not killed") } catch (_: Error) {}
        assertTrue("the file is the one before", before.contentEquals(File(folder, CounterStore.FILE_NAME).readBytes()))
        assertNotEquals(CounterStore.fingerprint(File(folder, CounterStore.FILE_NAME)), named(CounterStore.FILE_NAME))
        // the next process: same tag, the record brought up to the files, nothing set aside, nothing handed out twice
        val next = store()
        next.belongTo(tagA)
        assertEquals(3L, next.reserve(v00, 0, 1))
        assertFalse((folder.list() ?: emptyArray()).any { it.contains(".replaced.") })
    }

    @Test
    fun aRecordThatCannotBeWrittenRefusesTheWriteAndTheFileStaysAsItWas() {
        val s = store()
        s.markSeed(tagA)
        s.reserve(v00, 0, 3)
        s.fileOp = { op -> if (op == "write ${CounterStore.SEED_FILE_NAME}") throw java.io.IOException("full") }
        fails<CounterStore.Failure.Unwritable> { s.reserve(v00, 0, 5) }
        assertEquals(mapOf(v00 to 3L), onDisk())
        assertFalse("the temporary file deleted", (folder.list() ?: emptyArray()).any { it.endsWith(".tmp") })
        // the record as last written is forgotten: the next write writes it again, and names what lands
        s.fileOp = {}
        assertEquals(3L, s.reserve(v00, 0, 5))
        assertEquals(CounterStore.fingerprint(File(folder, CounterStore.FILE_NAME)), named(CounterStore.FILE_NAME))
    }

    @Test
    fun aTemporaryFileWhoseFingerprintCannotBeMadeRefusesTheWrite() {
        val s = store()
        s.markSeed(tagA)
        s.reserve(v00, 0, 3)
        val live = CounterStore.mtime
        try {
            CounterStore.mtime = { f -> if (f.name.endsWith(".tmp")) null else live(f) }
            fails<CounterStore.Failure.Unwritable> { s.reserve(v00, 0, 5) }
        } finally {
            CounterStore.mtime = live
        }
        assertEquals(mapOf(v00 to 3L), onDisk())
        assertEquals(CounterStore.fingerprint(File(folder, CounterStore.FILE_NAME)), named(CounterStore.FILE_NAME))
    }

    @Test
    fun theOtherFileThatCannotBeReadRefusesTheWrite() {
        val s = store()
        s.markSeed(tagA)
        s.reserve(v00, 0, 3)
        s.p2pkReserve(1)
        val index = File(folder, CounterStore.P2PK_FILE_NAME)
        assertTrue(index.setReadable(false))
        try {
            org.junit.Assume.assumeFalse("this user reads unreadable files (root?)", index.canRead())
            fails<CounterStore.Failure.Unwritable> { s.reserve(v00, 0, 5) }
            assertEquals(mapOf(v00 to 3L), onDisk())
        } finally {
            index.setReadable(true)
        }
    }

    @Test
    fun aRecordThatCannotBeReadNowSkipsTheWriteAhead() {
        store().markSeed(tagA)
        val rec = File(folder, CounterStore.SEED_FILE_NAME)
        val text = rec.readText()
        assertTrue(rec.setReadable(false))
        try {
            org.junit.Assume.assumeFalse("this user reads unreadable files (root?)", rec.canRead())
            // a store that has not read the record yet, writing without belongTo (as an import before the first use)
            assertEquals(mapOf(v00 to 7L), store().raise(mapOf(v00 to 7L)))
            assertEquals(mapOf(v00 to 7L), onDisk())
        } finally {
            rec.setReadable(true)
        }
        assertEquals("the record untouched", text, rec.readText())
    }
}
