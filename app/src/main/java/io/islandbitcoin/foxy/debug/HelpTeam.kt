package io.islandbitcoin.foxy.debug

import com.google.crypto.tink.subtle.Ed25519Verify
import io.islandbitcoin.foxy.bridge.Json
import java.security.GeneralSecurityException

/**
 * ASK FOXY's help threads (iOS Build 34, docs/HELP-CHAT.md): the Foxy team's signed messages and the phone's sealed
 * answers. The port of iOS Foxy/Debug/HelpTeam.swift at fe25a351.
 *
 * The team's message to a case comes back in a reply's lookup ([ProblemReports.replyLookup], the collector's /q). The phone
 * takes it as the team's only when it is signed, Ed25519, by a key pinned here ([MESSAGE_KEYS], the keeper's D6: the same
 * keys as iOS), over "foxy-team-1\n" and the message's own bytes, and only when the message names this case and this
 * case's reply id (`rk`). [readAnswer] makes the page's answer afresh from the collector's: the day, the plain reply (only
 * while no key is pinned: audit H6), and `team` (the message, signature held) or `forged` (it did not); anything else the
 * collector sent never reaches the page.
 *
 * An answer to a request is sealed here, Foxy seal v1 ([FoxySeal]), kind "problem", to the team's inbox keys pinned here
 * ([INBOX_KEYS]), bound to the case code (context "foxy-answer-1:<case>"), and posted with the case's secret and a proof
 * of work to the same onion, path /a. The collector reads none of it.
 */
object HelpTeam {
    /** The team's message keys: Ed25519, raw 32 bytes as 64 lowercase hex (iOS HelpTeam.messageKeys, keeper's D6). */
    val MESSAGE_KEYS: List<String> = listOf("d0019ee2e7bfe3551aa5cef80415ebcad9c4e70a2ff78f377a9856047b285fef")

    /** The team's inbox keys (main and spare): X25519, raw 32 bytes as 64 lowercase hex (iOS HelpTeam.inboxKeys, D6). */
    val INBOX_KEYS: List<String> = listOf(
        "1b602f1f4eb1a80b29be5794c571f0c584cb18fe5aaba3b56bdd85abb207523a",
        "d28c6c4378ebcca3ce3c615cd26a58163f6e1638aa2f8c2b37f2f16d65f44d0a",
    )

    const val LABEL = "foxy-team-1\n"

    /**
     * The largest signed message, in bytes: the most that fits the collector's answer of exactly 8,192 bytes (iOS team
     * review L1).
     */
    const val MESSAGE_MAX = 6042

    /** The largest answer, in bytes, before it is sealed (the page's HELP_ANSWER_MAX). */
    const val ANSWER_MAX = 65_536

    /** The proof of work on an answer's post: SHA-256 of "foxy-a-1:<secret>:<hour>:<w>" starts with this many zero bits. */
    const val ANSWER_POW_BITS = 18
    const val ANSWER_POW_LABEL = "foxy-a-1"

    /**
     * (iOS audit M4) What the page is told when an answer's post timed out before it went: not the words of one that may
     * have arrived (08s-help.js HELP_MAYBE_SENT), so the person may send it again.
     */
    const val ANSWER_NOT_REACHED = "It could not be reached in time. Nothing was sent."

    /** (Outside audit #3, AND-H3) An answer not sent because Foxy left the front before it went. */
    const val ANSWER_AWAY = "Foxy was put away before the answer went. Nothing was sent."

    fun hexData(s: String): ByteArray? {
        if (!ProblemReports.isKey(s)) return null
        return ByteArray(32) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }

    /** A case's reply id, as the report carried it: SHA-256 of "foxy-reply-1:<secret>", hex. */
    fun replyId(key: String): String = ProblemReports.hex(ProblemReports.sha256("foxy-reply-1:$key".toByteArray(Charsets.UTF_8)))

    /** Base64 as Foundation's `Data(base64Encoded:)` reads it: padded to a multiple of four, nothing else in it. */
    internal fun base64(s: String): ByteArray? {
        if (s.length % 4 != 0) return null
        return try {
            java.util.Base64.getDecoder().decode(s)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** The message's bytes, where its signature holds under one of `keys` and it names this case and its reply id. */
    fun verified(message: String, signature: String, key: String, caseCode: String, keys: List<String>): ByteArray? {
        val mb = base64(message) ?: return null
        if (mb.isEmpty() || mb.size > MESSAGE_MAX) return null
        val sig = base64(signature) ?: return null
        if (sig.size != 64) return null
        val signed = LABEL.toByteArray(Charsets.UTF_8) + mb
        val holds = keys.any { k ->
            val raw = hexData(k) ?: return@any false
            try {
                Ed25519Verify(raw).verify(sig, signed)
                true
            } catch (e: GeneralSecurityException) {
                false
            } catch (e: IllegalArgumentException) {
                false
            }
        }
        if (!holds) return null
        val text = ProblemReports.utf8(mb) ?: return null
        val o = ReportJson.parseObject(text) ?: return null
        if (!ReportJson.isOne(o["v"]) || o["case"] as? String != caseCode) return null
        val rk = o["rk"] as? String ?: return null
        return if (rk == replyId(key)) mb else null
    }

    /**
     * The page's answer to a lookup, made afresh from the collector's (already of its size: [ProblemReports.replyAnswer]):
     * {"d","r"} and `team` or `forged`. Null where the collector's is not one. (iOS audit H6) Once the team's keys are
     * pinned, a plain reply (Build 33's, not signed) is dropped here, words and all: a collector that strips a message's
     * signature could otherwise speak in the team's place.
     */
    fun readAnswer(body: String, key: String, caseCode: String, keys: List<String> = MESSAGE_KEYS): String? {
        val o = ReportJson.parseObject(body) ?: return null
        val d = o["d"] as? String ?: return null
        val r = o["r"] as? String ?: return null
        val out = LinkedHashMap<String, Any?>()
        out["d"] = d
        out["r"] = if (keys.isEmpty()) r else ""
        val m = o["m"] as? String ?: ""
        val s = o["s"] as? String ?: ""
        if (m.isNotEmpty() || s.isNotEmpty()) {
            val mb = if (ProblemReports.isCaseCode(caseCode) && ProblemReports.isKey(key)) verified(m, s, key, caseCode, keys) else null
            if (mb != null) out["team"] = String(mb, Charsets.UTF_8) else out["forged"] = true
        }
        return Json.write(out.toSortedMap())
    }

    /** The collector's address for answers: the same onion, path /a. */
    fun answerURL(beta: String = ProblemReports.destination): String? = ProblemReports.destinationHost(beta)?.let { "http://$it/a" }

    private val REQ = Regex("^[a-z0-9]{4,16}$")

    /**
     * Why an answer the page made may not go, in a word; null where it may: one JSON object of this case, version 1, at
     * most [ANSWER_MAX] bytes, and none of the shapes of a token, a key or an invoice anywhere in it.
     */
    fun answerCheck(body: ByteArray, caseCode: String): String? {
        if (body.isEmpty() || body.size > ANSWER_MAX) return "size"
        val text = ProblemReports.utf8(body) ?: return "not text"
        val o = ReportJson.parseObject(text) ?: return "not an object"
        val req = o["req"] as? String
        if (!ReportJson.isOne(o["v"]) || o["case"] as? String != caseCode || req == null || !REQ.matches(req) || !ReportJson.isBool(o["ok"])) {
            return "shape"
        }
        if (ProblemReports.holdsNever(text)) return "secret"
        // (iOS audit M1) and every string as it reads once decoded: a \u escape hides nothing
        if (ProblemReports.neverIn(o)) return "secret"
        return null
    }

    /**
     * The post's body: {"k":<secret>,"s":<the sealed answer, base64>,"w":<work>}. Null where it may not go (no inbox key
     * pinned, not a case's secret, an answer that fails [answerCheck]). The work's search starts from a random number, so no
     * two answers share it.
     */
    fun answerPost(
        key: String,
        caseCode: String,
        body: ByteArray,
        inboxKeys: List<String> = INBOX_KEYS,
        hour: Long = ProblemReports.lookupHour(),
        start: Long = ProblemReports.randomStart(),
    ): ByteArray? {
        if (!ProblemReports.isKey(key) || !ProblemReports.isCaseCode(caseCode) || answerCheck(body, caseCode) != null) return null
        val recipients = inboxKeys.mapNotNull { hexData(it) }
        if (recipients.isEmpty() || recipients.size != inboxKeys.size) return null
        val sealed = try {
            FoxySeal.seal("problem", body, recipients, context = "foxy-answer-1:$caseCode".toByteArray(Charsets.UTF_8))
        } catch (e: FoxySealError) {
            return null
        }
        val w = ProblemReports.lookupWork(key, hour, ANSWER_POW_BITS, ANSWER_POW_LABEL, start)
        val out = sortedMapOf("k" to key, "s" to java.util.Base64.getEncoder().encodeToString(sealed), "w" to w)
        return Json.write(out).toByteArray(Charsets.UTF_8)
    }
}
