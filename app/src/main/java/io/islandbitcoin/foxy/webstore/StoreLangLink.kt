package io.islandbitcoin.foxy.webstore

/**
 * Passive link between the native store (`foxy.lang`) and [io.islandbitcoin.foxy.FoxyLang]
 * (Foxy/WebStore/StoreGate.swift `StoreLangLink`).
 *
 * No extra JS-to-native bridge action and no SharedPreferences write: whenever the store
 * opens, loads a view, commits a bring-in, or receives a `storePut` touching [KEY], this
 * notifies the listener in memory so native dialogs, biometrics, notifications, and seed
 * screens match the page's chosen language immediately.
 *
 * Ordering: a monotonic [epoch] and serialized delivery ensure an older background open,
 * view, or commit can never overwrite a newer main-thread `storePut` language update.
 */
object StoreLangLink {
    const val KEY = "foxy.lang"

    private val lock = Any()
    private val deliverLock = Any()
    private var listener: ((String?) -> Unit)? = null
    private var currentEpoch: Long = 0L

    fun attach(listener: ((String?) -> Unit)?) {
        synchronized(lock) {
            this.listener = listener
        }
    }

    /** Current monotonic generation of language notifications. */
    fun epoch(): Long = synchronized(lock) { currentEpoch }

    fun notify(raw: String?) {
        val fn: ((String?) -> Unit)?
        val mine: Long
        synchronized(lock) {
            currentEpoch += 1
            mine = currentEpoch
            fn = listener
        }
        deliver(fn, raw, mine)
    }

    /** Notifies only if no newer update has occurred since [expectedEpoch]. */
    fun notifyIfUnchanged(raw: String?, expectedEpoch: Long): Boolean {
        val fn: ((String?) -> Unit)?
        val mine: Long
        synchronized(lock) {
            if (currentEpoch != expectedEpoch) return false
            currentEpoch += 1
            mine = currentEpoch
            fn = listener
        }
        deliver(fn, raw, mine)
        return true
    }

    /** Notifies from a full row snapshot unconditionally. */
    fun notifyRows(rows: List<Pair<String, String>>) {
        notify(rows.firstOrNull { it.first == KEY }?.second)
    }

    /** Notifies from a full row snapshot only if no newer update occurred since [expectedEpoch]. */
    fun notifyRowsIfUnchanged(rows: List<Pair<String, String>>, expectedEpoch: Long): Boolean =
        notifyIfUnchanged(rows.firstOrNull { it.first == KEY }?.second, expectedEpoch)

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

    private fun deliver(fn: ((String?) -> Unit)?, raw: String?, mine: Long) {
        if (fn == null) return
        synchronized(deliverLock) {
            if (synchronized(lock) { currentEpoch == mine }) {
                fn(raw)
            }
        }
    }
}
