package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.bridge.Json
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * What a launch writes in `meta` about the comparison, and never more
 * (Foxy/WebStore/StoreStages.swift, StoreReport): the key's class from a fixed
 * list, eight hex of a keyed hash of its full name (the file's own salt, never
 * exported), both lengths, four bytes of both sums. Never a value, never a
 * whole key name.
 */
object StoreReport {

    /** The wallet's key names and families. A key's class is the longest of these it starts with, else "other". */
    val KEY_CLASSES: List<String> = listOf(
        "foxy.", "foxy.backed.up", "foxy.backup.asked", "foxy.bank", "foxy.bt.asked",
        "foxy.cashu.atrisk", "foxy.cashu.audit", "foxy.cashu.carry", "foxy.cashu.convert", "foxy.cashu.held",
        "foxy.cashu.imported", "foxy.cashu.log", "foxy.cashu.melt.short", "foxy.cashu.melting", "foxy.cashu.mint",
        "foxy.cashu.mint.cache", "foxy.cashu.mint.nodes", "foxy.cashu.mints", "foxy.cashu.mints.chosen",
        "foxy.cashu.mints.hidden", "foxy.cashu.mints.returned", "foxy.cashu.mints.used", "foxy.cashu.move",
        "foxy.cashu.onchain", "foxy.cashu.onchain.out", "foxy.cashu.outtoken", "foxy.cashu.proofs", "foxy.cashu.proofs.",
        "foxy.cashu.quarantine", "foxy.cashu.quotes", "foxy.cashu.quotes.old", "foxy.cashu.reserves", "foxy.cashu.swaps",
        "foxy.cashu.taken", "foxy.cashu.token.watch", "foxy.cashu.topupfees", "foxy.cashu.unitswap", "foxy.change.seen",
        "foxy.cid.any", "foxy.cid.brought", "foxy.cid.choice.", "foxy.cid.foreign", "foxy.cid.heard", "foxy.cid.inbox",
        "foxy.cid.left", "foxy.cid.offers", "foxy.cid.outbox", "foxy.cid.recover", "foxy.cid.seen", "foxy.cid.shown",
        "foxy.cid.walks", "foxy.contacts", "foxy.counter.v1", "foxy.counter.v1.sentToPhone", "foxy.currencies.firstRun",
        "foxy.flashcard.", "foxy.flashcard.cards", "foxy.flashcard.checked", "foxy.flashcard.designs", "foxy.flashcard.due",
        "foxy.flashcard.explained", "foxy.flashcard.forholder", "foxy.flashcard.header", "foxy.flashcard.heights",
        "foxy.flashcard.kept", "foxy.flashcard.last", "foxy.flashcard.letgo", "foxy.flashcard.lifted",
        "foxy.flashcard.logseen", "foxy.flashcard.names", "foxy.flashcard.owed", "foxy.flashcard.pace",
        "foxy.flashcard.reads", "foxy.flashcard.real", "foxy.flashcard.receipts", "foxy.flashcard.swaps",
        "foxy.flashcard.taken", "foxy.flashcard.tied", "foxy.flashcard.transfer", "foxy.intro.day", "foxy.intro.seen",
        "foxy.lnurl.codes", "foxy.mint.health", "foxy.mint.spread", "foxy.msg.outbox", "foxy.msg.seen",
        "foxy.msg.threads", "foxy.myaddr", "foxy.nopasscode.off", "foxy.p2pk.refundn", "foxy.payer.tag", "foxy.pin.bio",
        "foxy.pin.tries", "foxy.pin.v1", "foxy.price.last", "foxy.price.line", "foxy.rail.default", "foxy.remind",
        "foxy.req.handedon", "foxy.req.lockkeys", "foxy.req.lockpool", "foxy.req.open", "foxy.req.unclaimed",
        "foxy.schema", "foxy.secure.asked", "foxy.secure.choice", "foxy.seed.v1", "foxy.seed.v1.toPhone",
        "foxy.shop.runs", "foxy.shops", "foxy.split.pending", "foxy.store.hold.", "foxy.store.reserve", "foxy.tap.auto",
        "foxy.tap.paid", "foxy.till.caps", "foxy.till.cashier", "foxy.till.home", "foxy.till.inbox", "foxy.till.issued",
        "foxy.till.keeper", "foxy.till.keeper.home", "foxy.till.outbox", "foxy.till.passes", "foxy.till.passes.log",
        "foxy.till.sales", "foxy.till.seen", "foxy.till.tag", "foxy.till.tips", "foxy.till.tips.carry",
        "foxy.till.tips.jobs", "foxy.till.tips.sales", "foxy.txmeta", "foxy.wake", "foxy.wallet.hold",
        "foxy.wallet.recv", "foxy.wallet.send", "foxy.warned",
    )

    const val DIFFERENCES_KEPT = 50

    fun keyClass(key: String): String {
        var best = "other"
        for (c in KEY_CLASSES) if (key.startsWith(c) && (best == "other" || c.length > best.length)) best = c
        return best
    }

    /** Eight hex characters of HMAC-SHA-256 of a key's full name, keyed with the file's salt. */
    fun nameHash(key: ByteArray, salt: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(if (salt.isEmpty()) ByteArray(1) else salt, "HmacSHA256"))
        return StoreText.hex(mac.doFinal(key).copyOf(4))
    }

    /** Keys in the order of their UTF-8 bytes, as the file orders them. */
    val BYTE_ORDER: Comparator<String> = Comparator { a, b ->
        val x = a.toByteArray(Charsets.UTF_8)
        val y = b.toByteArray(Charsets.UTF_8)
        for (i in 0 until minOf(x.size, y.size)) {
            val d = (x[i].toInt() and 0xFF) - (y[i].toInt() and 0xFF)
            if (d != 0) return@Comparator d
        }
        x.size - y.size
    }

    class Difference(
        val kind: String,
        val keyClass: String,
        val hash: String,
        val oldLength: Int?,
        val fileLength: Long?,
        val oldSum: String?,
        val fileSum: String?,
    ) {
        fun json(): Map<String, Any?> = buildMap {
            put("kind", kind); put("class", keyClass); put("hash", hash)
            oldLength?.let { put("oldLength", it) }
            fileLength?.let { put("fileLength", it) }
            oldSum?.let { put("oldSum", it) }
            fileSum?.let { put("fileSum", it) }
        }
    }

    class Comparison(var onlyOld: Int = 0, var onlyFile: Int = 0, var differ: Int = 0) {
        val differences = ArrayList<Difference>()
        val equal: Boolean get() = onlyOld == 0 && onlyFile == 0 && differ == 0
    }

    /**
     * The old store's items (the wallet's view: the store's own keys and the
     * check's mark already taken out) against the file's rows, by sum.
     */
    fun compare(old: List<Pair<String, String>>, file: Map<String, ByteArray>, salt: ByteArray,
                fileLengths: Map<String, Long> = emptyMap()): Comparison {
        val c = Comparison()
        val seen = HashSet<String>()
        fun note(d: Difference) { if (c.differences.size < DIFFERENCES_KEPT) c.differences.add(d) }
        for ((k, v) in old) {
            if (k in NativeStore.NEVER_COPIED) continue
            val kb = StoreText.keyBytes(k) ?: continue
            seen.add(k)
            val stored = StoreText.encode(v)
            val s = StoreText.sum(kb, stored)
            val fs = file[k]
            if (fs != null) {
                if (!fs.contentEquals(s)) {
                    c.differ++
                    note(Difference("differ", keyClass(k), nameHash(kb, salt), stored.bytes.size, fileLengths[k],
                        StoreText.hex(s.copyOf(4)), StoreText.hex(fs.copyOf(4))))
                }
            } else {
                c.onlyOld++
                note(Difference("onlyOld", keyClass(k), nameHash(kb, salt), stored.bytes.size, null, StoreText.hex(s.copyOf(4)), null))
            }
        }
        for (k in file.keys.sortedWith(BYTE_ORDER)) {
            if (k in seen) continue
            c.onlyFile++
            note(Difference("onlyFile", keyClass(k), nameHash(k.toByteArray(Charsets.UTF_8), salt), null, fileLengths[k], null,
                StoreText.hex(file.getValue(k).copyOf(4))))
        }
        return c
    }

    /** The changes that make the file equal to the old store: the rows that differ, the rows only in the old store, and removals of the rest. */
    fun corrections(old: List<Pair<String, String>>, file: Map<String, ByteArray>): List<NativeStore.Change> {
        val out = ArrayList<NativeStore.Change>()
        val seen = HashSet<String>()
        for ((k, v) in old) {
            if (k in NativeStore.NEVER_COPIED) continue
            val kb = StoreText.keyBytes(k) ?: continue
            seen.add(k)
            val fs = file[k]
            if (fs == null || !fs.contentEquals(StoreText.sum(kb, StoreText.encode(v)))) out.add(NativeStore.Change(k, v))
        }
        for (k in file.keys.sortedWith(BYTE_ORDER)) if (k !in seen) out.add(NativeStore.Change(k, null))
        return out
    }

    /** One report row, as JSON text: time, build, the counts, the differences (classes and hashes), and `extra`. */
    fun line(atSeconds: Long, build: String, c: Comparison, extra: Map<String, Any?>): String {
        val o = LinkedHashMap(extra)
        o["at"] = atSeconds
        o["build"] = build
        o["onlyOld"] = c.onlyOld
        o["onlyFile"] = c.onlyFile
        o["differ"] = c.differ
        o["differences"] = c.differences.map { it.json() }
        return json(o)
    }

    /**
     * JSON text with sorted keys, for report rows. As [Json.write], and a
     * Double too (a whole one written as an integer, as the page's JSON would
     * read it back), since a row may carry what [Json.parse] read.
     */
    fun json(value: Any?): String = when (value) {
        is Double -> if (value.isNaN() || value.isInfinite()) "null"
            else if (value == Math.floor(value) && Math.abs(value) < 1e15) value.toLong().toString() else value.toString()
        is Float -> json(value.toDouble())
        is Map<*, *> -> value.keys.map { it as String }.sorted().joinToString(",", "{", "}") { Json.quote(it) + ":" + json(value[it]) }
        is List<*> -> value.joinToString(",", "[", "]") { json(it) }
        else -> Json.write(value)
    }
}
