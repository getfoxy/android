package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.keychain.TextStore
import io.islandbitcoin.foxy.network.HostApprovals
import io.islandbitcoin.foxy.network.Route
import io.islandbitcoin.foxy.network.RouteAnswer
import io.islandbitcoin.foxy.network.RouteRequest
import io.islandbitcoin.foxy.network.Socks5Failure
import io.islandbitcoin.foxy.tor.Snapshot
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException

/**
 * `httpsPost` (Build 26; FoxyBridge+Delivery.swift:341-410) against a fake Tor
 * and a fake route: the address checks in iOS's order and words, the payment's
 * size, Tor only (never the open connection the person chose), one POST of
 * JSON on a circuit of its own with the page's time clamped to 3..60 s, never
 * redirected and never sent twice, and each way it can end said as iOS says it.
 */
class HttpsPostTest {
    private class Sent(val request: RouteRequest, val circuit: String, val done: (RouteAnswer) -> Unit)

    private val host = FakeHost()
    private val screen = PromptQueueTest.Screen()
    private val prompts = PromptQueue(screen.show)
    private val sent = mutableListOf<Sent>()
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private var tor = true
    private var unprotected = false
    private var routeOpen = true
    private val env = NetEnvironment(
        torRunning = { tor },
        bridged = { false },
        snapshot = { Snapshot.noTor(unprotected = unprotected) },
        restartTor = {},
        unprotected = { unprotected },
        setUnprotected = { unprotected = it },
        available = { tor || unprotected },
        approvals = HostApprovals(TextStore.Memory(), TextStore.Memory(), prompts),
        prompts = prompts,
        send = { r, c, d ->
            if (!routeOpen) {
                null
            } else {
                sent.add(Sent(r, c, d))
                val cancel: () -> Unit = {}
                cancel
            }
        },
        after = { ms, r -> timers.add(ms to r) },
    )
    private val replies = mutableListOf<Triple<String, String?, String?>>()
    private val net = NetBridge(env, host) { id, text, error -> replies.add(Triple(id, text, error)) }

    // the website every post below goes to has been contacted before: no dialog (the new one is asked: [aNewWebsiteIsAskedAboutFirst])
    init { env.approvals.carryOver(listOf("shop.example.com")) }

    private fun post(id: String, json: String) = net.handle("httpsPost", id, io.islandbitcoin.foxy.TestSupport.body(json))

    private fun postTo(id: String, url: String, body: String = "{\"proofs\":[]}") =
        net.handle("httpsPost", id, mapOf("url" to url, "body" to body))

    private fun url(raw: String) = Route.parse(raw)!!

    @Test
    fun onlyAnHttpsAddressWithNothingHiddenInItIsTaken() {
        val refused = listOf(
            "http://shop.example.com/pay", "HTTPS://shop.example.com/pay", "https:/shop.example.com/pay", "https:shop.example.com/pay",
            "ftp://shop.example.com/pay", "shop.example.com/pay", "", " https://shop.example.com/pay", "https://shop.example.com/pay ",
            "https://shop.example.com/p ay", "https://shop.example.com/pay\n", "https://shop.example.com/payé",
            "https://user@shop.example.com/pay", "https://user:pw@shop.example.com/pay", "https://shop.example.com/pay#x", "https://shop.example.com/pay#",
            "https://abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwd.onion/pay", "https://abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwd.onion./pay",
            "https://SHOP.ONION/pay", "https://shop.example.com/" + "a".repeat(2048 - "https://shop.example.com/".length + 1),
        )
        for ((n, u) in refused.withIndex()) postTo("r$n", u)
        net.handle("httpsPost", "x", mapOf("body" to "{}"))
        net.handle("httpsPost", "y", mapOf("url" to 5, "body" to "{}"))
        assertEquals(refused.size + 2, replies.size)
        for (r in replies) assertEquals(r.first, Triple(r.first, null, NetBridge.NOT_HTTPS), r)
        assertTrue("nothing was sent", sent.isEmpty())
        // 2048 characters exactly is taken
        postTo("ok", "https://shop.example.com/" + "a".repeat(2048 - "https://shop.example.com/".length))
        assertEquals(1, sent.size)
    }

    @Test
    fun anAddressNoMintCouldHaveIsNotPaidTo() {
        val refused = listOf(
            "https://localhost/pay", "https://192.168.1.1/pay", "https://127.1/pay", "https://2130706433/pay", "https://0x7f.1/pay",
            "https://[::1]/pay", "https://router/pay", "https://printer.local/pay", "https://nas.lan/pay", "https://box.home.arpa/pay", "https://x.internal/pay",
        )
        for ((n, u) in refused.withIndex()) postTo("r$n", u)
        for (r in replies) assertEquals(r.first, Triple(r.first, null, NetBridge.NOT_PAYABLE), r)
        assertEquals(refused.size, replies.size)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun thePaymentIsSomethingAndAtMostTheInboxsCap() {
        postTo("empty", "https://shop.example.com/pay", "")
        net.handle("httpsPost", "none", mapOf("url" to "https://shop.example.com/pay"))
        postTo("big", "https://shop.example.com/pay", "a".repeat(NetBridge.LARGEST_PAYMENT + 1))
        // counted in bytes, as sent: 128k two-byte characters are 256 kB and one more is over
        postTo("wide", "https://shop.example.com/pay", "é".repeat(NetBridge.LARGEST_PAYMENT / 2 + 1))
        for (r in replies) assertEquals(r.first, Triple(r.first, null, NetBridge.TOO_LARGE_TO_SEND), r)
        assertEquals(4, replies.size)
        assertTrue(sent.isEmpty())
        postTo("cap", "https://shop.example.com/pay", "a".repeat(NetBridge.LARGEST_PAYMENT))
        assertEquals(1, sent.size)
    }

    @Test
    fun withoutTorNothingIsSentEvenWithTheOpenConnectionChosen() {
        tor = false
        unprotected = true
        postTo("p", "https://shop.example.com/pay")
        assertEquals(listOf(Triple("p", null, Route.REFUSAL)), replies)
        assertTrue("not sent on the open connection", sent.isEmpty())
        // the address is checked before the route, as on iOS
        replies.clear()
        postTo("q", "http://shop.example.com/pay")
        assertEquals(listOf(Triple("q", null, NetBridge.NOT_HTTPS)), replies)
    }

    @Test
    fun theRouteShutAsFoxyIsPutAwayIsTheRefusal() {
        routeOpen = false
        postTo("p", "https://shop.example.com/pay")
        assertEquals(listOf(Triple("p", null, Route.REFUSAL)), replies)
    }

    @Test
    fun onePostOfJsonOnACircuitOfItsOwnNeverRedirectedAndForTorOnly() {
        postTo("a", "https://shop.example.com/pay?order=7", "{\"id\":\"8c0e\",\"proofs\":[]}")
        postTo("b", "https://shop.example.com/pay?order=7", "{\"id\":\"8c0e\",\"proofs\":[]}")
        val s = sent[0]
        assertEquals("POST", s.request.method)
        assertEquals(mapOf("Content-Type" to "application/json"), s.request.headers)
        assertArrayEquals("{\"id\":\"8c0e\",\"proofs\":[]}".toByteArray(), s.request.body)
        assertEquals("https://shop.example.com/pay?order=7", s.request.url.toString())
        assertFalse("never sent on", s.request.followRedirects)
        assertTrue("never the open connection", s.request.torOnly)
        assertEquals(60_000, s.request.timeoutMs)
        // a circuit of its own: 32 hex, a fresh one each time, never the shared one or the price's
        assertTrue(s.circuit.matches(Regex("[0-9a-f]{32}")))
        assertNotEquals(s.circuit, sent[1].circuit)
        assertNotEquals(NetBridge.SHARED_CIRCUIT, s.circuit)
        assertNotEquals(NetBridge.PRICE_CIRCUIT, s.circuit)
        // a page's label is not taken for it
        post("c", """{"url":"https://shop.example.com/pay","body":"{}","circuit":"0123456789abcdef"}""")
        assertNotEquals("0123456789abcdef", sent[2].circuit)
    }

    @Test
    fun thePagesTimeIsClampedToThreeToSixtySeconds() {
        for ((given, want) in listOf("30000" to 30_000L, "1000" to 3_000L, "0" to 60_000L, "-5" to 60_000L, "600000" to 60_000L, "45500.7" to 45_500L, "\"30000\"" to 60_000L)) {
            post("t", """{"url":"https://shop.example.com/pay","body":"{}","timeout":$given}""")
            assertEquals(given, want, sent.last().request.timeoutMs)
        }
        post("n", """{"url":"https://shop.example.com/pay","body":"{}"}""")
        assertEquals(60_000, sent.last().request.timeoutMs)
    }

    @Test
    fun theirAnswerIsTheStatusAndTheBodyAndARedirectIsNotTaken() {
        postTo("ok", "https://shop.example.com/pay")
        sent[0].done(RouteAnswer.Done(200, "{\"paid\":true}".toByteArray(), url("https://shop.example.com/pay")))
        postTo("no", "https://shop.example.com/pay")
        sent[1].done(RouteAnswer.Done(402, "no".toByteArray(), url("https://shop.example.com/pay")))
        // the redirect itself, on the address asked: its status, which the page counts as not taken
        postTo("moved", "https://shop.example.com/pay")
        sent[2].done(RouteAnswer.Done(302, "".toByteArray(), url("https://shop.example.com/pay")))
        // an answer from another place than the one asked: said as a redirect, never as taken
        postTo("elsewhere", "https://shop.example.com/pay")
        sent[3].done(RouteAnswer.Done(200, "ok".toByteArray(), url("https://shop.example.com/thanks")))
        postTo("query", "https://shop.example.com/pay?order=7")
        sent[4].done(RouteAnswer.Done(200, "ok".toByteArray(), url("https://shop.example.com/pay?order=8")))
        assertEquals(
            listOf(
                Triple("ok", "200\n{\"paid\":true}", null), Triple("no", "402\nno", null), Triple("moved", "302\n", null),
                Triple("elsewhere", "redirected 200\nok", null), Triple("query", "redirected 200\nok", null),
            ),
            replies,
        )
    }

    @Test
    fun eachWayItFailsIsSaidAsIOSSaysItAndNothingIsSentTwice() {
        fun failed(e: IOException, before: Boolean): String? {
            replies.clear()
            postTo("f", "https://shop.example.com/pay")
            sent.last().done(RouteAnswer.Failed(e, beforeRequest = before, dialled = 9150))
            return replies.single().third
        }
        // nothing left: Tor's handshake failed (refused, or timed out waiting for a circuit), no such host, TLS, called off
        assertEquals(NetBridge.NOT_REACHED, failed(Socks5Failure("host unreachable", 9150, code = 4), before = true))
        assertEquals(NetBridge.NOT_REACHED, failed(InterruptedIOException("timeout"), before = true))
        assertEquals(NetBridge.NOT_REACHED, failed(java.net.UnknownHostException("shop.example.com"), before = false))
        assertEquals(NetBridge.NOT_REACHED, failed(javax.net.ssl.SSLHandshakeException("bad certificate"), before = false))
        assertEquals(NetBridge.NOT_REACHED, failed(IOException("Canceled"), before = false))
        // sent, perhaps: a time out or a connection lost after the handshake
        assertEquals(NetBridge.MAY_HAVE_REACHED, failed(InterruptedIOException("timeout"), before = false))
        assertEquals(NetBridge.MAY_HAVE_REACHED, failed(java.net.SocketTimeoutException("read timed out"), before = false))
        assertEquals(NetBridge.MAY_HAVE_REACHED, failed(IOException("unexpected end of stream"), before = false))
        assertEquals("one send per post, and no retry after any failure, before the request or not", 8, sent.size)
        assertTrue("no retry was scheduled", timers.isEmpty())
        // an answer over the route's cap
        replies.clear()
        postTo("big", "https://shop.example.com/pay")
        sent.last().done(RouteAnswer.TooLarge)
        assertEquals(listOf(Triple("big", null, "The answer from shop.example.com was too large.")), replies)
    }

    /** iOS ecc4d0c3 (red team 2026-11-22 NET-H2): a website Foxy has not contacted is asked about first, as a mint is. */
    @Test
    fun aNewWebsiteIsAskedAboutFirst() {
        postTo("a", "https://pay.other.example/pay")
        assertTrue("nothing is posted while the dialog is up", sent.isEmpty())
        assertTrue(replies.isEmpty())
        val title = HostApprovals.title("pay.other.example")
        assertEquals(listOf(title), screen.shown)
        screen.tap(title, false)
        assertEquals(listOf(Triple("a", null, "You did not allow Foxy to contact pay.other.example.")), replies)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun anAllowedNewWebsiteIsPostedToOnceAndNotAskedAgain() {
        postTo("a", "https://pay.other.example/pay")
        screen.tap(HostApprovals.title("pay.other.example"), true)
        assertEquals(1, sent.size)
        postTo("b", "https://pay.other.example/pay")
        assertEquals("allowed once, posted to again with no dialog", 1, screen.shown.size)
        assertEquals(2, sent.size)
    }

    @Test
    fun torGoneWhileTheDialogWasUpSendsNothing() {
        postTo("a", "https://pay.other.example/pay")
        tor = false
        screen.tap(HostApprovals.title("pay.other.example"), true)
        assertEquals(listOf(Triple("a", null, Route.REFUSAL)), replies)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun everyErrorIsOneTheContractLists() {
        val e = io.islandbitcoin.foxy.TestSupport.contractEntries().single { it["name"] == "httpsPost" }
        @Suppress("UNCHECKED_CAST")
        val errors = (e["reply"] as Map<String, Any?>)["errors"] as List<String>
        for (w in listOf(NetBridge.NOT_HTTPS, NetBridge.NOT_PAYABLE, NetBridge.TOO_LARGE_TO_SEND, NetBridge.MAY_HAVE_REACHED, NetBridge.NOT_REACHED, Route.REFUSAL)) {
            assertTrue(w, w in errors)
        }
        assertTrue("The answer from <host> was too large." in errors)
        assertTrue("You did not allow Foxy to contact <host>." in errors)
        assertEquals("P3", e["phase"])
    }
}
