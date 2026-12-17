package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.bridge.Json

/**
 * The Nostr inbox keys of Cashu payment requests that were actually shown on screen,
 * kept in a Keystore-sealed file in `noBackupFilesDir` for up to 24 hours so a payment
 * left on relays while Foxy was closed or in the background can still be opened when
 * the receiver returns (iOS Foxy/Keychain/RequestKeys.swift).
 *
 * Stored in one sealed file (`foxy-req-nostr-v1.bin` via [TextStore]), never in WebStore
 * or SharedPreferences, and never returned to the page.
 * Expired entries (> 24 hours) are purged automatically on every load, read, and write.
 * All entries are erased immediately on DELETE ALL DATA and Replace Seed ([SeedActions]).
 */
class RequestKeys(
    private val store: TextStore,
    private val eraseStore: () -> Boolean,
) {
    data class Entry(
        val id: String,
        val pub: String,
        val secret: String,
        val at: Double,
    )

    /** One open or retiring request Nostr inbox candidate for `reqKeyKeep`. */
    class InboxCandidate(
        val pub: String,
        val secret: () -> String?,
    )

    private val lock = Any()

    companion object {
        const val KEY = "foxy.req.nostr.v1"
        const val FILE_NAME = "foxy-req-nostr-v1.bin"

        /** Strict 24-hour lifetime for a shown request's Nostr inbox key, in seconds. */
        const val TTL_S: Double = 24.0 * 60.0 * 60.0

        /** Cap against resource exhaustion (same bound as TillInboxes.most). */
        const val MAX_KEYS = 40

        /** Furthest back a saved-request listen asks relays: 24 hours + 2 days of NIP-59 backdating. */
        const val LISTEN_WINDOW_S = 3L * 86_400L

        const val BAD_ID = "That is not a request id."
        const val BAD_PUB = "That is not a request pubkey."
        const val MISMATCH = "The request key does not match the open inbox."
        const val NOT_KEPT = "The request key could not be kept."
        const val NO_REQUESTS = "No requests were named."

        private val ZERO_SECRET = "0".repeat(64)

        /** A payment request id as the page generates it: 8 to 64 lowercase hex characters. */
        fun validID(value: Any?): String? {
            val text = value as? String ?: return null
            if (text.length !in 8..64) return null
            if (!text.all { it in '0'..'9' || it in 'a'..'f' }) return null
            return text
        }

        /** 32 bytes as 64 lowercase hex characters. */
        fun validHex32(value: Any?): String? {
            val text = value as? String ?: return null
            if (text.length != 64) return null
            if (!text.all { it in '0'..'9' || it in 'a'..'f' }) return null
            return text
        }

        /** A non-zero 32-byte secret as 64 lowercase hex characters. */
        fun validSecret(value: Any?): String? {
            val hex = validHex32(value) ?: return null
            return if (hex == ZERO_SECRET) null else hex
        }

        /** Whether an entry is well-formed and within its 24-hour window at `now` (unix seconds). */
        fun isLive(entry: Entry, now: Double): Boolean {
            if (validID(entry.id) == null) return false
            if (validHex32(entry.pub) == null) return false
            if (validSecret(entry.secret) == null) return false
            if (!entry.at.isFinite() || entry.at <= 0.0) return false
            return (now - entry.at) < TTL_S
        }

        /** The page's `since`, in unix seconds, clamped to `[now - LISTEN_WINDOW_S, now]`. */
        fun listenSince(value: Any?, now: Long): Long {
            val fallback = now - LISTEN_WINDOW_S
            val number = value as? Number ?: return fallback
            val seconds = number.toDouble()
            if (!seconds.isFinite() || seconds < (now - LISTEN_WINDOW_S).toDouble() || seconds > now.toDouble()) {
                return fallback
            }
            return seconds.toLong()
        }

        /** In-memory store for tests and unwired bridges. */
        fun memory(): RequestKeys {
            var value: String? = null
            val mem = object : TextStore {
                override fun read(): TextStore.Read = value?.let { TextStore.Read.Found(it) } ?: TextStore.Read.Absent
                override fun write(text: String): Boolean {
                    value = text
                    return true
                }
            }
            return RequestKeys(mem) {
                value = null
                true
            }
        }
    }

    /**
     * Selects the open or retiring inbox whose public key matches `rawPub` (decoded from the
     * code's `nprofile`) and keeps its secret for 24 hours under `rawId`.
     * Refuses (and saves nothing) when `rawId` or `rawPub` is invalid, or when `rawPub` does not
     * match any candidate inbox.
     */
    fun keep(
        rawId: Any?,
        rawPub: Any?,
        candidates: List<InboxCandidate>,
        now: Double = System.currentTimeMillis() / 1000.0,
    ): Pair<String?, String?> {
        val reqId = validID(rawId) ?: return null to BAD_ID
        val wantPub = validHex32(rawPub) ?: return null to BAD_PUB
        val current = candidates.firstOrNull { it.pub.lowercase() == wantPub }
            ?: return null to MISMATCH
        val secretHex = current.secret() ?: return "ok" to null
        val pubHex = current.pub.lowercase()
        if (!keep(reqId, pubHex, secretHex, now)) {
            return null to NOT_KEPT
        }
        return "ok" to null
    }

    private fun decodeList(text: String): List<Entry>? {
        val parsed = try {
            Json.parse(text) as? List<*>
        } catch (_: Json.Malformed) {
            null
        } ?: return null
        val out = ArrayList<Entry>(parsed.size)
        for (item in parsed) {
            val map = item as? Map<*, *> ?: return null
            val id = map["id"] as? String ?: return null
            val pub = map["pub"] as? String ?: return null
            val secret = map["secret"] as? String ?: return null
            val at = (map["at"] as? Number)?.toDouble() ?: return null
            out.add(Entry(id, pub, secret, at))
        }
        return out
    }

    private fun saveList(list: List<Entry>): Boolean {
        if (list.isEmpty()) return eraseStore()
        val raw = list.map { mapOf("id" to it.id, "pub" to it.pub, "secret" to it.secret, "at" to it.at.toLong()) }
        return store.write(Json.write(raw))
    }

    /** All non-expired entries at `now` (unix seconds). Purges expired or invalid entries automatically. */
    fun live(now: Double = System.currentTimeMillis() / 1000.0): List<Entry> = synchronized(lock) {
        when (val r = store.read()) {
            TextStore.Read.Absent, is TextStore.Read.Failed -> emptyList()
            is TextStore.Read.Found -> {
                val decoded = decodeList(r.text)
                if (decoded == null) {
                    eraseStore()
                    return emptyList()
                }
                val kept = decoded.filter { isLive(it, now) }
                if (kept.size != decoded.size) saveList(kept)
                kept
            }
        }
    }

    /** Keeps `(id, pub, secret)` for 24 hours from `now`, purging expired entries and enforcing [MAX_KEYS]. */
    fun keep(
        id: String,
        pub: String,
        secret: String,
        now: Double = System.currentTimeMillis() / 1000.0,
    ): Boolean {
        val reqId = validID(id) ?: return false
        val pubHex = validHex32(pub.lowercase()) ?: return false
        val secHex = validSecret(secret.lowercase()) ?: return false
        if (!now.isFinite() || now <= 0.0) return false
        return synchronized(lock) {
            val current = when (val r = store.read()) {
                is TextStore.Read.Failed -> return false
                TextStore.Read.Absent -> ArrayList()
                is TextStore.Read.Found -> ArrayList((decodeList(r.text) ?: emptyList()).filter { isLive(it, now) })
            }
            current.removeAll { it.id == reqId }
            current.add(Entry(reqId, pubHex, secHex, now))
            val trimmed = if (current.size > MAX_KEYS) {
                current.sortedBy { it.at }.takeLast(MAX_KEYS)
            } else {
                current
            }
            saveList(trimmed)
        }
    }

    /** Removes `id` and purges any expired entries at `now`. */
    fun drop(id: String, now: Double = System.currentTimeMillis() / 1000.0): Boolean {
        val reqId = validID(id) ?: return false
        return synchronized(lock) {
            when (val r = store.read()) {
                TextStore.Read.Absent -> true
                is TextStore.Read.Failed -> false
                is TextStore.Read.Found -> {
                    val decoded = decodeList(r.text) ?: emptyList()
                    val kept = decoded.filter { it.id != reqId && isLive(it, now) }
                    if (kept.size == decoded.size) true else saveList(kept)
                }
            }
        }
    }

    /** Purges any expired entries at `now`; returns how many were removed. */
    fun purgeExpired(now: Double = System.currentTimeMillis() / 1000.0): Int = synchronized(lock) {
        val found = store.read() as? TextStore.Read.Found ?: return 0
        val decoded = decodeList(found.text)
        if (decoded == null) {
            eraseStore()
            return 1
        }
        val kept = decoded.filter { isLive(it, now) }
        val removed = decoded.size - kept.size
        if (removed > 0) saveList(kept)
        removed
    }

    /** Erases all stored request keys immediately (DELETE ALL DATA and Replace Seed). */
    fun forgetAll(): Boolean = synchronized(lock) {
        eraseStore()
    }
}
