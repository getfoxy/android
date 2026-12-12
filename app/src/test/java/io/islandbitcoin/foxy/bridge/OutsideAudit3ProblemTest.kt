package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.debug.HelpTeam
import io.islandbitcoin.foxy.debug.OnionSpacing
import io.islandbitcoin.foxy.debug.ProblemReports
import io.islandbitcoin.foxy.debug.ReplyWatches
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import io.islandbitcoin.foxy.network.OnionPost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * Outside audit #3, Part B: AND-H3 (ProblemBridge's teardown, in-front checks and lookups kept by request; iOS dd1cdc61) and
 * M11's spacing claimed only right before a post Tor took. Every test here fails at 4fd3538 but `theAnswerIsCheckedOnTheWorker`'s
 * and `reportWithNoTorClaimsNoSpacing`'s halves noted there. Nothing leaves the machine: the post is the test's.
 */
class OutsideAudit3ProblemTest {
    private val host = FakeHost()
    private val dir = TestSupport.tempDir("problem")
    private val env = SeedEnvironment(
        savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null }, counters = CounterStore(dir),
        candidates = SeedCandidates(), wordlist = { TestSupport.wordlist }, generate = { TestSupport.MADE },
        migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
    )

    /** One post the bridge made: where, what, on which circuit, and how to answer it. */
    class Post(val url: String, val body: ByteArray, val circuit: String, val timeoutMs: Long, val answerMs: Long, val done: (OnionPost.Result) -> Unit) {
        var stopped = false
    }

    private val posts = ArrayList<Post>()
    private val closed = ArrayList<String>()
    private val spacing = OnionSpacing()
    private val watches = ReplyWatches()
    private var torUp = true
    private var holdWork = false
    private val held = ArrayList<Runnable>()
    private var isBeta = false
    private var destination = ProblemReports.BETA_DESTINATION
    private val onion = "x27dyh5ij5keg2vyp4nom7e3k4rxn62ne7tscxvw2qbsb7rikxbcjiid.onion"

    private val problemEnv = ProblemEnvironment(
        isBeta = false,
        destination = { destination },
        post = { url, body, circuit, timeoutMs, answerMs, done ->
            if (!torUp) {
                done(OnionPost.Result.Failed(OnionPost.Failure.NoTor))
                null
            } else {
                val p = Post(url, body, circuit, timeoutMs, answerMs, done)
                posts.add(p)
                stopHandle(p)
            }
        },
        closeCircuits = { closed.add(it) },
        info = { mapOf("build" to "3", "ios" to "16", "phone" to "simulator") },
        facts = { "{\"net\":\"wifi\"}" },
        worker = Executor { if (holdWork) held.add(it) else it.run() },
        spacing = spacing,
        watches = watches,
    )

    /** The post's handle: stopping it is noted. */
    private fun stopHandle(p: Post): OnionPost.Handle = OnionPost.Handle { p.stopped = true }

    private val bridge = FoxyBridge(host, { env }, Executor { it.run() }, isDebug = false, problemEnvironment = problemEnv)

    private fun send(id: String, vararg pairs: Pair<String, Any?>) =
        bridge.onMessage(TestSupport.write(mapOf("action" to "problemReport", "id" to id, *pairs)), true, FoxyBridge.ORIGIN)

    private fun replies(): List<Triple<String?, String?, String?>> = host.evaluated.filter { it.contains("._scanResult(") }.map { js ->
        val args = js.substringAfter("_scanResult(").removeSuffix(")")
        @Suppress("UNCHECKED_CAST")
        val list = Json.parse("[$args]") as List<String?>
        Triple(list[0], list[1], list[2])
    }

    private fun reply(id: String) = replies().last { it.first == id }

    private fun pow(code: String): String {
        var n = 0
        while (!ProblemReports.powHolds(code, n.toString())) n++
        return n.toString()
    }

    private val code = "FX-7K3Q9M"
    private val secret = "ab".repeat(32)
    // ---- AND-H3 (a): the page gone / reloaded / Foxy put away ends every reply watch (iOS dd1cdc61 endReplyWatch(nil))
    private fun watchInFlight(w: String): Post {
        send("1", "op" to "reply", "key" to secret, "case" to code, "watch" to w)
        return posts.last()
    }

    @Test
    fun h3_pageGoneEndsEveryReplyWatch() {
        val w = "0123456789abcdef"
        val p = watchInFlight(w)
        bridge.pageGone()
        assertTrue("lookup in flight stopped at pageGone", p.stopped)
        assertEquals(listOf("reply-w-$w"), closed)
    }

    @Test
    fun h3_pageStartedEndsEveryReplyWatch() {
        val w = "0123456789abcdee"
        val p = watchInFlight(w)
        bridge.pageStarted()
        assertTrue("lookup in flight stopped at a reload", p.stopped)
        assertEquals(listOf("reply-w-$w"), closed)
    }

    @Test
    fun h3_letGoEndsEveryReplyWatch() {
        val w = "0123456789abcded"
        val p = watchInFlight(w)
        bridge.letGo()
        assertTrue("lookup in flight stopped when Foxy is put away", p.stopped)
        assertEquals(listOf("reply-w-$w"), closed)
    }

    // ---- AND-H3 (b): reply and answer go only while Foxy is in front
    @Test
    fun h3_replyNotPostedWhileAway() {
        host.front = false
        send("1", "op" to "reply", "key" to secret, "case" to code)
        assertTrue("a lookup went while Foxy was away", posts.isEmpty())
    }

    @Test
    fun h3_answerNotPostedWhileAway() {
        host.front = false
        val answer = "{\"case\":\"$code\",\"items\":{},\"ok\":false,\"req\":\"rq01\",\"v\":1}"
        send("1", "op" to "answer", "key" to secret, "case" to code, "body" to answer)
        assertTrue("an answer went while Foxy was away", posts.isEmpty())
    }

    // ---- AND-H3 (c): two lookups of one watch in flight: replyEnd stops both (iOS dd1cdc61, Medium #5a)
    @Test
    fun h3_twoLookupsOfOneWatchAreBothStopped() {
        val w = "00000000000000ab"
        send("1", "op" to "reply", "key" to secret, "case" to code, "watch" to w)
        send("2", "op" to "reply", "key" to secret, "case" to code, "watch" to w)
        assertEquals(2, posts.size)
        send("3", "op" to "replyEnd", "watch" to w)
        assertTrue("the second stopped", posts[1].stopped)
        assertTrue("the first stopped too (was overwritten in replyInFlight)", posts[0].stopped)
        assertEquals(ProblemReports.REPLY_WATCH_ENDED, reply("1").third)
    }

    // ---- MEDIUM 11: the spacing is claimed only right before the post (iOS dd1cdc61, Medium #5b)
    @Test
    fun m11_aLookupHeldBackClaimsNoSpacing() {
        val direct = ProblemBridge(problemEnv, host, { _, _, _ -> }, { true }, { false })
        direct.handle("1", mapOf("op" to "reply", "key" to secret, "case" to code, "watch" to "00000000000000ac"))
        assertTrue(posts.isEmpty())
        assertEquals("a lookup that never went holds a beta batch back", 0.0, spacing.betaWait(), 0.0)
    }

    @Test
    fun m11_aLookupWithNoTorClaimsNoSpacing() {
        torUp = false
        send("1", "op" to "reply", "key" to secret, "case" to code)
        assertEquals("a lookup Tor never took holds a beta batch back", 0.0, spacing.betaWait(), 0.0)
    }

    // ---- AND-H3: letGo tells the page its lookups ended; the page gone tells no one
    @Test
    fun h3_letGoTellsThePageItsLookupEnded() {
        watchInFlight("0123456789abcdec")
        bridge.letGo()
        assertEquals(ProblemReports.REPLY_WATCH_ENDED, reply("1").third)
    }

    @Test
    fun h3_anEndedWatchIsNeverAskedOnAgain() {
        val w = "0123456789abcdeb"
        watchInFlight(w)
        bridge.pageGone()
        send("2", "op" to "reply", "key" to secret, "case" to code, "watch" to w)
        assertEquals(1, posts.size)
        assertEquals(ProblemReports.REPLY_WATCH_ENDED, reply("2").third)
    }

    @Test
    fun h3_eachAnswerClearsOnlyItsOwnLookup() {
        val w = "00000000000000ad"
        send("1", "op" to "reply", "key" to secret, "case" to code, "watch" to w)
        send("2", "op" to "reply", "key" to secret, "case" to code, "watch" to w)
        posts[0].done(OnionPost.Result.Failed(OnionPost.Failure.NoTor))
        send("3", "op" to "replyEnd", "watch" to w)
        assertTrue("the second, still in flight, stopped", posts[1].stopped)
        assertEquals(ProblemReports.REPLY_WATCH_ENDED, reply("2").third)
        assertEquals(OnionPost.Failure.NoTor.serviceText, reply("1").third)
    }

    @Test
    fun h3_endAllEndsEveryWatch() {
        val w = ReplyWatches()
        val a = "0123456789abcdef"
        val b = "fedcba9876543210"
        assertEquals(ReplyWatches.circuitName(a), w.circuit(a, code))
        assertEquals(ReplyWatches.circuitName(b), w.circuit(b, "FX-5N8R2W"))
        assertEquals(setOf(ReplyWatches.circuitName(a), ReplyWatches.circuitName(b)), w.endAll().toSet())
        assertFalse(w.mayPost(a, moneyOut = false, cardUp = false))
        assertNull("an ended watch is never asked on again", w.circuit(b, "FX-5N8R2W"))
        assertEquals(emptyList<String>(), w.endAll())
    }

    // ---- MEDIUM 11: an answer or a report Tor never took holds no beta batch back
    @Test
    fun m11_anAnswerWithNoTorClaimsNoSpacing() {
        torUp = false
        val answer = "{\"case\":\"$code\",\"items\":{},\"ok\":false,\"req\":\"rq01\",\"v\":1}"
        send("1", "op" to "answer", "key" to secret, "case" to code, "body" to answer)
        assertEquals(0.0, spacing.betaWait(), 0.0)
    }

    @Test
    fun m11_aReportWithNoTorClaimsNoSpacing() {
        torUp = false
        var n = 0
        while (!ProblemReports.powHolds(code, n.toString())) n++
        val report = Json.write(sortedMapOf("case" to code, "from" to "menu", "pow" to n.toString(), "rk" to secret, "text" to "x", "v" to 1))
        send("1", "op" to "send", "body" to report)
        assertEquals(OnionPost.Failure.NoTor.serviceText, reply("1").third)
        assertEquals(0.0, spacing.betaWait(), 0.0)
    }

    @Test
    fun m11_aLookupTorTookIsStillClaimed() {
        send("1", "op" to "reply", "key" to secret, "case" to code)
        assertEquals(1, posts.size)
        assertTrue("a lookup that went holds a batch back its two minutes", spacing.betaWait() > 0)
    }

    // ---- LOW: the answer's check runs on the worker, never on the main thread
    @Test
    fun low_theAnswerIsCheckedOnTheWorker() {
        holdWork = true
        val tooBig = "{\"case\":\"$code\",\"items\":{\"n\":\"${"a".repeat(70_000)}\"},\"ok\":false,\"req\":\"rq01\",\"v\":1}"
        send("1", "op" to "answer", "key" to secret, "case" to code, "body" to tooBig)
        assertTrue("nothing answered before the worker ran", replies().none { it.first == "1" })
        held.forEach { it.run() }
        assertTrue(reply("1").third!!.startsWith("This answer could not be sent"))
    }
}
