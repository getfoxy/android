package io.islandbitcoin.foxy.nostr

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.network.MintCircuit
import io.islandbitcoin.foxy.network.RelayListener
import io.islandbitcoin.foxy.network.RelaySocket
import io.islandbitcoin.foxy.network.RouteSocket
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * A Cashu Card 3.3's daily mailbox: the notes payers post about money sent to the card's printed code (card33-qr SPEC.md 4,
 * 6.2). The port of `QrBox` in Foxy/Bridge/FoxyBridge+QrBox.swift (getfoxy/iOS ab276d8b, Build 31).
 *
 * `qrBoxAsk {box, since, untils, limit, most}` asks ONE box (a 32-byte x, the day's `box_day`, worked out by the page from the
 * card's printed key V) on ONE Tor circuit of its own, at every relay of [RELAYS] at once, each its own socket on that one
 * circuit, and closes it: no request ever names two boxes, so no relay learns from a request that two days belong to one
 * card. Each relay is sent `["REQ", sub, {"kinds":[1059], "#p":[box], "since", "until"?, "limit"}]` with that relay's `until`
 * (its cursor, from the page), and read to its EOSE, a CLOSED, [PATIENCE_MS] or its share of `most` (`most` divided among
 * the relays: one flooded relay cannot crowd the others out), whichever comes first. A box also ends [GRACE_MS] after its
 * second relay has ended. The events come back raw: nothing is opened here (the page opens a note's outer wrap with the
 * box's secret, which never comes here, and checks its work itself). Nothing is kept; every socket is let go.
 */
object QrBox {
    /**
     * The relays the payer's page posts to, in this order (the keeper's list of 2026-12-03). relay.damus.io is not among them
     * (SPEC.md 4.1), nor nos.lol (Tor's exits cannot reach its host), nor relay.nostr.wirednet.jp.
     */
    val RELAYS = listOf("wss://relay.minibits.cash", "wss://nostr.bitcoiner.social", "wss://relay.primal.net", "wss://purplerelay.com")

    /** Each relay's own limit; the relays run together, so a box takes at most this (and the page waits 30 s for it). */
    const val PATIENCE_MS = 20_000L
    const val LIMIT_MOST = 500
    const val MOST_BYTES = 2 * 1024 * 1024
    const val WINDOW_S = 32 * 86_400L
    private const val DAY_S = 86_400L

    /** A box ends this long after its second relay has ended (EOSE): a silent relay does not hold a holder at a till. */
    const val GRACE_MS = 3_000L

    /** A relay cut by a box's grace is given its full patience at a box of a later look begun more than this after the cut. */
    const val SPARE_AFTER_MS = 60_000L

    /**
     * The largest message one relay may send a box: the relay socket's own cap ([RouteSocket.LARGEST_MESSAGE], 1 MiB, iOS's
     * `maximumMessageSize`), which [RouteSocket.start] applies, and which [run] holds each message to again (review of
     * android-b31, L2: this said 2 MiB and was used nowhere).
     */
    const val LARGEST_MESSAGE = RouteSocket.LARGEST_MESSAGE

    /**
     * What one relay may hand the main thread for a box, counted on the socket's own thread before anything is posted (review
     * of android-b31, L1; iOS reads one message at a time): twice its share of the bytes and this much more for the
     * envelopes and what is not an event, and its `limit` of messages and [SPARE_FRAMES] more. An honest relay reaches its
     * share or its limit first, where it is ended as full; past either, the relay is ended as not answered and its socket let go.
     */
    const val SPARE_FRAME_BYTES = 64 * 1024
    const val SPARE_FRAMES = 16

    /** Lowercase hex of exactly `n` letters. */
    private fun isHex(text: String, n: Int): Boolean = text.length == n && isHex(text)

    data class Ask(val box: String, val since: Long, val untils: List<Long?>, val limit: Int, val most: Int)

    data class Result(val ok: Boolean, val events: List<String>, val full: Boolean)

    /** A whole number as iOS's NSNumber reads one: a finite Double with no fraction, never a Boolean or a string. */
    private fun number(value: Any?): Long? {
        val d = value as? Double ?: return null
        if (!d.isFinite() || d != Math.rint(d) || Math.abs(d) > 9.0e15) return null
        return d.toLong()
    }

    private fun isHex(text: String): Boolean = text.all { it in '0'..'9' || it in 'a'..'f' }

    /**
     * The page's ask, or null: a box that is not 32 lowercase hex bytes, a `since` outside the last 32 days (and a day's margin
     * ahead), an `until` not after `since` or more than a day ahead, more `untils` than relays, a limit outside 1 to 500, or
     * `most` outside 1 byte to 2 MiB.
     */
    fun check(body: Map<String, Any?>, now: Long): Ask? {
        val box = body["box"] as? String ?: return null
        if (box.length != 64 || !isHex(box)) return null
        val since = number(body["since"]) ?: return null
        if (since < now - WINDOW_S - DAY_S || since > now + DAY_S) return null
        val limit = number(body["limit"]) ?: return null
        if (limit < 1 || limit > LIMIT_MOST) return null
        val most = number(body["most"]) ?: return null
        if (most < 1 || most > MOST_BYTES) return null
        val untils = ArrayList<Long?>()
        val list = body["untils"]
        if (list is List<*>) {
            if (list.size > RELAYS.size) return null
            for (item in list) {
                if (item == null) {
                    untils.add(null)
                    continue
                }
                val u = number(item) ?: return null
                if (u <= since || u > now + DAY_S) return null
                untils.add(u)
            }
        }
        while (untils.size < RELAYS.size) untils.add(null)
        return Ask(box, since, untils, limit.toInt(), most.toInt())
    }

    /** The REQ for one box at one relay. */
    fun req(subscription: String, ask: Ask, until: Long?): String {
        val upTo = until?.let { ",\"until\":$it" } ?: ""
        return "[\"REQ\",\"$subscription\",{\"kinds\":[1059],\"#p\":[\"${ask.box}\"],\"since\":${ask.since}$upTo,\"limit\":${ask.limit}}]"
    }

    /** One relay's message read: an EVENT of `subscription` (its event, as JSON text), its EOSE or CLOSED (the end), or nothing of it. */
    sealed class Heard {
        data class Event(val json: String) : Heard()
        object End : Heard()
        object Other : Heard()
    }

    fun heard(text: String, subscription: String): Heard {
        val list = try {
            Json.parse(text) as? List<*>
        } catch (e: Json.Malformed) {
            null
        } ?: return Heard.Other
        if (list.size < 2 || list[1] != subscription) return Heard.Other
        return when (list[0]) {
            "EVENT" -> {
                val ev = (if (list.size >= 3) NostrEvent.fromJson(list[2]) else null) ?: return Heard.Other
                // NostrEvent.json writes id, pubkey and sig as they are: one that is not hex of its length would break the
                // whole answer's JSON, and every relay's notes with it (review of android-b31, M1). Such an event is no note.
                if (!isHex(ev.id, 64) || !isHex(ev.pubkey, 64) || !(ev.sig.isEmpty() || isHex(ev.sig, 128))) return Heard.Other
                if (ev.kind != 1059) Heard.Other else Heard.Event(NostrEvent.json(ev))
            }
            "EOSE", "CLOSED" -> Heard.End
            else -> Heard.Other
        }
    }

    /**
     * The relays a box's grace cut, by name, with when (ms on [run]'s clock): each is given its full patience at a box of a
     * later look begun more than [SPARE_AFTER_MS] after the cut, so a relay always slower than the first two is still read.
     * And the relays given their full patience that did not answer in it: not spared again until they answer. Main thread.
     */
    internal val cutLast = HashMap<String, Long>()
    internal val deadLast = HashSet<String>()

    /**
     * One box asked at every relay at once on `circuit`, sockets from `connect`. `done` gets the results in the order of
     * `relays`, once, on the main thread, when every relay has ended or its patience has passed. Each relay may bring
     * `most / relays.size` bytes. Everything here runs on the main thread (`main`, `after`).
     */
    fun run(
        ask: Ask, relays: List<String>, circuit: String, connect: RelayConnect, main: (Runnable) -> Unit,
        after: (Long, () -> Unit) -> Unit, now: () -> Long, patienceMs: Long = PATIENCE_MS, graceMs: Long = GRACE_MS,
        done: (List<Result>) -> Unit,
    ) {
        val results = arrayOfNulls<Result>(relays.size)
        var answered = false
        var ended = 0
        val cutters = Array<() -> Unit>(relays.size) { {} }
        val began = now()
        val share = maxOf(1, ask.most / maxOf(1, relays.size))
        fun check() {
            if (answered || results.any { it == null }) return
            answered = true
            done(results.map { it ?: Result(false, emptyList(), false) })
        }
        main(Runnable {
            if (relays.isEmpty()) return@Runnable check()
            for ((index, address) in relays.withIndex()) {
                val sub = MintCircuit.label(null)
                val events = ArrayList<String>()
                var bytes = 0
                var finished = false
                // a relay stopped at its share of the bytes has more: answered `full`, so the page keeps its cursor and asks on
                var more = false
                var timedOut = false
                val socket = AtomicReference<RelaySocket?>(null)
                fun finish(ok: Boolean) {
                    if (finished) return
                    finished = true
                    socket.get()?.close()
                    if (ok) {
                        cutLast.remove(address)
                        deadLast.remove(address)
                    } else if (timedOut && cutLast.containsKey(address)) {
                        cutLast.remove(address)
                        deadLast.add(address)
                    }
                    results[index] = Result(ok, events.toList(), more || events.size >= ask.limit)
                    if (ok) {
                        ended += 1
                        // the second relay to end: the rest have the grace, then are cut and logged
                        if (ended == 2 && results.any { it == null }) {
                            after(graceMs) {
                                if (answered) return@after
                                val waiting = relays.indices.filter { results[it] == null }
                                // (a relay this cut last time keeps its full patience now)
                                val spared = waiting.filter { k ->
                                    val at = cutLast[relays[k]] ?: return@filter false
                                    relays[k] !in deadLast && began - at > SPARE_AFTER_MS
                                }
                                val cut = waiting.filter { it !in spared }
                                for (k in cut) if (!cutLast.containsKey(relays[k])) cutLast[relays[k]] = now()
                                if (cut.isNotEmpty()) {
                                    Log.line("[foxy] qr box: " + cut.joinToString(", ") { NostrInbox.hostOf(relays[it]) } +
                                        " cut ${now() - began} ms in, ${graceMs / 1000} s after two relays ended; a later look asks them again")
                                }
                                for (k in cut) cutters[k]()
                            }
                        }
                    }
                    check()
                }
                cutters[index] = { finish(false) }
                // counted on the socket's thread (one at a time), before anything is posted to the main thread (L1)
                val over = AtomicBoolean(false)
                var wireBytes = 0L
                var wireFrames = 0
                val mostWireBytes = 2L * share + SPARE_FRAME_BYTES
                val mostWireFrames = ask.limit + SPARE_FRAMES
                val listener = object : RelayListener {
                    override fun opened() {}

                    override fun text(message: String) {
                        if (over.get()) return
                        val size = message.toByteArray(Charsets.UTF_8).size
                        wireBytes += size
                        wireFrames += 1
                        if (size > LARGEST_MESSAGE || wireBytes > mostWireBytes || wireFrames > mostWireFrames) {
                            over.set(true)
                            socket.get()?.close()
                            main(Runnable {
                                if (finished) return@Runnable
                                Log.line("[foxy] qr box: ${NostrInbox.hostOf(address)} sent more than a box takes; let go")
                                finish(false)
                            })
                            return
                        }
                        heardOnMain(message)
                    }

                    fun heardOnMain(message: String) = main(Runnable {
                        if (finished) return@Runnable
                        when (val h = heard(message, sub)) {
                            is Heard.Event -> {
                                val size = h.json.toByteArray(Charsets.UTF_8).size
                                if (bytes + size > share) {
                                    more = true
                                    finish(true)
                                    return@Runnable
                                }
                                bytes += size
                                events.add(h.json)
                                if (events.size >= ask.limit) finish(true)
                            }
                            Heard.End -> finish(true)
                            Heard.Other -> {}
                        }
                    })

                    override fun ended(why: String) = main(Runnable { finish(false) })
                }
                after(patienceMs) {
                    timedOut = true
                    finish(false)
                }
                val s = try {
                    connect(address, circuit, listener)
                } catch (e: Exception) {
                    null
                }
                if (s == null) {
                    finish(false)
                    continue
                }
                socket.set(s)
                if (over.get()) s.close()
                if (!s.send(req(sub, ask, ask.untils.getOrNull(index)))) finish(false)
            }
            check()
        })
    }

    /** The answer the page reads: {"relays":[{"ok","full","events"}]} in the order of the relays. */
    fun answer(results: List<Result>): String =
        "{\"relays\":[" + results.joinToString(",") { r -> "{\"ok\":${r.ok},\"full\":${r.full},\"events\":[" + r.events.joinToString(",") + "]}" } + "]}"
}

/**
 * A note about money this phone sent to a card's printed code (card33-qr SPEC.md 3.5, 4.1): the page's own inner layer (sealed
 * in the page, 08o-qr-pay.js), wrapped here to the day's box from a throwaway key (NIP-44 v2), stamped with its work and
 * signed, and posted to every relay of [QrBox.RELAYS] over Tor, each on a circuit of its own. The port of `QrNote` in
 * FoxyBridge+QrBox.swift (ab276d8b).
 *
 * `qrNotePost {box, inner}`: the box a 32-byte x (lowercase hex), the inner layer the compact {"v":1,"E","n","c"} and nothing
 * else, at most [MOST_INNER] bytes. Answers {"took": n, "relays": 4}: how many relays said OK.
 */
object QrNote {
    /** The work every note shows (4.1): 20 leading zero bits of SHA-256(c ‖ u64(n)) ([workHash]). */
    const val BITS = 20
    const val MOST_INNER = 48 * 1024

    /** What the page is told as soon as this many relays have said OK (SPEC.md 3.2 step 4). */
    const val ENOUGH = 2

    private fun isHex(text: String): Boolean = text.all { it in '0'..'9' || it in 'a'..'f' }

    /** The page's ask (the box's bytes and the inner layer as given), or null. */
    fun check(body: Map<String, Any?>): Pair<ByteArray, String>? {
        val box = body["box"] as? String ?: return null
        if (box.length != 64 || !isHex(box)) return null
        val inner = body["inner"] as? String ?: return null
        if (inner.toByteArray(Charsets.UTF_8).size > MOST_INNER) return null
        val o = try {
            Json.parse(inner) as? Map<*, *>
        } catch (e: Json.Malformed) {
            null
        } ?: return null
        if (o.size != 4 || (o["v"] as? Double) != 1.0) return null
        val e = o["E"] as? String ?: return null
        if (e.length != 66 || !(e.startsWith("02") || e.startsWith("03")) || !isHex(e)) return null
        val n = o["n"] as? String ?: return null
        if (n.length != 24 || !isHex(n)) return null
        val c = o["c"] as? String ?: return null
        if (c.length < 22 || !c.all { it in '0'..'9' || it in 'A'..'Z' || it in 'a'..'z' || it == '-' || it == '_' }) return null
        return NostrEvent.bytes(box) to inner
    }

    /** Leading zero bits of a 32-byte id. */
    fun zeroBits(id: ByteArray): Int {
        var n = 0
        for (b in id) {
            val v = b.toInt() and 0xff
            if (v == 0) {
                n += 8
                continue
            }
            n += Integer.numberOfLeadingZeros(v) - 24
            break
        }
        return n
    }

    fun u64(v: Long): ByteArray = ByteArray(8) { i -> (v ushr (56 - 8 * i)).toByte() }

    /**
     * The work's commitment (4.1 of 2026-12-03), once a note: c = SHA-256("CashuCard/qr-work" ‖ x(pubkey) ‖ box_day ‖
     * u64(created_at) ‖ SHA-256(content)), u64 big-endian, the content as its UTF-8 text.
     */
    fun workCommit(pubkey: ByteArray, box: ByteArray, createdAt: Long, content: String): ByteArray {
        val h = MessageDigest.getInstance("SHA-256")
        h.update("CashuCard/qr-work".toByteArray(Charsets.UTF_8))
        h.update(pubkey)
        h.update(box)
        h.update(u64(createdAt))
        h.update(NostrCrypto.sha256(content.toByteArray(Charsets.UTF_8)))
        return h.digest()
    }

    /** The work of try n: SHA-256(c ‖ u64(n)), 40 bytes, one block whatever the note's size. */
    fun workHash(c: ByteArray, n: Long): ByteArray = NostrCrypto.sha256(c + u64(n))

    /**
     * The first n from 0 whose [workHash] shows `bits` leading zero bits: one 40-byte buffer, n written in place, one digest
     * reused, no allocation per try but the digest's own answer.
     */
    fun grind(c: ByteArray, bits: Int): Long {
        require(c.size == 32)
        val buf = ByteArray(40)
        System.arraycopy(c, 0, buf, 0, 32)
        val md = MessageDigest.getInstance("SHA-256")
        var n = 0L
        while (true) {
            var v = n
            for (i in 39 downTo 32) {
                buf[i] = v.toByte()
                v = v ushr 8
            }
            md.update(buf)
            if (zeroBits(md.digest()) >= bits) return n
            n += 1
        }
    }

    /**
     * The stamp: n is ground from 0 until SHA-256(c ‖ u64(n)) shows `bits` leading zero bits; the tags are exactly
     * [["p", box], ["work", n as 16 lowercase hex]], so one stamp makes one event id; then the throwaway key signs it.
     */
    fun stamp(box: ByteArray, inner: String, now: Long = NostrEvent.now(), bits: Int = BITS): NostrEvent.Event {
        val key = NostrCrypto.newKey()
        try {
            val pub = NostrCrypto.publicKey(key)
            val content = NostrCrypto.encrypt(inner.toByteArray(Charsets.UTF_8), NostrCrypto.conversationKey(key, box))
            val c = workCommit(pub, box, now, content)
            val n = grind(c, bits)
            val event = NostrEvent.Event("", NostrEvent.hex(pub), now, 1059,
                listOf(listOf("p", NostrEvent.hex(box)), listOf("work", NostrEvent.hex(u64(n)))), content, "")
            return NostrEvent.signed(event, key)
        } finally {
            key.fill(0)
        }
    }

    /**
     * The stamped note posted to every relay through `publish` (NostrDelivery.publish: each on a fresh circuit, over Tor).
     * `done` once, on the main thread: as soon as [ENOUGH] relays have taken it, or once every relay has answered or run out
     * of patience, with how many took it. The rest are still posted to after the answer.
     */
    fun post(
        event: NostrEvent.Event, relays: List<String> = QrBox.RELAYS, main: (Runnable) -> Unit,
        publish: (message: String, id: String, relay: String, done: (String?) -> Unit) -> Unit, hold: () -> () -> Unit,
        done: (Int) -> Unit,
    ) {
        val message = "[\"EVENT\"," + NostrEvent.json(event) + "]"
        if (relays.isEmpty()) return main(Runnable { done(0) })
        var took = 0
        var left = relays.size
        var said = false
        val release = hold()
        for (relay in relays) {
            publish(message, event.id, relay) { refusal ->
                // main thread (NostrDelivery's)
                if (refusal == null) took += 1 else Log.line("[foxy] qr note: ${NostrInbox.hostOf(relay)} did not take it")
                left -= 1
                if (!said && (took >= minOf(ENOUGH, relays.size) || left == 0)) {
                    said = true
                    done(took)
                }
                if (left == 0) release()
            }
        }
    }
}
