package io.islandbitcoin.foxy.notify

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.keychain.Bytes
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * SOMETHING NEW's rules, with nothing of Android in them: which background run may do what in the time it has, which
 * findings are new since the last notification, and what is kept for the look (a port of iOS Build 34's
 * Foxy/Notify/SomethingNewRules.swift at fe25a351, docs/NOTIFICATIONS.md there). SomethingNew.kt and SomethingNewWake.kt
 * do the work; these are the decisions they ask, so the tests can ask them too (SomethingNewRulesTest).
 *
 * Android's differences (the keeper, 2026-12-11, D1/D8): the phone wakes itself with JobScheduler's periodic job, every
 * six hours or so, and there is no relay and no push. So iOS's relay half (`relayURL`, the token, the bodies of /r and /u,
 * the ledger of what is owed to the relay, the slots) has nothing to do here and is not ported: nothing about SOMETHING NEW
 * ever leaves the phone but the run's own questions to its mints and one Nostr relay, over Tor. Beta reports stay stubbed
 * (D5): the run never sends a batch ([wakeSendsBeta] is ported for its rule and always asked with `isBeta` false).
 */
object SomethingNewRules {

    // MARK: The background run

    /**
     * iOS gives a silent push about 30 seconds and ends the run by 28 (review L1); Android's job keeps the same clock, so the
     * run is the same run: the work (Tor's start, the page's look, the inbox's look) ends by [WORK_ENDS_S], leaving
     * [PARK_NEEDS_S] for putting Tor away (up to 4 s, TorMachine.backgrounded) and telling JobScheduler it is done.
     */
    const val DEADLINE_S = 28.0
    const val PARK_NEEDS_S = 5.0

    /**
     * (outside audit #3 AND-H6; iOS d5ef2319) A run ended early (its deadline, or onStopJob) waits this long at most for Tor to
     * park before JobScheduler hears it is over ([parkWait] bounds it by the deadline as well).
     */
    const val PARK_WAIT_MOST_S = 1.5

    /** (iOS 33c8587e `parkWait`) What is left of the whole run's time `elapsed` seconds in; never below zero. */
    fun parkWait(elapsed: Double): Double = maxOf(0.0, DEADLINE_S - elapsed)
    const val WORK_ENDS_S = DEADLINE_S - PARK_NEEDS_S

    /** What a step's own wait keeps back from the time left, to hand its answer on. */
    const val MARGIN_S = 1.0

    /** Tor is waited for at most this long; with no Tor by then nothing is asked and the run ends (cut). */
    const val TOR_WAIT_S = 15.0

    /** The beta batch is tried only with this long left of the work's time. */
    const val BETA_NEEDS_S = 6.0

    /**
     * (Build 34 audit H7) Whether the run's beta batch may go: a beta build, [BETA_NEEDS_S] left, a batch waiting, and no
     * reply lookup within OnionSpacing's gap before it. On Android beta reports stay stubbed (D5): asked with `isBeta`
     * false, it is always false.
     */
    fun wakeSendsBeta(isBeta: Boolean, timeLeft: Double, wants: Boolean, spacingWait: Double): Boolean =
        isBeta && timeLeft >= BETA_NEEDS_S && wants && spacingWait <= 0

    /**
     * (Build 34 audit H9, review R3) A run that comes while Foxy's own putting-away still works (a payment, the change top-up
     * or a request out, before Tor is parked: PutAway) waits for it, and starts the moment it is over: it would open the door
     * that putting-away is shutting, and park Tor under it. It does nothing this time only once less than [LOOK_NEEDS_S] of
     * the work's time would be left.
     */
    const val LOOK_NEEDS_S = 4.0
    val putAwayWaitMost: Double get() = WORK_ENDS_S - LOOK_NEEDS_S

    enum class Start { GO, WAIT, SKIP }

    fun start(putAwayWorking: Boolean, waited: Double): Start {
        if (!putAwayWorking) return Start.GO
        return if (waited < putAwayWaitMost) Start.WAIT else Start.SKIP
    }

    /**
     * (Build 34 audit review R2) Whether the run, at its deadline (and at its normal end, R2b), parks Tor and shuts the door
     * itself: only in the background (no activity of Foxy's started), never under money in flight, and never where a
     * putting-away newer than the run now has Tor, or is still working: that one parks it when its work is over.
     */
    fun deadlinePark(background: Boolean, moneyOut: Boolean, putAwayWorking: Boolean, newerPutAway: Boolean): Boolean =
        background && !moneyOut && !putAwayWorking && !newerPutAway

    /** The time a step started `elapsed` seconds into the run may wait (review L2): what is left of the work's time, less the margin. */
    fun stepWait(elapsed: Double): Double = maxOf(0.0, WORK_ENDS_S - elapsed - MARGIN_S)

    /** What the run does. It looks, and with a live page collects only a prepared paid invoice (the page's own `newBackground`). */
    enum class Plan {
        /** Only what the phone itself holds outside the page: the Ecash ID's inbox, looked at with no seed (NewPeek). */
        PEEK,

        /** The page asks the mints and the collector what is waiting, and the ID's inbox is looked at. */
        LOOK,
    }

    /**
     * `storeOpen`: the wallet's store can be read; `page`: the wallet's page is loaded and answering. On Android the store
     * is the page's (D2: no WebView is ever started for the run), so a page is the look and no page is the peek.
     */
    fun plan(storeOpen: Boolean, page: Boolean): Plan = if (storeOpen && page) Plan.LOOK else Plan.PEEK

    // MARK: New since the last notification

    /**
     * The findings already told, newest last, at most [TOLD_MOST]: each kept only as a salted hash ([toldHash]), never as the
     * key itself, which can be a quote id that alone collects a paid invoice (review M3).
     */
    const val TOLD_MOST = 512

    /** SHA-256(salt ‖ 0 ‖ key), hex: what the told list keeps of a finding. */
    fun toldHash(key: String, salt: String): String =
        Bytes.hex(MessageDigest.getInstance("SHA-256").digest((salt + "\u0000" + key).toByteArray(Charsets.UTF_8)))

    /** The findings not told before, as their hashes, in the order found, each once. */
    fun fresh(found: List<String>, told: List<String>, salt: String): List<String> {
        val seen = HashSet(told)
        val out = ArrayList<String>()
        for (k in found) {
            if (k.isEmpty() || k.length > 200) continue
            val h = toldHash(k, salt)
            if (seen.add(h)) out.add(h)
        }
        return out
    }

    /** The told list once `fresh` (hashes) has been told. */
    fun remember(fresh: List<String>, told: List<String>): List<String> {
        val all = told + fresh
        return if (all.size > TOLD_MOST) all.takeLast(TOLD_MOST) else all
    }

    // MARK: What is kept for the look (a file in noBackupFilesDir, review M3)

    /** One REQ of the Ecash ID's inbox as the inbox sends it: its `since` and its 48 keys, x-only hex, in the order sent. */
    data class Req(val since: Long, val keys: List<String>)

    /**
     * The inbox's REQs of today's group (CashuID.listenAsks group 0) from the last listen that heard every ID (`day`), as
     * they were sent, and the next day's as the inbox will send them (made with the seed at that listen): the look resends
     * only these (review M1). (Build 34 audit H10) `plan` and `next`: the hashes of the IDs' plans of `day` and the next day
     * the REQs were made for ([planHash]); a look with none is taken as made for another plan.
     */
    data class Look(val day: Int, val today: List<Req>, val tomorrow: List<Req>, val plan: String? = null, val next: String? = null)

    /** (Build 34 audit H10) The hash of an IDs' plan, as the listen writes it out (its today's group: each REQ's since and its IDs' index and day). */
    fun planHash(text: String): String =
        Bytes.hex(MessageDigest.getInstance("SHA-256").digest(("foxy-look-plan-1\n" + text).toByteArray(Charsets.UTF_8)))

    /**
     * (Build 34 audit H10) Whether a listen on `day` with the plan hashed `plan` makes `look` stale: its REQs for that day
     * were made for another plan, and sent beside the inbox's own they would show a relay which keys are real. A look for a
     * day the listen is not on is left alone.
     */
    fun lookStale(look: Look, day: Int, plan: String): Boolean = when (day) {
        look.day -> look.plan != plan
        look.day + 1 -> look.next != plan
        else -> false
    }

    /**
     * (outside audit #3 AND-H7, beyond iOS) Whether a listen on `day` whose next day's plan hashes to `next` makes the kept
     * look's next-day REQs stale: they were made for another set of IDs, and sent tomorrow beside the inbox's own they would
     * show a relay which keys are real.
     */
    fun nextStale(look: Look, day: Int, next: String): Boolean =
        look.day == day && look.next != next && !(look.tomorrow.isEmpty() && look.next == null)

    /** The REQs the look may send on UTC `day`: the inbox's own of that day, or none. */
    fun lookReqs(look: Look?, day: Int): List<Req> = when {
        look == null -> emptyList()
        day == look.day -> look.today
        day == look.day + 1 -> look.tomorrow
        else -> emptyList()
    }

    /** One copy-mark: the outer wrap pubkey `p` (64 lowercase hex) for a later copy of an already-dealt-with Ecash ID payment, active until UTC day `d`. */
    data class Mark(val p: String, val d: Int)

    /**
     * Serializes Tor parking so a normal-end `putAway` and a deadline/stop `endNow` never call `park` twice
     * (iOS SomethingNewRules.ParkGate, Build 35). Main thread only.
     */
    class ParkGate {
        var parking: Boolean = false
            private set
        private val waiters = ArrayList<() -> Unit>()

        /** Waits for an in-flight park; if no park is active, runs `then` immediately. */
        fun wait(then: () -> Unit) {
            if (!parking) return then()
            waiters.add(then)
        }

        /** Starts a park via `run` if none is in flight, or joins the active park. */
        fun park(run: ((() -> Unit) -> Unit), then: () -> Unit) {
            if (parking) {
                waiters.add(then)
                return
            }
            parking = true
            waiters.add(then)
            run {
                parking = false
                val pending = waiters.toList()
                waiters.clear()
                pending.forEach { it() }
            }
        }
    }

    /**
     * What the phone keeps for SOMETHING NEW beside the switch, in one file out of backups ([KeptFile]): the salt of the told
     * hashes, the told hashes, the ids of wraps the inbox has read, the look's REQs, and (wake-collect) the wraps the look was
     * sent that the inbox never read, kept whole and sealed as they came ([heldEvent]), with how many opens each was handed
     * to the inbox and not taken (review L-c).
     */
    data class Kept(
        val salt: String = "",
        val told: List<String> = emptyList(),
        val wraps: List<String> = emptyList(),
        val look: Look? = null,
        val held: List<String>? = null,
        val heldTries: Map<String, Int>? = null,
        /** (outside audit #3 AND-H4; iOS 33c8587e) The tag of the seed all this was kept under (StoreSeedTag): another seed, and it goes. */
        val seed: String? = null,
        /** (Build 35) Copy-mark outer wrap pubkeys for already-dealt-with Ecash ID payments. */
        val marks: List<Mark>? = null,
    )

    /**
     * (outside audit #3 AND-H4; iOS 33c8587e, 2cb5ac4f) What is kept, for the seed whose tag is `tag` now: as it is when it
     * was kept under that seed; under another seed (Replace Seed, a restore, a new wallet) only the salt is kept and the rest
     * goes: the old seed's look, the wraps read and kept, the copy marks, the told hashes. (review R2) A file an earlier Build 34 kept, with
     * no seed noted, takes the seed known now and drops only its look: its wraps read and told hashes stay, so the first
     * wake after the update says nothing for wraps already read. With the seed not known now (`tag` null), as it is: the
     * look then sends nothing ([lookReqs] with a tag).
     */
    fun underSeed(k: Kept, tag: String?): Kept {
        if (tag == null || k.seed == tag) return k
        // nothing kept but the salt: nothing to let go, and nothing written for it
        if (k.look == null && k.told.isEmpty() && k.wraps.isEmpty() && k.held == null && k.heldTries == null && k.marks == null) return k
        if (k.seed == null) return k.copy(look = null, seed = tag)
        return Kept(salt = k.salt, seed = tag)
    }

    const val MARKS_MOST = 4096

    /**
     * `k` with `incoming` marks merged: expired marks (`d < today`) dropped, invalid keys or days past `today + 40`
     * ignored, deduplicated by pubkey, and capped at [MARKS_MOST] (oldest dropped).
     */
    fun addMarks(k: Kept, incoming: List<Mark>, today: Int): Kept {
        val list = ArrayList((k.marks ?: emptyList()).filter { it.d >= today })
        val index = HashMap<String, Int>(list.size)
        for (i in list.indices) index[list[i].p] = i
        for (raw in incoming) {
            val p = raw.p.lowercase(java.util.Locale.ROOT)
            if (!hex64(p) || raw.d < today || raw.d > today + 40) continue
            val at = index[p]
            if (at != null) {
                if (raw.d > list[at].d) list[at] = Mark(p, raw.d)
            } else {
                index[p] = list.size
                list.add(Mark(p, raw.d))
            }
        }
        val capped = if (list.size > MARKS_MOST) list.takeLast(MARKS_MOST) else list
        return k.copy(marks = capped.ifEmpty { null })
    }

    /** The copy-mark public keys active on UTC `today` (`d >= today`). */
    fun activeMarks(k: Kept, today: Int): Set<String> =
        (k.marks ?: emptyList()).filter { it.d >= today }.map { it.p }.toSet()

    /** `k` with marks whose day has passed (`d < today`) removed. */
    fun pruneMarks(k: Kept, today: Int): Kept {
        val marks = k.marks ?: return k
        val kept = marks.filter { it.d >= today }
        if (kept.size == marks.size) return k
        return k.copy(marks = kept.ifEmpty { null })
    }

    /** Findings not already read by the inbox (`w:<id>` whose id is in `wraps` are dropped). */
    fun unread(found: List<String>, wraps: List<String>): List<String> {
        if (wraps.isEmpty()) return found
        val read = HashSet(wraps)
        return found.filter { key -> !key.startsWith("w:") || key.substring(2) !in read }
    }

    /**
     * The REQs the look may send on UTC `day` under the seed tagged `tag`: none where the seed is not known, or is not the one
     * they were kept under (the outside audit #3's IOS-H1 form: SomethingNew.lookAsks asks this one, never the look alone).
     */
    fun lookReqs(k: Kept, day: Int, tag: String?): List<Req> {
        if (tag == null || k.seed != tag) return emptyList()
        return lookReqs(k.look, day)
    }

    /** (outside audit #3 AND-H7; iOS 33c8587e `lookNextDropped`) The look as a new Ecash ID is shown: the next day's REQs go. */
    fun lookNextDropped(k: Kept): Kept {
        val look = k.look ?: return k
        if (look.tomorrow.isEmpty() && look.next == null) return k
        return k.copy(look = look.copy(tomorrow = emptyList(), next = null))
    }

    const val WRAPS_MOST = 2048

    // MARK: Wraps kept for the open (prefetch)

    /** At most this many wraps kept, this many bytes in all, and this many one: past them the oldest go. */
    const val HELD_MOST = 32
    const val HELD_BYTES_MOST = 256 * 1024
    const val HELD_ONE_MOST = 64 * 1024

    /** A wrap kept: its id and its JSON. */
    data class Held(val id: String, val json: String)

    private fun hex64(s: String) = s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' }

    /**
     * The wrap in one relay line (`["EVENT", sub, {…}]`), as it is kept: a kind 1059 event's seven fields and nothing else,
     * written again with its keys sorted. Null for any other line, or a wrap too large to keep.
     */
    fun heldEvent(line: String): Held? {
        if (line.length > 300_000 || line.toByteArray(Charsets.UTF_8).size > 300_000) return null
        val parts = try { Json.parse(line) as? List<*> } catch (e: Json.Malformed) { null } ?: return null
        if (parts.size < 3 || parts[0] != "EVENT") return null
        val ev = parts[2] as? Map<*, *> ?: return null
        return heldEvent(ev)
    }

    fun heldEvent(ev: Map<*, *>): Held? {
        if (whole(ev["kind"]) != 1059L) return null
        val id = (ev["id"] as? String)?.lowercase(java.util.Locale.ROOT)?.takeIf(::hex64) ?: return null
        val pub = (ev["pubkey"] as? String)?.lowercase(java.util.Locale.ROOT)?.takeIf(::hex64) ?: return null
        val sig = (ev["sig"] as? String)?.takeIf { it.length == 128 } ?: return null
        val at = whole(ev["created_at"]) ?: return null
        val content = ev["content"] as? String ?: return null
        val tags = ev["tags"] as? List<*> ?: return null
        val tagList = ArrayList<List<String>>()
        for (t in tags) {
            val tag = t as? List<*> ?: return null
            if (!tag.all { it is String }) return null
            tagList.add(tag.map { it as String })
        }
        val kept = mapOf("id" to id, "pubkey" to pub, "sig" to sig, "created_at" to at, "kind" to 1059L, "content" to content, "tags" to tagList)
        val json = try { Json.writeWire(kept) } catch (e: IllegalArgumentException) { return null }
        if (json.toByteArray(Charsets.UTF_8).size > HELD_ONE_MOST) return null
        return Held(id, json)
    }

    /** A JSON number that is a whole number, as a Long; null for anything else. */
    private fun whole(v: Any?): Long? {
        val d = (v as? Double) ?: (v as? Long)?.toDouble() ?: (v as? Int)?.toDouble() ?: return null
        if (!d.isFinite() || d != Math.floor(d) || Math.abs(d) > 9.0e15) return null
        return d.toLong()
    }

    private fun idOf(json: String): String? = heldEvent("[\"EVENT\",\"\",$json]")?.id

    /** `k` with these wraps kept: none the inbox read (`wraps`), none twice, the newest kept past the caps. */
    fun hold(k: Kept, events: List<Held>): Kept {
        val list = ArrayList(k.held ?: emptyList())
        val have = HashSet(list.mapNotNull(::idOf))
        val read = HashSet(k.wraps)
        for (e in events) {
            if (e.id in have || e.id in read) continue
            list.add(e.json)
            have.add(e.id)
        }
        var out: List<String> = if (list.size > HELD_MOST) list.takeLast(HELD_MOST) else list
        val trimmed = ArrayList(out)
        while (trimmed.isNotEmpty() && trimmed.sumOf { it.toByteArray(Charsets.UTF_8).size } > HELD_BYTES_MOST) trimmed.removeAt(0)
        out = trimmed
        return k.copy(held = out.ifEmpty { null })
    }

    /** The wraps kept, taken: `k` without them, and the wraps. */
    fun takeHeld(k: Kept): Pair<Kept, List<String>> = k.copy(held = null) to (k.held ?: emptyList())

    /** The wraps kept, read and left in place: the inbox is handed them, and only those it took go ([dropHeld], review L2). */
    fun heldNow(k: Kept): List<String> = k.held ?: emptyList()

    /** A kept wrap handed to the inbox at this many opens and never taken (a key the inbox no longer holds) goes (review L-c). */
    const val HELD_TRIES_MOST = 3

    /** `k` without the wraps of these ids, nor any the inbox has read since, nor any `tried` at [HELD_TRIES_MOST] opens untaken. */
    fun dropHeld(k: Kept, ids: Set<String>, tried: Set<String> = emptySet()): Kept {
        val tries = HashMap(k.heldTries ?: emptyMap())
        val read = HashSet(k.wraps)
        val left = (k.held ?: emptyList()).filter { json ->
            val id = idOf(json) ?: return@filter false
            if (id in ids || id in read) return@filter false
            if (id in tried) tries[id] = (tries[id] ?: 0) + 1
            (tries[id] ?: 0) < HELD_TRIES_MOST
        }
        val keep = left.mapNotNull(::idOf).toSet()
        val keptTries = tries.filterKeys { it in keep }
        return k.copy(held = left.ifEmpty { null }, heldTries = keptTries.ifEmpty { null })
    }

    // MARK: The file

    /** [Kept] as the file holds it: JSON, keys sorted. */
    fun encode(k: Kept): String {
        val m = LinkedHashMap<String, Any?>()
        m["salt"] = k.salt
        m["told"] = k.told
        m["wraps"] = k.wraps
        k.look?.let { l ->
            val look = LinkedHashMap<String, Any?>()
            look["day"] = l.day.toLong()
            look["today"] = l.today.map { mapOf("since" to it.since, "keys" to it.keys) }
            look["tomorrow"] = l.tomorrow.map { mapOf("since" to it.since, "keys" to it.keys) }
            l.plan?.let { look["plan"] = it }
            l.next?.let { look["next"] = it }
            m["look"] = look
        }
        k.held?.let { m["held"] = it }
        k.heldTries?.let { t -> m["heldTries"] = t.mapValues { it.value.toLong() } }
        k.seed?.let { m["seed"] = it }
        k.marks?.let { ms -> m["marks"] = ms.map { mapOf("p" to it.p, "d" to it.d.toLong()) } }
        return Json.writeWire(m)
    }

    /** The file read back, or null for anything that is not one. */
    fun decode(text: String): Kept? {
        val o = try { Json.parse(text) as? Map<*, *> } catch (e: Json.Malformed) { null } ?: return null
        val salt = o["salt"] as? String ?: return null
        fun strings(v: Any?): List<String>? = (v as? List<*>)?.let { l -> if (l.all { it is String }) l.map { it as String } else null }
        val told = strings(o["told"]) ?: return null
        val wraps = strings(o["wraps"]) ?: return null
        fun reqs(v: Any?): List<Req>? = (v as? List<*>)?.map { r ->
            val rm = r as? Map<*, *> ?: return null
            Req(whole(rm["since"]) ?: return null, strings(rm["keys"]) ?: return null)
        }
        val look = when (val l = o["look"]) {
            null -> null
            is Map<*, *> -> Look(
                (whole(l["day"]) ?: return null).toInt(),
                reqs(l["today"]) ?: return null,
                reqs(l["tomorrow"]) ?: return null,
                l["plan"] as? String,
                l["next"] as? String,
            )
            else -> return null
        }
        val held = o["held"]?.let { strings(it) ?: return null }
        val tries = (o["heldTries"] as? Map<*, *>)?.entries?.mapNotNull { e ->
            val n = whole(e.value) ?: return@mapNotNull null
            (e.key as? String ?: return@mapNotNull null) to n.toInt()
        }?.toMap()
        val seed = o["seed"]?.let { it as? String ?: return null }
        val marks = (o["marks"] as? List<*>)?.mapNotNull { item ->
            val mm = item as? Map<*, *> ?: return@mapNotNull null
            val p = mm["p"] as? String ?: return@mapNotNull null
            val d = whole(mm["d"])?.toInt() ?: return@mapNotNull null
            Mark(p, d)
        }?.ifEmpty { null }
        return Kept(salt, told, wraps, look, held, tries, seed, marks)
    }

    /**
     * The file it lives in: noBackupFilesDir/SomethingNew/kept.json, written whole and atomically. The app allows no backup
     * at all (allowBackup false) and noBackupFilesDir is out of every backup and device transfer besides (Android's own
     * rule for that folder): iOS's isExcludedFromBackup.
     */
    class KeptFile(val file: File) {
        /**
         * Null where the file is there and cannot be read: nothing may be written over it then. An empty [Kept] with a fresh
         * salt where there is no file yet; started again (a fresh salt, nothing told) where it is not one of ours.
         */
        fun load(): Kept? {
            if (!file.exists()) return Kept(salt = newSalt())
            val text = try { file.readText(Charsets.UTF_8) } catch (e: java.io.IOException) { return null }
            val k = decode(text) ?: return Kept(salt = newSalt())
            if (k.salt.length != 64) return k.copy(salt = newSalt(), told = emptyList())
            return k
        }

        /**
         * Written to a file beside it, flushed to the disk (fsync), then moved over it in one step (ATOMIC_MOVE,
         * REPLACE_EXISTING): a crash or a full disk leaves the old file or the new one, never none (outside audit #3 LOW).
         * The old file is never deleted first; a move that fails leaves it as it was.
         */
        fun save(k: Kept) {
            val folder = file.parentFile ?: return
            folder.mkdirs()
            val tmp = File(folder, file.name + ".new")
            try {
                java.io.FileOutputStream(tmp).use { out ->
                    out.write(encode(k).toByteArray(Charsets.UTF_8))
                    out.flush()
                    out.fd.sync()
                }
                java.nio.file.Files.move(tmp.toPath(), file.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } catch (e: java.io.IOException) {
                tmp.delete()
            } catch (e: UnsupportedOperationException) {
                tmp.delete()
            }
        }

        fun remove() {
            file.delete()
            File(file.parentFile, file.name + ".new").delete()
        }

        companion object {
            private val random = SecureRandom()
            fun newSalt(): String = Bytes.hex(ByteArray(32).also { random.nextBytes(it) })
        }
    }
}
