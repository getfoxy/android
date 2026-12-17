package io.islandbitcoin.foxy.notify

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.CashuID
import io.islandbitcoin.foxy.network.MintCircuit
import io.islandbitcoin.foxy.network.RelayListener
import io.islandbitcoin.foxy.network.RelaySocket
import io.islandbitcoin.foxy.nostr.IdInbox
import io.islandbitcoin.foxy.nostr.NostrEvent
import io.islandbitcoin.foxy.nostr.RelayConnect
import java.security.SecureRandom

/**
 * SOMETHING NEW's look at the Ecash ID's inbox with no seed (iOS Foxy/Keychain/CashuIDPeek.swift at fe25a351).
 *
 * In the background the seed is never read, so the ID's inbox cannot be opened. It can be looked at: a payment to the ID
 * is a wrap addressed to one of the day's sixteen drop keys, and a wrap there that the phone has not read before is
 * something new. Only REQs the inbox itself sends are sent, exactly as it sends them, fillers and all (review M1): at each
 * listen that heard every ID the phone keeps today's REQs of today's group as the inbox sent them, and the next day's as
 * it will send them (CashuIdBridge, made with the seed in hand by the inbox's own code, IdInbox.stableReqs). The look
 * resends the ones of its UTC day (SomethingNewRules.lookReqs).
 */
object CashuIdPeek {
    /** One REQ: its keys, x-only, in the order the inbox sent them, and its `since`. */
    class Ask(val keys: List<ByteArray>, val since: Long) {
        override fun equals(other: Any?): Boolean =
            other is Ask && other.since == since && other.keys.size == keys.size && keys.indices.all { keys[it].contentEquals(other.keys[it]) }

        override fun hashCode(): Int = since.hashCode() * 31 + keys.sumOf { it.contentHashCode() }
    }

    /** How many keys a REQ names (IdInbox.ASK_KEYS: three days of sixteen). */
    const val KEYS_PER_ASK = CashuID.PAIRS_PER_ASK * CashuID.DROP_SLOTS

    /** A kept REQ read back: null unless it is exactly [KEYS_PER_ASK] keys of 32 bytes each and a `since` that can be one. */
    fun ask(since: Long, keys: List<String>): Ask? {
        if (since < 0 || keys.size != KEYS_PER_ASK) return null
        val out = ArrayList<ByteArray>()
        for (k in keys) {
            if (k.length != 64 || !k.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
            out.add(Bytes.fromHex(k)?.takeIf { it.size == 32 } ?: return null)
        }
        return Ask(out, since)
    }
}

/**
 * SOMETHING NEW's look at the Ecash ID's inbox, with no seed (iOS Foxy/Notify/NewPeek.swift at fe25a351): the inbox's own
 * REQs of the day, resent as the inbox sent them (the same keys in the same order, the same `since`, limit 500), at one of
 * the relays the inbox listens on, picked at random, on a circuit of its own, at most [IdInbox.MOST_OPEN_ASKS] open at once
 * as the inbox holds them (each ended REQ closed for the next). Every wrap it is sent that the inbox never read is
 * something new: a payment to the ID, or one given back to it. Nothing is opened, so nothing is taken: the inbox takes it
 * when Foxy is opened, first of all (the wraps kept whole, [held]). Main thread.
 */
class NewPeek(
    private val connect: RelayConnect,
    private val main: (Runnable) -> Unit,
    private val after: (Long, () -> Unit) -> Unit,
    /** A monotonic clock in ms, for a NOTICE's nearness to this look's own CLOSE. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private var socket: RelaySocket? = null
    private val open = HashSet<String>()

    /** (outside audit #3 AND-H5; iOS 33c8587e `keysOf`) Each open REQ's keys (hex): a wrap counts only when it is p-tagged to one of them. */
    private val keysOf = HashMap<String, Set<String>>()

    /** (outside audit #3 M10) The lines and bytes this look has read: past [MOST_LINES] or [MOST_BYTES] it ends, cut short. */
    private var lines = 0
    private var bytes = 0L
    private val waiting = ArrayDeque<CashuIdPeek.Ask>()

    /** The REQs this look closed itself, and when it last sent a CLOSE: a CLOSED for one, or a NOTICE just after, is the relay's answer. */
    private val closedByUs = HashSet<String>()
    private var closedAt = Long.MIN_VALUE / 2
    private val found = ArrayList<String>()
    private var known: Set<String> = emptySet()
    private var marks: Set<String> = emptySet()

    /** (wake-collect) The new wraps whole, sealed as they came (SomethingNewRules.heldEvent), for the inbox to open first at the next open. */
    val held = ArrayList<SomethingNewRules.Held>()
    private var done: ((List<String>, Boolean) -> Unit)? = null
    private var gen = 0

    /**
     * Asks `asks` at `relay`, and answers the new wrap ids (not in `read`, and whose outer wrap pubkey is not in `marks`)
     * and whether every REQ was answered to its end, within `withinMs`. With nothing to ask, at once.
     */
    fun run(asks: List<CashuIdPeek.Ask>, relay: String, read: Set<String>, withinMs: Long, done: (fresh: List<String>, ended: Boolean) -> Unit) =
        run(asks, relay, read, emptySet(), withinMs, done)

    fun run(asks: List<CashuIdPeek.Ask>, relay: String, read: Set<String>, marks: Set<String>, withinMs: Long, done: (fresh: List<String>, ended: Boolean) -> Unit) {
        if (asks.isEmpty()) return done(emptyList(), true)
        this.done = done
        lines = 0
        bytes = 0
        known = read
        this.marks = marks
        waiting.addAll(asks)
        val mine = ++gen
        val listener = object : RelayListener {
            override fun opened() {
                main(Runnable {
                    if (gen != mine || this@NewPeek.done == null) return@Runnable
                    repeat(minOf(waiting.size, IdInbox.MOST_OPEN_ASKS)) { sendNext() }
                })
            }

            override fun text(message: String) {
                main(Runnable { if (gen == mine) took(message) })
            }

            override fun ended(why: String) {
                main(Runnable { if (gen == mine) finish(false) })
            }
        }
        val made = connect(relay, MintCircuit.label(null), listener)
        if (made == null) {
            this.done = null
            waiting.clear()
            return done(emptyList(), false)
        }
        socket = made
        after(maxOf(1000L, withinMs)) { main(Runnable { if (gen == mine) finish(false) }) }
    }

    /** The next REQ waiting, as the inbox sends it (IdInbox.ask, limit 500, no `until` on a first page). */
    private fun sendNext() {
        val s = socket ?: return
        val ask = waiting.removeFirstOrNull() ?: return
        val sub = Bytes.hex(ByteArray(8).also { random.nextBytes(it) })
        open.add(sub)
        keysOf[sub] = ask.keys.map { Bytes.hex(it) }.toSet()
        if (!s.send(IdInbox.ask(sub, ask.keys, ask.since, null, IdInbox.LIMIT))) finish(false)
    }

    /** One relay line. Main thread. */
    internal fun took(text: String) {
        val s = socket ?: return
        if (done == null) return
        // (outside audit #3 M10) a relay that streams without end is let go: what came so far is kept, the look cut short
        lines++
        bytes += text.length
        if (lines > MOST_LINES || bytes > MOST_BYTES) return finish(false)
        when (val l = line(text)) {
            is Line.Event -> {
                if (l.sub !in open) return
                /* (outside audit #3 AND-H5; iOS 33c8587e) only a wrap to one of the REQ's keys whose id and signature are its
                 * own: a relay's junk never says "You have something new", nor fills what is kept for the open */
                if (l.id !in known && l.pub !in marks && l.id !in found && found.size < 64 &&
                    NostrEvent.wrapFor(l.event, keysOf[l.sub] ?: emptySet())?.id?.lowercase(java.util.Locale.ROOT) == l.id
                ) {
                    found.add(l.id)
                    val e = SomethingNewRules.heldEvent(l.event)
                    if (e != null && e.id == l.id && held.size < SomethingNewRules.HELD_MOST) held.add(e)
                }
            }
            is Line.End -> {
                if (l.sub !in open) return
                open.remove(l.sub)
                keysOf.remove(l.sub)
                if (waiting.isNotEmpty()) {
                    // closed for the next, as the inbox does while REQs wait
                    closedByUs.add(l.sub)
                    closedAt = clock()
                    s.send("[\"CLOSE\",\"${l.sub}\"]")
                    sendNext()
                }
                if (open.isEmpty() && waiting.isEmpty()) finish(true)
            }
            is Line.Closed -> if (l.sub !in closedByUs) finish(false)
            Line.Notice -> if (clock() - closedAt >= 3_000) finish(false)
            Line.Other -> {}
        }
    }

    /**
     * (outside audit #3 AND-H6) Foxy came to the front during the run: the look ends now, with what it has found, cut short
     * (the inbox opens with the page anyway). Main thread.
     */
    fun cancel() = finish(false)

    private fun finish(ended: Boolean) {
        val d = done ?: return
        done = null
        gen++
        keysOf.clear()
        socket?.let { s ->
            for (sub in open) s.send("[\"CLOSE\",\"$sub\"]")
            s.close()
        }
        socket = null
        d(ArrayList(found), ended)
    }

    sealed class Line {
        /** `event`: the event's parsed JSON, as the relay sent it (read again only to check it, never parsed twice). */
        data class Event(val sub: String, val id: String, val pub: String = "", val event: Map<*, *> = emptyMap<String, Any?>()) : Line()
        data class End(val sub: String) : Line()
        data class Closed(val sub: String) : Line()
        object Notice : Line()
        object Other : Line()
    }

    companion object {
        private val random = SecureRandom()

        /** (outside audit #3 M10) The most lines, and bytes (characters), one look reads: 64 wraps found is the most it keeps. */
        const val MOST_LINES = 4_096
        const val MOST_BYTES = 8L * 1024 * 1024

        /** One relay line: an EVENT's subscription, wrap id and outer pubkey (kind 1059 only), an EOSE, a CLOSED (its subscription) or a NOTICE. */
        fun line(text: String): Line {
            if (text.length > 300_000) return Line.Other
            val parts = try { Json.parse(text) as? List<*> } catch (e: Json.Malformed) { null } ?: return Line.Other
            return when (parts.firstOrNull()) {
                "EVENT" -> {
                    val sub = parts.getOrNull(1) as? String ?: return Line.Other
                    val ev = parts.getOrNull(2) as? Map<*, *> ?: return Line.Other
                    if ((ev["kind"] as? Double) != 1059.0) return Line.Other
                    val id = (ev["id"] as? String)?.lowercase(java.util.Locale.ROOT)?.takeIf { it.length == 64 } ?: return Line.Other
                    val pub = (ev["pubkey"] as? String)?.lowercase(java.util.Locale.ROOT)?.takeIf { it.length == 64 } ?: ""
                    Line.Event(sub, id, pub, ev)
                }
                "EOSE" -> (parts.getOrNull(1) as? String)?.let { Line.End(it) } ?: Line.Other
                "CLOSED" -> Line.Closed(parts.getOrNull(1) as? String ?: "")
                "NOTICE" -> Line.Notice
                else -> Line.Other
            }
        }
    }
}
