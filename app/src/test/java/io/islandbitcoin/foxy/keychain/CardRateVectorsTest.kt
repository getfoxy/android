package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.TestSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * iOS's shared rate vectors (tests/fixtures/card-rate-vectors.json, iOS f54e2b2a,
 * b19/rate10, recorded again for build 2.1 at 69108290 with the limits turned off
 * and a peg kept at a set-up, and again by iOS build 3's model for AND-H10 (pegs that hold
 * the card's figures as the keeper's, `held`: 23,230 cases; copied from build 3's working
 * tree before it was committed, to be copied again from the pin that takes build 3);
 * the page's model recorded them, NUT13Tests replays them): for every
 * case, how the owner key signs a set-limit (a lift, unasked, a put-back, a yes,
 * or not at all); for six, whether a card's rate at an owner's read is taken as
 * agreed with the pegs this full; for twenty-four, what a SET_LIMIT_PIN and a
 * RESET_CARD answered 9000 may do; and seven yeses the phone refuses to ask.
 * Android's [CardOwner.way], [CardOwner.seedsAgreed], [CardOwner.pegsAtSetUp],
 * [CardOwner.dropsAtReset] and [CardOwner.approval] agree with every one.
 */
class CardRateVectorsTest {
    @Suppress("UNCHECKED_CAST")
    private val all = TestSupport.fixture("card-rate-vectors.json") as Map<String, Any?>
    private val key = CardOwner.key(all["key"]) ?: error("no key")

    private fun n(v: Any?): Long? = (v as? Number)?.toLong()

    private fun figures(v: Any?): Map<CardOwner.Figure, Long>? {
        val d = v as? Map<*, *> ?: return null
        return d.entries.mapNotNull { (k, x) -> CardOwner.Figure.of(k as String)?.let { f -> n(x)?.let { f to it } } }.toMap()
    }

    private fun u32(n: Long): ByteArray = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())

    /** iOS's `limit(day, tap, noPin, rate:)` with its last byte (the window) dropped: 17 bytes. */
    private fun limit(shape: String, rate: Long): ByteArray = when (shape) {
        "own" -> u32(1000) + u32(200) + u32(50) + byteArrayOf(7) + u32(rate)
        "lift" -> u32(0) + u32(0) + u32(50) + byteArrayOf(7) + u32(rate)
        "tap" -> u32(1000) + u32(700) + u32(50) + byteArrayOf(7) + u32(rate)
        "repeg" -> u32(1000) + u32(400) + u32(50) + byteArrayOf(7) + u32(rate)
        else -> u32(1000) + u32(200) + u32(50)
    }

    private fun seens(): List<CardOwner.Seen> = (all["seens"] as List<*>).map { s ->
        s as Map<*, *>
        CardOwner.Seen(proved = true).apply {
            key = (s["key"] as? String)?.let { CardOwner.key(it) }
            limits = figures(s["limits"])
            rate = n(s["rate"])
            said = n(s["said"])
            unit = n(s["unit"])?.toInt()
            budget = n(s["budget"])?.toInt()
            window = n(s["window"])?.toInt()
            owned = s["owned"] as? Boolean ?: false
            rateSigned = s["rateSigned"] as? Boolean ?: false
            granted = true
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun yeses(): List<List<CardOwner.Approval>> = (all["yeses"] as List<*>).map { set ->
        (set as List<*>).flatMap { body -> CardOwner.split(CardOwner.approval(body as Map<String, Any?>, 0) ?: error("not an approval: $body")) }
    }

    private fun lifts(): List<List<CardOwner.Lift>> = (all["lifts"] as List<*>).map { set ->
        (set as List<*>).mapNotNull { l ->
            l as Map<*, *>
            val card = CardOwner.key(l["card"]) ?: return@mapNotNull null
            CardOwner.Lift(card, figures(l["from"]) ?: return@mapNotNull null)
        }
    }

    private fun pegs(): List<List<CardOwner.Peg>> = (all["pegs"] as List<*>).map { set ->
        (set as List<*>).mapNotNull { p ->
            p as Map<*, *>
            val card = CardOwner.key(p["card"]) ?: return@mapNotNull null
            // figures held as the card had them at its first owner's read (AND-H10, iOS build 3's `held`)
            CardOwner.Peg(card).with(figures(p["figures"]) ?: emptyMap()).withRate(n(p["rate"]) ?: 0).holding(figures(p["held"]) ?: emptyMap())
        }
    }

    private fun said(way: CardOwner.Way?): String = when (way) {
        null -> "none"
        CardOwner.Way.Lift -> "lift"
        CardOwner.Way.Unasked -> "unasked"
        is CardOwner.Way.PutBack -> "putBack"
        is CardOwner.Way.Yes -> "yes:${way.index}"
    }

    @Test
    fun everyCaseSignsAsTheModelAndIosSay() {
        val shapes = (all["shapes"] as List<*>).map { it as String }
        val seens = seens()
        val yeses = yeses()
        val lifts = lifts()
        val pegs = pegs()
        val cases = all["cases"] as List<*>
        assertEquals(23230, cases.size)
        val off = mutableListOf<String>()
        val ways = mutableMapOf<String, Int>()
        for ((i, c) in cases.withIndex()) {
            c as List<*>
            val si = n(c[0])!!.toInt()
            val yi = n(c[1])!!.toInt()
            val li = n(c[2])!!.toInt()
            val pi = n(c[3])!!.toInt()
            val shape = shapes[n(c[4])!!.toInt()]
            val rate = n(c[5])!!
            val want = c[6] as String
            val request = CardOwner.SignRequest(key, CardOwner.Label.SET_LIMIT, ByteArray(16), limit(shape, rate))
            val got = said(CardOwner.way(request, seens[si].copy(), yeses[yi], lifts[li], pegs[pi]))
            ways[got] = (ways[got] ?: 0) + 1
            if (got != want) {
                off.add("#$i $shape at $rate, card said ${seens[si].rate ?: "none"}, agreed ${pegs[pi].firstOrNull()?.rate ?: 0}: model $want, phone $got")
            }
        }
        assertTrue("${off.size} of ${cases.size} cases differ: " + off.take(10).joinToString("; "), off.isEmpty())
        assertEquals("every way is in the cases: $ways", 5, ways.size)
    }

    @Test
    fun aCardsRateIsTakenAsAgreedOnlyWithRoomInThePegs() {
        assertEquals(512, CardOwner.MOST_PEGS)
        for (s in all["seeds"] as List<*>) {
            s as List<*>
            val filler = n(s[0])!!.toInt()
            val agreed = n(s[1])!!
            val rate = n(s[2])!!
            val want = s[3] as Boolean
            val list = (0 until filler).map { i ->
                CardOwner.Peg(byteArrayOf(0x02, (i shr 8).toByte(), (i and 0xff).toByte()) + ByteArray(30) { 0x33 }).withRate(1)
            }.toMutableList()
            if (agreed > 0) list.add(CardOwner.Peg(key).withRate(agreed))
            val seen = CardOwner.Seen(said = rate, proved = true)
            assertEquals("$s", want, CardOwner.seedsAgreed(key, seen, list))
        }
    }

    /** What a SET_LIMIT_PIN and a RESET_CARD answered 9000 may do, as the model's own `saw` does them. */
    @Test
    fun onlyTheSetUpTapPegsAndOnlyASignedResetForgets() {
        val other = byteArrayOf(0x03) + ByteArray(32) { 0x22 }
        val off = mutableListOf<String>()
        val saws = all["saws"] as List<*>
        assertEquals(24, saws.size)
        for (s in saws) {
            s as List<*>
            val seen = CardOwner.Seen(key = key, unowned = s[0] as Boolean, setUpBefore = s[1] as Boolean)
            seen.resetSigned = when (n(s[2])?.toInt()) {
                1 -> key
                2 -> other
                else -> null
            }
            // a sixth field (iOS 64b732e3, H3): a peg is kept for this card already, which a SET_LIMIT_PIN answered 9000 never replaces
            val kept = if (s.size > 5 && s[5] == true) listOf(CardOwner.Peg(key).withRate(555)) else emptyList()
            val pegs = CardOwner.pegsAtSetUp(seen, kept)
            val drops = CardOwner.dropsAtReset(seen, key)
            if (pegs != s[3] || drops != s[4]) off.add("$s: phone pegs $pegs, drops $drops")
        }
        assertTrue("${off.size} of ${saws.size} differ: $off", off.isEmpty())
    }

    /** Yeses the phone refuses to ask, as the model refuses to keep them. */
    @Suppress("UNCHECKED_CAST")
    @Test
    fun theYesesTheModelRefusesThePhoneRefuses() {
        val off = mutableListOf<String>()
        val refused = all["refused"] as List<*>
        assertEquals(7, refused.size)
        for (r in refused) {
            r as List<*>
            assertEquals(true, r[1])
            val body = r[0] as Map<String, Any?>
            if (CardOwner.approval(body, 0) != null) off.add("$body")
        }
        assertTrue("${off.size} of ${refused.size} taken: $off", off.isEmpty())
    }
}
