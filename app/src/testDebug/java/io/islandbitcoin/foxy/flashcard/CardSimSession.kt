package io.islandbitcoin.foxy.flashcard

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.FoxyBridge
import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.NUT13
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executor

/**
 * The bridge as the page posts to it, CardGate and the debug build's SimCardLink,
 * for [CardSimEndToEndTest]: a card on a loopback port behind the line protocol
 * of cashucard's tools/cardsim (CardServer), the applet itself in jCardSim.
 *
 * Run by tools/cardsim-test.sh, which builds the simulator at tools/cardsim.PIN,
 * starts it, and passes its port as `-Pfoxy.cardsimPort`; a test that needs it
 * ([newCard]) is skipped when no port is given (a plain `testDebugUnitTest`).
 * The commands are the page's, as 08a-flashcard.js builds them (`cardCommand`).
 */
abstract class CardSimSession {
    protected val port: Int? = System.getProperty("foxy.cardsimPort")?.toIntOrNull()
    protected val main = PumpedMain()
    protected val host = FakeHost()
    private val dir = TestSupport.tempDir("cardsim")
    private val env = SeedEnvironment(
        savedSeed = { SeedVault.SecretsSeed.Found(NUT13.seed(TestSupport.ABANDON_ABOUT)) },
        seedPresent = { true },
        write = { null },
        counters = CounterStore(dir),
        candidates = SeedCandidates(),
        wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE },
        migrationWindowOpen = { false },
        closeMigrationWindow = {},
        flags = Flags(dir),
    )
    protected val bridge = FoxyBridge(host, { env }, Executor { it.run() }, isDebug = true, cardOwnerExecutor = Executor { it.run() })
    private var ids = 0

    /** A card out of its packet, on the simulator's reader. */
    protected fun newCard() {
        assumeTrue("no card simulator: run tools/cardsim-test.sh", port != null)
        host.cardLinks = { SimCardLink(main, listOf(port!!)) }
        assertEquals("ok", ctl("new"))
    }

    /**
     * The sheet is taken down whatever the test did. The simulator serves one connection at a time, so a test that
     * failed with its sheet up left its card connected, and the next test's [ctl] waited for an answer until it timed out.
     */
    @After
    fun theSheetIsTakenDown() {
        bridge.pageGone()
    }

    /** One line to the simulator's control (CardServer `ctl`), between sessions: it serves one connection at a time. */
    protected fun ctl(word: String): String {
        Socket().use { s ->
            s.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port!!), 2_000)
            s.soTimeout = 20_000
            s.getOutputStream().write("ctl $word\n".toByteArray(StandardCharsets.US_ASCII))
            return BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII)).readLine().trim()
        }
    }

    protected fun post(action: String, extra: Map<String, Any?> = emptyMap()): String {
        val id = "e" + ids++
        bridge.onMessage(Json.write(mapOf("action" to action, "id" to id) + extra), true, FoxyBridge.ORIGIN)
        return id
    }

    protected fun reply(id: String): Pair<String?, String?>? = host.evaluated.filter { it.contains("._scanResult(") }.map { js ->
        @Suppress("UNCHECKED_CAST")
        val list = Json.parse("[" + js.substringAfter("_scanResult(").removeSuffix(")") + "]") as List<String?>
        Triple(list[0], list[1], list[2])
    }.firstOrNull { it.first == id }?.let { it.second to it.third }

    /** Ask, and wait for the answer on the main thread. */
    protected fun ask(action: String, extra: Map<String, Any?> = emptyMap()): Pair<String?, String?> {
        val id = post(action, extra)
        main.pump("$action answered") { reply(id) != null }
        return reply(id)!!
    }

    protected fun pushes(): List<String> = host.evaluated.filter { it.contains("._card(") }.map { js ->
        @Suppress("UNCHECKED_CAST")
        val o = Json.parse(js.substringAfter("._card(").removeSuffix(")")) as Map<String, Any?>
        "${o["stage"]}: ${o["text"]}"
    }

    /** A command to the card; its answer's data, after the 9000 it must end with. */
    protected fun card(apdu: String, what: String): String {
        val (text, error) = ask("cardSend", mapOf("apdu" to apdu))
        assertEquals("$what: no error", null, error)
        assertTrue("$what answered $text", text!!.endsWith("9000"))
        return text.dropLast(4)
    }

    protected fun sw(apdu: String): String {
        val (text, error) = ask("cardSend", mapOf("apdu" to apdu))
        assertEquals(null, error)
        return text!!.takeLast(4)
    }

    /** As 08a-flashcard.js `cardCommand`: class B0, the instruction, P1, P2, the data with its length, the length expected back. */
    protected fun command(ins: String, p1: Int, data: String, le: Int?, p2: Int = 0): String =
        "b0" + ins + "%02x".format(p1) + "%02x".format(p2) + (if (data.isEmpty()) "" else "%02x".format(data.length / 2) + data) +
            (if (le == null) "" else "%02x".format(le))

    /** An answer that is an object (`{"sig": …}`), read. */
    protected fun answer(action: String, extra: Map<String, Any?>): Map<String, Any?> {
        val (text, error) = ask(action, extra)
        assertEquals(action, null, error)
        @Suppress("UNCHECKED_CAST")
        return Json.parse(text!!) as Map<String, Any?>
    }

    protected fun u32(n: Long) = "%08x".format(n)
}
