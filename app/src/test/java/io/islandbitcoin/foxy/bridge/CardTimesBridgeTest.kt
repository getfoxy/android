package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.flashcard.CardGate
import io.islandbitcoin.foxy.flashcard.CardLink
import io.islandbitcoin.foxy.flashcard.CardLinkError
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * `cardTimes` through the bridge (iOS b19/card-speed, FoxyBridge+Flashcard.swift `handleCardTimes`): a debug build sets
 * the link's measure at each cardBegin and answers the session's list once, then an empty one; a release build sets no
 * measure (nothing timed) and answers "off".
 */
class CardTimesBridgeTest {
    private class TimedLink : CardLink {
        override var onGone: (() -> Unit)? = null
        override var onProgress: ((String, String) -> Unit)? = null
        override var timed: ((ByteArray, ByteArray?, Double) -> Unit)? = null
        var found: ((CardLinkError?) -> Unit)? = null
        override fun begin(text: String, found: (CardLinkError?) -> Unit) { this.found = found }
        override fun again(text: String, found: (CardLinkError?) -> Unit) { this.found = found }
        override fun send(apdu: ByteArray, done: (ByteArray?, CardLinkError?) -> Unit) {
            val a = if ((apdu[1].toInt() and 0xff) == 0xA4) byteArrayOf(0x02, 0x03, 0x90.toByte(), 0x00) else byteArrayOf(0x90.toByte(), 0x00)
            timed?.invoke(apdu, a, 0.0123)
            done(a, null)
        }
        override fun say(text: String) {}
        override fun end(error: String?, text: String?) { onGone?.invoke() }
        override fun putAway() {}
        fun connect() = found!!.also { found = null }(null)
    }

    private val dir = TestSupport.tempDir("card-times")
    private val env = SeedEnvironment(
        savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null }, counters = CounterStore(dir),
        candidates = SeedCandidates(), wordlist = { TestSupport.wordlist }, generate = { TestSupport.MADE },
        migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
    )
    private var ids = 0

    private fun run(debug: Boolean): Triple<FakeHost, FoxyBridge, ArrayList<TimedLink>> {
        val host = FakeHost()
        val links = ArrayList<TimedLink>()
        host.cardLinks = { TimedLink().also { links.add(it) } }
        return Triple(host, FoxyBridge(host, { env }, Executor { it.run() }, isDebug = debug), links)
    }

    private fun ask(b: FoxyBridge, action: String, extra: Map<String, Any?> = emptyMap()): String {
        val id = "t" + ids++
        b.onMessage(Json.write(mapOf("action" to action, "id" to id) + extra), true, FoxyBridge.ORIGIN)
        return id
    }

    private fun reply(host: FakeHost, id: String): Pair<String?, String?>? = host.evaluated.filter { it.contains("._scanResult(") }.map { js ->
        @Suppress("UNCHECKED_CAST")
        Json.parse("[" + js.substringAfter("_scanResult(").removeSuffix(")") + "]") as List<String?>
    }.firstOrNull { it[0] == id }?.let { it[1] to it[2] }

    private fun aSession(host: FakeHost, b: FoxyBridge, links: List<TimedLink>) {
        ask(b, "cardBegin", mapOf("text" to "Tap."))
        links.last().connect()
        ask(b, "cardSend", mapOf("apdu" to "00a404000bf04341534855434152440100"))
        ask(b, "cardSend", mapOf("apdu" to "b040010004" + "abababab"))
        ask(b, "cardAgain", mapOf("text" to "Again."))
        links.last().connect()
    }

    @Test
    fun aDebugBuildAnswersEachCommandsTimeOnceAndNeverItsData() {
        val (host, b, links) = run(debug = true)
        aSession(host, b, links)
        val id = ask(b, "cardTimes")
        val (text, error) = reply(host, id)!!
        assertNull(error)
        assertEquals("{\"c\":[[164,4,\"9000\",12.3,\"work\"],[64,1,\"9000\",12.3,\"work\"]],\"looks\":1}", text)
        assertTrue("no PIN in it", !text!!.contains("abab"))
        // once: asked again, the list is begun again
        assertEquals("{\"c\":[],\"looks\":0}" to null, reply(host, ask(b, "cardTimes")))
        // a new session begins its own list
        aSession(host, b, links)
        ask(b, "cardBegin", mapOf("text" to "Tap."))
        links.last().connect()
        assertEquals("{\"c\":[],\"looks\":0}" to null, reply(host, ask(b, "cardTimes")))
    }

    @Test
    fun aReleaseBuildTimesNothingAndSaysOff() {
        val (host, b, links) = run(debug = false)
        aSession(host, b, links)
        assertTrue("no measure set on the link", links.all { it.timed == null })
        assertEquals(null to CardBridge.TIMES_OFF, reply(host, ask(b, "cardTimes")))
        assertTrue(CardGate.INSTRUCTIONS.isNotEmpty())
    }
}
