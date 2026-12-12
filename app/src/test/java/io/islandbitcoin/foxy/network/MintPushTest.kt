package io.islandbitcoin.foxy.network

import io.islandbitcoin.foxy.bridge.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PERF-APP-06: the phone's NUT-17 socket for a mint quote, its words only
 * (network/MintPush.kt; the sockets are MintPushesTest's). iOS's
 * FoxyTests/MintPushTests.swift at 439258b6, case for case. On (instant pay);
 * what it reads is one quote's state on one subscription, nothing else.
 */
class MintPushTest {
    /** Instant pay is on (build 4); off is MintPushesTest's `offNothingOpensAndOnWithNoTorNothingOpens`. */
    @Test
    fun itIsOn() {
        assertTrue(MintPush.ENABLED)
    }

    @Test
    fun theSocketIsTheMintsOwnHostOverWssAtV1Ws() {
        assertEquals("wss://mint.example/v1/ws", MintPush.socketUrl("https://mint.example"))
        assertEquals("wss://mint.example:3338/cashu/v1/ws", MintPush.socketUrl("https://mint.example:3338/cashu/"))
        assertNull(MintPush.socketUrl("http://mint.example"))
        assertNull(MintPush.socketUrl("wss://mint.example"))
        assertNull(MintPush.socketUrl("https://user:pw@mint.example"))
        assertNull(MintPush.socketUrl("https://mint.example/?x=1"))
        assertNull(MintPush.socketUrl("https://mint.example/#f"))
        // and what iOS's URLComponents refuses or keeps that OkHttp's parser would have let by
        assertEquals("the scheme in any case, as iOS lowercases it", "wss://mint.example/v1/ws", MintPush.socketUrl("HTTPS://mint.example/"))
        assertNull("an empty query is a query", MintPush.socketUrl("https://mint.example/?"))
        assertNull("an empty fragment is a fragment", MintPush.socketUrl("https://mint.example/#"))
        assertNull("an empty user is a user", MintPush.socketUrl("https://@mint.example"))
        assertNull("a space is escaped by OkHttp, refused by iOS", MintPush.socketUrl("https://mint.example/a b"))
        assertNull(MintPush.socketUrl("https://mint.example/\n"))
        assertNull(MintPush.socketUrl("https://[::1]/"))
        assertNull(MintPush.socketUrl("not a url"))
        // an http .onion mint has no socket (iOS review note 9): its polls go on as before
        assertNull(MintPush.socketUrl("http://mintmintmintmint.onion"))
        assertEquals("wss://mintmintmintmint.onion/v1/ws", MintPush.socketUrl("https://mintmintmintmint.onion"))
    }

    @Test
    fun theSubscribeNamesOneQuote() {
        val text = MintPush.subscribe("q-1_A", "s1")!!
        val o = Json.parse(text) as Map<*, *>
        assertEquals("subscribe", o["method"])
        assertEquals("2.0", o["jsonrpc"])
        assertEquals(0.0, o["id"])
        val params = o["params"] as Map<*, *>
        assertEquals("bolt11_mint_quote", params["kind"])
        assertEquals(listOf("q-1_A"), params["filters"])
        assertEquals("s1", params["subId"])
        // iOS writes it with sorted keys: the same bytes
        assertEquals("""{"id":0,"jsonrpc":"2.0","method":"subscribe","params":{"filters":["q-1_A"],"kind":"bolt11_mint_quote","subId":"s1"}}""", text)
        assertNull("a quote id is letters, digits, - and _ only", MintPush.subscribe("q\"],\"x", "s1"))
        assertNull(MintPush.subscribe("", "s1"))
        assertNull(MintPush.subscribe("a".repeat(129), "s1"))
        assertTrue(MintPush.quoteOk("a".repeat(128)))
        assertFalse(MintPush.quoteOk("q1\n"))
        assertFalse(MintPush.quoteOk("é"))
    }

    private fun note(sub: String, quote: String, state: String) =
        """{"jsonrpc":"2.0","method":"subscribe","params":{"subId":"$sub","payload":{"quote":"$quote","state":"$state"}}}"""

    @Test
    fun onlyThatQuotesStateOnThatSubscriptionIsRead() {
        assertEquals("PAID", MintPush.state(note("s1", "q1", "PAID"), "s1", "q1"))
        assertEquals("ISSUED", MintPush.state(note("s1", "q1", "ISSUED"), "s1", "q1"))
        assertEquals("UNPAID", MintPush.state(note("s1", "q1", "UNPAID"), "s1", "q1"))
        assertNull("another subscription", MintPush.state(note("s2", "q1", "PAID"), "s1", "q1"))
        assertNull("another quote", MintPush.state(note("s1", "q2", "PAID"), "s1", "q1"))
        assertNull("a state NUT-04 does not name", MintPush.state(note("s1", "q1", "paid!"), "s1", "q1"))
        assertNull("the subscribe's own answer", MintPush.state("""{"jsonrpc":"2.0","result":{"status":"OK","subId":"s1"},"id":0}""", "s1", "q1"))
        assertNull(MintPush.state("not json", "s1", "q1"))
        assertNull("not JSON-RPC 2.0", MintPush.state(note("s1", "q1", "PAID").replace("\"2.0\"", "\"1.0\""), "s1", "q1"))
        assertNull("a list, not an object", MintPush.state("[${note("s1", "q1", "PAID")}]", "s1", "q1"))
        val big = note("s1", "q1", "PAID").replace("\"state\"", "\"pad\":\"" + "x".repeat(17_000) + "\",\"state\"")
        assertNull("a frame over 16 KB", MintPush.state(big, "s1", "q1"))
    }

    /** Instant pay: the mint refusing the subscribe is a JSON-RPC answer with an `error` and no `method` (iOS `refused`). */
    @Test
    fun aRefusalIsAnErrorWithNoMethod() {
        assertTrue(MintPush.refused("""{"jsonrpc":"2.0","error":{"code":-32601,"message":"unknown kind"},"id":0}"""))
        // iOS outside review of Build 31, L10 (MintPushesTests at 9c904b80): an answer with "error": null is no refusal, and the
        // socket is kept (it was one here until then, as iOS read it before)
        assertFalse(MintPush.refused("""{"jsonrpc":"2.0","error":null,"id":0}"""))
        assertFalse(MintPush.refused("""{"jsonrpc":"2.0","result":{"status":"OK"},"error":null,"id":0}"""))
        assertTrue(MintPush.refused("""{"jsonrpc":"2.0","error":"no","id":0}"""))
        assertFalse(MintPush.refused("""{"jsonrpc":"2.0","result":{"status":"OK"},"id":0}"""))
        assertFalse("a notification is not an answer", MintPush.refused("""{"jsonrpc":"2.0","method":"subscribe","error":{}}"""))
        assertFalse(MintPush.refused("not json"))
        assertFalse(MintPush.refused("""{"error":"x","pad":"${"x".repeat(17_000)}"}"""))
    }

    /** A frame's length as iOS counts it (`utf8.count`): what the 16 KB and 64 KB caps are measured in. */
    @Test
    fun framesAreCountedInUtf8Bytes() {
        assertEquals(0, MintPush.utf8Length(""))
        assertEquals(3, MintPush.utf8Length("abc"))
        assertEquals(2, MintPush.utf8Length("é"))
        assertEquals(3, MintPush.utf8Length("€"))
        assertEquals(4, MintPush.utf8Length("🦊"))
        assertEquals("a lone surrogate is the replacement character's three", 3, MintPush.utf8Length("\uD83E"))
        val mixed = "a€🦊é"
        assertEquals(mixed.toByteArray(Charsets.UTF_8).size, MintPush.utf8Length(mixed))
    }
}
