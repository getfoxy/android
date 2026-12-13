package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.CashuID
import io.islandbitcoin.foxy.keychain.SeedActions
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.nostr.IdInbox
import io.islandbitcoin.foxy.nostr.NostrInbox
import io.islandbitcoin.foxy.nostr.RelayConnect
import io.islandbitcoin.foxy.notify.SomethingNew
import io.islandbitcoin.foxy.notify.SomethingNewRules
import java.security.SecureRandom
import java.util.concurrent.Executor

/**
 * The Ecash ID's inboxes on the bridge: a port of Foxy/Bridge/FoxyBridge+CashuID.swift.
 *
 * An Ecash ID names a Nostr key for this wallet's deliveries, the delivery key Q,
 * derived from the words at its own path (CashuID) and used for nothing else. A
 * payer gift-wraps each payment not to Q but to one of the sixteen keys Q moves
 * to on the UTC day it posts, and the relays hold them until this phone listens.
 *
 * `cashuIdInboxOpen {ids, any}` names, for every ID of this phone's that the
 * listen asks, its index and the oldest day it asks (`ids`: [[index, day], …],
 * the IDs that can wait first), and listens on all of them at once, on one socket
 * at one relay, in the REQs CashuID.listenAsks packs ([IdInbox]). Each delivery
 * reaches the page with the index whose key it opened with
 * (`_cashuIdArrived(body, index)`), and each ID whose REQs have all ended is
 * handed back as heard on that day (`_cashuIdHeard(day, "0,3,7")`). With no
 * `ids`, `days` names ID 0's days, as the page asked before there were several
 * IDs. It answers "1" once the relay has ended every REQ, "0" when none would
 * or the listen was ended first; a second open closes the first.
 *
 * A random few seconds later, in REQs of their own at every relay, it listens on
 * each ANY WALLET request's key in `any` (8 hex each), moved from ID 0's delivery
 * key, and once every relay has ended them or failed hands the ids back
 * (`_cashuIdAnyHeard`). Q itself is never asked for.
 *
 * `cashuIdCopiesOpen {since}` is the same on the recovery key: the copies this
 * phone sends itself of its own payments, read back after a restore, each
 * reaching the page as `_cashuIdCopy(body)`. `cashuIdInboxClose` ends both, as
 * Foxy being put away and the page going do ([close]); the page opens them again
 * when it wakes.
 *
 * The private halves are read on the seed executor, through the same saved seed
 * and the same protection every seed action goes through, and handed to the
 * inbox, which keeps copies until it closes; nothing of them reaches the page or
 * the log. Every handler runs on the main thread.
 */
class CashuIdBridge(
    private val environment: () -> SeedEnvironment,
    private val executor: Executor,
    private val host: PageHost,
    private val resolve: (id: String, text: String?, error: String?) -> Unit,
    private val connect: RelayConnect,
    /** A run on the main thread after `ms`. */
    private val after: (Long, () -> Unit) -> Unit,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    companion object {
        val ACTIONS = setOf("cashuIdInboxOpen", "cashuIdInboxClose", "cashuIdCopiesOpen")

        const val CANNOT_MAKE = "The Ecash ID's inbox could not be made."

        /** The furthest back the page may ask the relays to reach, and what is asked when it names no start: thirty-two days. */
        const val WINDOW_S = 32 * 86_400L

        /** How many pages of 500 one relay is asked for, back to `since`. */
        const val PAGES = 8

        /** The most ANY WALLET requests listened for at once, in REQs of 48. */
        const val MOST_ANY = 20 * IdInbox.ASK_KEYS

        /** How long after the day's keys the ANY WALLET keys are asked for, at the least and at the most. */
        val LASTING_DELAY_MS = 3_000L..30_000L

        /**
         * How many relays must each end every REQ of the day's keys, whole, before an ID is heard for the day
         * ([IdInbox.relaysWanted]): a payer's wrap may sit at one relay of three, and one relay that did not hold it answered
         * the day as heard, never to be asked again (iOS 1f3a3cd2, red team EID-S3). Two, one after the other.
         */
        const val RELAYS_WANTED = 2

        /**
         * The secret the filler keys are worked out from with each REQ's own secrets and its own day (IdInbox `padSalt`):
         * ID 0's delivery secret, hashed. A REQ asked again is the same REQ, fillers and all, on any day it is asked, so two
         * of them laid side by side tell a relay nothing (iOS `cashuIdPadSalt`, red team EID-P3). Nobody without the seed can
         * work any of them out.
         */
        fun padSalt(base: ByteArray): ByteArray {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            digest.update("foxy-cid-pad-v2".toByteArray(Charsets.UTF_8))
            digest.update(base)
            return digest.digest()
        }

        /**
         * Whether a listen that opened is the answer "1", which marks every ID it asked heard for the day: every REQ went with
         * its own keys, none was cut short at a relay counted, and as many relays as were wanted ended them all (iOS
         * `cashuIdHeardAll`).
         */
        fun heardAll(ok: Boolean, everyAskAsked: Boolean, cutShort: Boolean, relaysEnded: Int, relaysWanted: Int): Boolean =
            ok && everyAskAsked && !cutShort && relaysEnded >= relaysWanted

        /**
         * The ANY WALLET request ids that count as asked: those whose REQ ([IdInbox.ASK_KEYS] of them to a REQ, in order) no
         * relay cut short or dropped lines from (iOS `cashuIdAnyAsked`, a6b6405a).
         */
        fun anyAsked(any: List<String>, cutAsks: Set<Int>): List<String> =
            any.filterIndexed { i, _ -> i / IdInbox.ASK_KEYS !in cutAsks }

        private fun number(value: Any?): Double? = (value as? Double)?.takeIf { it.isFinite() }

        /** The page's `since`, in unix seconds, when it is a number inside the last [WINDOW_S]; otherwise that far back from now. */
        fun since(value: Any?, now: Long): Long {
            val fallback = now - WINDOW_S
            val seconds = number(value) ?: return fallback
            if (seconds < (now - WINDOW_S).toDouble() || seconds > now.toDouble()) return fallback
            return seconds.toLong()
        }

        /** The page's `days`: whole numbers from 32 days before `today` to `today`, each once, newest first; today alone when none are. */
        fun days(value: Any?, today: Int): List<Int> {
            val out = ArrayList<Int>()
            for (item in value as? List<*> ?: emptyList<Any>()) {
                val d = number(item) ?: continue
                if (d != Math.floor(d)) continue
                if (d < (today - (CashuID.WINDOW_DAYS - 1)).toDouble() || d > today.toDouble()) continue
                val day = d.toInt()
                if (day !in out) out.add(day)
            }
            out.sortDescending()
            return out.ifEmpty { listOf(today) }
        }

        /** The most wrap ids the page may name as handled already (`skip`): the page keeps 512 (08e-cashu-id.js `cidWraps`). */
        const val MOST_SKIP = 1_024

        /**
         * The page's `skip`: the ids of wraps whose payment it has handled already, kept in its memory (`cidWraps`), each 64
         * hex characters, lowercased, at most [MOST_SKIP]; anything else dropped (iOS FoxyBridge.cashuIdSkip, Build 30).
         */
        fun skipIds(value: Any?): Set<String> {
            val out = LinkedHashSet<String>()
            for (item in (value as? List<*>) ?: emptyList<Any?>()) {
                val text = item as? String ?: continue
                if (text.length != 64) continue
                val lower = text.lowercase(java.util.Locale.ROOT)
                if (!lower.all { it in '0'..'9' || it in 'a'..'f' }) continue
                out.add(lower)
                if (out.size == MOST_SKIP) break
            }
            return out
        }

        /** The page's `any`: 4-byte request ids in hex, each once, at most [MOST_ANY]. */
        fun anyIds(value: Any?): List<ByteArray> {
            val out = ArrayList<ByteArray>()
            for (item in value as? List<*> ?: emptyList<Any>()) {
                val text = item as? String ?: continue
                if (text.length != 8) continue
                val bytes = Bytes.fromHex(text) ?: continue
                if (out.any { it.contentEquals(bytes) }) continue
                out.add(bytes)
                if (out.size == MOST_ANY) break
            }
            return out
        }

        /**
         * The page's `ids`: [[index, oldest day], …], each index a whole number below
         * 2^31 named once, each day a whole number no later than today; the rest
         * dropped. With none, ID 0 from the oldest of `days`, as a page before there
         * were several IDs asked.
         */
        fun listenIds(value: Any?, dayList: Any?, today: Int): List<CashuID.ListenID> = listenPick(value, dayList, today).first

        /**
         * The same, and whether an ID the page named was left out: a listen that asks fewer IDs than the page named is never
         * its "1", which marks every one of them heard (FoxyBridge+CashuID.swift `cashuIdListenPick`, neon audit
         * REL-CONN-33). An oldest day one past today, a page whose clock is a moment ahead across UTC midnight, is asked from
         * today: it was dropped, and every ID but 0 with it.
         */
        fun listenPick(value: Any?, dayList: Any?, today: Int): Pair<List<CashuID.ListenID>, Boolean> {
            val out = ArrayList<CashuID.ListenID>()
            var dropped = false
            for (item in value as? List<*> ?: emptyList<Any>()) {
                val pair = item as? List<*>
                val index = pair?.takeIf { it.size == 2 }?.let { SeedBridge.exactInteger(it[0]) }
                val named = pair?.takeIf { it.size == 2 }?.let { SeedBridge.exactInteger(it[1]) }
                if (index == null || named == null || index < 0 || index >= CashuID.INDEX_LIMIT || named > today + 1L ||
                    out.any { it.index == index }) {
                    dropped = true
                    continue
                }
                val oldest = minOf(named, today.toLong())
                out.add(CashuID.ListenID(index, maxOf((today - (CashuID.WINDOW_DAYS - 1)).toLong(), oldest).toInt()))
            }
            if (out.isNotEmpty()) return out to dropped
            return listOf(CashuID.ListenID(0, days(dayList, today).min())) to dropped
        }

        /**
         * The day a listen is for: the page's (`today`), which it marks its IDs heard on, where it is within a day of this
         * phone's clock; this phone's otherwise, and then the listen is no "1" (FoxyBridge+CashuID.swift `cashuIdToday`,
         * REL-CONN-33). Each worked its own out, and a clock stepping back across UTC midnight between the two marked a
         * day heard the phone had not asked.
         */
        fun listenToday(value: Any?, nowSeconds: Long): Pair<Int, Boolean> {
            val mine = (nowSeconds / 86_400).toInt()
            if (value == null) return mine to true // a page from before it sent one
            val page = SeedBridge.exactInteger(value) ?: return mine to false
            if (kotlin.math.abs(page - mine) > 1) return mine to false
            return page.toInt() to true
        }

        /**
         * The copies read's cut count for the page: its REQs cut short, or every REQ where a relay was let go before its end
         * (FoxyBridge+CashuID.swift `cashuIdCopiesCut`, review of b4/connections, M2).
         */
        fun copiesCut(cut: Int, short: Boolean, asks: Int): Int = if (short) maxOf(cut, asks, 1) else cut

        /** For each REQ of a listen, the IDs it holds keys of; for each ID, how many REQs it is in. */
        fun whose(plan: List<CashuID.ListenAsk>): Pair<List<Set<Long>>, Map<Long, Int>> {
            val byAsk = plan.map { ask -> ask.pairs.map { it.index }.toSet() }
            val count = HashMap<Long, Int>()
            for (set in byAsk) for (o in set) count[o] = (count[o] ?: 0) + 1
            return byAsk to count
        }

        /**
         * (Build 34) The next day's listen for SOMETHING NEW's look: the page's `next` ([[index, oldest day], …] for the day
         * after `today`, `cidIdsNext`), planned as the inbox will plan it then; empty while it is off, or for a `next` that is
         * missing or names anything it should not (FoxyBridge+CashuID.swift `cashuIdNextPlan`).
         */
        fun nextPlan(value: Any?, today: Int, on: Boolean): List<CashuID.ListenAsk> {
            if (!on) return emptyList()
            val list = value as? List<*>
            if (list.isNullOrEmpty()) return emptyList()
            val (ids, dropped) = listenPick(list, null, today + 1)
            if (dropped) return emptyList()
            return CashuID.listenAsks(ids, today + 1)
        }

        /** The REQ secrets of a listen's plan, in its order, each with whose it is (`keys` the IDs' delivery secrets, `at` an index's place). */
        fun wanted(plan: List<CashuID.ListenAsk>, keys: List<ByteArray>, at: Map<Long, Int>): List<IdInbox.Wanted> = plan.map { ask ->
            val secrets = ArrayList<ByteArray>()
            val whose = ArrayList<Int>()
            for (pair in ask.pairs) {
                val k = at[pair.index] ?: continue
                val made = CashuID.dropSecrets(keys[k], listOf(pair.day.toLong()))
                secrets += made
                whose += List(made.size) { pair.index.toInt() }
            }
            IdInbox.Wanted(secrets, ask.since, whose)
        }

        /**
         * (Build 34) The REQs of `plan`'s today's group (group 0) as the inbox will send them, by the inbox's own code
         * (IdInbox.stableReqs, the Ecash ID inbox's stable fillers and `salt`): empty if one cannot be made
         * (FoxyBridge+CashuID.swift `cashuIdLookREQs`). The secrets made here are wiped.
         */
        fun lookReqs(plan: List<CashuID.ListenAsk>, keys: List<ByteArray>, at: Map<Long, Int>, salt: ByteArray): List<SomethingNewRules.Req> {
            val w = try { wanted(plan, keys, at) } catch (e: Exception) { return emptyList() }
            try {
                val places = plan.indices.filter { plan[it].group == 0 }
                val made = IdInbox.stableReqs(w, salt, places) ?: return emptyList()
                return made.map { (since, ks) -> SomethingNewRules.Req(since, ks.map { Bytes.hex(it) }) }
            } finally {
                for (one in w) one.secrets.forEach { Bytes.wipe(it) }
            }
        }

        /**
         * (Build 34 audit H10) The hash of a plan's today's group (group 0, what the look sends): each REQ's since and its IDs'
         * index and day, in order (FoxyBridge+CashuID.swift `cashuIdPlanHash`); (outside audit #3 AND-H4, iOS 33c8587e) and the
         * seed's tag, so another seed with IDs at the same indexes is another plan. Reads the tag (SomethingNew.seedTag): off
         * the main thread.
         */
        fun planHash(plan: List<CashuID.ListenAsk>, seed: String? = SomethingNew.seedTag()): String = SomethingNewRules.planHash(
            "seed:${seed ?: ""}\n" +
                plan.filter { it.group == 0 }.joinToString("\n") { ask -> "${ask.since}:" + ask.pairs.joinToString(",") { "${it.index}.${it.day}" } },
        )

        /** (Build 34) Today's group's REQs as this listen's inbox sent them (`asks`, in the plan's order), for SOMETHING NEW's look. */
        fun sentToday(plan: List<CashuID.ListenAsk>, asks: List<IdInbox.Ask>): List<SomethingNewRules.Req> {
            if (asks.size != plan.size) return emptyList()
            val sent = plan.indices.filter { plan[it].group == 0 }.map { asks[it] }
            if (!sent.all { it.pubkeys.size == IdInbox.ASK_KEYS }) return emptyList()
            return sent.map { a -> SomethingNewRules.Req(a.since, a.pubkeys.map { Bytes.hex(it) }) }
        }

        private fun push(name: String, args: String) =
            "window.FoxyWallet && window.FoxyWallet.$name && window.FoxyWallet.$name($args)"
    }

    private val random = SecureRandom()

    /** The delivery keys' inbox, the open waiting on it, and the ticket that says which open is current. */
    private var inbox: IdInbox? = null
    private var answer: ((Int) -> Unit)? = null
    private var ticket: Any? = null

    /** (Build 34) The next day's REQs for SOMETHING NEW's look, made for the listen of this ticket, and their plan's hash. */
    private var lookNext: Triple<Any, List<SomethingNewRules.Req>, String>? = null

    /** The ANY WALLET keys' inbox, at every relay, made with the day's and opened later. */
    private var lasting: IdInbox? = null

    /** The recovery key's inbox. */
    private var copies: IdInbox? = null
    private var copiesAnswer: ((Int) -> Unit)? = null
    private var copiesTicket: Any? = null

    fun handle(action: String, id: String, body: Map<String, Any?>) {
        when (action) {
            "cashuIdInboxOpen" -> inboxOpen(id, body)
            "cashuIdCopiesOpen" -> copiesOpen(id, body)
            "cashuIdInboxClose" -> {
                close()
                resolve(id, "ok", null)
            }
            else -> resolve(id, null, "Unknown action: $action")
        }
    }

    /** What the seed executor hands back for a listen: the day keys' REQs and the ANY WALLET keys' REQs, or why not. */
    private class Read(val days: List<IdInbox.Wanted>, val lasting: List<IdInbox.Wanted>, val salt: ByteArray) {
        /** (Build 34) The next day's IDs' delivery secrets and the salt, copied out for SOMETHING NEW's look; wiped once its REQs are made. */
        var nextKeys: List<ByteArray> = emptyList()
        var nextAt: Map<Long, Int> = emptyMap()
        var nextSalt: ByteArray = ByteArray(0)

        fun wipe() {
            for (w in days + lasting) w.secrets.forEach { Bytes.wipe(it) }
            Bytes.wipe(salt)
        }

        fun wipeNext() {
            nextKeys.forEach { Bytes.wipe(it) }
            Bytes.wipe(nextSalt)
        }
    }

    private fun inboxOpen(id: String, body: Map<String, Any?>) {
        closeDelivery()
        val (today, agreed) = listenToday(body["today"], now())
        val (ids, dropped) = listenPick(body["ids"], body["days"], today)
        // an ID the page named left out, or a day this phone's clock does not share: never the "1" that marks them all heard
        val short = dropped || !agreed
        if (short) Log.line("[foxy] ecash id inbox: the listen asks less than the page named; its answer will not mark them heard")
        val plan = CashuID.listenAsks(ids, today)
        /* (Build 34) The next day's listen as the page will ask it (`next`, `cidIdsNext`), while SOMETHING NEW is on: its REQs
         * of today's group are made below with the seed in hand, for the look with no seed (CashuIdPeek, review M1). */
        val nextPlan = nextPlan(body["next"], today, SomethingNew.enabled)
        /* (Build 34 audit H10) a look kept for another plan of today goes now: the look never sends REQs this listen will not;
         * (outside audit #3 AND-H7, beyond iOS) nor next-day REQs made for other IDs than this listen's next day. On
         * SomethingNew's own thread (review of P4 L4: the kept file is never read or written on the main thread), where the
         * hashes, which read the seed's tag, are made too. */
        if (SomethingNew.enabled) SomethingNew.worker(Runnable { SomethingNew.planSeen(today, planHash(plan), planHash(nextPlan)) })
        val any = anyIds(body["any"])
        val skip = skipIds(body["skip"])
        // an ANY WALLET request is heard for a year; its payments reach back as far as a payment waits, rounded to the day
        val lastingSince = (today - 32) * 86_400L
        val mine = Any()
        ticket = mine
        executor.execute {
            var problem: String? = null
            val read = try {
                readKeys(plan, any, lastingSince, nextPlan)
            } catch (e: Exception) {
                problem = SeedActions.problem(e)
                null
            } catch (e: Throwable) {
                Log.line("[foxy] ecash id inbox: the keys could not be read (${e.javaClass.simpleName})")
                problem = "the seed could not be read"
                null
            }
            host.post { listen(id, read, problem, any, plan, today, mine, short, skip) }
            // (Build 34) then, the listen on its way, the next day's REQs for SOMETHING NEW's look, kept for this listen's end
            if (read == null || read.nextKeys.isEmpty()) return@execute
            val next = try { lookReqs(nextPlan, read.nextKeys, read.nextAt, read.nextSalt) } finally { read.wipeNext() }
            val nextHash = planHash(nextPlan)
            host.post { if (ticket === mine) lookNext = Triple(mine, next, nextHash) }
        }
    }

    /** On the seed executor: every ID's delivery key read once, made into its days' keys and the ANY WALLET keys. */
    private fun readKeys(plan: List<CashuID.ListenAsk>, any: List<ByteArray>, lastingSince: Long,
        nextPlan: List<CashuID.ListenAsk> = emptyList()): Read {
        val indexes = ArrayList<Long>()
        for (ask in plan + nextPlan) for (pair in ask.pairs) if (pair.index !in indexes) indexes.add(pair.index)
        if (0L !in indexes) indexes.add(0L)
        val keys = SeedActions.cashuIdDeliverySecrets(environment(), indexes)
        // every secret made so far, wiped if a later one fails: a listen that throws leaves no copy behind
        val madeSoFar = ArrayList<ByteArray>()
        try {
            val at = indexes.withIndex().associate { it.value to it.index }
            val days = plan.map { ask ->
                val secrets = ArrayList<ByteArray>()
                val whose = ArrayList<Int>()
                for (pair in ask.pairs) {
                    val made = CashuID.dropSecrets(keys[at.getValue(pair.index)], listOf(pair.day.toLong()))
                    madeSoFar += made
                    secrets += made
                    whose += List(made.size) { pair.index.toInt() }
                }
                IdInbox.Wanted(secrets, ask.since, whose)
            }
            // the ANY WALLET codes are keys moved from ID 0's delivery key, and the day's fillers are worked out from it
            // (read in place: `keys` is wiped below)
            val salt = padSalt(keys[at.getValue(0L)])
            madeSoFar += salt
            val lasting = CashuID.anySecrets(keys[at.getValue(0L)], any).chunked(IdInbox.ASK_KEYS).map { IdInbox.Wanted(it, lastingSince) }
            madeSoFar.clear()
            val read = Read(days, lasting, salt)
            if (nextPlan.isNotEmpty()) {
                /* (Build 34) The next day's IDs' delivery secrets, copied out for SOMETHING NEW's look: its REQs are made after
                 * the listen has been handed on, never in its way (speed), and these are wiped then. */
                val wanted = nextPlan.flatMap { a -> a.pairs.map { it.index } }.toSortedSet()
                val nk = ArrayList<ByteArray>()
                val na = HashMap<Long, Int>()
                for (index in wanted) {
                    val k = at[index] ?: continue
                    na[index] = nk.size
                    nk.add(keys[k].copyOf())
                }
                read.nextKeys = nk
                read.nextAt = na
                read.nextSalt = salt.copyOf()
            }
            return read
        } catch (e: Throwable) {
            madeSoFar.forEach { Bytes.wipe(it) }
            throw e
        } finally {
            keys.forEach { Bytes.wipe(it) }
        }
    }

    /** The day's inbox, made and opened unless a close (or another open) came while the seed was read; then the ANY WALLET one, later. */
    private fun listen(id: String, read: Read?, problem: String?, any: List<ByteArray>, plan: List<CashuID.ListenAsk>, today: Int, mine: Any,
        short: Boolean = false, skip: Set<String> = emptySet()) {
        if (read == null) return resolve(id, null, problem ?: "the seed could not be read")
        try {
            if (ticket !== mine) return resolve(id, "0", null)
            // the same fillers all day ([padSalt]), and two relays to end every REQ ([RELAYS_WANTED])
            val made = IdInbox.make(read.days, "ecash id inbox", PAGES, mostOpen = IdInbox.MOST_OPEN_ASKS, stablePads = true,
                padSalt = read.salt, onPayment = { arrived(it, 0) }, connect = connect, main = host::post, after = after)
                ?: return resolve(id, null, CANNOT_MAKE)
            made.relaysWanted = RELAYS_WANTED
            // never relay.damus.io (NostrInbox.NOT_LISTENED): this inbox alone, which asks one relay at a time (iOS Build 30)
            made.listenOn = NostrInbox.LISTEN_RELAYS
            made.onPaymentFrom = { body, index -> arrived(body, index) }
            // with the wrap's id, which the page keeps in memory once it has handled it (`cidWraps`); and those it has, skipped
            made.onPaymentWrap = { body, index, wrap -> arrived(body, index, wrap) }
            made.skipWraps = skip
            // (outside audit #3 M6; iOS 2fa3039a) today's keys, sent first (CashuID.listenAsks), stay open to hear a payment made
            // while Foxy is in front; and a wrap the background look kept is looked for among today's REQs only (`takeKept`)
            made.stayOpen = CashuID.todayFirst(plan)
            made.keptPlaces = plan.indices.filter { plan[it].group == 0 }.toSet()
            // (Build 34) every wrap to one of the IDs' keys that is read, handled or not: never news to SOMETHING NEW's look again
            made.onWrapRead = { SomethingNew.wrapRead(it) }
            /* Each ID whose REQs have all ended at the relay listening is heard for the day, and handed back as
             * such (`_cashuIdHeard`): a listen cut short keeps what it finished. */
            val (byAsk, counts) = whose(plan)
            val left = HashMap(counts)
            val ended = HashSet<Int>()
            made.onAskEnded = { ask ->
                if (ask in byAsk.indices && ended.add(ask)) {
                    val heard = ArrayList<Long>()
                    for (o in byAsk[ask].sorted()) {
                        val n = (left[o] ?: 0) - 1
                        left[o] = n
                        if (n == 0) heard.add(o)
                    }
                    if (heard.isNotEmpty()) host.evaluate(push("_cashuIdHeard", "$today, " + FoxyBridge.literal(heard.joinToString(","))))
                }
            }
            val anyHex = any.map { Bytes.hex(it) }
            val later = if (read.lasting.isEmpty()) null else IdInbox.make(read.lasting, "ecash id any wallet", PAGES, everyRelay = true,
                onPayment = { arrived(it, 0) }, connect = connect, main = host::post, after = after)
            later?.skipWraps = skip
            /* only now does the page count these requests as asked (a listen put away before this asks them again); never one
             * whose REQ a relay cut short or dropped lines from: the page asks that one again (iOS a6b6405a) */
            later?.onEnded = {
                // none at all where a relay was let go before its end: what it holds was not read (review of b4/connections, M2)
                if (later?.endedShort == true) {
                    Log.line("[foxy] ecash id any wallet: a relay was let go before its end; the requests are asked again")
                } else {
                    val asked = anyAsked(anyHex, later?.cutAsks?.toSet() ?: emptySet())
                    if (asked.isNotEmpty()) host.evaluate(push("_cashuIdAnyHeard", FoxyBridge.literal(asked.joinToString(","))))
                }
            }
            inbox = made
            answer = { n -> resolve(id, n.toString(), null) }
            /* (Build 34, wake-collect) The wraps SOMETHING NEW's look kept sealed in the background are opened first, before any
             * relay is asked: a payment it saw is in the page within a second or two of the open (`takeKept`). Only the wraps
             * this inbox took leave the file (review L2): one it could not open waits for the next open. */
            // read on SomethingNew's own thread (review of P4 L4), opened here on the main one, let go there again
            if (SomethingNew.enabled) SomethingNew.worker(Runnable {
                val kept = SomethingNew.heldNow()
                if (kept.isEmpty()) return@Runnable
                val tried = kept.mapNotNull { SomethingNewRules.heldEvent("[\"EVENT\",\"\",$it]")?.id }.toSet()
                host.post {
                    if (inbox !== made) return@post
                    val began = System.nanoTime()
                    made.takeKept(kept) { taken ->
                        // (a closed inbox tried nothing: `taken` is empty, and no wrap is counted as tried)
                        val tries = if (made.isClosed) emptySet() else tried
                        SomethingNew.worker(Runnable { SomethingNew.dropHeld(taken, tries) })
                        Log.line("[foxy] ecash id inbox: ${kept.size} wrap(s) kept by the background look, ${taken.size} taken in " +
                            "${(System.nanoTime() - began) / 1_000_000} ms")
                    }
                }
            })
            Log.line("[foxy] ecash id inbox: ${read.days.size} REQ(s) of the day's keys, for ${counts.size} ID(s)" +
                if (later == null) "" else ", the ANY WALLET keys later")
            made.open { ok ->
                if (inbox !== made) return@open
                if (!ok) {
                    made.close()
                    inbox = null
                }
                Log.line("[foxy] ecash id inbox: " + if (ok) "every REQ answered; listening" else "not listening: no relay answered every REQ")
                /* A REQ that went as filler alone (its keys could not be made) heard nobody: answered 0, so the page does
                 * not mark every ID of the listen heard and asks their days again; the IDs whose REQs all went are marked
                 * as they ended (`_cashuIdHeard`), and the inbox listens on (iOS FoxyBridge+CashuID.swift). */
                if (ok && !made.everyAskAsked) Log.line("[foxy] ecash id inbox: a REQ went without its keys; the page asks again")
                /* Nor one a relay cut short (a full last page, a page in one second, wraps too large to read, lines dropped),
                 * nor fewer relays than wanted: "1" marks every ID of the listen heard, and a cut REQ's IDs were not (iOS
                 * 1f3a3cd2, red team M9.1, EID-S3, EID-S4). */
                if (ok && made.cutShort) Log.line("[foxy] ecash id inbox: a relay cut ${made.cutAsks.size} REQ(s) short; the page asks those days again")
                if (ok && made.relaysEnded < made.relaysWanted) {
                    Log.line("[foxy] ecash id inbox: ${made.relaysEnded} of ${made.relaysWanted} relays ended every REQ; the page asks again")
                }
                val waiting = answer
                answer = null
                val all = !short && heardAll(ok, made.everyAskAsked, made.cutShort, made.relaysEnded, made.relaysWanted)
                /* (Build 34) Only a listen read to its end: then every wrap there is to its IDs' keys was read (`onWrapRead`),
                 * and SOMETHING NEW's look takes as new only what comes after. */
                if (all && SomethingNew.enabled) {
                    // the next day's, if they were made for this listen; with the plans they were made for (audit H10)
                    val next = lookNext?.takeIf { it.first === mine }
                    val sent = sentToday(plan, made.asks)
                    // (the plan's hash, which reads the seed's tag, on SomethingNew's own thread)
                    SomethingNew.worker(Runnable {
                        SomethingNew.keepLook(SomethingNewRules.Look(today, sent, next?.second ?: emptyList(), planHash(plan), next?.third ?: ""))
                    })
                }
                waiting?.invoke(if (all) 1 else 0)
            }
            if (later == null) return
            /* Not in the same REQ, nor on the same circuit, nor at the same moment: an ANY WALLET key
             * is asked on many days, so a REQ holding it beside the day's keys would tie those days
             * together. At every relay, a random few seconds on. */
            lasting = later
            val wait = LASTING_DELAY_MS.first + (random.nextDouble() * (LASTING_DELAY_MS.last - LASTING_DELAY_MS.first)).toLong()
            after(wait) {
                host.post {
                    if (lasting !== later || ticket !== mine) return@post
                    later.open { ok ->
                        if (lasting !== later) return@open
                        if (!ok) {
                            later.close()
                            lasting = null
                        }
                        Log.line("[foxy] ecash id any wallet: " + if (ok) "listening" else "not listening: no relay answered")
                    }
                }
            }
        } finally {
            read.wipe()
        }
    }

    private fun copiesOpen(id: String, body: Map<String, Any?>) {
        closeCopies()
        val from = since(body["since"], now())
        val mine = Any()
        copiesTicket = mine
        executor.execute {
            var problem: String? = null
            val secret = try {
                SeedActions.cashuIdRecoverySecret(environment())
            } catch (e: Exception) {
                problem = SeedActions.problem(e)
                null
            } catch (e: Throwable) {
                problem = "the seed could not be read"
                null
            }
            host.post {
                if (secret == null) return@post resolve(id, null, problem ?: "the seed could not be read")
                try {
                    if (copiesTicket !== mine) return@post resolve(id, "0", null)
                    val made = IdInbox.single(secret, from, "ecash id copies", PAGES, onPayment = ::copyArrived,
                        connect = connect, main = host::post, after = after) ?: return@post resolve(id, null, CANNOT_MAKE)
                    copies = made
                    copiesAnswer = { n -> resolve(id, n.toString(), null) }
                    /* Its "1" is a relay listening, before any page is read: the page is told too when every relay has ended the
                     * read or failed, and how many REQs were cut short, and reads again where one was (iOS
                     * FoxyBridge+CashuID.swift, neon audit REL-CONN-56). */
                    made.onEnded = {
                        if (copies === made) host.evaluate(push("_cashuIdCopiesHeard", copiesCut(made.cutAsks.size, made.endedShort, made.asks.size).toString()))
                    }
                    made.open { ok ->
                        if (copies !== made) return@open
                        if (!ok) {
                            made.close()
                            copies = null
                        }
                        Log.line("[foxy] ecash id copies: " + if (ok) "listening" else "not listening: no relay would")
                        val waiting = copiesAnswer
                        copiesAnswer = null
                        waiting?.invoke(if (ok) 1 else 0)
                    }
                } finally {
                    Bytes.wipe(secret)
                }
            }
        }
    }

    /** Ends every inbox of the ID's: `cashuIdInboxClose`, Foxy put away, the page gone. Main thread. */
    fun close() {
        closeDelivery()
        closeCopies()
    }

    /** Ends the delivery keys' inbox and the ANY WALLET one, and answers an open still waiting with "0". */
    private fun closeDelivery() {
        ticket = null
        val open = inbox
        inbox = null
        val waiting = answer
        answer = null
        lasting?.close()
        lasting = null
        if (open != null) {
            Log.line("[foxy] ecash id: closing the inbox")
            open.close()
        }
        waiting?.invoke(0)
    }

    private fun closeCopies() {
        copiesTicket = null
        val open = copies
        copies = null
        val waiting = copiesAnswer
        copiesAnswer = null
        if (open != null) {
            Log.line("[foxy] ecash id: closing the copies' inbox")
            open.close()
        }
        waiting?.invoke(0)
    }

    /** One delivery: nobody to answer; the page decides whether it takes it. `index`: the ID whose key it opened with. */
    private fun arrived(payment: String, index: Int, wrap: String = "") {
        Log.line("[foxy] ecash id: a delivery arrived (${payment.toByteArray(Charsets.UTF_8).size} bytes)")
        // with the wrap's id third (Build 30): the page keeps it once it has handled the payment and names it in the next `skip`
        host.evaluate(push("_cashuIdArrived", FoxyBridge.literal(payment) + ", ${maxOf(0, index)}, " + FoxyBridge.literal(wrap)))
    }

    /** One of this phone's own copies, read back after a restore. The page believes it only where this seed made it. */
    private fun copyArrived(copy: String) {
        Log.line("[foxy] ecash id: a copy of a payment arrived (${copy.toByteArray(Charsets.UTF_8).size} bytes)")
        host.evaluate(push("_cashuIdCopy", FoxyBridge.literal(copy)))
    }
}
