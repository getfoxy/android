package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.TestSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * What the three payment deliveries let the page send ([DeliveryRules]; iOS FoxyTests/DeliveryRulesTests.swift at b377babd,
 * case for case, red team 2026-11-22 NET-H2, outside audit 2026-11-23 B3-H11 / AND-H12 and its review): a website Foxy has
 * not contacted is asked about before anything is posted to it, as a mint is; an onion post is one payment, made again from
 * what a payment holds, each field held to its shape; a Nostr send is one of the page's own messages, within its own largest.
 * The dialog itself (HostApprovals.ask) is HttpsPostTest's.
 */
@Suppress("UNCHECKED_CAST")
class DeliveryRulesTest {
    private fun proof(n: Int): Map<String, Any?> =
        mapOf("id" to "00ad268c4d1f5826", "amount" to (1 shl (n % 10)), "secret" to "a".repeat(64), "C" to "02" + "b".repeat(64))

    private fun body(value: Any?): ByteArray = Json.write(value).toByteArray(Charsets.UTF_8)

    private fun json(value: Any?): String = Json.write(value)

    private fun Map<String, Any?>.with(vararg pairs: Pair<String, Any?>): Map<String, Any?> = this + pairs

    // MARK: httpsPost: HostApprovals first

    @Test
    fun aNewWebsiteIsAskedAboutAndNothingIsPostedBeforeTheAnswer() {
        val asked = mutableListOf<String>()
        var answer: ((Boolean) -> Unit)? = null
        var sent = 0
        val refused = mutableListOf<String>()
        DeliveryRules.askBeforePosting("Shop.Example.com", "shop.example.com", { false },
            { h, done -> asked.add(h); answer = done }, { sent += 1 }, { refused.add(it) })
        assertEquals("the host is asked about", listOf("Shop.Example.com"), asked)
        assertEquals("nothing is posted while the dialog is up", 0, sent)
        answer!!(true)
        assertEquals("Allow: the payment is posted, once", 1, sent)
        assertTrue(refused.isEmpty())
    }

    @Test
    fun dontAllowPostsNothingAndSaysSoInTheMintRequestsWords() {
        var sent = 0
        val refused = mutableListOf<String>()
        DeliveryRules.askBeforePosting("evil.example", "evil.example", { false }, { _, done -> done(false) }, { sent += 1 }, { refused.add(it) })
        assertEquals(0, sent)
        assertEquals(listOf("You did not allow Foxy to contact evil.example."), refused)
    }

    @Test
    fun aWebsiteAlreadyAllowedIsPostedToWithNoDialog() {
        var asked = 0
        var sent = 0
        DeliveryRules.askBeforePosting("pay.example.com", "pay.example.com", { it == "pay.example.com" },
            { _, _ -> asked += 1 }, { sent += 1 }, { fail("refused") })
        assertEquals(0, asked)
        assertEquals(1, sent)
    }

    // MARK: onionPost: one payment, nothing else

    @Test
    fun aPaymentAsThePageMakesItGoes() {
        val payment = mapOf("id" to "abc", "mint" to "https://mint.example", "unit" to "sat", "proofs" to (0 until 64).map { proof(it) })
        assertNull(DeliveryRules.onionPaymentProblem(body(payment)))
        assertNull("the receiver's most, 500 proofs", DeliveryRules.onionPaymentProblem(body(mapOf("proofs" to (0 until 500).map { proof(it) }))))
    }

    @Test
    fun anythingThatIsNotAPaymentIsRefused() {
        val words = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        for (bad in listOf(
            words.toByteArray(),
            body(mapOf("seed" to words)),
            body(mapOf("proofs" to emptyList<Any>())),
            body(mapOf("proofs" to listOf(mapOf("id" to "x", "secret" to "s")))),
            body(mapOf("proofs" to listOf("cashuB..."))),
            body(mapOf("proofs" to (0 until 501).map { proof(it) })),
            body(listOf(1, 2, 3)),
        )) {
            assertEquals(String(bad).take(60), DeliveryRules.NOT_A_PAYMENT, DeliveryRules.onionPaymentProblem(bad))
        }
        assertEquals("That is not a payment Foxy will send.", DeliveryRules.NOT_A_PAYMENT)
    }

    /** iOS F9: what goes on the wire is the payment made again from what a payment holds, and nothing else the page put in it. */
    @Test
    fun onlyWhatAPaymentHoldsGoesToAnOnion() {
        val first = proof(0).with(
            "dleq" to mapOf("e" to "1".repeat(64), "s" to "2".repeat(64), "r" to "3".repeat(64)),
            "witness" to "{\"signatures\":[\"" + "f".repeat(128) + "\"]}",
            "extra" to "z".repeat(1000),
        )
        val payment = mapOf("id" to "abc", "mint" to "https://mint.example", "unit" to "sat", "memo" to "lunch", "from" to "0123456789abcdef",
            "changeTo" to "02" + "c".repeat(64), "overpaid" to true, "proofs" to listOf(first, proof(1)), "exfil" to "x".repeat(200_000))
        assertNull(DeliveryRules.onionPaymentProblem(body(payment)))
        val sent = DeliveryRules.onionPaymentBody(body(payment))!!
        val obj = Json.parse(String(sent)) as Map<String, Any?>
        assertEquals("no exfil", setOf("id", "mint", "unit", "memo", "from", "changeTo", "overpaid", "proofs"), obj.keys)
        assertEquals(true, obj["overpaid"])
        val proofs = obj["proofs"] as List<Map<String, Any?>>
        assertEquals("no extra", setOf("id", "amount", "secret", "C", "dleq", "witness"), proofs[0].keys)
        assertEquals(setOf("id", "amount", "secret", "C"), proofs[1].keys)
        assertEquals(1.0, proofs[0]["amount"])
        assertTrue("an amount is written as a whole number", String(sent).contains("\"amount\":1,"))
        assertTrue(sent.size < 2_000)
        // a keyset id of v2 (66 hex) is a keyset id too
        assertNotNull(DeliveryRules.onionPaymentBody(body(mapOf("proofs" to listOf(proof(0).with("id" to "01" + "a".repeat(64)))))))
        for (bad in listOf(
            proof(0).with("id" to "not-hex-at-all!!"),
            proof(0).with("C" to "zz"),
            proof(0).with("amount" to 0),
            proof(0).with("amount" to "1"),
            proof(0).with("secret" to ""),
            proof(0).with("dleq" to "e"),
            // review of 2026-11-23: each field held to its shape
            proof(0).with("secret" to "z".repeat(5000)),
            proof(0).with("secret" to "[\"P2PK\",{\"nonce\":\"n\",\"data\":\"d\",\"extra\":\"x\"}]"),
            proof(0).with("witness" to "{\"signatures\":[\"zz\"]}"),
            proof(0).with("witness" to mapOf("signatures" to emptyList<Any>(), "extra" to "x".repeat(100))),
            proof(0).with("dleq" to mapOf("e" to "1".repeat(64), "s" to "not hex")),
            proof(0).with("dleq" to mapOf("e" to "1".repeat(64), "s" to "2".repeat(64), "x" to "1")),
            // a JSON null is no value (NSNull on iOS)
            proof(0).with("witness" to null),
            proof(0).with("dleq" to null),
        )) {
            assertEquals(bad.toString(), DeliveryRules.NOT_A_PAYMENT, DeliveryRules.onionPaymentProblem(body(mapOf("proofs" to listOf(bad)))))
        }
        // an amount of 1.5 (Json.write writes whole numbers only)
        val half = "{\"proofs\":[{\"id\":\"00ad268c4d1f5826\",\"amount\":1.5,\"secret\":\"${"a".repeat(64)}\",\"C\":\"02${"b".repeat(64)}\"}]}"
        assertEquals(DeliveryRules.NOT_A_PAYMENT, DeliveryRules.onionPaymentProblem(half.toByteArray()))
        assertNotNull("a key of a payment with another type", DeliveryRules.onionPaymentProblem(body(mapOf("proofs" to listOf(proof(0)), "mint" to 5))))
        assertNotNull("a memo over 200", DeliveryRules.onionPaymentProblem(body(mapOf("proofs" to listOf(proof(0)), "memo" to "m".repeat(201)))))
        assertNotNull("a change key that is not a point", DeliveryRules.onionPaymentProblem(body(mapOf("proofs" to listOf(proof(0)), "changeTo" to "02abc"))))
        // what the page sends: a NUT-10 secret, a witness of one signature as its JSON, a dleq of e, s and r
        val locked = proof(0).with(
            "secret" to "[\"P2PK\",{\"nonce\":\"" + "a".repeat(64) + "\",\"data\":\"02" + "b".repeat(64) + "\",\"tags\":[[\"sigflag\",\"SIG_INPUTS\"]]}]",
            "witness" to "{\"signatures\":[\"" + "f".repeat(128) + "\"]}",
        )
        assertNotNull(DeliveryRules.onionPaymentBody(body(mapOf("proofs" to listOf(locked), "memo" to "m".repeat(200)))))
    }

    @Test
    fun anOnionPostIsNoLargerThanTheReceiversInbox() {
        assertEquals(256 * 1024, DeliveryRules.ONION_LARGEST)
        assertEquals("That payment is too large to send.", DeliveryRules.onionPaymentProblem(ByteArray(0)))
        val huge = body(mapOf("proofs" to listOf(proof(0)), "memo" to "x".repeat(DeliveryRules.ONION_LARGEST)))
        assertEquals("That payment is too large to send.", DeliveryRules.onionPaymentProblem(huge))
    }

    // MARK: nostrSend: the page's own largest, and its own messages

    @Test
    fun aNostrSendIsHeldToThePagesOwnLargest() {
        assertEquals("the page's CID_SEND_MAX", 32767, DeliveryRules.NOSTR_LARGEST)
        // a message the page sends, filled with its filler to the very limit (since B3-H11 a body must be one of its messages)
        fun padded(size: Int): String {
            val bare = "{\"v\":2,\"type\":\"foxy-cashu-id\",\"token\":\"cashuBo2F0gaJhaUgA\",\"pad\":\"\"}"
            return bare.replace("\"pad\":\"\"", "\"pad\":\"" + "0".repeat(size - bare.length) + "\"")
        }
        assertEquals(32767, padded(32767).toByteArray().size)
        assertNull(DeliveryRules.nostrProblem(padded(32767)))
        assertEquals("That payment is too large to send over Nostr.", DeliveryRules.nostrProblem(padded(32768)))
        assertNotNull(DeliveryRules.nostrProblem(""))
        assertNotNull("text that is no message of the page's", DeliveryRules.nostrProblem("x".repeat(32767)))
    }

    // MARK: outside audit 2026-11-23, B3-H11: each field held to its shape and size

    private val hex64 = "a".repeat(64)
    private val key66 = "02" + "b".repeat(64)
    private val sig128 = "c".repeat(128)

    private fun lock(tags: String = "[]", nonce: String? = null, data: String? = null, kind: String = "P2PK"): String =
        "[\"$kind\",{\"nonce\":\"${nonce ?: hex64}\",\"data\":\"${data ?: key66}\",\"tags\":$tags}]"

    private fun onionRefuses(payment: Map<String, Any?>, why: String) {
        assertEquals(why, DeliveryRules.NOT_A_PAYMENT, DeliveryRules.onionPaymentProblem(body(payment)))
        assertNull(why, DeliveryRules.onionPaymentBody(body(payment)))
    }

    @Test
    fun eachOfAPaymentsFieldsIsHeldToItsShapeAndSize() {
        val base = mapOf<String, Any?>("proofs" to listOf(proof(0)))
        for (good in listOf(
            mapOf("mint" to "https://mint.minibits.cash/Bitcoin", "unit" to "sat", "id" to "0f3a9c1e", "from" to "0123456789abcdef"),
            mapOf("mint" to "https://8333.space:3338", "unit" to "usd", "id" to "till:00ff00ff00ff00ff:12.1"),
            mapOf("mint" to "http://" + "m".repeat(56) + ".onion", "unit" to "msat", "id" to "6f1b2c3d-1111-4222-8333-944445555666"),
            mapOf("mint" to "https://" + "a".repeat(504), "memo" to "é".repeat(100)),
        )) {
            assertNull(good.toString(), DeliveryRules.onionPaymentProblem(body(base + good)))
        }
        onionRefuses(base.with("mint" to "https://" + "a".repeat(505)), "a mint over 512 bytes")
        onionRefuses(base.with("mint" to "http://mint.example.com"), "http that is not an onion")
        onionRefuses(base.with("mint" to "https://mint.example.com\n"), "a last newline")
        onionRefuses(base.with("mint" to "https://user@mint.example.com"), "a sign-in")
        onionRefuses(base.with("mint" to "https://mint.example.com/?seed=abandon"), "a query")
        onionRefuses(base.with("mint" to "https://mint.example.com/#abandon"), "a fragment")
        onionRefuses(base.with("mint" to "ftp://mint.example.com"), "not a web address")
        onionRefuses(base.with("mint" to "abandon abandon abandon"), "words")
        onionRefuses(base.with("unit" to "s".repeat(17)), "a unit over 16")
        onionRefuses(base.with("unit" to "s a t"), "a unit that is not a word")
        onionRefuses(base.with("unit" to "sat\n"), "a unit with a last newline")
        onionRefuses(base.with("id" to "a".repeat(257)), "an id over 256")
        onionRefuses(base.with("id" to "café"), "an id that is not ASCII")
        onionRefuses(base.with("id" to "a\tb"), "an id with a control character")
        onionRefuses(base.with("id" to "abc\n"), "an id with a last newline")
        onionRefuses(base.with("from" to "Ana"), "a name: the page sends a payer's tag, 16 hex")
        onionRefuses(base.with("from" to "0123456789abcdef0"), "a tag over 16")
        onionRefuses(base.with("from" to "0123456789abcdef\n"), "a tag with a last newline")
        // memo counted in bytes: 101 é are 101 characters and 202 bytes
        onionRefuses(base.with("memo" to "é".repeat(101)), "a memo over 200 bytes")
        onionRefuses(base.with("changeTo" to key66 + "\n"), "a change key with a last newline")
        // Android: a port that is not figures, a percent that escapes nothing, and a JSON null are refused too
        onionRefuses(base.with("mint" to "https://mint.example:abc"), "a port that is not figures")
        onionRefuses(base.with("mint" to "https://mint.example/%zz"), "a percent that escapes nothing")
        onionRefuses(base.with("mint" to null), "a mint that is null")
    }

    @Test
    fun aProofsLockIsFoxysP2PKAndNothingElse() {
        fun paysWith(secret: String) = body(mapOf("proofs" to listOf(proof(0).with("secret" to secret))))
        // the locks Foxy makes: none, a date and a refund key, the one-signature flag (08a-flashcard.js `cardSecret`, cashu-ts)
        for (good in listOf(
            lock(),
            lock("[[\"locktime\",\"1767225600\"],[\"refund\",\"$key66\"],[\"sigflag\",\"SIG_ALL\"]]"),
            lock("[[\"sigflag\",\"SIG_INPUTS\"],[\"n_sigs\",\"1\"],[\"pubkeys\",\"$key66\"],[\"n_sigs_refund\",\"1\"]]"),
            "[\"P2PK\",{\"nonce\":\"$hex64\",\"data\":\"$key66\"}]",
        )) {
            assertNull(good, DeliveryRules.onionPaymentProblem(paysWith(good)))
        }
        for ((bad, why) in listOf(
            hex64 + "\n" to "a plain secret with a last newline",
            lock(kind = "HTLC") to "a kind Foxy does not make",
            lock(nonce = "a".repeat(63)) to "a nonce of 63",
            lock(nonce = "a".repeat(3000)) to "a nonce of 3,000",
            lock(nonce = "abandon abandon abandon") to "words for a nonce",
            lock(data = "02" + "b".repeat(63)) to "data that is not a key",
            lock(data = "b".repeat(64)) to "an x-only key",
            lock(data = "z".repeat(3000)) to "data of 3,000",
            lock("[[\"note\",\"abandon\"]]") to "a tag NUT-11 does not have",
            lock("[[\"locktime\",\"1\"],[\"locktime\",\"2\"]]") to "a tag said twice",
            lock("[[\"locktime\"]]") to "a tag with no value",
            lock("[[\"refund\",\"abandon abandon\"]]") to "a value with a space",
            lock("[[\"refund\",\"" + "a".repeat(67) + "\"]]") to "a value over 66",
            lock("[[\"pubkeys\"" + ",\"$key66\"".repeat(11) + "]]") to "eleven keys",
            lock("[" + listOf("sigflag", "n_sigs", "pubkeys", "locktime", "refund", "n_sigs_refund", "x", "y", "z")
                .joinToString(",") { "[\"$it\",\"1\"]" } + "]") to "nine tags",
            lock("[[\"locktime\",1]]") to "a value that is not a string",
            lock("null") to "tags that are null (Foxy's own shape has none or a list)",
        )) {
            assertNotNull(why, DeliveryRules.onionPaymentProblem(paysWith(bad)))
        }
    }

    /**
     * The messages the page sends over Nostr (08e-cashu-id.js, 08j-card-delivery.js, 08k-card-dropoff.js, 08d-till.js), as it
     * makes them, each passes; anything else, or one of them with a key it does not have or of another shape, does not.
     */
    @Test
    fun aNostrBodyIsOneOfThePagesMessages() {
        val token = "cashuBo2FteBtodHRwczovL21pbnQubWluaWJpdHMuY2FzaGhh"
        val cardDrop = mapOf<String, Any?>("v" to 1, "type" to "foxy-card-drop", "W" to 2920, "j" to 0, "id" to hex64.take(32),
            "D" to 1767225600, "token" to token, "tag" to "", "sig" to sig128, "own" to sig128, "mark" to sig128, "pad" to "000")
        val messages: List<Map<String, Any?>> = listOf(
            mapOf("mint" to "https://mint.example", "unit" to "sat", "id" to "0f3a9c1e", "proofs" to listOf(proof(0), proof(1))),
            // a till's: its pieces' amounts as their digits, as it kept them (08d-till.js `tillBodyOf`)
            mapOf("id" to "till:00ff00ff00ff00ff:3.1", "mint" to "https://mint.example", "unit" to "sat", "memo" to "till",
                "proofs" to listOf(proof(0).with("amount" to "16")),
                "tip" to 100, "base" to 900, "at" to 1767225600, "n" to hex64.take(32), "payHash" to hex64, "forUnit" to "usd", "value" to 125,
                "rate" to 90000, "notSale" to true),
            mapOf("v" to 2, "type" to "foxy-cashu-id", "token" to token, "E" to key66, "from" to "ecashid1qqqsyqcyq5rqwzqf", "tag" to hex64,
                "note" to "for the café ☕", "pad" to "0000"),
            mapOf("v" to 1, "type" to "foxy-cashu-id-copy", "token" to token, "E" to key66, "contact" to "ecashid1qqqsyqcyq5rqwzqf",
                "to" to "nprofile1qqsrhuxx8l9ex335q7he0f09aej04zpazpl0ne2cgukyawd24mayt8g", "locktime" to 1767225600, "index" to 3,
                "refund" to key66, "name" to "Ana’s shop", "mint" to "https://mint.example", "unit" to "sat", "amount" to 21, "at" to 1767225600000L,
                "sentAt" to null, "pad" to ""),
            mapOf("v" to 1, "type" to "foxy-cashu-ids", "next" to 3, "ids" to listOf(listOf(0, "Ecash ID"), listOf(2, "Shop")),
                "at" to 1767225600000L, "tag" to hex64, "pad" to "0"),
            cardDrop,
            mapOf("v" to 1, "type" to "foxy-card-pickup", "W" to 2920, "j" to 0, "id" to hex64.take(32), "D" to 0, "token" to hex64 + hex64, "sig" to sig128),
            mapOf("v" to 1, "type" to "foxy-card-handoff", "W" to 2920, "j" to 0, "id" to hex64.take(32), "D" to 1767225600, "token" to token,
                "sig" to sig128, "pad" to "00"),
            mapOf("v" to 1, "type" to "foxy-card-drop-copy", "id" to hex64.take(32), "card" to key66, "refundKey" to key66, "index" to 4, "ownerC" to 0,
                "mint" to "https://mint.example", "unit" to "sat", "amount" to 64, "D" to 1767225600, "at" to 1767225600000L, "token" to token, "from" to "",
                "incoming" to false, "kept" to false, "checked" to true, "sid" to "", "stag" to ""),
            mapOf("v" to 1, "type" to "foxy-dropoff-grants", "card" to key66, "refundKey" to key66, "index" to 4, "ownerC" to 1, "at" to 1767225600000L,
                "grants" to listOf(mapOf("id" to hex64.take(32), "j" to 1, "gen" to 0, "name" to "Grandma", "state" to "active", "seq" to 2,
                    "lastWeek" to 2921, "deletedAt" to 0, "at" to 1767225600000L))),
            mapOf("v" to 1, "type" to "foxy-dropoff-batch", "tag" to hex64.take(32), "seq" to 2, "issued" to 1767225600, "state" to "active", "j" to 1,
                "mint" to "https://mint.example", "unit" to "sat", "maxPiece" to 64, "dates" to listOf(listOf(1767225600, key66, key66)),
                "weeks" to listOf(listOf(2920, key66, hex64)), "sig" to sig128),
            mapOf("v" to 1, "type" to "foxy-dropoff-got", "C" to 2920, "tag" to hex64.take(32), "ids" to listOf(hex64.take(32)),
                "hs" to listOf(hex64), "sig" to sig128),
            mapOf("v" to 1, "type" to "foxy-dropoff-again", "C" to 2920, "id" to hex64.take(32), "tag" to hex64.take(32),
                "drop" to cardDrop, "sig" to sig128, "pad" to "0"),
        )
        for (m in messages) assertNull((m["type"] ?: "a payment").toString(), DeliveryRules.nostrProblem(json(m)))
        // a version written 2.0 is the version 2
        assertNull(DeliveryRules.nostrProblem(json(messages[2]).replace("\"v\":2", "\"v\":2.0")))
        val words = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        val refused = "That is not a message Foxy will send over Nostr."
        for ((bad, why) in listOf(
            words to "the words, as text",
            json(mapOf("words" to words)) to "an object that is no message",
            json(mapOf("v" to 1, "type" to "foxy-seed", "words" to words)) to "a type the page does not send",
            json(messages[0].with("note" to words)) to "a payment with a key a payment does not have",
            json(messages[0].with("mint" to "https://mint.example/?$words")) to "a payment's mint with a query",
            json(messages[1].with("codeOf" to words)) to "a till's field of another shape",
            json(messages[2].with("words" to words)) to "an Ecash ID payment with a key it does not have",
            json(messages[2].with("note" to "n".repeat(561))) to "a note over its size",
            json(messages[2].with("pad" to words)) to "filler that is not zeros",
            json(messages[2].with("token" to words)) to "a token that is not one",
            json(messages[2].with("v" to 3)) to "a version the page does not send",
            json(messages[3].with("name" to "n".repeat(257))) to "a name over its size",
            json(messages[4].with("ids" to listOf(listOf(0, words + words + words)))) to "an ID's name over its size",
            json(messages[5].with("sig" to words)) to "a signature that is not hex",
            json(messages[5].with("W" to "2920")) to "a week that is not a number",
            json(messages[5].with("W" to -1)) to "a week below 0",
            json(messages[9].with("grants" to listOf(mapOf("id" to "x", "words" to words)))) to "a grant with a key it does not have",
            json(messages[10].with("weeks" to listOf(listOf(2920, key66, hex64, words)))) to "a row longer than its shape",
            json(messages[12].with("drop" to mapOf("v" to 1, "type" to "foxy-card-drop", "token" to token, "words" to words))) to
                "a drop inside with a key it does not have",
            json(mapOf("v" to 2, "type" to "foxy-cashu-id")) to "an Ecash ID payment with no token",
            json(messages[1].with("proofs" to listOf(proof(0).with("amount" to "016")))) to "an amount's digits with a 0 first",
            json(messages[1].with("proofs" to listOf(proof(0).with("amount" to "1e3")))) to "an amount that is not digits",
            json(messages[2].with("type" to null)) to "a type that is null",
        )) {
            assertEquals(why, refused, DeliveryRules.nostrProblem(bad))
        }
    }

    /**
     * The relays a Nostr send goes to: the request's relays Foxy ships or the person allowed (HostApprovals), the others left
     * out; a request naming only relays of neither kind asks about its first, and one naming none goes to Foxy's own.
     */
    @Test
    fun aRelayIsOneFoxyShipsOrOneThePersonAllowed() {
        val shipped = listOf("wss://relay.damus.io", "wss://relay.primal.net", "wss://relay.minibits.cash")
        val allowed: (String) -> Boolean = { it == "relay.allowed.example" }
        val mixed = DeliveryRules.relaysAllowed(listOf("wss://relay.damus.io/", "wss://evil.example", "wss://relay.allowed.example"), shipped, allowed)
        assertEquals("the one nobody allowed is left out", listOf("wss://relay.damus.io/", "wss://relay.allowed.example"), mixed.send)
        assertNull(mixed.ask)
        val strangers = DeliveryRules.relaysAllowed(listOf("wss://Evil.Example.", "wss://other.example"), shipped, allowed)
        assertEquals(emptyList<String>(), strangers.send)
        assertEquals("the first relay it names is asked about", "evil.example", strangers.ask)
        val none = DeliveryRules.relaysAllowed(emptyList(), shipped, allowed)
        assertEquals("no relay named: Foxy's own, nothing asked", shipped, none.send)
        assertNull(none.ask)
        val notRelays = DeliveryRules.relaysAllowed(listOf("https://relay.damus.io", "nope"), shipped, allowed)
        assertEquals(emptyList<String>(), notRelays.send)
        assertNull("nothing that is a relay: nothing to ask about, nothing sent", notRelays.ask)
        assertEquals("a shipped relay in capitals is still one", listOf("wss://RELAY.PRIMAL.NET"),
            DeliveryRules.relaysAllowed(listOf("wss://RELAY.PRIMAL.NET"), shipped) { false }.send)
    }

    /** What the page really sent in the node suites (iOS tests/fixtures/delivery-bodies.json), every kind of body: none is refused. */
    @Test
    fun everyBodyThePageSentInTheSuitesIsSent() {
        val list = TestSupport.fixture("delivery-bodies.json") as List<Map<String, String>>
        assertTrue(list.size > 20)
        val kinds = HashSet<String>()
        for (one in list) {
            val action = one.getValue("action")
            val text = one.getValue("body")
            kinds.add(action + " " + (one["kind"] ?: ""))
            if (action == "onionPost") {
                assertNull("${one["suite"]}: ${text.take(200)}", DeliveryRules.onionPaymentProblem(text.toByteArray(Charsets.UTF_8)))
            } else {
                assertNull("${one["suite"]}: ${text.take(200)}", DeliveryRules.nostrProblem(text))
            }
        }
        assertTrue(kinds.sorted().toString(), kinds.size >= 6)
    }

    // MARK: review of b40/delivery-rules

    /**
     * F1: a till forwards a payer's pieces to its keeper as they came (08d-till.js `tillOutboxAdd(... ecash: true)`), and its
     * `readPayment` takes any NUT-10 piece: what is held is their size, not Foxy's own shape. An onion payment stays strict.
     */
    @Test
    fun aTillForwardsAnotherWalletsPiecesAsTheyCame() {
        val nutshell = mapOf<String, Any?>("id" to "009a1f293253e41e", "amount" to 8, "C" to key66,
            "secret" to "[\"P2PK\",{\"nonce\":\"" + "c".repeat(32) + "\",\"data\":\"$key66\",\"tags\":[[\"sigflag\",\"SIG_INPUTS\"],[\"e\",\"note\"]]}]",
            "dleq" to mapOf("e" to "1".repeat(63), "s" to "2".repeat(62)))
        val older = mapOf<String, Any?>("id" to "I2yN+iRYfkzT", "amount" to "4", "C" to key66, "secret" to "aGVsbG8gd29ybGQgdGhpcyBpcyBhIHNlY3JldA==")
        val nullTags = mapOf<String, Any?>("id" to "009a1f293253e41e", "amount" to 2, "C" to key66,
            "secret" to "[\"P2PK\",{\"nonce\":\"abc123\",\"data\":\"$key66\",\"tags\":null}]",
            "witness" to "{\"signatures\":[\"" + "f".repeat(126) + "\"]}")
        val htlc = mapOf<String, Any?>("id" to "009a1f293253e41e", "amount" to 1, "C" to key66,
            "secret" to "[\"HTLC\",{\"nonce\":\"$hex64\",\"data\":\"$hex64\",\"tags\":[[\"pubkeys\",\"$key66\"]]}]",
            "witness" to mapOf("preimage" to hex64, "signatures" to listOf(sig128)))
        val till = mapOf<String, Any?>("id" to "till:00ff00ff00ff00ff:4", "mint" to "https://mint.example", "unit" to "sat", "memo" to "till",
            "codeOf" to "pieces", "proofs" to listOf(nutshell, older, nullTags, htlc))
        assertNull("a till passes on what its payer handed it", DeliveryRules.nostrProblem(json(till)))
        // an onion payment, which only Foxy makes, is still held to Foxy's own shape
        assertNotNull(DeliveryRules.onionPaymentProblem(body(mapOf("proofs" to listOf(nutshell)))))
        // and the sizes still hold
        val refused = "That is not a message Foxy will send over Nostr."
        fun with(piece: Map<String, Any?>) = json(till.with("proofs" to listOf(piece)))
        fun lock(nonce: String = "abc", data: String = "02ab", tags: String = "[]") = "[\"P2PK\",{\"nonce\":\"$nonce\",\"data\":\"$data\",\"tags\":$tags}]"
        for ((piece, why) in listOf(
            nutshell.with("secret" to lock(nonce = "n".repeat(129))) to "a nonce over 128",
            nutshell.with("secret" to lock(nonce = "a b\\n")) to "a nonce with a control character",
            nutshell.with("secret" to lock(data = "a".repeat(67))) to "data over 66",
            nutshell.with("secret" to lock(data = "abandon")) to "data that is not hex",
            nutshell.with("secret" to lock(tags = "[" + (0 until 17).joinToString(",") { "[\"t$it\",\"1\"]" } + "]")) to "17 tags",
            nutshell.with("secret" to lock(tags = "[[\"e\",\"" + "x".repeat(129) + "\"]]")) to "a tag value over 128",
            nutshell.with("secret" to "[\"SEED\",{\"nonce\":\"a\",\"data\":\"ab\"}]") to "a kind that is neither P2PK nor HTLC",
            nutshell.with("secret" to "s".repeat(257)) to "a plain secret over 256",
            nutshell.with("dleq" to mapOf("e" to "1".repeat(65), "s" to "2")) to "a DLEQ scalar over 64",
            nutshell.with("id" to "not a keyset!") to "a keyset id of no NUT-02 version",
            nutshell.with("witness" to mapOf("signatures" to listOf(sig128), "words" to "abandon")) to "a witness with a key it does not have",
        )) {
            assertEquals(why, refused, DeliveryRules.nostrProblem(with(piece)))
        }
    }

    /** F2: an owner's "got" says up to 128 drop-offs at once (08k-card-dropoff.js `DO_ACK_IDS`). */
    @Test
    fun anOwnersGotNamesUpTo128DropOffs() {
        fun got(n: Int) = json(mapOf("v" to 1, "type" to "foxy-dropoff-got", "C" to 2920, "tag" to hex64.take(32),
            "ids" to List(n) { hex64.take(32) }, "hs" to List(n) { hex64.take(32) }, "sig" to sig128))
        assertNull(DeliveryRules.nostrProblem(got(128)))
        assertNotNull(DeliveryRules.nostrProblem(got(129)))
    }

    /** F3: NUT-18's `i` is any string: printable ASCII up to 256 bytes is sent. */
    @Test
    fun aRequestIdIsAnyPrintableAsciiUpTo256() {
        for (id in listOf("abc+/=", "order #1042 for Ana", "i".repeat(256), "~!@$%^&*()[]{}<>?,;'\"`|\\")) {
            assertNull(id, DeliveryRules.onionPaymentProblem(body(mapOf("proofs" to listOf(proof(0)), "id" to id))))
        }
    }

    /** F4: for build 3 relays are not gated (as 2.1): every relay the request names is tried, nothing asked. */
    @Test
    fun relaysAreNotGatedUntilTheKeeperTurnsItOn() {
        assertFalse(DeliveryRules.GATE_RELAYS)
        val shipped = listOf("wss://relay.damus.io")
        val listed = listOf("wss://relay.cashu.me", "wss://nos.lol")
        val pick = DeliveryRules.relaysToTry(listed, shipped) { false }
        assertEquals("every listed relay is tried", listed, pick.send)
        assertNull("and nothing is asked", pick.ask)
        assertEquals("none named: NostrDelivery goes to Foxy's own, as before", emptyList<String>(),
            DeliveryRules.relaysToTry(emptyList(), shipped) { false }.send)
    }

    /** F5: a mint's path may hold an `@`, as the wallet's own rule takes it (`mintUrlProblem`); a sign-in may not. */
    @Test
    fun aMintsPathMayHoldAnAt() {
        assertNull(DeliveryRules.onionPaymentProblem(body(mapOf("proofs" to listOf(proof(0)), "mint" to "https://mint.example/@shop"))))
        assertNotNull(DeliveryRules.onionPaymentProblem(body(mapOf("proofs" to listOf(proof(0)), "mint" to "https://ana@mint.example/x"))))
        assertNotNull(DeliveryRules.onionPaymentProblem(body(mapOf("proofs" to listOf(proof(0)), "mint" to "https://@mint.example"))))
    }

    /**
     * Review round 2: offline, a payment may hand on rows that came locked to this phone (16b-two-balances.js `exactWithLocked`,
     * `forwardLocked`), signed for with a witness, and another wallet made them. Over an onion such a piece is held to the
     * passed-on rules; a piece with no witness is Foxy's own and keeps Foxy's shape.
     */
    @Test
    fun anOnionPaymentHandsOnAnotherWalletsLockedPieceWithItsWitness() {
        val foreign = "[\"P2PK\",{\"nonce\":\"" + "c".repeat(32) + "\",\"data\":\"$key66\",\"tags\":[[\"e\",\"note\"]]}]"
        val signed = proof(0).with("secret" to foreign, "witness" to "{\"signatures\":[\"$sig128\"]}",
            "dleq" to mapOf("e" to "1".repeat(63), "s" to "2".repeat(64)))
        assertNull(DeliveryRules.onionPaymentProblem(body(mapOf("proofs" to listOf(proof(1), signed), "mint" to "https://mint.example", "unit" to "sat"))))
        val sent = DeliveryRules.onionPaymentBody(body(mapOf("proofs" to listOf(signed))))?.let { Json.parse(String(it)) as Map<String, Any?> }
        assertEquals("sent as it came", foreign, ((sent?.get("proofs") as? List<Map<String, Any?>>)?.first()?.get("secret")))
        assertNotNull("with no witness: Foxy's own shape", DeliveryRules.onionPaymentProblem(body(mapOf("proofs" to listOf(proof(0).with("secret" to foreign))))))
        val huge = "[\"P2PK\",{\"nonce\":\"" + "n".repeat(129) + "\",\"data\":\"$key66\"}]"
        assertNotNull("the sizes still hold", DeliveryRules.onionPaymentProblem(body(mapOf("proofs" to listOf(signed.with("secret" to huge))))))
        assertNotNull("and the witness is still a witness",
            DeliveryRules.onionPaymentProblem(body(mapOf("proofs" to listOf(signed.with("witness" to "{\"words\":\"abandon\"}"))))))
    }

    // MARK: RT-X1 (outside red team 2), Android

    /** A key named twice, at any depth, is no message: the check read one copy and the wire carried both. */
    @Test
    fun aKeyNamedTwiceAnywhereIsRefused() {
        val token = "cashuB" + "a".repeat(40)
        val one = """{"v":"2","type":"foxy-cashu-id","token":"$token"}"""
        assertNull(DeliveryRules.nostrProblem(one))
        // Android's parser kept the last copy: the hidden one went first
        assertEquals(DeliveryRules.NOT_A_NOSTR_MESSAGE,
            DeliveryRules.nostrProblem("""{"v":"2","type":"seed words here","type":"foxy-cashu-id","token":"$token"}"""))
        val till = """{"proofs":[{"id":"00ad268c4d1f5826","amount":1,"secret":"${"a".repeat(64)}","C":"02${"b".repeat(64)}"}],"memo":"SEED","memo":"hi"}"""
        assertEquals(DeliveryRules.NOT_A_NOSTR_MESSAGE, DeliveryRules.nostrProblem(till))
        // inside a proof, and inside a secret, which goes as it is written
        val inProof = """{"proofs":[{"id":"00ad268c4d1f5826","amount":1,"amount":1,"secret":"${"a".repeat(64)}","C":"02${"b".repeat(64)}"}]}"""
        assertEquals(DeliveryRules.NOT_A_NOSTR_MESSAGE, DeliveryRules.nostrProblem(inProof))
        val secret = "[\"P2PK\",{\"nonce\":\"${"1".repeat(64)}\",\"data\":\"02${"c".repeat(64)}\",\"nonce\":\"hidden\"}]"
        assertFalse(DeliveryRules.isSecret(secret))
        assertFalse(DeliveryRules.isPassedOnSecret(secret))
        assertNull(DeliveryRules.onionPaymentBody(body(mapOf("proofs" to listOf(proof(0).with("secret" to secret))))))
        assertFalse(DeliveryRules.isPassedOnWitness("{\"signatures\":[\"ab\"],\"signatures\":[\"cd\"]}"))
    }

    /**
     * What goes over Nostr is the page's own text, once it reads with no key twice and holds its shape: never written again,
     * because a Drop Off ID batch is signed over JSON.stringify's key order (08k `doBatchDigest`; iOS review of rt2).
     */
    @Test
    fun aNostrBodyGoesAsThePageWroteIt() {
        val token = "cashuB" + "a".repeat(40)
        val spelled = "{\"v\":\"2\",\"type\":\"foxy-cashu-id\",\"token\":\"$token\",\"note\":\"\\u0041 </b> & \u2028\"}"
        assertNull(DeliveryRules.nostrProblem(spelled))
        assertEquals(spelled, DeliveryRules.nostrBody(spelled))
        // a till's rate is any number
        val rate = """{"proofs":[{"id":"00ad268c4d1f5826","amount":"1","secret":"${"a".repeat(64)}","C":"02${"b".repeat(64)}"}],"rate":64.125}"""
        assertEquals(rate, DeliveryRules.nostrBody(rate))
        // a drop-off batch in the page's own key order (08k), signed over that order: byte for byte as it was
        val key = "02" + "c".repeat(64)
        val batch = """{"v":"1","type":"foxy-dropoff-batch","tag":"t1","seq":3,"issued":1790000000,"state":"live","j":2,""" +
            """"mint":"https://mint.example","unit":"sat","maxPiece":1000,"dates":[[20400,"$key","$key"]],""" +
            """"weeks":[[2914,"$key","${"d".repeat(64)}"]],"sig":"${"e".repeat(128)}"}"""
        assertNull(DeliveryRules.nostrProblem(batch))
        assertEquals("sent byte for byte", batch, DeliveryRules.nostrBody(batch))
    }

    /**
     * Note 3 (REVIEW-rt2): whitespace outside a string is refused over Nostr. JSON.stringify never writes any, so it could
     * only be a channel within the size; inside a string it is the string's own and stays.
     */
    @Test
    fun whitespaceOutsideAStringIsNoNostrBody() {
        val token = "cashuB" + "a".repeat(40)
        val bare = """{"v":"2","type":"foxy-cashu-id","token":"$token","note":"a b\tc"}"""
        assertNull(DeliveryRules.nostrProblem(bare))
        assertEquals(bare, DeliveryRules.nostrBody(bare))
        for (spaced in listOf(
            " $bare", "$bare ", "$bare\n", bare.replace(",\"type\"", ", \"type\""), bare.replace("\"v\":", "\"v\" :"),
            bare.replace("{\"v\"", "{\r\n\"v\""), bare.replace(",\"token\"", ",\t\"token\""),
        )) {
            assertEquals(spaced, DeliveryRules.NOT_A_NOSTR_MESSAGE, DeliveryRules.nostrProblem(spaced))
            assertNull(spaced, DeliveryRules.nostrBody(spaced))
        }
        // a payment in arrays too, and an escaped quote does not end the string early
        val pay = """{"proofs":[{"id":"00ad268c4d1f5826","amount":1,"secret":"${"a".repeat(64)}","C":"02${"b".repeat(64)}"}],"memo":"say \" hi"}"""
        assertNull(DeliveryRules.nostrProblem(pay))
        assertEquals(DeliveryRules.NOT_A_NOSTR_MESSAGE, DeliveryRules.nostrProblem(pay.replace("[{", "[ {")))
        assertEquals(DeliveryRules.NOT_A_NOSTR_MESSAGE, DeliveryRules.nostrProblem(pay.replace("hi\"}", "hi\" }")))
    }

    /** An empty witness switched a piece to the looser passed-on rules: one signature or a preimage at least. */
    @Test
    fun anEmptyWitnessIsNoWitness() {
        val sig = "f".repeat(128)
        assertFalse(DeliveryRules.isPassedOnWitness("{\"signatures\":[]}"))
        assertFalse(DeliveryRules.isPassedOnWitness(mapOf("signatures" to emptyList<Any>())))
        assertTrue(DeliveryRules.isPassedOnWitness("{\"signatures\":[\"$sig\"]}"))
        assertTrue("an HTLC's preimage with no signature", DeliveryRules.isPassedOnWitness("{\"preimage\":\"${"1".repeat(64)}\",\"signatures\":[]}"))
        assertTrue(DeliveryRules.isPassedOnWitness(mapOf("preimage" to "ab")))
        // so a loose secret behind an empty witness is refused over an onion
        val loose = proof(0).with("secret" to "any-printable-text-not-hex", "witness" to "{\"signatures\":[]}")
        assertNull(DeliveryRules.onionPaymentBody(body(mapOf("proofs" to listOf(loose)))))
    }

    /** An onion payment is written without the page's escapes, and held to the inbox's largest once written. */
    @Test
    fun anOnionPaymentIsHeldToItsLargestAfterItIsWritten() {
        val plain = DeliveryRules.onionPaymentBody(body(mapOf("proofs" to listOf(proof(0)), "memo" to "<&>")))!!
        assertTrue(String(plain), String(plain).contains("\"memo\":\"<&>\""))
        // a memo of 200 control characters is 200 bytes read and 1,200 written: still within the largest, so it goes
        val ctl = "\u0001".repeat(200)
        assertNotNull(DeliveryRules.onionPaymentBody(body(mapOf("proofs" to listOf(proof(0)), "memo" to ctl))))
    }

    /** `wss://evil.com\@relay.damus.io/` read as relay.damus.io; the HTTP client connects to evil.com. A `\` is no relay. */
    @Test
    fun aRelaysHostIsTheOneTheConnectionGoesTo() {
        assertNull(DeliveryRules.relayHost("wss://evil.com\\@relay.damus.io/"))
        assertNull(DeliveryRules.relayHost("wss://evil.com\\.relay.damus.io/"))
        assertEquals("relay.damus.io", DeliveryRules.relayHost("wss://relay.damus.io/"))
        assertEquals("relay.damus.io", DeliveryRules.relayHost("wss://someone@relay.damus.io:443/x?y#z"))
        assertEquals("::1", DeliveryRules.relayHost("wss://[::1]:7777"))
        assertEquals("evil.example", DeliveryRules.relayHost("wss://Evil.Example."))
        assertNull(DeliveryRules.relayHost("https://relay.damus.io"))
        assertNull(DeliveryRules.relayHost("wss://"))
        val shipped = listOf("wss://relay.damus.io")
        val sneaky = DeliveryRules.relaysAllowed(listOf("wss://evil.com\\@relay.damus.io/"), shipped) { false }
        assertTrue("not taken for a shipped relay", sneaky.send.isEmpty())
    }
}
