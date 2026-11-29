package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.keychain.TextStore
import java.util.concurrent.Executor

/**
 * A Cashu Card's secret c, kept for each card whose refund key is this phone's: the port of
 * Foxy/Keychain/CardSecrets.swift and the two actions of FoxyBridge+Flashcard.swift (getfoxy/iOS
 * ca41d6c9, Build 27).
 *
 * A card of 2.3 locks every piece to its key for the piece's date, and names a refund key for
 * that date. The phone whose refund key it is reads c from the card and keeps it here, and never
 * in the page's store: a take-back after a date is signed with the refund key and c together. c
 * opens nothing by itself. The page works the keys of each date out itself; c is only kept here
 * and given back.
 *
 * A card draws a new c at a reset and when a new owner replaces the last. The old one is kept
 * beside the new, the newest last, because pieces locked under it come back only with it. At most
 * [MOST] for one card: one more is refused, and the page reads the card's keys from the card.
 *
 * Where it is kept is [store]'s: on a phone a file in `noBackupFilesDir` per card, sealed with a
 * Keystore key of its own (SealedFile), which never leaves the phone, as iOS's keychain item
 * (`kSecAttrAccessibleWhenUnlockedThisDeviceOnly`) does not. A phone restored from its words
 * reads c again from the card, or works it out from the words (`cardOwnerC`).
 *
 * One request at a time, on [executor]: a keep reads the list, adds to it and writes it.
 */
class CardSecrets(
    /** The kept list of one card, by its key in lowercase hex. */
    private val store: (card: String) -> TextStore,
    private val executor: Executor,
    private val resolve: (id: String, text: String?, error: String?) -> Unit,
) {
    data class Entry(val c: String, val refundKey: String)
    data class KeepRequest(val card: String, val entry: Entry)

    sealed class Result<out T> {
        data class Ok<T>(val value: T) : Result<T>()
        data class Refused(val message: String) : Result<Nothing>()
    }

    companion object {
        val ACTIONS = setOf("cardSecretKeep", "cardSecretRead")
        const val MOST = 64
        const val PREFIX = "foxy.card.secret.v1."

        fun account(card: String) = PREFIX + card

        /** A store per card in memory: for a bridge made with nowhere to keep anything, and the tests. */
        fun memory(): (String) -> TextStore {
            val all = HashMap<String, TextStore.Memory>()
            return { card -> synchronized(all) { all.getOrPut(card) { TextStore.Memory() } } }
        }

        private fun hex(value: Any?, bytes: Int): String? {
            val text = value as? String ?: return null
            if (text.length != bytes * 2 || !text.all { it in '0'..'9' || it in 'a'..'f' }) return null
            return text
        }

        /** A compressed point's form, 33 bytes starting 02 or 03, lowercase hex: a card's key, or a refund key. */
        fun pointHex(value: Any?): String? {
            val text = hex(value, 33) ?: return null
            return if (text.startsWith("02") || text.startsWith("03")) text else null
        }

        /** cardSecretKeep {key, refundKey, c}: the card's key, its record's refund key (or "" for none) and c, all lowercase hex. */
        fun keepCheck(body: Map<String, Any?>): Result<KeepRequest> {
            val card = pointHex(body["key"]) ?: return Result.Refused("bad request")
            val c = hex(body["c"], 32)?.takeIf { it != "0".repeat(64) } ?: return Result.Refused("bad request")
            val r = body["refundKey"]
            val refund = if (r is String && r.isEmpty()) "" else pointHex(r) ?: return Result.Refused("bad request")
            return Result.Ok(KeepRequest(card, Entry(c, refund)))
        }

        /** cardSecretRead {key}: the card's key. */
        fun readCheck(body: Map<String, Any?>): Result<String> {
            val card = pointHex(body["key"]) ?: return Result.Refused("bad request")
            return Result.Ok(card)
        }

        /** The list as kept: JSON, [{"c", "refundKey"}], the newest last. Null for text that is not that. */
        fun decode(text: String): List<Entry>? {
            val list = try {
                Json.parse(text) as? List<*>
            } catch (e: Json.Malformed) {
                null
            } ?: return null
            val out = ArrayList<Entry>()
            for (one in list) {
                val m = one as? Map<*, *> ?: return null
                val c = hex(m["c"], 32) ?: return null
                val r = (m["refundKey"] as? String) ?: ""
                if (r.isNotEmpty() && pointHex(r) == null) return null
                out.add(Entry(c, r))
            }
            return out
        }

        /** The c a card holds now: the newest kept for it, as 32 bytes; null for none or for a list that will not read. */
        fun newestC(text: String): ByteArray? {
            val entry = decode(text)?.lastOrNull() ?: return null
            return io.islandbitcoin.foxy.flashcard.RotatingTag.hexBytes(entry.c)?.takeIf { it.size == 32 }
        }

        /** What [forTag] found: the cards with their c, in the order listed, and whether one may have gone unchecked. */
        class TagCards(val owned: List<Pair<String, ByteArray>>, val unsure: Boolean)

        /**
         * The rotating tag's check (flashcard/RotatingTag.kt, iOS d7a00a41 `CardSecrets.forTag`): the newest c kept for each of
         * `cards`, the cards MY CARDS lists as this phone's now, newest seen first, as the page names them. Only the first
         * `most` are looked at, each read BY NAME (one sealed file a card, its own and no other): no directory is listed and
         * the seed is never touched. Keys of cards reset, handed on or taken off the list are not in `cards`, so they take
         * no place however many of their lists are kept for take-backs.
         *
         * `unsure` says a card may have gone unchecked: more than `most` were listed, or one of those tried has no c kept (a
         * phone restored from its words, which reads c again from the card), or its list did not read. A tag that matches
         * none of `owned` is then not taken for somebody else's card. Nothing is logged. The caller lets the bytes go.
         */
        fun forTag(store: (card: String) -> TextStore, cards: List<String>, most: Int): TagCards {
            var unsure = cards.size > most
            val owned = ArrayList<Pair<String, ByteArray>>()
            val tried = HashSet<String>()
            for (one in cards.take(maxOf(0, most))) {
                val card = pointHex(one) ?: continue
                if (!tried.add(card)) continue
                val c = try {
                    (store(card).read() as? TextStore.Read.Found)?.let { newestC(it.text) }
                } catch (e: Exception) {
                    null
                }
                if (c == null) {
                    unsure = true
                    continue
                }
                owned.add(card to c)
            }
            return TagCards(owned, unsure)
        }

        /** Sorted keys, as iOS writes it (`.sortedKeys`). */
        fun encode(list: List<Entry>): String = "[" + list.joinToString(",") { "{\"c\":\"${it.c}\",\"refundKey\":\"${it.refundKey}\"}" } + "]"

        /** The list with `entry` newest: one already kept with the same c is moved to the end, never kept twice. Null past [MOST]. */
        fun merged(list: List<Entry>, entry: Entry): List<Entry>? {
            val out = list.filter { it.c != entry.c } + entry
            return if (out.size > MOST) null else out
        }
    }

    /**
     * The secrets kept for a card, the newest last; [] for none. A store that does not answer, or a list that will not
     * read, is refused: the page then learns the card's keys from the card.
     */
    fun read(card: String): Result<List<Entry>> = when (val r = store(card).read()) {
        is TextStore.Read.Absent -> Result.Ok(emptyList())
        is TextStore.Read.Failed -> Result.Refused("the keychain did not answer")
        is TextStore.Read.Found -> decode(r.text)?.let { Result.Ok(it) } ?: Result.Refused("the card's secrets could not be read")
    }

    /** `entry` kept for the card, beside what was kept for it before: written, and read back. */
    fun keep(request: KeepRequest): Result<Unit> {
        val had = when (val r = read(request.card)) {
            is Result.Ok -> r.value
            is Result.Refused -> return r
        }
        if (had.lastOrNull() == request.entry) return Result.Ok(Unit)
        val next = merged(had, request.entry) ?: return Result.Refused("too many secrets kept for that card")
        if (!store(request.card).write(encode(next))) return Result.Refused("the keychain did not keep it")
        val back = read(request.card)
        if (back !is Result.Ok || back.value != next) return Result.Refused("the keychain did not keep it")
        return Result.Ok(Unit)
    }

    fun keepReply(body: Map<String, Any?>): Pair<String?, String?> = when (val c = keepCheck(body)) {
        is Result.Refused -> null to c.message
        is Result.Ok -> when (val k = keep(c.value)) {
            is Result.Ok -> "{\"kept\":true}" to null
            is Result.Refused -> null to k.message
        }
    }

    fun readReply(body: Map<String, Any?>): Pair<String?, String?> = when (val c = readCheck(body)) {
        is Result.Refused -> null to c.message
        is Result.Ok -> when (val r = read(c.value)) {
            is Result.Ok -> "{\"secrets\":" + encode(r.value) + "}" to null
            is Result.Refused -> null to r.message
        }
    }

    fun handle(action: String, id: String, body: Map<String, Any?>) {
        executor.execute {
            val (text, error) = try {
                when (action) {
                    "cardSecretKeep" -> keepReply(body)
                    "cardSecretRead" -> readReply(body)
                    else -> null to "Unknown action: $action"
                }
            } catch (e: Exception) {
                null to "the keychain did not answer"
            }
            resolve(id, text, error)
        }
    }
}
