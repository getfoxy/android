package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.FoxyBridge
import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The bridge with the store awake (FoxyBridge + StoreLink): `storePut` goes to
 * the link and is answered to nobody, every other action passes the gate, a
 * refusal is the gate's words through `_scanResult`, and with no store every
 * action runs as it did before (Foxy/Bridge/FoxyBridge+Store.swift).
 */
class StoreBridgeTest {
    private lateinit var root: File
    private lateinit var store: NativeStore
    private val host = FakeHost()
    private val mainThread = Executors.newSingleThreadExecutor { Thread(it, "test-main") }
    private lateinit var env: SeedEnvironment
    private lateinit var bridge: FoxyBridge
    private val writers = ArrayList<StoreWriter>()

    @Before
    fun setUp() {
        FakeDisk.reset()
        root = TestSupport.tempDir("storebridge")
        store = (NativeStore.open(File(root, NativeStore.FOLDER_NAME), FakeDisk.OPENER) as NativeStore.Opened.Good).store
        env = SeedEnvironment(
            savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null },
            counters = CounterStore(root), candidates = SeedCandidates(), wordlist = { TestSupport.wordlist },
            generate = { TestSupport.MADE }, migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(root),
        )
        bridge = FoxyBridge(host, { env }, Executor { it.run() }, isDebug = false)
    }

    @After
    fun tearDown() {
        writers.forEach { it.shutdown() }
        mainThread.shutdownNow()
        store.close()
        FakeDisk.reset()
        root.deleteRecursively()
    }

    private fun <T> onMain(work: () -> T): T = mainThread.submit(work).get(10, TimeUnit.SECONDS)
    private fun send(json: String) = onMain { bridge.onMessage(json, true, FoxyBridge.ORIGIN) }

    private fun replies(): List<Triple<String?, String?, String?>> = host.evaluated.filter { it.contains("._scanResult(") }.map { js ->
        @Suppress("UNCHECKED_CAST")
        val list = Json.parse("[" + js.substringAfter("_scanResult(").removeSuffix(")") + "]") as List<String?>
        Triple(list[0], list[1], list[2])
    }

    private fun link(mode: StoreGate.Mode): Pair<StoreLink, StoreWriter> {
        val w = StoreWriter(store).also { it.callbacks = Executor { r -> mainThread.execute(r) }; writers.add(it) }
        val k = onMain { StoreLink(mode, w, { host.evaluated.add(it) }).also { bridge.store = it } }
        return k to w
    }

    private fun until(done: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!onMain(done)) {
            if (System.nanoTime() > end) fail("never happened")
            Thread.sleep(5)
        }
    }

    @Test
    fun withNoStoreABatchIsDroppedAndEveryActionRunsAsBefore() {
        send("""{"action":"storePut","id":"s1.1","gen":1,"seq":1,"ops":[["k","v"]]}""")
        assertEquals("a batch is answered to nobody", emptyList<Any>(), replies())
        send("""{"action":"copy","id":"c","text":"hello","w":3}""")
        assertEquals(listOf(Triple("c", "ok", null)), replies())
    }

    @Test
    fun aSendWaitsForItsWriteAndABatchIsNeverAnswered() {
        val (k, w) = link(StoreGate.Mode.TWO)
        val gen = onMain { k.newPage() }
        val held = CountDownLatch(1)
        w.onThread { held.await(5, TimeUnit.SECONDS) }
        send("""{"action":"storePut","id":"s$gen.1","gen":$gen,"seq":1,"ops":[["foxy.cashu.swaps","[1]"]]}""")
        send("""{"action":"copy","id":"c","text":"cashuB","w":1,"wg":$gen}""")
        // free, but behind a held action: first in, first out; the log line and a haptic never wait
        send("""{"action":"scan","id":"s","prompt":"x"}""")
        send("""{"action":"log","id":"l","text":"line"}""")
        send("""{"haptic":"tap"}""")
        assertEquals(listOf(Triple("l", "ok", null)), replies())
        assertEquals(listOf("tap"), host.haptics)
        assertEquals(listOf("copy", "scan"), onMain { k.gate.heldNames })
        held.countDown()
        until { replies().size == 3 }
        assertEquals(listOf("l", "c", "s"), replies().map { it.first })
        assertTrue(host.evaluated.contains("window.FoxyStore && FoxyStore._durable($gen, 1)"))
    }

    @Test
    fun aRefusedSendIsAnsweredWithTheGatesWords() {
        val (k, _) = link(StoreGate.Mode.THREE)
        onMain { k.newPage() }
        // a gated message with no w cannot be placed after any write: refused before sending
        send("""{"action":"nostrSend","id":"n","payload":"x"}""")
        assertEquals(listOf(Triple("n", null, StoreGate.REFUSAL)), replies())
    }

    /**
     * A session stopped with its page still up takes the store away: until the next page is loaded a gated action is
     * refused and answered, never run with no gate, and a free one runs.
     */
    @Test
    fun aStoppedSessionRefusesGatedActionsUntilTheNextPage() {
        val (k, _) = link(StoreGate.Mode.TWO)
        onMain { k.newPage() }
        onMain { bridge.store = null; bridge.storeShut = true }
        send("""{"action":"copy","id":"c","text":"cashuB","w":0,"wg":1}""")
        send("""{"action":"tapSend","id":"t","w":0,"wg":1}""")
        send("""{"action":"isDebug","id":"d"}""")
        assertEquals(listOf(Triple("c", null, StoreGate.REFUSAL), Triple("t", null, StoreGate.REFUSAL), Triple("d", "no", null)), replies())
        // the next page: no store (a session without the file), every action as before
        onMain { bridge.storeShut = false }
        send("""{"action":"copy","id":"c2","text":"cashuB"}""")
        assertEquals(Triple("c2", "ok", null), replies().last())
    }

    /** A gated message of an earlier page, through the bridge: refused as it arrives, and the new page's own runs. */
    @Test
    fun aGatedMessageOfAnEarlierPageIsRefused() {
        val (k, _) = link(StoreGate.Mode.THREE)
        val gen1 = onMain { k.newPage() }
        val gen2 = onMain { k.newPage() }
        send("""{"action":"copy","id":"old","text":"cashuB","w":0,"wg":$gen1}""")
        send("""{"action":"copy","id":"none","text":"cashuB","w":0}""")
        send("""{"action":"copy","id":"new","text":"cashuB","w":0,"wg":$gen2}""")
        assertEquals(listOf(Triple("old", null, StoreGate.REFUSAL), Triple("none", null, StoreGate.REFUSAL), Triple("new", "ok", null)), replies())
    }

    @Test
    fun aMessageTooLongForTheStoreBreaksItAndOneTooLongWithoutAStoreIsDropped() {
        val long = "{\"action\":\"covered\",\"id\":\"x\",\"pad\":\"" + "a".repeat(FoxyBridge.MOST_MESSAGE_CHARS) + "\"}"
        send(long)
        assertEquals(emptyList<Any>(), replies())
        val (k, _) = link(StoreGate.Mode.TWO)
        val gen = onMain { k.newPage() }
        // over the old limit, under the store's: read
        send(long)
        assertEquals(listOf(Triple("x", "ok", null)), replies())
        assertEquals(null, onMain { k.gate.down })
        // past the store's: the store cannot follow the page, so it is told, and nothing is sent on the gap
        onMain { bridge.onMessage("x".repeat(FoxyBridge.MOST_STORE_MESSAGE_CHARS + 1), true, FoxyBridge.ORIGIN) }
        assertTrue(onMain { k.gate.down } is StoreGate.Down.Broken)
        assertTrue(host.evaluated.any { it.startsWith("window.FoxyStore && FoxyStore._down($gen, ") })
    }

    @Test
    fun aPageGoneDropsWhatItHeldUnanswered() {
        val (k, w) = link(StoreGate.Mode.TWO)
        val gen = onMain { k.newPage() }
        val held = CountDownLatch(1)
        w.onThread { held.await(5, TimeUnit.SECONDS) }
        send("""{"action":"storePut","id":"s$gen.1","gen":$gen,"seq":1,"ops":[["k","v"]]}""")
        send("""{"action":"copy","id":"c","text":"cashuB","w":1,"wg":$gen}""")
        onMain { bridge.pageGone() }
        assertEquals(0, onMain { k.gate.heldCount })
        held.countDown()
        w.settle()
        onMain { }
        assertEquals("never run and never answered", emptyList<Any>(), replies())
    }
}
