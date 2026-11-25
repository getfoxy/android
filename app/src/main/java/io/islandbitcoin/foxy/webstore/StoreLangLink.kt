package io.islandbitcoin.foxy.webstore

/**
 * Passive link between the native store (`foxy.lang`) and [io.islandbitcoin.foxy.FoxyLang]
 * (Foxy/WebStore/StoreGate.swift `StoreLangLink`).
 *
 * No extra JS-to-native bridge action and no SharedPreferences write: whenever the store
 * opens, loads a view, commits a change, or receives a `storePut` touching [KEY], this
 * notifies the listener in memory so native dialogs, biometrics, notifications, and seed
 * screens match the page's chosen language immediately.
 */
object StoreLangLink {
    const val KEY = "foxy.lang"

    private val lock = Any()
    private var listener: ((String?) -> Unit)? = null

    fun attach(listener: ((String?) -> Unit)?) {
        synchronized(lock) {
            this.listener = listener
        }
    }

    fun notify(raw: String?) {
        val fn = synchronized(lock) { listener }
        fn?.invoke(raw)
    }

    /** Notifies from a full row snapshot (e.g. StoreWriter.view / storeScriptMaker). */
    fun notifyRows(rows: List<Pair<String, String>>) {
        notify(rows.firstOrNull { it.first == KEY }?.second)
    }

    /** Notifies only when a `storePut` batch actually touches [KEY], using its last value. */
    fun notifyOps(ops: List<Any?>) {
        var found = false
        var latest: String? = null
        for (op in ops) {
            val pair = op as? List<*> ?: continue
            if (pair.size == 2 && pair[0] == KEY) {
                found = true
                latest = pair[1] as? String
            }
        }
        if (found) notify(latest)
    }
}
