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
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The bridge against the page that uses the store, by one transcript
 * (fixtures/store-page.json): the exact messages Web/foxy-store.js posts
 * through Android's shim, fed to FoxyBridge with the store awake in mode 3 (Build 27),
 * must give exactly the pushes the transcript holds, in order, and the file
 * must hold the writes, a lone surrogate as its code unit. The page's side of
 * the same transcript is conformance/test/store-page.test.js, which runs the
 * real foxy-store.js.
 */
@Suppress("UNCHECKED_CAST")
class StorePageTest {
    private val t = TestSupport.fixture("store-page.json") as Map<String, Any?>
    private val root = TestSupport.tempDir("storepage")
    private val mainThread = Executors.newSingleThreadExecutor { Thread(it, "test-main") }
    private val host = FakeHost()

    @After
    fun tearDown() {
        mainThread.shutdownNow()
        FakeDisk.reset()
        root.deleteRecursively()
    }

    private fun <T> onMain(work: () -> T): T = mainThread.submit(work).get(10, TimeUnit.SECONDS)

    private val given: List<Pair<String, String>> get() = (t["given"] as List<List<String>>).map { it[0] to it[1] }

    @Test
    fun whatThePageIsGivenIsByteForByteTheTranscripts() {
        assertEquals(t["storeJs"], String(StoreScript.make(3, 1, false, emptyList(), given), Charsets.US_ASCII))
        assertEquals(t["modeScript"], StoreHost.inPage(StoreScript.modeScript(3, 1)))
        assertEquals(t["stalled"], StoreLink.stalledScript(1, true))
        assertEquals(t["report"], StoreLink.reportScript(1, "{\"said\":\"stores agree\"}"))
        assertEquals(t["refusal"], StoreGate.REFUSAL)
        assertEquals(t["free"], StoreGate.FREE)
    }

    @Test
    fun theBridgeFedThePagesMessagesGivesTheTranscriptsPushes() {
        FakeDisk.reset()
        val store = (NativeStore.open(File(root, NativeStore.FOLDER_NAME), FakeDisk.OPENER) as NativeStore.Opened.Good).store
        store.put(given.map { NativeStore.Change(it.first, it.second) })
        val env = SeedEnvironment(
            savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null },
            counters = CounterStore(root), candidates = SeedCandidates(), wordlist = { TestSupport.wordlist },
            generate = { TestSupport.MADE }, migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(root),
        )
        val bridge = FoxyBridge(host, { env }, Executor { it.run() }, isDebug = false)
        val w = StoreWriter(store).also { it.callbacks = Executor { r -> mainThread.execute(r) } }
        try {
            val link = onMain { StoreLink(StoreGate.Mode.THREE, w, { host.evaluated.add(it) }).also { bridge.store = it } }
            assertEquals(1, onMain { link.newPage() })
            // the page's run of script lands as one group: the writer is held until every message is in
            val held = CountDownLatch(1)
            w.onThread { held.await(5, TimeUnit.SECONDS) }
            for (m in t["posted"] as List<String>) onMain { bridge.onMessage(m, true, FoxyBridge.ORIGIN) }
            held.countDown()
            val want = t["evaluated"] as List<Map<String, String>>
            val end = System.nanoTime() + 5_000_000_000
            while (onMain { said().size } < want.size) {
                if (System.nanoTime() > end) fail("the pushes never came: ${said()}")
                Thread.sleep(5)
            }
            assertEquals(want, said())
            var rows: Map<String, String> = emptyMap()
            w.onThread { rows = it.readAll().toMap() }
            w.settle()
            for ((k, v) in (t["rows"] as List<List<String>>)) assertEquals(k, v, rows[k])
            assertEquals("a lone surrogate kept as its code unit", 0xD800, rows.getValue("foxy.u")[1].code)
            // a batch out of order: the store goes down for this page, and the page is told in its words
            val down = t["down"] as Map<String, String>
            onMain { bridge.onMessage(down["message"], true, FoxyBridge.ORIGIN) }
            assertEquals(down["push"], onMain { host.evaluated.last() })
            // and a send after it is refused before it leaves, in the gate's words
            onMain { bridge.onMessage("""{"action":"mintRequest","id":"m2","url":"https://mint.example.com/v1/info","method":"GET","w":2}""", true, FoxyBridge.ORIGIN) }
            assertEquals(listOf("m2", null, t["refusal"]), Json.parse("[" + host.evaluated.last().substringAfter("_scanResult(").removeSuffix(")") + "]"))
        } finally {
            w.shutdown()
            store.close()
        }
    }

    /** Replies by id and the store's pushes, in the order the page would hear them. */
    private fun said(): List<Map<String, String>> = host.evaluated.mapNotNull { js ->
        when {
            js.contains("._scanResult(") -> mapOf("reply" to (Json.parse("[" + js.substringAfter("_scanResult(").removeSuffix(")") + "]") as List<*>)[0] as String)
            js.startsWith("window.FoxyStore") -> mapOf("push" to js)
            else -> null
        }
    }
}
