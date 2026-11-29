package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.bridge.Json
import java.security.MessageDigest

/**
 * What a file START EMPTY makes carries: the wallet's on-chain address records (getfoxy/iOS ca561957,
 * `Foxy/WebStore/WebStore.swift` `carryOnchain`, `onchainWithoutRanges`, `onchainGiven`).
 *
 * Each record (the page's 16a-onchain.js) holds the random NUT-20 key the mint wants a claim on that address signed
 * with, in that record alone: the words do not bring it back, and an address can be paid at any time. So a new empty
 * file that replaces a damaged one, or one made under other words, is born with them, and the page watches and collects
 * them as before. No money moves here: a record is an address and its key.
 */
object OnchainCarry {
    /** The page's key for the records. */
    const val KEY = "foxy.cashu.onchain"
    /** The new file's meta naming the records it was made with ([given]). */
    const val META_KEY = "onchain"
    /** The fields that say only when an address was last asked about. */
    val ASKED_FIELDS = setOf("checked", "seenAt")
    /** A claim's counter ranges in a record: the seed's counters a lost claim is rebuilt from. */
    val RANGE_FIELDS = listOf("outputs", "outputsMint")

    /** A JSON list cut at its top-level commas, each entry's text as it stands; null for anything that is not a list. */
    fun splitList(value: String): List<String>? {
        val u = value
        var i = 0
        fun space(c: Char) = c == ' ' || c == '\n' || c == '\r' || c == '\t'
        fun skip() { while (i < u.length && space(u[i])) i++ }
        skip()
        if (i >= u.length || u[i] != '[') return null
        i++
        skip()
        val out = ArrayList<String>()
        if (i < u.length && u[i] == ']') {
            i++
            skip()
            return if (i == u.length) out else null
        }
        while (true) {
            skip()
            val start = i
            var depth = 0
            var quoted = false
            while (i < u.length) {
                val c = u[i]
                if (quoted) {
                    if (c == '\\') { i += 2; continue }
                    if (c == '"') quoted = false
                } else if (c == '"') {
                    quoted = true
                } else if (c == '[' || c == '{') {
                    depth++
                } else if (c == ']' || c == '}') {
                    if (depth == 0) break
                    depth--
                } else if (c == ',' && depth == 0) {
                    break
                }
                i++
            }
            if (i >= u.length || quoted || depth != 0) return null
            var end = i
            while (end > start && space(u[end - 1])) end--
            if (end <= start) return null
            out.add(u.substring(start, end))
            if (u[i] == ',') { i++; continue }
            if (u[i] != ']') return null
            i++
            skip()
            return if (i == u.length) out else null
        }
    }

    private fun parse(text: String): Any? = try { Json.parse(text) } catch (_: Exception) { NotJson }
    private object NotJson

    /** The text of each entry of a JSON list, as written; null when the value is not a list. */
    fun recordTexts(value: String): List<String>? {
        splitList(value)?.let { texts -> if (texts.all { parse(it) !== NotJson }) return texts }
        val list = parse(value) as? List<*> ?: return null
        return list.map { e -> if (e is Map<*, *> || e is List<*>) StoreReport.json(sorted(e)) else "null" }
    }

    /** A value with every map's keys sorted, for a text written again. */
    private fun sorted(v: Any?): Any? = when (v) {
        is Map<*, *> -> java.util.TreeMap<String, Any?>().also { m -> v.forEach { (k, x) -> m[k.toString()] = sorted(x) } }
        is List<*> -> v.map { sorted(it) }
        else -> v
    }

    private fun number(v: Any?): Double = when (v) {
        is Number -> v.toDouble()
        is String -> v.toDoubleOrNull() ?: 0.0
        else -> 0.0
    }

    /** A record's place in the carry: its quote at its mint (no trailing slash) with its key; null for one with no quote. */
    fun id(r: Map<*, *>): String? {
        val quote = r["quote"] as? String
        if (quote.isNullOrEmpty()) return null
        val mint = (r["mint"] as? String ?: "").trimEnd('/')
        return listOf(quote, mint, (r["privkey"] as? String) ?: "").joinToString("\n")
    }

    /**
     * The values with each record's counter ranges left out ([RANGE_FIELDS]), for a file whose seed may not be the one
     * that reserved them (START EMPTY after a changed seed). A record without them, and a value with none, is kept as written.
     */
    fun withoutRanges(values: List<String>): List<String> = values.map { value ->
        val texts = recordTexts(value) ?: return@map value
        var changed = false
        val out = texts.map { text ->
            val r = parse(text) as? Map<*, *>
            if (r == null || RANGE_FIELDS.none { r.containsKey(it) }) text
            else {
                changed = true
                StoreReport.json(sorted(r.filterKeys { it !in RANGE_FIELDS }))
            }
        }
        if (changed) "[" + out.joinToString(",") + "]" else value
    }

    /**
     * The records a new file is made with, from the values read (the old store's, then the file's own): null when they
     * hold none. Each record is kept as its store wrote it. One list comes as it is. Lists from several stores are joined
     * in the order given, a record once for its quote at its mint: two copies of one record (the same quote, mint and key)
     * keep the one that says the most was issued, then the one asked about last. Records with different keys are all
     * kept, and so is a record with no quote, once for each text.
     */
    fun carry(values: List<String>): Pair<String, Int>? {
        class Kept(var text: String, val id: String?, var rank: List<Double>)
        val kept = ArrayList<Kept>()
        var lists = 0
        var only: String? = null
        var changed = false
        for (value in values) {
            val texts = recordTexts(value) ?: continue
            var held = false
            for (text in texts) {
                val r = parse(text) as? Map<*, *>
                if (r == null) { changed = true; continue }
                held = true
                val rank = listOf(number(r["issued"]), number(r["seenIssued"]), number(r["seenAt"]), number(r["checked"]))
                val id = id(r)
                val i = kept.indexOfFirst { if (id != null) it.id == id else it.id == null && it.text == text }
                if (i >= 0) {
                    changed = true
                    if (!after(rank, kept[i].rank)) continue
                    kept[i].text = text
                    kept[i].rank = rank
                    continue
                }
                kept.add(Kept(text, id, rank))
            }
            if (held) { lists++; only = value }
        }
        if (kept.isEmpty()) return null
        if (lists == 1 && !changed && only != null) return only to kept.size
        return "[" + kept.joinToString(",") { it.text } + "]" to kept.size
    }

    /** Whether `a` comes after `b`, field by field. */
    private fun after(a: List<Double>, b: List<Double>): Boolean {
        for (k in a.indices) if (a[k] != b[k]) return a[k] > b[k]
        return false
    }

    /** The meta naming the records a file is given: a short print of each record, its asking times left out, once each and sorted. */
    fun given(values: List<String>): String {
        val prints = values.flatMap { v ->
            (recordTexts(v) ?: emptyList()).mapNotNull { text ->
                val r = parse(text) as? Map<*, *> ?: return@mapNotNull null
                val d = MessageDigest.getInstance("SHA-256").digest(StoreReport.json(sorted(r.filterKeys { it !in ASKED_FIELDS })).toByteArray(Charsets.UTF_8))
                d.copyOf(16).joinToString("") { "%02x".format(it.toInt() and 0xff) }
            }
        }.toSortedSet()
        return "[" + prints.joinToString(",") { "\"$it\"" } + "]"
    }
}
