package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.nostr.IdInbox
import io.islandbitcoin.foxy.nostr.RelayConnect

/**
 * A Cashu Card's boxes: a port of Foxy/Bridge/FoxyBridge+CardMail.swift (iOS b18/delivery, merged in b19/integrate).
 *
 * Money a card's owner sent it for pickup, and the pickup proofs readers leave, gift-wrapped (NIP-59) to keys worked
 * out one way from the card's weekly inbox name (the page's 08j-card-delivery.js). A phone that has just read a card's
 * inbox looks in that week's boxes once; the owner's phone looks in box 0 for pickup proofs. All of it sits behind the
 * page's own switch (`CARD_DELIVERY`), off as Foxy ships, on iOS and here alike: with it off the page never asks this.
 *
 * The keys' secrets come from the page, worked out from what the card said in a tap (INBOX, to anyone holding it) or,
 * on the owner's phone, from the card's secret: they are not the phone's, are not kept here, and are wiped once the
 * inbox is made. `cardMailLook {asks}` opens one inbox at one relay picked at random, in REQs of [IdInbox.ASK_KEYS]
 * keys padded with keys made for the one REQ (the Ecash ID's way of asking), hands each message to the page as
 * `FoxyWallet._cardMail(body)`, and closes once that relay has answered every REQ to its end, answering 1; 0 where no
 * relay would. `relays` (1 to 3) asks that many relays in turn, each to its end, and answers how many did. Where a
 * counted relay sent a full last page with more before it, the answer has " cut:" and the places of the REQs cut short
 * after the number, each with the oldest second its last page reached ("1 cut:0@1795000000,2@1795003600"). A REQ may
 * name its own `until`. A second look ends the first. Foxy leaving the foreground ends it too ([close]). Main thread.
 */
class CardMailBridge(
    private val host: PageHost,
    private val resolve: (id: String, text: String?, error: String?) -> Unit,
    private val connect: RelayConnect,
    private val after: (Long, () -> Unit) -> Unit,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    companion object {
        val ACTIONS = setOf("cardMailLook")

        /** The most REQs one look sends: three weeks of nine boxes are one. */
        const val MOST_ASKS = 4

        /** How far back a REQ may reach: three weeks and NIP-59's two days of backdating, with a day to spare. */
        const val WINDOW_S = 24 * 86_400L

        /** How many pages of 500 one relay is asked for, back to `since`. */
        const val PAGES = 2

        const val NOT_A_BOX = "That is not a card's box."

        /** How long a look's relays are kept from the other kind of box's looks (iOS `cardMailApartFor`). */
        const val APART_FOR_S = 10 * 60L

        /** The relays (by host) one kind of a card's box was looked in at, and when last (iOS CardMailHosts). */
        data class Hosts(val hosts: Set<String>, val at: Long)

        /**
         * The relays a look in `box` keeps apart from: every relay the other kind's looks were made at within [APART_FOR_S].
         * None for a look that names no box (iOS FoxyBridge.cardMailAvoid).
         */
        fun avoid(box: String?, record: Map<String, Hosts>, now: Long): Set<String> {
            if (box == null) return emptySet()
            return record.filter { (kind, h) -> kind != box && now - h.at < APART_FOR_S }.values.flatMap { it.hosts }.toSet()
        }

        /** `record` with the relays a look in `box` was made at: added to that kind's own within [APART_FOR_S], else in their place. */
        fun noted(box: String, hosts: Set<String>, record: Map<String, Hosts>, now: Long): Map<String, Hosts> {
            if (hosts.isEmpty()) return record
            val had = record[box]?.takeIf { now - it.at < APART_FOR_S }?.hosts ?: emptySet()
            return record + (box to Hosts(had + hosts, now))
        }
        const val CANNOT_OPEN = "The card's box could not be opened."

        /** A number as iOS's NSNumber reads it: a Double, never a Boolean or a string, and finite. */
        private fun number(value: Any?): Double? = (value as? Double)?.takeIf { it.isFinite() }

        /**
         * The page's REQs, each { secrets: [64 hex], since, until? }, or null for anything else (FoxyBridge+CardMail.swift
         * `cardMailAsks`): no REQ, too many, a REQ with more keys than one names or none, a secret that is not 64
         * lowercase hex, a `since` outside the window, or an `until` that is not after `since` or past three days ahead.
         * The secrets returned are the caller's to wipe.
         */
        fun asks(value: Any?, now: Long): List<IdInbox.Wanted>? {
            val list = value as? List<*> ?: return null
            if (list.isEmpty() || list.size > MOST_ASKS) return null
            val out = ArrayList<IdInbox.Wanted>()
            for (item in list) {
                val one = item as? Map<*, *> ?: return null
                val keys = one["secrets"] as? List<*> ?: return null
                if (keys.isEmpty() || keys.size > IdInbox.ASK_KEYS) return null
                val since = number(one["since"]) ?: return null
                if (since < (now - WINDOW_S).toDouble() || since > now.toDouble()) return null
                var until: Long? = null
                if (one.containsKey("until")) {
                    val u = number(one["until"]) ?: return null
                    if (u <= since || u > (now + 3 * 86_400L).toDouble()) return null
                    until = u.toLong()
                }
                val secrets = ArrayList<ByteArray>()
                for (key in keys) {
                    val hex = key as? String
                    if (hex == null || hex.length != 64 || !hex.all { it in '0'..'9' || it in 'a'..'f' }) {
                        secrets.forEach { Bytes.wipe(it) }
                        out.forEach { w -> w.secrets.forEach { Bytes.wipe(it) } }
                        return null
                    }
                    secrets.add(Bytes.fromHex(hex)!!)
                }
                out.add(IdInbox.Wanted(secrets, since.toLong(), until = until))
            }
            return out
        }

        /** The answer: how many relays answered, and " cut:" with each cut REQ's place and oldest second, where any counted relay answered. */
        fun answer(relays: Int, cut: Map<Int, Long>): String =
            relays.toString() + if (cut.isNotEmpty() && relays > 0) " cut:" + cut.keys.sorted().joinToString(",") { "$it@${cut[it]}" } else ""

        private fun push(name: String, args: String) =
            "window.FoxyWallet && window.FoxyWallet.$name && window.FoxyWallet.$name($args)"
    }

    private var inbox: IdInbox? = null
    private var waiting: ((String) -> Unit)? = null

    /**
     * Which of a card's boxes the open look is in ("hand" for the hand-off box, "zero" for box 0), and the relays each kind of
     * look was made at lately: a look in one kind is made at a relay the other kind's looks of the last [APART_FOR_S] were not
     * made at, where another relay is there. The page looks in the two one after the other, and a relay that had both in a
     * row could tie them by their timing (iOS review of b30 mailbox-fix L-c). The relays stay here; the page is never told.
     */
    private var box: String? = null
    private var hostsByBox: Map<String, Hosts> = emptyMap()

    fun handle(action: String, id: String, body: Map<String, Any?>) {
        if (action == "cardMailLook") look(id, body)
    }

    private fun look(id: String, body: Map<String, Any?>) {
        close()
        val asks = asks(body["asks"], now()) ?: return resolve(id, null, NOT_A_BOX)
        val made = try {
            IdInbox.make(asks, "card box", PAGES, onPayment = { arrived(it) }, connect = connect, main = { host.post(it) }, after = after)
        } finally {
            asks.forEach { w -> w.secrets.forEach { Bytes.wipe(it) } }
        } ?: return resolve(id, null, CANNOT_OPEN)
        number(body["relays"])?.let { made.relaysWanted = maxOf(1, minOf(3, it.toInt())) }
        val named = (body["box"] as? String)?.takeIf { it == "hand" || it == "zero" }
        made.avoid = avoid(named, hostsByBox, now())
        box = named
        inbox = made
        waiting = { found -> resolve(id, found, null) }
        made.open { ok ->
            if (inbox !== made) return@open
            val cut = made.cutOldest
            val count = if (ok) maxOf(1, made.relaysEnded) else 0
            Log.line("[foxy] card box: " + (if (ok) "looked in at $count relay(s)" else "no relay answered") +
                (if (cut.isEmpty()) "" else ", ${cut.size} REQ(s) cut short"))
            close(count, cut)
        }
    }

    /**
     * Ends the look, and answers a call still waiting on it (`answer`: how many relays answered, 0 when it was ended
     * before one did; `cut`: the REQs a counted relay cut short at their last page). `cardMailLook` again, Foxy put
     * away and the page gone call it. Main thread.
     */
    fun close(answer: Int = 0, cut: Map<Int, Long> = emptyMap()) {
        val open = inbox
        val w = waiting
        // (the relays this look was made at, for the other kind of box's looks to keep apart from, [avoid])
        val kind = box
        if (open != null && kind != null) hostsByBox = noted(kind, open.hostsTried, hostsByBox, now())
        box = null
        inbox = null
        waiting = null
        open?.close()
        w?.invoke(answer(answer, cut))
    }

    private fun arrived(message: String) {
        host.evaluate(push("_cardMail", FoxyBridge.literal(message)))
    }
}
