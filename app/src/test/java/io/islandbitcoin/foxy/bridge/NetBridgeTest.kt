package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.network.HostApprovals
import io.islandbitcoin.foxy.network.Route
import io.islandbitcoin.foxy.network.RouteAnswer
import io.islandbitcoin.foxy.network.RouteRequest
import io.islandbitcoin.foxy.keychain.TextStore
import io.islandbitcoin.foxy.tor.Snapshot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * The seven P2 actions against a fake Tor and a fake route: mintRequest's
 * checks in iOS's order, the headers it passes, its one retry, the money it
 * counts; CONTINUE WITHOUT TOR (S11); the price walk; the chart; and the rest.
 */
class NetBridgeTest {
    class Sent(val request: RouteRequest, val circuit: String, val done: (RouteAnswer) -> Unit)

    private val host = FakeHost()
    private val screen = PromptQueueTest.Screen()
    private val prompts = PromptQueue(screen.show)
    private val sent = mutableListOf<Sent>()
    private val routes = mutableListOf<String>()
    private val cancelled = mutableListOf<RouteRequest>()
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private var tor = false
    private var unprotected = false
    private var restarts = mutableListOf<String>()
    private var routeOpen = true
    /** Route as in "continue without Tor": an .onion is refused, a clear host is sent. */
    private var refuseOnions = false
    private val approvals = HostApprovals(TextStore.Memory(), TextStore.Memory(), prompts)
    private val env = NetEnvironment(
        torRunning = { tor },
        bridged = { false },
        snapshot = { Snapshot.noTor(unprotected = unprotected) },
        restartTor = { restarts.add(it) },
        unprotected = { unprotected },
        setUnprotected = { unprotected = it },
        available = { tor || unprotected },
        approvals = approvals,
        prompts = prompts,
        send = { r, c, d ->
            if (!routeOpen || (refuseOnions && r.url.host.endsWith(".onion"))) {
                null
            } else {
                sent.add(Sent(r, c, d))
                // the way Route.start would carry it at this moment: Tor whenever it runs, else the person's open connection
                routes.add(if (tor) "tor" else if (unprotected && !r.torOnly) "open" else "none")
                val cancel: () -> Unit = { cancelled.add(r) }
                cancel
            }
        },
        after = { ms, r -> timers.add(ms to r) },
        nowSeconds = { 1_790_000_000 },
    )
    private val net = NetBridge(env, host) { id, text, error -> replies.add(Triple(id, text, error)) }
    private val replies = mutableListOf<Triple<String, String?, String?>>()

    @After
    fun reset() {
        Route.unprotected = false
    }

    private fun mint(id: String, json: String) = net.handle("mintRequest", id, body(json))
    private fun body(json: String): Map<String, Any?> = io.islandbitcoin.foxy.TestSupport.body(json)

    @Test
    fun mintRequestChecksInIOSOrder() {
        // 1. the URL parses
        mint("a", """{"url":"not a url"}""")
        // 2. urlProblem
        mint("b", """{"url":"http://mint.example.com/v1/keys"}""")
        mint("c", """{"url":"https://192.168.1.1/v1/keys"}""")
        // 3. GET or POST, before the route
        mint("d", """{"url":"https://mint.minibits.cash/v1/keys","method":"PUT"}""")
        // 4. the route
        mint("e", """{"url":"https://mint.minibits.cash/v1/keys","method":"GET"}""")
        // 5. an unknown host, with no route: refused before any dialog
        mint("f", """{"url":"https://mint.unknown.example/v1/keys"}""")
        assertEquals(
            listOf(
                Triple("a", null, Route.NOT_A_MINT), Triple("b", null, Route.NOT_A_MINT), Triple("c", null, Route.NOT_A_MINT),
                Triple("d", null, NetBridge.NOT_A_REQUEST), Triple("e", null, Route.REFUSAL), Triple("f", null, Route.REFUSAL),
            ),
            replies,
        )
        assertTrue("no dialog was shown", screen.shown.isEmpty())
        assertTrue("nothing was sent", sent.isEmpty())
    }

    @Test
    fun anUnknownHostIsAskedAboutAndADontAllowSendsNothing() {
        tor = true
        mint("n", """{"url":"https://mint.new.example/v1/info"}""")
        assertEquals(listOf(HostApprovals.title("mint.new.example")), screen.shown)
        assertTrue(sent.isEmpty())
        screen.tap(HostApprovals.title("mint.new.example"), false)
        assertEquals(listOf(Triple("n", null, "You did not allow Foxy to contact mint.new.example.")), replies)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun anAllowedHostIsSentOnTheLabelledCircuitWithOnlyTheTwoHeaders() {
        tor = true
        mint("y", """{"url":"https://mint.new.example/v1/swap","method":"post","circuit":"0123456789abcdef","body":"{\"inputs\":[]}",
            "headers":{"Content-Type":"application/json","Accept":"application/json","Cookie":"x=1","User-Agent":"Foxy/1","X-Who":"me"}}""")
        screen.tap(HostApprovals.title("mint.new.example"), true)
        val s = sent.single()
        assertEquals("0123456789abcdef", s.circuit)
        assertEquals("POST", s.request.method)
        assertEquals(mapOf("Content-Type" to "application/json", "Accept" to "application/json"), s.request.headers)
        assertEquals("{\"inputs\":[]}", String(s.request.body!!))
        assertEquals("a swap is money in flight", setOf("y"), net.moneyInFlight)
        s.done(RouteAnswer.Done(200, "{\"signatures\":[]}".toByteArray(), s.request.url))
        assertEquals(Triple("y", "200\n{\"signatures\":[]}", null), replies.single())
    }

    /** Build 31: `clock` puts the mint's `Date` after the status as unix seconds; without it, or with no date that reads, the plain status. */
    @Test
    fun aClockAskedCarriesTheMintsDateAfterTheStatus() {
        tor = true
        mint("c", """{"url":"https://mint.new.example/v1/keys","circuit":"0123456789abcdef","clock":true,"warm":"twin"}""")
        screen.tap(HostApprovals.title("mint.new.example"), true)
        sent.single().let { it.done(RouteAnswer.Done(200, "{}".toByteArray(), it.request.url, "Sun, 06 Nov 1994 08:49:37 GMT")) }
        assertEquals(Triple("c", "200 784111777\n{}", null), replies.last())
        // no Date header: the plain status
        mint("d", """{"url":"https://mint.new.example/v1/keys","clock":true}""")
        sent.last().let { it.done(RouteAnswer.Done(200, "{}".toByteArray(), it.request.url)) }
        assertEquals(Triple("d", "200\n{}", null), replies.last())
        // a date that does not read: the plain status
        mint("e", """{"url":"https://mint.new.example/v1/keys","clock":true}""")
        sent.last().let { it.done(RouteAnswer.Done(200, "{}".toByteArray(), it.request.url, "yesterday")) }
        assertEquals(Triple("e", "200\n{}", null), replies.last())
        // not asked: never added, whatever the mint sent
        mint("f", """{"url":"https://mint.new.example/v1/keys","clock":false}""")
        sent.last().let { it.done(RouteAnswer.Done(200, "{}".toByteArray(), it.request.url, "Sun, 06 Nov 1994 08:49:37 GMT")) }
        assertEquals(Triple("f", "200\n{}", null), replies.last())
    }

    @Test
    fun httpDateReadsOnlyAnImfFixdate() {
        assertEquals(784111777L, NetBridge.httpDate("Sun, 06 Nov 1994 08:49:37 GMT"))
        for (bad in listOf(null, "", "06 Nov 1994", "Sun, 06 Nov 1994 08:49:37 GMT" + " ".repeat(40), "Thu, 01 Jan 1970 00:00:00 GMT")) {
            assertNull(bad, NetBridge.httpDate(bad))
        }
    }

    @Test
    fun aBodyWithNoTypeIsJsonAndAnUnlabelledRequestGetsACircuitOfItsOwn() {
        tor = true
        mint("j", """{"url":"https://testnut.cashu.space/v1/mint/quote/bolt11","method":"POST","body":"{}"}""")
        mint("k", """{"url":"https://testnut.cashu.space/v1/keys"}""")
        assertEquals(mapOf("Content-Type" to "application/json"), sent[0].request.headers)
        assertEquals(32, sent[0].circuit.length)
        assertTrue(sent[0].circuit != sent[1].circuit)
        assertNull("a GET carries no body", sent[1].request.body)
        assertTrue("a quote is not money in flight", net.moneyInFlight.isEmpty())
    }

    @Test
    fun onlyAHandshakeFailureIsSentAgainAndOnlyOnce() {
        tor = true
        mint("r", """{"url":"https://testnut.cashu.space/v1/melt/bolt11","method":"POST","body":"{}"}""")
        val first = sent.single()
        first.done(RouteAnswer.Failed(IOException("refused"), beforeRequest = true, dialled = 9050))
        assertTrue("nothing sent yet: after 0.4 s", sent.size == 1)
        assertEquals(NetBridge.RETRY_AFTER_MS, timers.single().first)
        timers.single().second()
        assertEquals(2, sent.size)
        // (a request the page sent with no circuit of its own is asked again on a fresh one: REL-CONN-54, MintRequestRetryTest)
        assertTrue("the same request, on a fresh circuit", sent[1].request === first.request && sent[1].circuit != first.circuit)
        sent[1].done(RouteAnswer.Failed(IOException("refused"), beforeRequest = true, dialled = 9051))
        assertEquals(1, timers.size)
        assertEquals(Triple("r", null, "Foxy's private connection was rebuilt mid-request. Try again."), replies.single())
    }

    @Test
    fun twoHandshakeFailuresOnTheSamePortAreNotARebuiltTor() {
        tor = true
        mint("q", """{"url":"https://testnut.cashu.space/v1/keys"}""")
        sent.single().done(RouteAnswer.Failed(IOException("refused"), beforeRequest = true, dialled = 9050))
        timers.single().second()
        sent[1].done(RouteAnswer.Failed(IOException("refused"), beforeRequest = true, dialled = 9050))
        assertEquals("the same listener refused twice: Tor is not there", Triple("q", null, Route.REFUSAL), replies.single())
    }

    @Test
    fun aRetryOnPortNineIsNotARebuiltTor() {
        tor = true
        mint("p", """{"url":"https://testnut.cashu.space/v1/keys"}""")
        sent.single().done(RouteAnswer.Failed(IOException("refused"), beforeRequest = true, dialled = 9050))
        timers.single().second()
        // Tor's port became unknown between the tries: the retry dialled the dead port
        sent[1].done(RouteAnswer.Failed(IOException("refused"), beforeRequest = true, dialled = 9))
        assertEquals(Triple("p", null, Route.REFUSAL), replies.single())
    }

    @Test
    fun torRefusingTheStreamIsSaidAsTorsRefusal() {
        tor = true
        mint("u", """{"url":"https://testnut.cashu.space/v1/keys"}""")
        sent.single().done(RouteAnswer.Failed(io.islandbitcoin.foxy.network.Socks5Failure("Tor could not open the stream", 9050, code = 4), beforeRequest = true, dialled = 9050))
        timers.single().second()
        sent[1].done(RouteAnswer.Failed(io.islandbitcoin.foxy.network.Socks5Failure("Tor could not open the stream", 9050, code = 4), beforeRequest = true, dialled = 9050))
        assertEquals(Triple("u", null, "testnut.cashu.space could not be asked over Tor: host unreachable"), replies.single())
    }

    @Test
    fun aFailureAfterTheRequestLeftIsNeverSentAgain() {
        tor = true
        mint("s", """{"url":"https://testnut.cashu.space/v1/swap","method":"POST","body":"{}"}""")
        sent.single().done(RouteAnswer.Failed(java.net.SocketTimeoutException("timeout"), beforeRequest = false, dialled = 9050))
        assertTrue(timers.isEmpty())
        assertEquals(1, sent.size)
        assertEquals(Triple("s", null, "The request timed out."), replies.single())
    }

    @Test
    fun aTooLargeAnswerAndAnOnionFailureAreSaidPlainly() {
        tor = true
        mint("t", """{"url":"https://testnut.cashu.space/v1/keys"}""")
        sent.last().done(RouteAnswer.TooLarge)
        mint("o", """{"url":"http://mempoolhqx4isw62xs7abwphsq7ldayuidyx2v2oethdhhj6mlo2r6ad.onion/api/blocks/tip/hash"}""")
        sent.last().done(RouteAnswer.Failed(IOException("x"), beforeRequest = false, dialled = 9050))
        assertEquals(Triple("t", null, "The answer from testnut.cashu.space was too large."), replies[0])
        assertEquals(
            Triple("o", null, "mempoolhqx4isw62xs7abwphsq7ldayuidyx2v2oethdhhj6mlo2r6ad.onion could not be asked over Tor: The network connection was lost."),
            replies[1],
        )
    }

    @Test
    fun theRouteGoingAwayBetweenTheChecksAndTheSendIsTheRefusal() {
        tor = true
        routeOpen = false
        mint("g", """{"url":"https://testnut.cashu.space/v1/keys"}""")
        assertEquals(Triple("g", null, Route.REFUSAL), replies.single())
    }

    @Test
    fun theMethodsAndTheMoneyTable() {
        assertEquals("GET", NetBridge.mintMethod(emptyMap()))
        assertEquals("POST", NetBridge.mintMethod(mapOf("method" to "post")))
        for (m in listOf("PUT", "DELETE", "HEAD", "OPTIONS", "PATCH")) assertNull(m, NetBridge.mintMethod(mapOf("method" to m)))
        assertNull(NetBridge.mintMethod(mapOf("method" to 5.0)).let { if (it == "GET") null else it })
        for (yes in listOf("/v1/swap", "/v1/restore", "/v1/melt/bolt11", "/v1/mint/bolt11", "/Bitcoin/v1/swap")) {
            assertTrue(yes, NetBridge.movesMoney("POST", yes))
        }
        for (no in listOf("/v1/melt/quote/bolt11", "/v1/mint/quote/bolt11", "/v1/checkstate", "/v1/keys", "/v1/info")) {
            assertFalse(no, NetBridge.movesMoney("POST", no))
        }
        assertFalse("a GET moves nothing", NetBridge.movesMoney("GET", "/v1/swap"))
    }

    // MARK: CONTINUE WITHOUT TOR (S11)

    @Test
    fun turningItOnNeedsAYesInTheDialog() {
        net.handle("unprotected", "u1", body("""{"on":true}"""))
        assertEquals(listOf("Continue without Tor?"), screen.shown)
        assertTrue(replies.isEmpty())
        screen.tap("Continue without Tor?", false)
        assertFalse(unprotected)
        assertEquals("u1", replies.single().first)
        assertTrue("answered with the snapshot", replies.single().second!!.contains("\"unprotected\":false"))
        net.handle("unprotected", "u2", body("""{"on":true}"""))
        screen.tap("Continue without Tor?", true)
        assertTrue(unprotected)
        assertTrue(replies.last().second!!.contains("\"unprotected\":true"))
        assertTrue("pushed to the page", host.evaluated.any { it.contains("_privacy(") && it.contains("\"unprotected\":true") })
    }

    @Test
    fun turningItOffNeedsNothingAndAskWhileTorRunsIsIgnored() {
        unprotected = true
        net.handle("unprotected", "u3", body("""{"on":false}"""))
        assertFalse(unprotected)
        assertTrue(screen.shown.isEmpty())
        tor = true
        net.handle("unprotected", "u4", body("""{"on":true}"""))
        assertTrue("no dialog while Tor runs", screen.shown.isEmpty())
        assertFalse(unprotected)
        assertEquals(2, replies.size)
    }

    @Test
    fun aSecondAskWhileTheDialogIsUpIsANo() {
        net.handle("unprotected", "u5", body("""{"on":true}"""))
        net.handle("unprotected", "u6", body("""{"on":true}"""))
        assertEquals(1, screen.shown.size)
        assertEquals("u6", replies.single().first)
    }

    @Test
    fun torConnectingWhileTheDialogIsUpMakesAYesANo() {
        net.handle("unprotected", "u7", body("""{"on":true}"""))
        tor = true
        screen.tap("Continue without Tor?", true)
        assertFalse("Tor carries it now: no open connection", unprotected)
    }

    // MARK: the rest

    @Test
    fun privacyTorRetryAndHostsKnown() {
        net.handle("privacy", "p", emptyMap())
        net.handle("torRetry", "q", emptyMap())
        net.handle("hostsKnown", "h", body("""{"hosts":["mint.coinos.io",5,"getalby.com"]}"""))
        assertEquals(Snapshot.noTor(), replies[0].second)
        assertEquals(listOf("the person asked"), restarts)
        assertEquals(Snapshot.noTor(), replies[1].second)
        assertEquals(Triple("h", "ok", null), replies[2])
        assertTrue(approvals.isApproved("mint.coinos.io"))
    }

    @Test
    fun thePriceIsRefusedWithNoRoute() {
        net.handle("price", "x", emptyMap())
        assertEquals(Triple("x", "", Route.REFUSAL), replies.single())
        net.handle("candles", "c", emptyMap())
        assertEquals(Triple("c", "", Route.REFUSAL), replies.last())
    }

    @Test
    fun thePriceWalksTwoAtATimeFromTheOnionAndTheFirstAnswerWins() {
        tor = true
        net.handle("price", "p", emptyMap())
        assertEquals(listOf("mempoolhqx4isw62xs7abwphsq7ldayuidyx2v2oethdhhj6mlo2r6ad.onion", "api.kraken.com"), sent.map { it.request.url.host })
        assertEquals(NetBridge.PRICE_CIRCUIT, sent[0].circuit)
        assertEquals(10_000, sent[0].request.timeoutMs)
        assertEquals(4_000, sent[1].request.timeoutMs)
        sent[0].done(RouteAnswer.Failed(IOException("no"), false, 0))
        assertEquals("the third starts as one fails", "www.bitstamp.net", sent[2].request.url.host)
        sent[1].done(RouteAnswer.Done(200, """{"result":{"XXBTZUSD":{"c":["65000.5","0.1"]}}}""".toByteArray(), sent[1].request.url))
        assertEquals(Triple("p", "65000.5", null), replies.single())
        assertEquals("the source still asking is called off", listOf(sent[2].request), cancelled)
    }

    /**
     * iOS d149cb04 (9ada0268, outside audit #2 low): the walk follows no redirect, as Flash's ask follows none: a price comes
     * from the host asked, and a redirect is no price. Every source of the walk and of a `source` ask by name. Fails at
     * 4fd3538: the walk's requests followed redirects.
     */
    @Test
    fun thePriceWalkFollowsNoRedirect() {
        tor = true
        net.handle("price", "p", body("""{"agree":true}"""))
        var i = 0
        while (i < sent.size) {
            sent[i].done(RouteAnswer.Done(503, ByteArray(0), sent[i].request.url))
            i++
        }
        assertEquals(6, sent.size)
        net.handle("price", "m", body("""{"source":"mempool"}"""))
        net.handle("price", "k", body("""{"source":"kraken"}"""))
        assertEquals(8, sent.size)
        sent.forEach { assertFalse("no redirect followed: " + it.request.url.host, it.request.followRedirects) }
    }

    /** FOXY-MED-87, REL-CONN-10: with Tor off, the onion source is skipped and the clear sources still give the price. */
    @Test
    fun withTorOffTheOnionSourceIsSkippedAndTheClearOnesAnswer() {
        unprotected = true
        refuseOnions = true
        net.handle("price", "p", emptyMap())
        assertEquals(listOf("api.kraken.com", "www.bitstamp.net"), sent.map { it.request.url.host })
        sent[0].done(RouteAnswer.Done(200, """{"result":{"XXBTZUSD":{"c":["65000.5","0.1"]}}}""".toByteArray(), sent[0].request.url))
        assertEquals(Triple("p", "65000.5", null), replies.single())
    }

    @Test
    fun aWalkWhoseEverySourceIsRefusedSaysRoutesWords() {
        unprotected = true
        routeOpen = false
        net.handle("price", "p", emptyMap())
        assertTrue(sent.isEmpty())
        assertEquals(Triple("p", "", Route.REFUSAL), replies.single())
    }

    @Test
    fun aDollarPaymentNeedsTwoSourcesWithinTwoPercent() {
        tor = true
        net.handle("price", "p", body("""{"agree":true}"""))
        sent[0].done(RouteAnswer.Done(200, """{"USD":60000}""".toByteArray(), sent[0].request.url))
        assertTrue(replies.isEmpty())
        sent[1].done(RouteAnswer.Done(200, """{"result":{"X":{"c":["66000"]}}}""".toByteArray(), sent[1].request.url))
        assertTrue("10% apart: not yet", replies.isEmpty())
        sent[2].done(RouteAnswer.Done(200, """{"last":"60600"}""".toByteArray(), sent[2].request.url))
        assertEquals(Triple("p", "60300.0", null), replies.single())
    }

    @Test
    fun whenNoSourceAnswersItSaysSo() {
        tor = true
        net.handle("price", "p", emptyMap())
        var i = 0
        while (i < sent.size) {
            sent[i].done(RouteAnswer.Done(503, ByteArray(0), sent[i].request.url))
            i++
        }
        assertEquals(6, sent.size)
        assertEquals(Triple("p", "", "no price source answered"), replies.single())
        // and the walk's own deadline
        net.handle("price", "q", emptyMap())
        timers.last().second()
        assertEquals(Triple("q", "", "no price source answered"), replies.last())
    }

    private val flashAnswer = """{"data":{"realtimePrice":{"btcSatPrice":{"base":46670968750,"offset":12},"denominatorCurrency":"USD","timestamp":1796962646}}}"""

    /**
     * iOS Build 34 (FoxyBridge.swift `priceOne`): `source: "flash"` asks Flash's public GraphQL alone, the same bytes from
     * every Foxy (POST, its one Content-Type, the fixed query), no redirect followed, over Tor while it is up, on the circuit every
     * unlabelled request shares, and answers "<usd> <seconds>". Fails at 3bb1869: the walk answered it (six sources, a bare
     * figure).
     */
    @Test
    fun flashsPriceIsOneFixedPostOverTorAndAnswersItsFigureAndTime() {
        tor = true
        net.handle("price", "f", body("""{"source":"flash"}"""))
        val s = sent.single()
        assertEquals("https://api.flashapp.me/graphql", s.request.url.toString())
        assertEquals("POST", s.request.method)
        assertEquals(mapOf("Content-Type" to "application/json"), s.request.headers)
        assertEquals("""{"query":"query{realtimePrice{btcSatPrice{base offset} denominatorCurrency timestamp}}"}""", String(s.request.body!!))
        assertFalse("no redirect followed", s.request.followRedirects)
        assertEquals("Tor carries it while Tor is up", listOf("tor"), routes)
        assertEquals(NetBridge.SHARED_CIRCUIT, s.circuit)
        assertEquals(10_000, s.request.timeoutMs)
        s.done(RouteAnswer.Done(200, flashAnswer.toByteArray(), s.request.url))
        assertEquals(Triple("f", "46670.96875 1796962646", null), replies.single())
        // the same request every time: nothing in it names the phone or the moment
        net.handle("price", "g", body("""{"source":"flash","agree":true}"""))
        assertEquals(String(s.request.body!!), String(sent.last().request.body!!))
        assertEquals(s.request.headers, sent.last().request.headers)
    }

    @Test
    fun flashsPriceIsRefusedWhenItsAnswerIsNotUsable() {
        tor = true
        val cases = listOf(
            RouteAnswer.Done(302, ByteArray(0), Route.parse("https://api.flashapp.me/graphql")!!) to "Flash's price was not usable.",
            RouteAnswer.Done(200, """{"errors":[{"message":"no"}]}""".toByteArray(), Route.parse("https://api.flashapp.me/graphql")!!) to "Flash's price was not usable.",
            RouteAnswer.Done(200, "not json".toByteArray(), Route.parse("https://api.flashapp.me/graphql")!!) to "Flash's price was not usable.",
            RouteAnswer.Done(200, flashAnswer.replace("46670968750", "46670968750000").toByteArray(), Route.parse("https://api.flashapp.me/graphql")!!) to "Flash's price was not usable.",
            RouteAnswer.TooLarge to "Flash's price was not usable.",
            RouteAnswer.Failed(IOException("no"), false, 0) to "Flash's price did not answer.",
        )
        for ((i, c) in cases.withIndex()) {
            net.handle("price", "f$i", body("""{"source":"flash"}"""))
            sent.last().done(c.first)
            assertEquals(Triple("f$i", "", c.second), replies.last())
        }
    }

    /**
     * Keeper 2026-12-11: once the person chose CONTINUE WITHOUT TOR for this session (Route.unprotected), Flash is asked on
     * the open connection, the same fixed request and the same checks, as iOS's Route.start does. Fails at 1e73f12 (the
     * request was Tor only and refused with Tor down).
     */
    @Test
    fun flashsPriceGoesOnTheOpenConnectionOnceThePersonChoseToContinueWithoutTor() {
        unprotected = true
        net.handle("price", "f", body("""{"source":"flash"}"""))
        val s = sent.single()
        assertEquals(listOf("open"), routes)
        assertFalse("the open connection may carry it", s.request.torOnly)
        assertEquals("https://api.flashapp.me/graphql", s.request.url.toString())
        assertEquals("POST", s.request.method)
        assertEquals(mapOf("Content-Type" to "application/json"), s.request.headers)
        assertEquals("""{"query":"query{realtimePrice{btcSatPrice{base offset} denominatorCurrency timestamp}}"}""", String(s.request.body!!))
        assertFalse("no redirect followed", s.request.followRedirects)
        s.done(RouteAnswer.Done(200, flashAnswer.toByteArray(), s.request.url))
        assertEquals(Triple("f", "46670.96875 1796962646", null), replies.single())
        // the same checks on that route
        net.handle("price", "g", body("""{"source":"flash"}"""))
        sent.last().done(RouteAnswer.Done(200, """{"errors":[{"message":"no"}]}""".toByteArray(), s.request.url))
        assertEquals(Triple("g", "", "Flash's price was not usable."), replies.last())
    }

    /**
     * Never in the clear while Tor is merely not up yet: with no Tor and no CONTINUE WITHOUT TOR (Tor starting, or failed and
     * the person not asked yet), Flash is refused with nothing sent. And a route that will not send it is refused too.
     */
    @Test
    fun flashsPriceIsRefusedWithNoTorAndNoChoiceToContinueWithoutIt() {
        net.handle("price", "f", body("""{"source":"flash"}"""))
        assertTrue(sent.isEmpty())
        assertEquals(Triple("f", "", Route.REFUSAL), replies.single())
        tor = true
        routeOpen = false
        net.handle("price", "g", body("""{"source":"flash"}"""))
        assertTrue(sent.isEmpty())
        assertEquals(Triple("g", "", Route.REFUSAL), replies.last())
    }

    /** iOS Build 34: `source: "mempool"` or `"kraken"` is that one source alone, its figure as the walk gives it; any other name is refused. */
    @Test
    fun oneMarketSourceIsAskedAloneAndAnyOtherNameIsRefused() {
        tor = true
        net.handle("price", "m", body("""{"source":"mempool"}"""))
        assertEquals(listOf("mempoolhqx4isw62xs7abwphsq7ldayuidyx2v2oethdhhj6mlo2r6ad.onion"), sent.map { it.request.url.host })
        assertEquals(NetBridge.PRICE_CIRCUIT, sent[0].circuit)
        sent[0].done(RouteAnswer.Done(503, ByteArray(0), sent[0].request.url))
        assertEquals("no other source is tried", 1, sent.size)
        assertEquals(Triple("m", "", "no price source answered"), replies.last())
        net.handle("price", "k", body("""{"source":"kraken"}"""))
        assertEquals("api.kraken.com", sent.last().request.url.host)
        assertEquals(8_000, sent.last().request.timeoutMs)
        sent.last().done(RouteAnswer.Done(200, """{"result":{"XXBTZUSD":{"c":["65000.5","0.1"]}}}""".toByteArray(), sent.last().request.url))
        assertEquals(Triple("k", "65000.5", null), replies.last())
        assertEquals(2, sent.size)
        for (name in listOf("coinbase", "Flash", "", "bitstamp")) {
            net.handle("price", "x", body("""{"source":"$name"}"""))
            assertEquals(Triple("x", "", "No such price source."), replies.last())
        }
        assertEquals("nothing sent for a name not known", 2, sent.size)
        // a source that is not text is no source: the walk answers, as iOS reads it
        net.handle("price", "w", body("""{"source":5}"""))
        assertEquals(listOf("mempoolhqx4isw62xs7abwphsq7ldayuidyx2v2oethdhhj6mlo2r6ad.onion", "api.kraken.com"), sent.drop(2).map { it.request.url.host })
    }

    @Test
    fun theChartAsksKrakenForAnIntervalThatFitsAndAnswersPairs() {
        tor = true
        net.handle("candles", "c", body("""{"g":3600,"span":86400}"""))
        val u = sent.single().request.url
        assertEquals("api.kraken.com", u.host)
        assertEquals("60", u.queryParameter("interval"))
        assertEquals((1_790_000_000 - 86_400).toString(), u.queryParameter("since"))
        assertEquals(12_000, sent.single().request.timeoutMs)
        sent.single().done(RouteAnswer.Done(200, """{"error":[],"result":{"XXBTZUSD":[[1790000000,"1","2","0.5","64000.1","0","0",1],[1790003600,"1","2","0.5","65000","0","0",1]],"last":1}}""".toByteArray(), u))
        assertEquals(Triple("c", "[[1790000000,64000.1],[1790003600,65000]]", null), replies.single())
    }

    @Test
    fun theChartsNumbersAreClampedAndItsIntervalsChosen() {
        assertEquals(1, NetBridge.candleInterval(60, 3600))
        assertEquals(60, NetBridge.candleInterval(3600, 86_400))
        assertEquals("a year at hourly is too many candles", 1440, NetBridge.candleInterval(3600, 365 * 86_400))
        assertEquals(10080, NetBridge.candleInterval(86_400, 1_461 * 86_400))
        assertEquals(21600, NetBridge.candleInterval(86_400, 1_461 * 86_400 * 4))
        tor = true
        net.handle("candles", "c", body("""{"g":-5,"span":1e30}"""))
        val u = sent.single().request.url
        assertEquals((1_790_000_000L - 1_461L * 86_400).toString(), u.queryParameter("since"))
        assertNull(NetBridge.candleRows("not json"))
        assertNull(NetBridge.candleRows("""{"error":["EGeneral"]}"""))
    }

    /** The route, to a page that may have started after it last changed: until the page takes it, then not again until the next page. */
    @Test
    fun aPageIsGivenTheRouteUntilItTakesItAndTheNextPageAgain() {
        host.readAnswer = "false"
        net.tellPageTheRoute()
        assertEquals("a page with no wallet yet is given it", 1, host.reads.size)
        host.readAnswer = null
        net.tellPageTheRoute()
        assertEquals("and again when it said nothing", 2, host.reads.size)
        host.readAnswer = "true"
        net.tellPageTheRoute()
        net.tellPageTheRoute()
        net.tellPageTheRoute()
        assertEquals("once taken, not again for every screen it draws", 3, host.reads.size)
        net.pageStarted()
        net.tellPageTheRoute()
        net.tellPageTheRoute()
        assertEquals("the next page is given it, once", 4, host.reads.size)
        assertTrue(host.reads.all { it.contains("window.FoxyWallet._privacy(" + env.snapshot()) })
        assertTrue("nothing is pushed by it", host.evaluated.isEmpty())
    }

    /** Audit 2026-11-23: a header value the HTTP client would throw on (on the main thread) is never passed on. */
    @Test
    fun onlyPrintableHeaderValuesArePassed() {
        val given = mapOf("Content-Type" to "application/json\u0000", "Accept" to "text/plain\u00e9", "accept" to "a\tb")
        assertEquals(mapOf("accept" to "a\tb", "Content-Type" to "application/json"), NetBridge.passedHeaders(given, hasBody = true))
        assertEquals(mapOf("Content-Type" to "text/x"), NetBridge.passedHeaders(mapOf("Content-Type" to "text/x"), hasBody = true))
        assertEquals(emptyMap<String, String>(), NetBridge.passedHeaders(mapOf("Accept" to "x\ny"), hasBody = false))
    }

    /** iOS Build 29's `mintStop`: the GETs still out on one circuit are stopped and answered; a POST never is. */
    @Test
    fun mintStopStopsOnlyTheGetsStillOutOnItsCircuit() {
        tor = true
        val x = "0123456789abcdef"; val y = "fedcba9876543210"
        mint("g1", """{"url":"https://mint.minibits.cash/Bitcoin/v1/keys","circuit":"$x"}""")
        mint("g2", """{"url":"https://mint.minibits.cash/Bitcoin/v1/keysets","circuit":"$x"}""")
        mint("g3", """{"url":"https://mint.minibits.cash/Bitcoin/v1/info","circuit":"$y"}""")
        mint("p1", """{"url":"https://mint.minibits.cash/Bitcoin/v1/swap","method":"POST","circuit":"$x","body":"{}"}""")
        assertEquals(4, sent.size)
        net.handle("mintStop", "s", body("""{"circuit":"$x"}"""))
        assertEquals("the two GETs on that circuit were cancelled, nothing else",
            listOf("/Bitcoin/v1/keys", "/Bitcoin/v1/keysets"), cancelled.map { it.url.encodedPath }.sorted())
        assertEquals(Triple("s", "2", null), replies.last())
        assertEquals(setOf("g1", "g2"), replies.filter { it.third?.endsWith("was not waited for: it was stopped.") == true }.map { it.first }.toSet())
        // a stopped question's own late answer says nothing more; the others answer as ever
        val before = replies.size
        sent[0].done(RouteAnswer.Done(200, "{}".toByteArray(), sent[0].request.url))
        assertEquals(before, replies.size)
        sent[2].done(RouteAnswer.Done(200, "{}".toByteArray(), sent[2].request.url))
        sent[3].done(RouteAnswer.Done(200, "{}".toByteArray(), sent[3].request.url))
        assertEquals(listOf("g3", "p1"), replies.drop(before).map { it.first })
        // answered questions are off the list: stopping again stops nothing
        net.handle("mintStop", "s2", body("""{"circuit":"$y"}"""))
        assertEquals(Triple("s2", "0", null), replies.last())
    }

    @Test
    fun mintStopRefusesWhatIsNotACircuit() {
        for (bad in listOf("""{}""", """{"circuit":"short"}""", """{"circuit":"0123456789ABCDEF"}""", """{"circuit":5}""")) {
            net.handle("mintStop", "s", body(bad))
            assertEquals(Triple("s", null, "That is not a circuit."), replies.last())
        }
    }
}
