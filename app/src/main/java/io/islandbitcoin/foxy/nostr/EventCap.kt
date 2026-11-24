package io.islandbitcoin.foxy.nostr

import io.islandbitcoin.foxy.debug.Log

/**
 * At most [most] EVENT lines handled in one second from one relay, each relay its own allowance (iOS NostrInbox
 * `mostEventsPerSecond`, 5838785b and 532ddcd7, B3 audit): a hostile relay streaming wraps cannot keep the main thread busy
 * opening them, nor use up an honest relay's allowance. A page of 500 fits. A line over the allowance is dropped, with one
 * log line a second; the inbox marks its REQ at that relay cut ([IdInbox]). Main thread.
 */
internal class EventCap(private val label: String) {
    companion object {
        const val MOST_EVENTS_PER_SECOND = 3_000

        /** Whether a line is an EVENT line: its first element, whatever whitespace comes before it. */
        fun isEventLine(text: String): Boolean {
            var seenOpen = false
            val quoted = StringBuilder()
            for (c in text) {
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') continue
                if (!seenOpen) {
                    if (c != '[') return false
                    seenOpen = true
                    continue
                }
                quoted.append(c)
                if (quoted.length == 7) return quoted.toString() == "\"EVENT\""
            }
            return false
        }

        private val SUBSCRIPTION = Regex("^\\s*\\[\\s*\"EVENT\"\\s*,\\s*\"([0-9A-Za-z_-]{1,64})\"")

        /** The subscription an `["EVENT", <sub>, …]` names, read from its first 200 characters alone: for a line too large to parse. */
        fun eventSubscription(text: String): String? = SUBSCRIPTION.find(text.take(200))?.groupValues?.get(1)
    }

    /** The cap; a test's own where it needs one. */
    var most = MOST_EVENTS_PER_SECOND

    /** The clock the cap reads, in seconds; a test's own where it needs one. */
    var secondsNow: () -> Double = { System.currentTimeMillis() / 1000.0 }

    private val second = HashMap<Int, Long>()
    private val handled = HashMap<Int, Int>()
    private val dropped = HashMap<Int, Int>()

    /** Whether this EVENT line from `relay` is within the second's allowance; counts it. */
    fun within(relay: Int): Boolean {
        val now = secondsNow().toLong()
        if (second[relay] != now) {
            dropped[relay]?.takeIf { it > 0 }?.let { Log.line("[foxy] $label: $it events over the per-second cap were dropped") }
            second[relay] = now
            handled[relay] = 0
            dropped[relay] = 0
        }
        val n = (handled[relay] ?: 0) + 1
        handled[relay] = n
        if (n <= most) return true
        dropped[relay] = (dropped[relay] ?: 0) + 1
        return false
    }
}
