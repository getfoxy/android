package io.islandbitcoin.foxy.flashcard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rotating card tag's fragment, read for the first screen only (RotatingTag.kt), against the card program's own
 * vectors, and every route on its way to the page (CardTapDelivery): getfoxy/iOS `FoxyTests/CardTagTests.swift` at
 * d7a00a41, case for case. iOS's first-run arrival case is not here: Android has no arrivals (`_arrived` is LATER).
 */
class RotatingTagTest {
    private fun bytes(hex: String): ByteArray = RotatingTag.hexBytes(hex)!!
    private fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private val c1 = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
    private val c3 = "509bc5c1b9803489c07206216ea710d04a28f3a296d23a6332ff8c505c17fb4e"
    private val cardA = "02" + "a1".repeat(32)
    private val cardB = "03" + "b2".repeat(32)
    private val r1 = "0123456789abcdeffedcba9876543210"

    /** The three vectors of the card program's spec (TAG-SPEC, computed with Python's hashlib and hmac). */
    @Test
    fun theCardProgramsVectors() {
        assertEquals("d535d7590e7a1459ef2501f958b06e2683ca196848454ba969ac10462db7c9d0", hex(RotatingTag.key(bytes(c1))))
        assertEquals("000000000000000000000000000000004fe881e85d9bc23e", RotatingTag.fragment(bytes(c1), ByteArray(16)))
        assertEquals("0123456789abcdeffedcba987654321063564fb9e14298a1", RotatingTag.fragment(bytes(c1), bytes(r1)))
        assertEquals("ecc8d6316ab43774812f78edc5384b2b7912fc19971216a5455369d29986900f", hex(RotatingTag.key(bytes(c3))))
        assertEquals("ffffffffffffffffffffffffffffffffbcb614027c0522f5", RotatingTag.fragment(bytes(c3), ByteArray(16) { 0xff.toByte() }))
        assertEquals("CashuCard/tag-address", String(RotatingTag.LABEL, Charsets.US_ASCII))
    }

    private val owned: List<RotatingTag.Owned> get() = listOf(RotatingTag.Owned(cardA, bytes(c1)), RotatingTag.Owned(cardB, bytes(c3)))

    /** `#new`: the set-up, with no card looked at. */
    @Test
    fun newIsTheSetUp() {
        var asked = 0
        assertEquals(RotatingTag.Route.New, RotatingTag.route("https://getfoxy.io/card#new") { asked++; owned })
        assertEquals(RotatingTag.Route.New, RotatingTag.route("https://getfoxy.io/card/#new") { owned })
        assertEquals("no card's secret is read for #new", 0, asked)
    }

    /** A fragment made with one of this phone's cards' c opens that card, whichever it is in the list. */
    @Test
    fun aFragmentOfOneOfThisPhonesCardsIsThatCard() {
        val a = RotatingTag.fragment(bytes(c1), bytes(r1))
        val b = RotatingTag.fragment(bytes(c3), ByteArray(16) { 0xff.toByte() })
        assertEquals(RotatingTag.Route.Mine(cardA), RotatingTag.route("https://getfoxy.io/card#$a") { owned })
        assertEquals(RotatingTag.Route.Mine(cardB), RotatingTag.route("https://getfoxy.io/card#$b") { owned })
        assertEquals(RotatingTag.Route.Mine(cardB), RotatingTag.route("https://getfoxy.io/card/#$b") { owned })
    }

    /** Another card's key, this phone's card's key with a check one bit off, or a phone with no cards: SET AMOUNT. */
    @Test
    fun anotherCardsFragmentIsSomeoneElses() {
        val theirs = RotatingTag.fragment(ByteArray(32) { 0x42 }, bytes(r1))
        assertEquals(RotatingTag.Route.Other, RotatingTag.route("https://getfoxy.io/card#$theirs") { owned })
        val a = RotatingTag.fragment(bytes(c1), bytes(r1)).toCharArray()
        a[a.size - 1] = if (a[a.size - 1] == '1') '0' else '1'
        assertEquals(RotatingTag.Route.Other, RotatingTag.route("https://getfoxy.io/card#" + String(a)) { owned })
        val mine = RotatingTag.fragment(bytes(c1), bytes(r1))
        val swapped = "1123456789abcdeffedcba9876543210" + mine.takeLast(16)
        assertEquals(RotatingTag.Route.Other, RotatingTag.route("https://getfoxy.io/card#$swapped") { owned })
        assertEquals("a phone with no cards", RotatingTag.Route.Other, RotatingTag.route("https://getfoxy.io/card#$mine") { emptyList() })
    }

    /** A fragment read before and handed over again opens the same card again: only a hint for the first screen. */
    @Test
    fun aReplayedFragmentIsTheSameHintAgain() {
        val a = "https://getfoxy.io/card#" + RotatingTag.fragment(bytes(c1), bytes(r1))
        assertEquals(RotatingTag.Route.Mine(cardA), RotatingTag.route(a) { owned })
        assertEquals(RotatingTag.Route.Mine(cardA), RotatingTag.route(a) { owned })
    }

    /** The plain address, and every fragment that is not exactly `new` or 48 lowercase hex characters: plain, no secret read. */
    @Test
    fun everythingElseIsPlainAndReadsNoSecret() {
        val good = RotatingTag.fragment(bytes(c1), bytes(r1))
        val base = "https://getfoxy.io/card"
        val rest = good.drop(1)
        val fragments = listOf(
            "", "#", "#top", "#NEW", "#new2", "#ne",
            "#" + good.dropLast(1), "#" + good + "0", "#" + good + "00", "#" + "ab".repeat(4096),
            "#" + good.uppercase(), "#A$rest",
            "#%30$rest", "%23$good", "#%6eew",
            "#%3Cscript%3Ealert(1)%3C/script%3E", "#');alert(1);('", "#javascript:alert(1)", "#new');alert('",
            "?x=1#$good", "?#new", "##$good", "#" + good.take(47) + "#",
            "#" + good.take(32) + "-" + good.takeLast(16),
        )
        val texts = fragments.map { base + it } + listOf("https://getfoxy.io/card/", "https://getfoxy.io/card/#")
        for (text in texts) {
            var asked = 0
            assertEquals(text.take(80), RotatingTag.Route.Plain, RotatingTag.route(text) { asked++; owned })
            assertEquals("no secret read for " + text.take(80), 0, asked)
        }
        assertEquals(RotatingTag.Route.Plain, RotatingTag.route(null) { owned })
        // Android only: the scheme and host as a browser may spell them are not the tag's (iOS reads URL.absoluteString)
        assertEquals(RotatingTag.Route.Plain, RotatingTag.route("HTTPS://GETFOXY.IO/card#new") { owned })
    }

    /** At most [RotatingTag.MOST_CARDS] cards are tried, and a card whose key or c is not one is passed over. */
    @Test
    fun theWorkIsBounded() {
        val mine = "https://getfoxy.io/card#" + RotatingTag.fragment(bytes(c1), bytes(r1))
        val filler = (0 until RotatingTag.MOST_CARDS).map { i -> RotatingTag.Owned("02" + "%064x".format(i + 1), ByteArray(32) { i.toByte() }) }
        assertEquals("the card past the cap is not tried, and is not taken for somebody else's",
            RotatingTag.Route.Plain, RotatingTag.route(mine) { filler + RotatingTag.Owned(cardA, bytes(c1)) })
        assertEquals("not a card's key", RotatingTag.Route.Other, RotatingTag.route(mine) { listOf(RotatingTag.Owned("zz", bytes(c1))) })
        assertEquals("not a c", RotatingTag.Route.Other, RotatingTag.route(mine) { listOf(RotatingTag.Owned(cardA, byteArrayOf(1, 2, 3))) })
    }

    /** Where a card of this phone's may have gone untried, an address none of the others answers is plain, never SET AMOUNT. */
    @Test
    fun unsureIsPlainNeverSomebodyElses() {
        val theirs = "https://getfoxy.io/card#" + RotatingTag.fragment(ByteArray(32) { 0x42 }, ByteArray(16) { 1 })
        val a = "https://getfoxy.io/card#" + RotatingTag.fragment(bytes(c1), ByteArray(16) { 1 })
        assertEquals(RotatingTag.Route.Plain, RotatingTag.routeOf(theirs) { RotatingTag.Mine(owned, unsure = true) })
        assertEquals(RotatingTag.Route.Other, RotatingTag.routeOf(theirs) { RotatingTag.Mine(owned, unsure = false) })
        assertEquals("a match is a match", RotatingTag.Route.Mine(cardA), RotatingTag.routeOf(a) { RotatingTag.Mine(owned, unsure = true) })
        assertEquals(RotatingTag.Route.New, RotatingTag.routeOf("https://getfoxy.io/card#new") { RotatingTag.Mine(emptyList(), unsure = true) })
    }

    @Test
    fun sameIsEquality() {
        assertTrue(RotatingTag.same(byteArrayOf(1, 2, 3), byteArrayOf(1, 2, 3)))
        assertFalse(RotatingTag.same(byteArrayOf(1, 2, 3), byteArrayOf(1, 2, 4)))
        assertFalse(RotatingTag.same(byteArrayOf(1, 2, 3), byteArrayOf(1, 2)))
        assertTrue(RotatingTag.same(ByteArray(0), ByteArray(0)))
    }

    /** The plain address's call as it always was, and fixed words for the others, with the key only where it is a card's key. */
    @Test
    fun thePageCalls() {
        assertEquals(CardAddress.PAGE_CALL, RotatingTag.pageCall(RotatingTag.Route.Plain))
        assertEquals("window.FoxyWallet && window.FoxyWallet._cardTapped && window.FoxyWallet._cardTapped('new')", RotatingTag.pageCall(RotatingTag.Route.New))
        assertEquals("window.FoxyWallet && window.FoxyWallet._cardTapped && window.FoxyWallet._cardTapped('other')", RotatingTag.pageCall(RotatingTag.Route.Other))
        assertEquals("window.FoxyWallet && window.FoxyWallet._cardTapped && window.FoxyWallet._cardTapped('mine', '$cardA')",
            RotatingTag.pageCall(RotatingTag.Route.Mine(cardA)))
        assertEquals(CardAddress.PAGE_CALL, RotatingTag.pageCall(RotatingTag.Route.Mine("02');alert('x")))
    }

    // ---- on its way to the page (CardTapDelivery) ----

    private class Rig(owned: List<RotatingTag.Owned>) {
        val delivery = CardTapDelivery(now = { 0L }, wait = { _, _ -> }, say = { lines.add(it) })
        val calls = ArrayList<String>()
        val lines = ArrayList<String>()
        var secretsRead = 0
        val keysTried = ArrayList<List<String>>()

        init {
            delivery.ownedKeys = { done -> done(CardTapDelivery.OwnedKeys.Keys(owned.map { it.card })) }
            delivery.ownedCards = { keys ->
                secretsRead++
                keysTried.add(keys)
                RotatingTag.Mine(owned.filter { keys.contains(it.card) }, unsure = false)
            }
            delivery.tell = { done -> calls.add(delivery.pageCall); done(true) }
            delivery.pageLoaded()
            delivery.coverChanged(up = false)
        }
    }

    /** Each route reaches the page as its own call, and the next plain address is plain again. */
    @Test
    fun eachRouteReachesThePage() {
        val rig = Rig(owned)
        val a = RotatingTag.fragment(bytes(c1), bytes(r1))
        val theirs = RotatingTag.fragment(ByteArray(32) { 9 }, bytes(r1))
        rig.delivery.received("https://getfoxy.io/card#new")
        rig.delivery.received("https://getfoxy.io/card#$a")
        rig.delivery.received("https://getfoxy.io/card#$theirs")
        rig.delivery.received("https://getfoxy.io/card")
        rig.delivery.received("https://getfoxy.io/card#%3Cscript%3E")
        assertEquals(listOf(RotatingTag.pageCall(RotatingTag.Route.New), RotatingTag.pageCall(RotatingTag.Route.Mine(cardA)), RotatingTag.pageCall(RotatingTag.Route.Other),
            CardAddress.PAGE_CALL, CardAddress.PAGE_CALL), rig.calls)
        assertEquals("secrets read only for the two tagged addresses", 2, rig.secretsRead)
        assertEquals("back to plain once told", RotatingTag.Route.Plain, rig.delivery.route)
        for (line in rig.lines) {
            assertFalse("the log names no fragment, card or route: $line",
                line.contains(a) || line.contains(theirs) || line.contains(cardA) || line.contains("mine") || line.contains("other"))
        }
    }

    /** A launch from the card: the address comes before the page can say which cards are this phone's; it is asked again. */
    @Test
    fun theRouteIsReadWhenThePageCanSay() {
        var waits = 0
        val delivery = CardTapDelivery(now = { 0L }, wait = { _, run -> waits++; run() }, say = {})
        val calls = ArrayList<String>()
        val answers = ArrayDeque(listOf(CardTapDelivery.OwnedKeys.NotYet, CardTapDelivery.OwnedKeys.NotYet, CardTapDelivery.OwnedKeys.Keys(listOf(cardB, cardA))))
        delivery.received("https://getfoxy.io/card#" + RotatingTag.fragment(bytes(c1), bytes(r1)))
        delivery.ownedKeys = { done -> done(answers.removeFirst()) }
        delivery.ownedCards = { keys -> RotatingTag.Mine(owned.filter { keys.contains(it.card) }, unsure = false) }
        delivery.tell = { done -> calls.add(delivery.pageCall); done(true) }
        delivery.pageLoaded()
        assertTrue("the splash is still up", calls.isEmpty())
        delivery.coverChanged(up = false)
        assertEquals(listOf(RotatingTag.pageCall(RotatingTag.Route.Mine(cardA))), calls)
        assertEquals("asked again while the page could not say", 2, waits)
        assertEquals(RotatingTag.Route.Plain, delivery.route)
    }

    /** Only the cards the page lists now are tried, in its order; a list it cannot read is plain; one it no longer lists is somebody else's. */
    @Test
    fun onlyTheCardsThePageListsAreTried() {
        val a = "https://getfoxy.io/card#" + RotatingTag.fragment(bytes(c1), bytes(r1))
        val cases = listOf<Pair<CardTapDelivery.OwnedKeys, RotatingTag.Route>>(
            CardTapDelivery.OwnedKeys.Keys(listOf(cardB, cardA)) to RotatingTag.Route.Mine(cardA),
            CardTapDelivery.OwnedKeys.Keys(listOf(cardB)) to RotatingTag.Route.Other,
            CardTapDelivery.OwnedKeys.Unknown to RotatingTag.Route.Plain,
        )
        for ((answer, expected) in cases) {
            val delivery = CardTapDelivery(now = { 0L }, wait = { _, _ -> }, say = {})
            val calls = ArrayList<String>()
            val tried = ArrayList<List<String>>()
            delivery.ownedKeys = { done -> done(answer) }
            delivery.ownedCards = { keys -> tried.add(keys); RotatingTag.Mine(owned.filter { keys.contains(it.card) }, unsure = false) }
            delivery.tell = { done -> calls.add(delivery.pageCall); done(true) }
            delivery.pageLoaded()
            delivery.coverChanged(up = false)
            delivery.received(a)
            assertEquals(listOf(RotatingTag.pageCall(expected)), calls)
            if (answer is CardTapDelivery.OwnedKeys.Keys) assertEquals("the page's list, in its order", listOf(answer.keys), tried)
            else assertTrue(tried.isEmpty())
        }
    }

    /** One that comes while the page is asked is the one read; one that comes while it is told is the same tap. */
    @Test
    fun anAddressThatComesMeanwhile() {
        val a = "https://getfoxy.io/card#" + RotatingTag.fragment(bytes(c1), bytes(r1))
        val b = "https://getfoxy.io/card#" + RotatingTag.fragment(bytes(c3), bytes(r1))
        val delivery = CardTapDelivery(now = { 0L }, wait = { _, _ -> }, say = {})
        val calls = ArrayList<String>()
        val pendingKeys = ArrayList<(CardTapDelivery.OwnedKeys) -> Unit>()
        val pendingTell = ArrayList<(Boolean) -> Unit>()
        var tried = 0
        delivery.ownedKeys = { done -> pendingKeys.add(done) }
        delivery.ownedCards = { keys -> tried++; RotatingTag.Mine(owned.filter { keys.contains(it.card) }, unsure = false) }
        delivery.tell = { done -> calls.add(delivery.pageCall); pendingTell.add(done) }
        delivery.pageLoaded()
        delivery.coverChanged(up = false)
        delivery.received(a)
        delivery.received(b)
        assertEquals(1, pendingKeys.size)
        pendingKeys.removeAt(0)(CardTapDelivery.OwnedKeys.Keys(listOf(cardA, cardB)))
        assertEquals("the first answer is for an address no longer waiting", 0, tried)
        assertEquals("asked again for the second", 1, pendingKeys.size)
        pendingKeys.removeAt(0)(CardTapDelivery.OwnedKeys.Keys(listOf(cardA, cardB)))
        assertEquals(listOf(RotatingTag.pageCall(RotatingTag.Route.Mine(cardB))), calls)
        delivery.received(a)
        pendingTell.removeAt(0)(true)
        assertEquals(RotatingTag.Route.Plain, delivery.route)
        delivery.cardTapped()
        assertEquals("nothing of the address that came meanwhile is read", 0, pendingKeys.size)
        assertEquals("the plain tap", CardAddress.PAGE_CALL, calls.last())
    }

    /** Android only: a question for the cards out to a page whose process ended is forgotten, and the reloaded page is asked. */
    @Test
    fun aKeysQuestionToAGonePageIsForgotten() {
        val delivery = CardTapDelivery(now = { 0L }, wait = { _, _ -> }, say = {})
        val pendingKeys = ArrayList<(CardTapDelivery.OwnedKeys) -> Unit>()
        val calls = ArrayList<String>()
        delivery.ownedKeys = { done -> pendingKeys.add(done) }
        delivery.ownedCards = { keys -> RotatingTag.Mine(owned.filter { keys.contains(it.card) }, unsure = false) }
        delivery.tell = { done -> calls.add(delivery.pageCall); done(true) }
        delivery.pageLoaded()
        delivery.coverChanged(up = false)
        delivery.received("https://getfoxy.io/card#" + RotatingTag.fragment(bytes(c1), bytes(r1)))
        delivery.pageGone()
        pendingKeys.removeAt(0)(CardTapDelivery.OwnedKeys.Keys(listOf(cardA)))
        assertTrue("a dead page's answer is not heard", calls.isEmpty())
        delivery.pageLoaded()
        pendingKeys.removeAt(0)(CardTapDelivery.OwnedKeys.Keys(listOf(cardA)))
        assertEquals(listOf(RotatingTag.pageCall(RotatingTag.Route.Mine(cardA))), calls)
    }

    /** What the page says of its cards: a list of text, or not yet, or unknown. */
    @Test
    fun thePagesAnswer() {
        assertEquals(CardTapDelivery.OwnedKeys.NotYet, CardTapDelivery.keys(null))
        assertEquals(CardTapDelivery.OwnedKeys.NotYet, CardTapDelivery.keys(false))
        assertEquals(CardTapDelivery.OwnedKeys.NotYet, CardTapDelivery.keys(0))
        assertEquals(CardTapDelivery.OwnedKeys.Keys(emptyList()), CardTapDelivery.keys("[]"))
        assertEquals(CardTapDelivery.OwnedKeys.Keys(listOf(cardA, cardB)), CardTapDelivery.keys("[\"$cardA\",\"$cardB\"]"))
        assertEquals(CardTapDelivery.OwnedKeys.Unknown, CardTapDelivery.keys(""))
        assertEquals(CardTapDelivery.OwnedKeys.Unknown, CardTapDelivery.keys("{}"))
        assertEquals(CardTapDelivery.OwnedKeys.Unknown, CardTapDelivery.keys("[1]"))
        assertEquals(CardTapDelivery.OwnedKeys.Unknown, CardTapDelivery.keys("[\"" + "a".repeat(70_000) + "\"]"))
        // Android: what evaluateJavascript hands back, the page's value as JSON
        assertEquals(CardTapDelivery.OwnedKeys.NotYet, CardTapDelivery.keysEvaluated(null))
        assertEquals(CardTapDelivery.OwnedKeys.NotYet, CardTapDelivery.keysEvaluated("null"))
        assertEquals(CardTapDelivery.OwnedKeys.NotYet, CardTapDelivery.keysEvaluated("false"))
        assertEquals(CardTapDelivery.OwnedKeys.Keys(listOf(cardA)), CardTapDelivery.keysEvaluated("\"[\\\"$cardA\\\"]\""))
        assertEquals(CardTapDelivery.OwnedKeys.Unknown, CardTapDelivery.keysEvaluated("\"{}\""))
    }

    /** Android: only an address of the rotating tag's shape rides to MainActivity, and the intake reads it for its route. */
    @Test
    fun onlyATagsAddressRidesOn() {
        val a = "https://getfoxy.io/card#" + RotatingTag.fragment(bytes(c1), bytes(r1))
        assertEquals(a, CardTapRoute.tagOf(a))
        assertEquals("https://getfoxy.io/card#new", CardTapRoute.tagOf("https://getfoxy.io/card#new"))
        assertNull(CardTapRoute.tagOf("https://getfoxy.io/card"))
        assertNull(CardTapRoute.tagOf("https://getfoxy.io/card#top"))
        assertNull(CardTapRoute.tagOf("https://evil.example/card#new"))
        assertNull(CardTapRoute.tagOf(null))
        val rig = Rig(owned)
        val intake = CardTapIntake(rig.delivery, now = { 0L }, cardSession = { false }, say = {})
        intake.tap(replayed = false, tag = a)
        intake.tap(replayed = false)
        intake.tap(replayed = true, tag = "https://getfoxy.io/card#new")
        assertEquals(listOf(RotatingTag.pageCall(RotatingTag.Route.Mine(cardA)), CardAddress.PAGE_CALL), rig.calls)
    }

    /**
     * PERF-CARD-11: the cards' sealed files are read off the main thread, and only the route comes back to it; nothing is
     * asked of the page meanwhile, and an address that came while they were read is read instead.
     */
    @Test
    fun theCardsAreReadOffTheMainThreadAndOnlyTheRouteComesBack() {
        val off = ArrayList<() -> Unit>()
        val back = ArrayList<() -> Unit>()
        val delivery = CardTapDelivery(now = { 0L }, wait = { _, _ -> }, say = {}, offMain = { off.add(it) }, toMain = { back.add(it) })
        val calls = ArrayList<String>()
        var readOn: String? = null
        delivery.ownedKeys = { done -> done(CardTapDelivery.OwnedKeys.Keys(owned.map { it.card })) }
        delivery.ownedCards = { keys -> readOn = Thread.currentThread().name; RotatingTag.Mine(owned.filter { keys.contains(it.card) }, unsure = false) }
        delivery.tell = { done -> calls.add(delivery.pageCall); done(true) }
        delivery.pageLoaded()
        delivery.coverChanged(up = false)
        delivery.received("https://getfoxy.io/card#" + RotatingTag.fragment(bytes(c1), bytes(r1)))
        assertEquals("the files are not read on the caller's thread", null, readOn)
        assertTrue("nothing told while they are read", calls.isEmpty())
        val worker = Thread { off.removeAt(0)() }.apply { name = "card-tag-test"; start(); join() }
        assertEquals("card-tag-test", readOn)
        assertTrue("the route waits for the main thread", calls.isEmpty())
        back.removeAt(0)()
        assertEquals(listOf(RotatingTag.pageCall(RotatingTag.Route.Mine(cardA))), calls)
        assertFalse(worker.isAlive)
    }

    /**
     * The page gone while the cards are read (iOS f3711872, CardTagTests.testAPageGoneWhileTheCardsAreReadAsksTheNextPageAfresh):
     * the next page is not told the address with no route meanwhile, it is asked afresh, the gone page's read moves nothing,
     * and the tap is told once, with its route.
     */
    @Test
    fun aPageGoneWhileTheCardsAreReadAsksTheNextPageAfresh() {
        val a = "https://getfoxy.io/card#" + RotatingTag.fragment(bytes(c1), bytes(r1))
        val off = ArrayList<() -> Unit>()
        val back = ArrayList<() -> Unit>()
        val delivery = CardTapDelivery(now = { 0L }, wait = { _, _ -> }, say = {}, offMain = { off.add(it) }, toMain = { back.add(it) })
        val calls = ArrayList<String>()
        var asked = 0
        delivery.ownedKeys = { done -> asked++; done(CardTapDelivery.OwnedKeys.Keys(listOf(cardA))) }
        delivery.ownedCards = { keys -> RotatingTag.Mine(owned.filter { keys.contains(it.card) }, unsure = false) }
        delivery.tell = { done -> calls.add(delivery.pageCall); done(true) }
        delivery.pageLoaded()
        delivery.coverChanged(up = false)
        delivery.received(a)
        assertEquals(1, off.size)
        delivery.pageGone()
        delivery.pageLoaded()
        assertTrue("the next page was told the address with no route while the cards were read: $calls", calls.isEmpty())
        assertEquals("the next page is asked which cards are this phone's", 2, asked)
        assertEquals(2, off.size)
        // the gone page's read, then its answer
        off.removeAt(0)()
        back.removeAt(0)()
        assertTrue("the gone page's read moved something", calls.isEmpty())
        off.removeAt(0)()
        back.removeAt(0)()
        assertEquals(listOf(RotatingTag.pageCall(RotatingTag.Route.Mine(cardA))), calls)
    }
}
