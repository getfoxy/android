package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.keychain.Bytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PERF-CARD-11: the owner key's rule reads its four kept lists on every card answer; they are kept in memory once read
 * (CardKept.Cached). Reads after the first do not touch the store; a write goes to the store and is read back there; a
 * failed write, a failed read, a seed change and a wipe each leave nothing in memory to go stale.
 */
class CardKeptCacheTest {
    /** The phone's store, counting what reaches it. */
    private class Counting : CardKept {
        val memory = CardKept.Memory()
        val loads = HashMap<String, Int>()
        val writes = ArrayList<String>()
        override fun read(name: String): String? = memory.read(name)
        override fun load(name: String): CardKept.Loaded {
            loads[name] = (loads[name] ?: 0) + 1
            return memory.load(name)
        }
        override fun write(name: String, text: String?): Boolean {
            writes.add(name)
            return memory.write(name, text)
        }
    }

    private val store = Counting()
    private val cached = CardKept.Cached(store)
    private val key = Bytes.fromHex("0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798")!!

    @Test
    fun readsAfterTheFirstDoNotTouchTheStore() {
        store.memory.files[CardKept.SETUP] = "[]"
        repeat(5) { assertTrue(cached.load(CardKept.SETUP) is CardKept.Loaded.Found) }
        repeat(5) { assertTrue(cached.load(CardKept.PEGS) is CardKept.Loaded.Absent) }
        assertEquals(1, store.loads[CardKept.SETUP])
        assertEquals("none kept is kept too", 1, store.loads[CardKept.PEGS])
    }

    @Test
    fun aWriteGoesToTheStoreAndTheReadAfterItIsTheStores() {
        assertTrue(cached.load(CardKept.LIFTS) is CardKept.Loaded.Absent)
        assertTrue(cached.write(CardKept.LIFTS, "[1]"))
        assertEquals(listOf(CardKept.LIFTS), store.writes)
        assertEquals("[1]", cached.read(CardKept.LIFTS))
        assertEquals("read back from the store after the write", 2, store.loads[CardKept.LIFTS])
        cached.read(CardKept.LIFTS)
        assertEquals(2, store.loads[CardKept.LIFTS])
    }

    @Test
    fun aFailedWriteLetsEveryListGo() {
        cached.load(CardKept.SETUP)
        cached.load(CardKept.PEGS)
        store.memory.unwritable.add(CardKept.MOVES)
        assertFalse(cached.write(CardKept.MOVES, "[]"))
        cached.load(CardKept.SETUP)
        cached.load(CardKept.PEGS)
        assertEquals(2, store.loads[CardKept.SETUP])
        assertEquals(2, store.loads[CardKept.PEGS])
    }

    @Test
    fun aReadThatFailsKeepsNothingAndFailsClosedAsBefore() {
        store.memory.unreadable.add(CardKept.PEGS)
        assertTrue(cached.load(CardKept.PEGS) is CardKept.Loaded.Failed)
        assertTrue(cached.load(CardKept.PEGS) is CardKept.Loaded.Failed)
        assertEquals("asked of the store each time", 2, store.loads[CardKept.PEGS])
        // the rule over it: nothing kept, nothing peggable, as with no cache
        val gate = CardOwnerGate(cached) { 0L }
        assertEquals(0L, gate.rateAgreed(key))
        store.memory.unreadable.clear()
        store.memory.files[CardKept.PEGS] = "[]"
        assertTrue("readable again: read", cached.load(CardKept.PEGS) is CardKept.Loaded.Found)
    }

    @Test
    fun theRuleReadsEachListOnceAcrossATapAndAfreshAfterASeedChange() {
        val gate = CardOwnerGate(cached) { 0L }
        gate.sessionBegan()
        repeat(4) {
            gate.saw(byteArrayOf(0xB0.toByte(), 0x10, 0, 0, 0), key + byteArrayOf(0x90.toByte(), 0x00))
            gate.setUpBefore(key)
            gate.rateAgreed(key)
        }
        assertEquals(1, store.loads[CardKept.SETUP])
        assertEquals(1, store.loads[CardKept.PEGS])
        // the seed made, replaced or wiped: the lists are the store's again
        gate.seedChanged()
        gate.setUpBefore(key)
        assertEquals(2, store.loads[CardKept.SETUP])
        gate.forgetKept()
        gate.rateAgreed(key)
        assertEquals(2, store.loads[CardKept.PEGS])
    }

    @Test
    fun thePhonesStoreIsTheCachedOne() {
        val src = java.io.File(System.getProperty("foxy.mainSrc") ?: "src/main/java", "io/islandbitcoin/foxy/FoxyServices.kt").readText()
        assertTrue(src.contains("CardKept.Cached(io.islandbitcoin.foxy.bridge.CardKept.Files(directory))"))
    }
}
