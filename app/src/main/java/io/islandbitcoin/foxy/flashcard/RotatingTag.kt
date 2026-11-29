package io.islandbitcoin.foxy.flashcard

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Where a card's address sends the person, read from the address's fragment: a hint, never a fact
 * (getfoxy/iOS `Foxy/Flashcard/CardTag.swift`, d7a00a41).
 *
 * A Cashu Card 2.3 with the rotating tag answers a phone's background read with
 * `https://getfoxy.io/card#new` while it has no owner (or no record), and with
 * `https://getfoxy.io/card#<R><M>` once it is set up: R sixteen fresh random bytes for each read,
 * M the first eight bytes of HMAC-SHA256(k, R), k = SHA-256("CashuCard/tag-address" || c), c the
 * owner's secret for that card. Both are lowercase hex, 48 characters in all. Only the phone that
 * keeps that card's c can tell M from noise, so to everybody else each read is new random bytes and
 * the card cannot be followed by its address.
 *
 * The phone uses it to choose the first screen, and for nothing else:
 *
 *  - [Route.New]   `#new`: the card's set-up (the card sheet, the card read, its set-up);
 *  - [Route.Mine]  M is right for one of the cards whose c this phone keeps: that card's screen as last seen;
 *  - [Route.Other] a well-formed R and M that no card here answers to, every card of this phone's tried: SET AMOUNT,
 *                  someone paying this phone (where one may have gone untried, the address is [Route.Plain] instead);
 *  - [Route.Plain] no fragment, or anything else (another length, upper case, percent signs, a query, text): what the
 *                  card's address has always done, the card's screen and the card sheet.
 *
 * Nothing is kept, claimed or written because of it, and the card read that follows decides everything
 * about money and ownership. A fragment copied from an earlier read opens the same screen again (a replay):
 * there is nothing to gain from that, since the screen is the owner's own and the card itself is read before
 * anything moves.
 *
 * The work is bounded before any of it is done: the fragment's length is checked first, and at most
 * [MOST_CARDS] cards are tried (the cards MY CARDS lists as this phone's now, newest seen first), each with
 * the same work whether it matched or not, and the eight bytes compared in constant time. Nothing of the
 * fragment, the key or the card that matched is logged. Nothing here touches the keystore, NFC or the web
 * view, so the JVM tests hold it to the card program's vectors (RotatingTagTest, iOS `CardTagTests`).
 */
object RotatingTag {
    /** The label the tag key is made under. */
    val LABEL: ByteArray = "CashuCard/tag-address".toByteArray(Charsets.US_ASCII)
    /** The random part and the check, in bytes. */
    const val RANDOM_BYTES = 16
    const val MAC_BYTES = 8
    /** The fragment of a set-up card: lowercase hex of R then M. */
    const val FRAGMENT_LENGTH = 2 * (RANDOM_BYTES + MAC_BYTES)
    /** The fragment of a card with no owner. */
    const val NEW_FRAGMENT = "new"
    /** The most cards whose keys are tried for one address. */
    const val MOST_CARDS = 32

    sealed class Route {
        object Plain : Route() { override fun toString() = "Plain" }
        object New : Route() { override fun toString() = "New" }
        object Other : Route() { override fun toString() = "Other" }
        /** The card's key, 33 bytes as lowercase hex (66 characters, 02 or 03 first). */
        data class Mine(val card: String) : Route()
    }

    /** A card this phone owns: its key (lowercase hex, as the page names it) and its c (32 bytes). */
    class Owned(val card: String, val c: ByteArray)

    /**
     * The cards to try for a tagged address, and whether any card of this phone's may have gone untried (more than
     * [MOST_CARDS] listed, or one with no c kept, as after a restore from the words, or one whose c could not be read).
     * An address none of them answers is then not taken for somebody else's card: it is the plain address, today's tap,
     * and the card read that follows says whose it is.
     */
    class Mine(val owned: List<Owned>, val unsure: Boolean)

    /** What the fragment is, before any card is looked at. */
    sealed class Shape {
        object Plain : Shape()
        object New : Shape()
        class Tagged(val random: ByteArray, val mac: ByteArray) : Shape()
    }

    /**
     * The fragment as the tag wrote it, read from the address as it was handed over, letter by letter: the address must
     * be exactly `https://getfoxy.io/card#…` or `https://getfoxy.io/card/#…` (a query makes it plain: the tag writes none),
     * and what follows `#` either `new` or 48 lowercase hex characters. Anything else, of any length, is plain. The caller
     * has already found it to be the card's address (CardAddress.isCard).
     */
    fun shape(url: String?): Shape {
        if (url == null) return Shape.Plain
        val text = url.toByteArray(Charsets.UTF_8)
        val head = (CardAddress.SCHEME + "://" + CardAddress.HOST + CardAddress.PATH).toByteArray(Charsets.US_ASCII)
        if (text.size <= head.size || text.size > head.size + 2 + FRAGMENT_LENGTH) return Shape.Plain
        // the head as iOS's URL.absoluteString holds it: the scheme and host already lower case, the path as written
        for (i in head.indices) if (text[i] != head[i]) return Shape.Plain
        var at = head.size
        if (text[at] == '/'.code.toByte()) at++
        if (at >= text.size || text[at] != '#'.code.toByte()) return Shape.Plain
        val frag = text.copyOfRange(at + 1, text.size)
        if (frag.contentEquals(NEW_FRAGMENT.toByteArray(Charsets.US_ASCII))) return Shape.New
        if (frag.size != FRAGMENT_LENGTH) return Shape.Plain
        val bytes = hexBytes(frag) ?: return Shape.Plain
        return Shape.Tagged(bytes.copyOfRange(0, RANDOM_BYTES), bytes.copyOfRange(RANDOM_BYTES, bytes.size))
    }

    /** Lowercase hex to bytes; null for anything that is not lowercase hex of an even length. */
    fun hexBytes(chars: ByteArray): ByteArray? {
        if (chars.size % 2 != 0) return null
        fun nibble(c: Byte): Int? = when (c.toInt()) {
            in '0'.code..'9'.code -> c - '0'.code.toByte()
            in 'a'.code..'f'.code -> c - 'a'.code.toByte() + 10
            else -> null
        }
        val out = ByteArray(chars.size / 2)
        var i = 0
        while (i < chars.size) {
            val hi = nibble(chars[i]) ?: return null
            val lo = nibble(chars[i + 1]) ?: return null
            out[i / 2] = ((hi shl 4) or lo).toByte()
            i += 2
        }
        return out
    }

    fun hexBytes(text: String): ByteArray? = hexBytes(text.toByteArray(Charsets.UTF_8))

    /** k = SHA-256("CashuCard/tag-address" || c). */
    fun key(c: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(LABEL + c)

    /** M = the first eight bytes of HMAC-SHA256(k, R). */
    fun mac(key: ByteArray, random: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(key, "HmacSHA256"))
        return m.doFinal(random).copyOf(MAC_BYTES)
    }

    /** The fragment a card with this c would write for R: what the tests make, and what the card makes. */
    fun fragment(c: ByteArray, random: ByteArray): String {
        val k = key(c)
        try {
            return (random + mac(k, random)).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        } finally {
            k.fill(0)
        }
    }

    /** Whether two byte strings are equal, in time that depends on their length only. */
    fun same(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }

    /** A card's key as the page names it: 33 bytes, lowercase hex, 02 or 03 first. */
    fun isCardKey(text: String): Boolean {
        if (text.length != 66 || hexBytes(text) == null) return false
        return text.startsWith("02") || text.startsWith("03")
    }

    /** The route for the card's address, with cards whose every one is known to have been tried. */
    fun route(url: String?, owned: () -> List<Owned>): Route = routeOf(url) { Mine(owned(), unsure = false) }

    /**
     * The route for the card's address. `mine` is asked only for a tagged fragment, and at most [MOST_CARDS] of what it
     * gives are tried, every one of them in full, whichever matched. A card's key that is not one is never told to the
     * page. No match is [Route.Other] (SET AMOUNT) only when every card of this phone's was tried; otherwise [Route.Plain].
     */
    fun routeOf(url: String?, mine: () -> Mine): Route = when (val s = shape(url)) {
        is Shape.Plain -> Route.Plain
        is Shape.New -> Route.New
        is Shape.Tagged -> {
            val cards = mine()
            var found: String? = null
            for (one in cards.owned.take(MOST_CARDS)) {
                if (one.c.size != 32 || !isCardKey(one.card)) continue
                val k = key(one.c)
                val ok = same(mac(k, s.random), s.mac)
                k.fill(0)
                if (ok && found == null) found = one.card
            }
            when {
                found != null -> Route.Mine(found)
                cards.unsure || cards.owned.size > MOST_CARDS -> Route.Plain
                else -> Route.Other
            }
        }
    }

    /**
     * What the page is told for a route: the plain one is [CardAddress.PAGE_CALL], unchanged; the others name the route
     * and, for [Route.Mine], the card's key, checked to need no quoting.
     */
    fun pageCall(route: Route): String {
        val call = "window.FoxyWallet && window.FoxyWallet._cardTapped && window.FoxyWallet._cardTapped"
        return when (route) {
            is Route.Plain -> CardAddress.PAGE_CALL
            is Route.New -> "$call('new')"
            is Route.Other -> "$call('other')"
            is Route.Mine -> if (isCardKey(route.card)) "$call('mine', '${route.card}')" else CardAddress.PAGE_CALL
        }
    }
}
