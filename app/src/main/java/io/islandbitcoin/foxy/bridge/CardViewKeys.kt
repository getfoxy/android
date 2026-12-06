package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.keychain.TextStore
import java.util.concurrent.Executor

/**
 * A Cashu Card 3.3's viewing key v, kept for each card whose printed code this phone reads (card33-qr SPEC.md 6.1): the
 * port of Foxy/Keychain/CardViewKeys.swift and `cardViewKey` (FoxyBridge+QrBox.swift, getfoxy/iOS ab276d8b, Build 31).
 *
 * The QR on a 3.3 card's back names its viewing key V. Whoever holds v reads the notes payers post about money sent to the
 * card's printed code and checks the money is locked to the card; v spends nothing (the card's claim key never leaves the
 * card). The card gives v once to the phone whose refund key its record names, sealed to that key as it gives c; the page
 * opens it, holds it to V (v·G = V) and hands it here. It is kept like c ([CardSecrets]): never in the page's store, and
 * given back only to the page. Where it is kept is [store]'s: on a phone a file in `noBackupFilesDir` per card, sealed with
 * a Keystore key of its own (FoxyServices `cardViewStore`).
 *
 * One v a card, beside the V it opens. Wiped by the page when the card is reset or handed on from this phone, or taken off
 * it: the card's next holder's deposits are not this phone's to read. And every one is wiped with the seed (a seed made,
 * replaced or deleted: FoxyServices `seedChanged`), and goes with the app: the next PIN tap reads it again.
 */
class CardViewKeys(
    /** The kept {V, v} of one card, by its key in lowercase hex. */
    private val store: (card: String) -> TextStore,
    /** The card's kept {V, v} gone: true when nothing is kept for it now. */
    private val erase: (card: String) -> Boolean,
    private val executor: Executor,
    private val resolve: (id: String, text: String?, error: String?) -> Unit,
) {
    sealed class Request {
        /** `point` is V (the x the card prints), `key` is v. */
        data class Keep(val card: String, val point: String, val key: String) : Request()
        data class Read(val card: String) : Request()
        data class Wipe(val card: String) : Request()
    }

    companion object {
        const val ACTION = "cardViewKey"
        val ACTIONS = setOf(ACTION)
        const val PREFIX = "foxy.card.view.v1."
        const val BAD_REQUEST = "bad request"

        fun account(card: String) = PREFIX + card

        private fun hex(value: Any?, bytes: Int): String? {
            val text = value as? String ?: return null
            if (text.length != bytes * 2 || !text.all { it in '0'..'9' || it in 'a'..'f' }) return null
            return text
        }

        /**
         * cardViewKey {op, key, V?, v?}: "keep" with V (32 bytes, the x the card prints) and v (32 bytes, not zero), "read",
         * "wipe"; the card's key a compressed point, all lowercase hex. Null for anything else.
         */
        fun check(body: Map<String, Any?>): Request? {
            val card = CardSecrets.pointHex(body["key"]) ?: return null
            return when (body["op"]) {
                "keep" -> {
                    val big = hex(body["V"], 32) ?: return null
                    val small = hex(body["v"], 32)?.takeIf { it != "0".repeat(64) } ?: return null
                    Request.Keep(card, big, small)
                }
                "read" -> Request.Read(card)
                "wipe" -> Request.Wipe(card)
                else -> null
            }
        }

        /** What is kept: {"V", "v"} as JSON text. Null for text that is not that. */
        fun decode(text: String): Pair<String, String>? {
            val one = try {
                Json.parse(text) as? Map<*, *>
            } catch (e: Json.Malformed) {
                null
            } ?: return null
            val big = hex(one["V"], 32) ?: return null
            val small = hex(one["v"], 32) ?: return null
            return big to small
        }

        fun encode(big: String, small: String): String = "{\"V\":\"$big\",\"v\":\"$small\"}"

        /** A store per card in memory, and its erase: for a bridge made with nowhere to keep anything, and the tests. */
        fun memory(): Pair<(String) -> TextStore, (String) -> Boolean> {
            val all = HashMap<String, TextStore.Memory>()
            val store: (String) -> TextStore = { card -> synchronized(all) { all.getOrPut(card) { TextStore.Memory() } } }
            val erase: (String) -> Boolean = { card -> synchronized(all) { all.remove(card) }; true }
            return store to erase
        }
    }

    /** The bridge's answer to a checked request, as JSON text or a plain refusal (iOS CardViewKeys.run). */
    fun run(request: Request): Pair<String?, String?> = when (request) {
        is Request.Keep -> {
            val text = encode(request.point, request.key)
            val kept = store(request.card).write(text) && (store(request.card).read() as? TextStore.Read.Found)?.text == text
            if (kept) "{\"kept\":true}" to null else null to "the keychain did not keep it"
        }
        is Request.Read -> when (val r = store(request.card).read()) {
            is TextStore.Read.Absent -> "{}" to null
            is TextStore.Read.Failed -> null to "the keychain did not answer"
            is TextStore.Read.Found -> decode(r.text)?.let { (big, small) -> encode(big, small) to null } ?: ("{}" to null)
        }
        is Request.Wipe -> if (erase(request.card)) "{\"wiped\":true}" to null else null to "the keychain did not wipe it"
    }

    fun reply(body: Map<String, Any?>): Pair<String?, String?> = check(body)?.let { run(it) } ?: (null to BAD_REQUEST)

    fun handle(id: String, body: Map<String, Any?>) {
        executor.execute {
            val (text, error) = try {
                reply(body)
            } catch (e: Exception) {
                null to "the keychain did not answer"
            }
            resolve(id, text, error)
        }
    }
}
