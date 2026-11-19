package io.islandbitcoin.foxy.webstore

/**
 * The WebView's localStorage on the JVM: the five scripts the launch runs on it
 * ([OldStore]), worked out in Kotlin over a map, step for step as the
 * JavaScript does them. Records which scripts ran, so a test can say a stage-1
 * build never writes the old store.
 */
class FakeOldStore(vararg items: Pair<String, String>) : OldStore {
    val ls = LinkedHashMap<String, String>().apply { items.forEach { put(it.first, it.second) } }
    val ran = ArrayList<String>()
    /** The export fails (the page did not answer). */
    var failExport = false

    private fun name(script: String): String = when (script) {
        OldStore.EXPORT -> "export"
        OldStore.OFFER -> "offer"
        OldStore.REFOLLOW -> "refollow"
        OldStore.CLEAR -> "clear"
        OldStore.SPARE_STALE -> "spareStale"
        OldStore.MARK_STALE -> "markStale"
        else -> error("a script the launch does not run")
    }

    override fun run(script: String, args: Map<String, Any?>): Result<Map<String, Any?>> {
        val n = name(script)
        ran.add(n)
        if (n == "export" && failExport) return Result.failure(IllegalStateException("the page did not answer"))
        return Result.success(when (n) {
            "export" -> export(args["wordsKey"] as String?)
            "offer" -> offer(args["keptSchema"] as String?)
            "refollow" -> refollow(@Suppress("UNCHECKED_CAST") (args["items"] as List<List<String>>))
            "clear" -> clear()
            "spareStale" -> { ls[FOLLOW] = "stale"; mapOf("follow" to ls[FOLLOW]) }
            else -> { if (tomb()) ls[FOLLOW] = "stale"; mapOf("follow" to ls[FOLLOW]) }
        })
    }

    val writes: List<String> get() = ran.filter { it != "export" }

    private val TOMB = StoreStages.TOMBSTONE_KEY
    private val KEPT = StoreStages.SCHEMA_KEPT_KEY
    private val RES = StoreStages.RESERVE_KEY
    private val RES_KEPT = StoreStages.RESERVE_KEPT_KEY
    private val FOLLOW = StoreStages.FOLLOW_KEY
    private val MARK = OldStore.MARK_KEY

    fun tomb() = ls[TOMB] == StoreStages.TOMBSTONE

    private fun export(wordsKey: String?): Map<String, Any?> {
        val t = tomb()
        val own = setOf(MARK, KEPT, RES_KEPT, FOLLOW)
        val items = ArrayList<List<String>>()
        var words = false
        var left = 0
        for ((k, v) in ls) {
            if (k in own) continue
            if (t && (k == TOMB || k == RES)) continue
            if (k in NativeStore.NEVER_COPIED) { if (k == wordsKey) words = true; continue }
            left++
            items.add(listOf(k, v))
        }
        if (t) {
            ls[KEPT]?.let { items.add(listOf(TOMB, it)) }
            ls[RES_KEPT]?.let { items.add(listOf(RES, it)) }
        }
        return mapOf("items" to items, "tombstone" to t, "follow" to ls[FOLLOW], "schemaKept" to (KEPT in ls),
            "reserveKept" to (RES_KEPT in ls), "legacyWords" to words, "cleared" to (t && left == 0))
    }

    private fun offer(keptSchema: String?): Map<String, Any?> {
        val did = ArrayList<String>()
        val t = tomb()
        if (KEPT !in ls) {
            val schema = if (t) keptSchema else ls[TOMB]
            if (schema != null) { ls[KEPT] = schema; did.add("schemaKept") }
        }
        ls.remove(RES)?.let { ls[RES_KEPT] = it; did.add("reserveRemoved"); did.add("reserveKept") }
        if (RES !in ls && KEPT in ls) {
            if (!t) { ls[TOMB] = StoreStages.TOMBSTONE; did.add("tombstone") }
            if (FOLLOW !in ls) { ls[FOLLOW] = StoreStages.LIVE; did.add("follow") }
        }
        return mapOf("tombstone" to tomb(), "schemaKept" to (KEPT in ls), "follow" to ls[FOLLOW], "reserveLeft" to (RES in ls), "did" to did, "error" to null)
    }

    private fun refollow(items: List<List<String>>): Map<String, Any?> {
        if (!tomb()) return mapOf("refused" to "no tombstone")
        ls[FOLLOW] = "stale"
        val keep = setOf(TOMB, MARK, FOLLOW, KEPT)
        ls.keys.filter { it !in keep }.forEach { ls.remove(it) }
        for ((k0, v) in items) {
            if (k0 in NativeStore.NEVER_COPIED || k0 == MARK || k0 == FOLLOW || k0 == KEPT || k0 == RES_KEPT) continue
            val k = if (k0 == TOMB) KEPT else if (k0 == RES) RES_KEPT else k0
            ls[k] = v
        }
        ls[FOLLOW] = StoreStages.LIVE
        return mapOf("follow" to ls[FOLLOW])
    }

    private fun clear(): Map<String, Any?> {
        if (!tomb()) return mapOf("refused" to "no tombstone")
        ls[FOLLOW] = StoreStages.GONE
        val keep = setOf(TOMB, MARK, FOLLOW)
        val names = ls.keys.filter { it !in keep }
        names.forEach { ls.remove(it) }
        return mapOf("removed" to names.size, "left" to ls.size)
    }
}
