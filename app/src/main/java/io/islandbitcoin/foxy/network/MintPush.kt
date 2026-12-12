package io.islandbitcoin.foxy.network

import io.islandbitcoin.foxy.bridge.Json

/**
 * A mint quote's state pushed by its mint over NUT-17's socket, read by the
 * phone for the page (PERF-APP-06; Foxy/Network/MintPush.swift at iOS 439258b6).
 *
 * ON ([ENABLED]), as iOS build 4 ships it with the page's own `MINT_PUSH`
 * (instant pay). The sockets are [MintPushes]: the relay sockets' own kind
 * ([RouteSocket.start], pinged), keyed by mint and quote, capped in frames a
 * second and in all, and their end told to the page, whose poll keeps its own
 * pace beside them. Off, the bridge refuses `mintQuoteSubscribe` before
 * anything opens.
 *
 * What this file holds is the socket's words, with no socket in it: the one
 * request it sends, what of the mint's answers it reads, and the limits. What
 * the socket says is only ever a reason for the page to ask the mint now, over
 * `mintRequest` (`watch`'s `pushed`); nothing is claimed on its word.
 */
object MintPush {
    /** The switch, on as iOS's `MintPush.enabled` is in build 4. */
    const val ENABLED = true

    /** The largest frame read from a mint; anything larger ends the socket (iOS's `maximumMessageSize` for it). */
    const val LARGEST_FRAME = 16 * 1024

    /** The most quote sockets open at once. */
    const val MOST_OPEN = 4

    /** How long one is kept at most: a quote's life on the receive screen. */
    const val LONGEST_MS = 15 * 60 * 1000L

    /**
     * The most frames a mint may send on one socket in any one second; one more
     * and the socket is let go. A quote's socket hears the subscribe's answer and
     * a state or two: more is a mint making the phone call into the page.
     */
    const val MOST_FRAMES_A_SECOND = 4

    /**
     * The most frames one socket may send in its whole life, and the most bytes:
     * an honest mint sends the subscribe's answer and two or three small states a
     * quote. More, and the socket is let go (told CLOSED; the poll goes on).
     */
    const val MOST_FRAMES = 32
    const val MOST_BYTES = 64 * 1024

    /** The three states NUT-04 names for a mint quote. */
    val STATES = setOf("UNPAID", "PAID", "ISSUED")

    /**
     * What a socket follows (NUT-17's kinds): a mint quote (an invoice being paid to this phone), or a melt quote (a
     * payment this phone made that the mint answered PENDING, iOS Build 30). A melt's socket is a nudge in the same way:
     * what it says only starts the page's sweep, which asks the mint over HTTP and settles on that answer alone; nothing is
     * settled, and no melt is sent again, on the socket's word (iOS MintPush.Kind).
     */
    enum class Kind(val nut17: String, val states: Set<String>, val waiting: String) {
        MINT("bolt11_mint_quote", setOf("UNPAID", "PAID", "ISSUED"), "UNPAID"),
        MELT("bolt11_melt_quote", setOf("UNPAID", "PENDING", "PAID"), "PENDING");

        companion object {
            /** The kind a page names: none (every page before Build 30) or "mint" is a mint quote, "melt" a melt quote; anything else is refused (null). */
            fun named(value: Any?): Kind? = when (value) {
                null -> MINT
                "mint" -> MINT
                "melt" -> MELT
                else -> null
            }

            /**
             * The kind a page's message names: no `kind` key is a mint quote ([named]), but a `kind` that is there as JSON
             * null is refused, as iOS refuses NSNull (review of android-b31, L5).
             */
            fun namedIn(body: Map<String, Any?>): Kind? =
                if (body.containsKey("kind") && body["kind"] == null) null else named(body["kind"])
        }
    }

    /** The most melt sockets open at once, out of [MOST_OPEN]: a held melt is rare, and the four places are the receive screen's first. */
    const val MOST_MELT_OPEN = 1

    /** How long a melt's socket is kept at most: the pending screen sweeps at 30 s and 150 s and every resume sweeps. */
    const val LONGEST_MELT_MS = 5 * 60 * 1000L

    /**
     * The socket's address for a mint's https address: wss, the same host and
     * port, its path and `/v1/ws`. Null for any other scheme, a user or password
     * in it, a query or a fragment (even empty), or a character a URL may not
     * hold unescaped (iOS's URLComponents refuses those; OkHttp's parser would
     * have escaped them).
     */
    fun socketUrl(mint: String): String? {
        if (mint.any { it <= ' ' || it.code >= 0x7f }) return null
        val url = Route.parse(mint) ?: return null
        // an IPv6 literal (`[::1]`) is no mint's name, and has no place in the address written below
        if (url.scheme != "https" || url.host.isEmpty() || ':' in url.host) return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.encodedQuery != null || url.fragment != null) return null
        // "https://@mint.example": an empty user is still a user written
        if ('@' in mint.substringAfter("://").substringBefore('/')) return null
        val port = if (url.port == 443) "" else ":${url.port}"
        val path = url.encodedPath.trimEnd('/')
        return "wss://${url.host}$port$path/v1/ws"
    }

    /** A quote id the page may name: what mints make (letters, digits, `-` and `_`), 1 to 128 of them. */
    fun quoteOk(quote: String): Boolean =
        quote.isNotEmpty() && quote.length <= 128 && quote.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }

    /** NUT-17's subscribe for one bolt11 mint quote, as JSON text (its keys in order, as iOS's `.sortedKeys` writes them). */
    fun subscribe(quote: String, subId: String, kind: Kind = Kind.MINT): String? {
        if (!quoteOk(quote)) return null
        return """{"id":0,"jsonrpc":"2.0","method":"subscribe","params":{"filters":[${Json.quote(quote)}],"kind":"${kind.nut17}","subId":${Json.quote(subId)}}}"""
    }

    /** A frame's length in UTF-8 bytes, as iOS counts it (`utf8.count`), without copying it. */
    fun utf8Length(text: String): Int {
        var n = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            n += when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> {
                    i++
                    4
                }
                else -> 3
            }
            i++
        }
        return n
    }

    private fun objectOf(frame: String): Map<*, *>? {
        if (utf8Length(frame) > LARGEST_FRAME) return null
        return try {
            Json.parse(frame) as? Map<*, *>
        } catch (e: Json.Malformed) {
            null
        }
    }

    /**
     * Whether a frame is the mint refusing: a JSON-RPC answer that names an
     * `error` (the subscribe refused, a kind it does not know, too many
     * subscriptions) and no `method`. The socket is then of no use and is let
     * go. `"error": null` is a JSON-RPC answer with no error, not a refusal, and
     * the socket is kept (iOS outside review of Build 31, L10); a `method` named,
     * even as null, is a notification, as iOS reads it.
     */
    fun refused(frame: String): Boolean {
        val o = objectOf(frame) ?: return false
        return o["error"] != null && !o.containsKey("method")
    }

    /**
     * The state a frame from the mint says for `quote` on `subId`: a NUT-17
     * notification for that subscription whose payload is that quote, with a
     * state of UNPAID, PAID or ISSUED. Null for anything else (an answer to the
     * subscribe, an error, another quote, a frame too large).
     */
    fun state(frame: String, subId: String, quote: String, kind: Kind = Kind.MINT): String? {
        val o = objectOf(frame) ?: return null
        if (o["jsonrpc"] as? String != "2.0" || o["method"] as? String != "subscribe") return null
        val params = o["params"] as? Map<*, *> ?: return null
        if (params["subId"] as? String != subId) return null
        val payload = params["payload"] as? Map<*, *> ?: return null
        if (payload["quote"] as? String != quote) return null
        val state = payload["state"] as? String ?: return null
        return state.takeIf { it in kind.states }
    }
}
