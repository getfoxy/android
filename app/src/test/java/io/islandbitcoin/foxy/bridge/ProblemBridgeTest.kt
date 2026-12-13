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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * `problemReport` through the bridge (bridge/ProblemBridge.kt; iOS Foxy/Bridge/FoxyBridge+Problem.swift at fe25a351):
 * what goes where, on which circuit, and what the page is told: a report checked and sent only while Foxy is in front, a
 * lookup to /q with a watch bound to one case and held back while money moves or a card sheet is up, `replyEnd` stopping
 * the lookup in flight and closing its circuit, an answer sealed to /a with the M4 words. Nothing leaves the machine: the
 * post is the test's. Fails at 31e766e (problemReport was the contract's stub there, "Reports cannot be sent from this build.").
 */
class ProblemBridgeTest {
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
        worker = Executor { it.run() },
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
    private val report: String by lazy {
        Json.write(mapOf("v" to 1, "case" to code, "pow" to pow(code), "from" to "menu", "text" to "stuck", "rk" to HelpTeam.replyId(secret),
            "app" to mapOf("build" to "3"), "path" to emptyList<String>(), "answers" to emptyMap<String, Any?>(), "notes" to emptyList<String>(),
            "pasted" to null, "payment" to null, "journal" to null))
    }

    @Test
    fun infoAndFactsAreThePhonesFieldsAlone() {
        send("1", "op" to "info")
        assertEquals(Triple("1", "{\"build\":\"3\",\"ios\":\"16\",\"phone\":\"simulator\"}", null), reply("1"))
        send("2", "op" to "facts")
        assertEquals("{\"net\":\"wifi\"}", reply("2").second)
        send("3", "op" to "nonsense")
        assertEquals("Unknown problemReport step.", reply("3").third)
        assertTrue("nothing went", posts.isEmpty())
    }

    @Test
    fun aReportIsCheckedAndPostedToPOverTorOnACircuitOfItsOwn() {
        send("1", "op" to "send", "body" to report)
        val p = posts.single()
        assertEquals("http://$onion/p", p.url)
        assertEquals(report, String(p.body))
        assertTrue(p.circuit, Regex("^problem-[0-9a-f]{16}$").matches(p.circuit))
        assertEquals(60_000L, p.timeoutMs)
        assertEquals(30_000L, p.answerMs)
        p.done(OnionPost.Result.Done(204, ""))
        assertEquals(Triple("1", "204", null), reply("1"))
        // a second report: its own circuit
        send("2", "op" to "send", "body" to report)
        assertTrue(posts[1].circuit != p.circuit)
    }

    @Test
    fun aReportThatFailsTheCheckOrComesWhileAwayOrWithoutTorDoesNotGo() {
        send("1", "op" to "send", "body" to report.replace("\"text\":\"stuck\"", "\"text\":\"cashuBo2FteBtodHRwczovL21pbnQubWluaWJpdHM\""))
        assertEquals("This report could not be sent (secret).", reply("1").third)
        send("2", "op" to "send", "body" to "")
        assertEquals("This report could not be sent (empty).", reply("2").third)
        host.front = false
        send("3", "op" to "send", "body" to report)
        assertEquals(ProblemReports.REPORT_AWAY, reply("3").third)
        host.front = true
        torUp = false
        send("4", "op" to "send", "body" to report)
        assertEquals(io.islandbitcoin.foxy.network.Route.REFUSAL, reply("4").third)
        assertTrue(posts.isEmpty())
        // a beta batch under two minutes ago (none on Android, D5; the rule kept): the page waits and sends again
        torUp = true
        spacing.betaTried(System.currentTimeMillis() - 30_000)
        send("5", "op" to "send", "body" to report)
        assertTrue(reply("5").third!!, reply("5").third!!.startsWith("Not yet: "))
        destination = ""
        spacing.betaTried(0)
        send("6", "op" to "send", "body" to report)
        assertEquals("Reports cannot be sent from this build.", reply("6").third)
        assertTrue(posts.isEmpty())
    }

    @Test
    fun aLookupGoesToQAloneAndItsAnswerIsReadAfresh() {
        send("1", "op" to "reply", "key" to secret, "case" to code)
        val p = posts.single()
        assertEquals("http://$onion/q", p.url)
        assertTrue(p.circuit, Regex("^reply-[0-9a-f]{16}$").matches(p.circuit))
        @Suppress("UNCHECKED_CAST")
        val o = Json.parse(String(p.body)) as Map<String, String>
        assertEquals(setOf("k", "w"), o.keys)
        assertEquals(95, p.body.size)
        // a plain reply from a collector: dropped, the keys being pinned (H6); the day stays
        val answer = "{\"d\":\"2026-12-11\",\"p\":\"\",\"r\":\"hello\"}".let { it.replace("\"p\":\"\"", "\"p\":\"" + " ".repeat(4096 - it.length) + "\"") }
        p.done(OnionPost.Result.Done(200, answer))
        assertEquals(Triple("1", "{\"d\":\"2026-12-11\",\"r\":\"\"}", null), reply("1"))
        send("2", "op" to "reply", "key" to secret, "case" to code)
        posts[1].done(OnionPost.Result.Done(200, "{}"))
        assertEquals("Our server did not answer.", reply("2").third)
        send("3", "op" to "reply", "key" to "AB".repeat(32), "case" to code)
        assertEquals("That is not a case's key.", reply("3").third)
        send("4", "op" to "reply", "key" to secret, "case" to code)
        posts[2].done(OnionPost.Result.Failed(OnionPost.Failure.TimedOut))
        assertEquals("It did not answer in time.", reply("4").third)
        // within two minutes of a beta batch: not now
        spacing.betaTried(System.currentTimeMillis())
        send("5", "op" to "reply", "key" to secret, "case" to code)
        assertEquals("Not now: asked again later.", reply("5").third)
        assertEquals(3, posts.size)
    }

    @Test
    fun aWatchKeepsOneCircuitForOneCaseAndHoldsBackWhileMoneyMovesOrACardIsUp() {
        val w = "0123456789abcdef"
        send("1", "op" to "reply", "key" to secret, "case" to code, "watch" to w)
        assertEquals("reply-w-$w", posts.single().circuit)
        posts[0].done(OnionPost.Result.Done(200, " ".repeat(4096)))
        send("2", "op" to "reply", "key" to secret, "case" to code, "watch" to w)
        assertEquals("reply-w-$w", posts[1].circuit)
        posts[1].done(OnionPost.Result.Done(200, " ".repeat(4096)))
        // another case on the same watch: never
        send("3", "op" to "reply", "key" to secret, "case" to "FX-AB12CD", "watch" to w)
        assertEquals(ProblemReports.REPLY_WATCH_ENDED, reply("3").third)
        assertEquals(2, posts.size)
    }

    /** Review LOW-4: a watch's lookup not yet sent when money starts moving or a card sheet comes up is not sent. */
    @Test
    fun aWatchsLookupIsHeldBackWhileMoneyMovesOrACardSheetIsUp() {
        var money = false
        var card = false
        val answers = ArrayList<Triple<String, String?, String?>>()
        val direct = ProblemBridge(problemEnv, host, { id, text, error -> answers.add(Triple(id, text, error)) }, { money }, { card })
        val w = "00000000000000aa"
        money = true
        direct.handle("1", mapOf("op" to "reply", "key" to secret, "case" to code, "watch" to w))
        assertEquals(Triple("1", null, ProblemReports.REPLY_WATCH_ENDED), answers.last())
        money = false
        card = true
        direct.handle("2", mapOf("op" to "reply", "key" to secret, "case" to code, "watch" to w))
        assertEquals(Triple("2", null, ProblemReports.REPLY_WATCH_ENDED), answers.last())
        assertTrue("nothing went", posts.isEmpty())
        card = false
        direct.handle("3", mapOf("op" to "reply", "key" to secret, "case" to code, "watch" to w))
        assertEquals("reply-w-$w", posts.single().circuit)
        // and the hourly lookup (no watch) is not held to it, as on iOS
        money = true
        direct.handle("4", mapOf("op" to "reply", "key" to secret, "case" to code))
        assertEquals(2, posts.size)
    }

    /** Review L1 (p3): the collector's answer is read (HelpTeam.readAnswer, a signature check) on the worker, never on main. */
    @Test
    fun theAnswerIsReadOnTheWorker() {
        val queued = ArrayList<Runnable>()
        val env2 = ProblemEnvironment(isBeta = false, destination = { destination }, post = problemEnv.post, closeCircuits = {},
            info = { emptyMap() }, facts = { "{}" }, worker = Executor { queued.add(it) }, spacing = OnionSpacing(), watches = ReplyWatches())
        val answers = ArrayList<Triple<String, String?, String?>>()
        val direct = ProblemBridge(env2, host, { id, text, error -> answers.add(Triple(id, text, error)) }, { false }, { false })
        direct.handle("1", mapOf("op" to "reply", "key" to secret, "case" to code))
        queued.removeAt(0).run() // the proof of work
        posts.single().done(OnionPost.Result.Done(200, " ".repeat(4096)))
        assertTrue("nothing read on the posting thread", answers.isEmpty())
        assertEquals(1, queued.size)
        queued.removeAt(0).run()
        assertEquals(Triple("1", null, "Our server did not answer."), answers.single())
    }

    @Test
    fun replyEndStopsTheLookupInFlightAndClosesItsCircuit() {
        val w = "fedcba9876543210"
        send("1", "op" to "reply", "key" to secret, "case" to code, "watch" to w)
        val p = posts.single()
        send("2", "op" to "replyEnd", "watch" to w)
        assertTrue("the lookup in flight stopped", p.stopped)
        assertEquals(Triple("1", null, ProblemReports.REPLY_WATCH_ENDED), reply("1"))
        assertEquals(Triple("2", "ok", null), reply("2"))
        assertEquals(listOf("reply-w-$w"), closed)
        // nothing more on its name
        send("3", "op" to "reply", "key" to secret, "case" to code, "watch" to w)
        assertEquals(ProblemReports.REPLY_WATCH_ENDED, reply("3").third)
        assertEquals(1, posts.size)
        // a watch never begun: answered ok, nothing to close
        send("4", "op" to "replyEnd", "watch" to "1111111111111111")
        assertEquals("ok", reply("4").second)
        assertEquals(1, closed.size)
    }

    @Test
    fun anAnswerIsSealedToAAndATimeOutBeforeItWentSaysNothingWasSent() {
        val answer = "{\"case\":\"$code\",\"items\":{},\"ok\":false,\"req\":\"rq01\",\"v\":1}"
        send("1", "op" to "answer", "key" to secret, "case" to code, "body" to answer)
        val p = posts.single()
        assertEquals("http://$onion/a", p.url)
        assertTrue(p.circuit, Regex("^answer-[0-9a-f]{16}$").matches(p.circuit))
        @Suppress("UNCHECKED_CAST")
        val o = Json.parse(String(p.body)) as Map<String, String>
        assertEquals(setOf("k", "s", "w"), o.keys)
        assertTrue(!String(p.body).contains("rq01"))
        p.done(OnionPost.Result.Failed(OnionPost.Failure.TimedOut))
        assertEquals("It could not be reached in time. Nothing was sent.", reply("1").third)
        send("2", "op" to "answer", "key" to secret, "case" to code, "body" to answer)
        posts[1].done(OnionPost.Result.Failed(OnionPost.Failure.AnswerLost))
        assertEquals("It did not answer in time.", reply("2").third)
        send("3", "op" to "answer", "key" to secret, "case" to code, "body" to answer.replace("\"v\":1", "\"v\":true"))
        assertEquals("This answer could not be sent (shape).", reply("3").third)
        send("4", "op" to "answer", "key" to secret, "case" to "nope", "body" to answer)
        assertEquals("That is not a case's key.", reply("4").third)
        send("5", "op" to "answer", "key" to secret, "case" to code, "body" to answer)
        posts[2].done(OnionPost.Result.Done(204, ""))
        assertEquals("204", reply("5").second)
    }

    @Test
    fun aBuildThatMayNotSendSendsNothing() {
        assertTrue("every build may send while ALLOW_ON_APP_STORE (iOS's line)", ProblemReports.maySend(isBeta))
        assertNull(ProblemReports.replyLookup(secret, 1, isBeta = false, allowOnAppStore = false))
    }

    @Test
    fun problemReportIsServedNotStubbed() {
        assertTrue("problemReport" in FoxyBridge.P3_ACTIONS)
        send("1", "op" to "info")
        assertTrue(reply("1").second != null)
    }
}
