package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.bridge.Json

/**
 * The old store, the WebView's localStorage, as the launch reads and writes it.
 *
 * Nothing native can read the WebView's localStorage: it is the WebView's
 * own files, in its own format, under the app's data folder. So, as
 * on iOS (WebStore.exportScript and the scripts after it, run in a check page),
 * every read and write of it at launch is a script run in a page of the same
 * origin (`https://appassets.androidplatform.net`) before the wallet's page
 * loads. [run] is that page; the scripts are iOS's, word for word, and
 * [invocation] turns one with its arguments into the text `evaluateJavascript`
 * takes, whose answer is the script's returned object as JSON.
 */
fun interface OldStore {
    /** Runs a script with its arguments in the check page; its answer, or a failure that says why. */
    fun run(script: String, args: Map<String, Any?>): Result<Map<String, Any?>>

    companion object {
        /** iOS's mark of its own WebKit check (WebStore.markKey). Android never writes it; it is hidden as there. */
        const val MARK_KEY = "foxy-store-mark"

        /**
         * Words an older install kept in the page. Of the keys never copied, only this one is words: the other is the
         * record of their move to the phone, kept for good once the move is answered.
         */
        const val WORDS_KEY = "foxy.seed.v1"

        /** Written on every launch, or records of a one-time move: not the wallet (WebStore.notTheWallet). */
        val NOT_THE_WALLET: Set<String> = setOf("foxy.schema", "foxy.counter.v1.sentToPhone", "foxy.seed.v1.toPhone")

        /** Values that hold nothing (WebStore.emptyValues). */
        val EMPTY_VALUES: Set<String> = setOf("", "[]", "{}", "null", "\"\"", "0")

        /** The key's name in the wallet, `flash.` read as the `foxy.` the page renames it to; null for a key that is not the wallet's. */
        fun walletName(key: String): String? {
            val name = if (key.startsWith("flash.")) "foxy." + key.removePrefix("flash.") else key
            if (!name.startsWith("foxy.") || name in NOT_THE_WALLET) return null
            return name
        }

        /** The arguments the store scripts take: the check's mark key and the store's own keys. */
        fun arguments(): Map<String, Any?> = linkedMapOf(
            "markKey" to MARK_KEY,
            "tombstoneKey" to StoreStages.TOMBSTONE_KEY,
            "tombstone" to StoreStages.TOMBSTONE,
            "schemaKeptKey" to StoreStages.SCHEMA_KEPT_KEY,
            "reserveKey" to StoreStages.RESERVE_KEY,
            "reserveKeptKey" to StoreStages.RESERVE_KEPT_KEY,
            "followKey" to StoreStages.FOLLOW_KEY,
            "legacyKeys" to NativeStore.NEVER_COPIED.sorted(),
            "wordsKey" to WORDS_KEY,
            "live" to StoreStages.LIVE,
            "gone" to StoreStages.GONE,
            "keptSchema" to null,
        )

        /** One script with its arguments as one expression: each argument a `var` of its JSON, the body a function. */
        fun invocation(script: String, args: Map<String, Any?>): String {
            val out = StringBuilder("(function () {\n")
            for ((name, value) in args) {
                require(Regex("^[A-Za-z_][A-Za-z0-9_]*$").matches(name)) { "not a name: $name" }
                out.append("var ").append(name).append(" = ").append(literal(value)).append(";\n")
            }
            out.append("return (function () {\n").append(script).append("\n})();\n})()")
            return out.toString()
        }

        private fun literal(value: Any?): String = when (value) {
            null -> "null"
            is String -> StoreScript.jsonString(value)
            is Boolean, is Int, is Long -> value.toString()
            is List<*> -> value.joinToString(",", "[", "]") { literal(it) }
            else -> throw IllegalArgumentException("not an argument: ${value::class.java.name}")
        }

        /**
         * A proof pile, the history, words an older install kept in the page (WebStore.isMoney), or the on-chain address
         * records: each holds the one copy of the NUT-20 key its address's deposits are claimed with, which the words do
         * not bring back (OnchainCarry). Counted, an address an older build made after the bring-in stops the launch
         * (`twoWallets`) instead of being left behind (review 2026-11-20 (e); iOS ca95ad46 brings it in as a round).
         */
        fun isMoney(name: String): Boolean =
            name == "foxy.cashu.proofs" || name.startsWith("foxy.cashu.proofs.") || name == "foxy.cashu.log" || name == "foxy.seed.v1" ||
                name == OnchainCarry.KEY || name == "foxy.till.outbox"

        /**
         * Whether a `(key, value)` row holds money (iOS WebStore.swift `hasMoney`):
         * `foxy.till.outbox` counts as money until the keeper's phone confirms (`confirmedAt`),
         * or while `stranded` (a relay taking it via `sentAt` is not enough).
         */
        fun rowHoldsMoney(name: String, value: String): Boolean {
            if (!isMoney(name) || value in EMPTY_VALUES) return false
            if (name != "foxy.till.outbox") return true
            val parsed = try {
                Json.parse(value)
            } catch (_: Json.Malformed) {
                return true
            }
            val list = parsed as? List<*> ?: return parsed != null
            return list.any { entry ->
                if (entry == null) return@any false
                val map = entry as? Map<*, *> ?: return@any true
                val conf = map["confirmedAt"]
                val unconfirmed = conf == null ||
                    (conf is Number && conf.toDouble() == 0.0) ||
                    (conf is String && conf.isEmpty())
                if (unconfirmed) return@any true
                val stranded = map["stranded"]
                stranded != null && stranded != false
            }
        }

        /** The export's answer as what the launch decides on, and the old store's items as the wallet sees them. */
        fun exported(r: Map<String, Any?>): Pair<StoreStages.Old, List<Pair<String, String>>> {
            val items = ArrayList<Pair<String, String>>()
            for (pair in (r["items"] as? List<*>) ?: emptyList<Any?>()) {
                val p = pair as? List<*> ?: continue
                if (p.size != 2) continue
                val k = p[0] as? String ?: continue
                val v = p[1] as? String ?: continue
                items.add(k to v)
            }
            val legacy = r["legacyWords"] as? Boolean ?: false
            val old = StoreStages.Old(
                tombstone = r["tombstone"] as? Boolean ?: false,
                follow = r["follow"] as? String,
                schemaKept = r["schemaKept"] as? Boolean ?: false,
                reserveKept = r["reserveKept"] == true,
                legacyWords = legacy,
                money = legacy || items.any { (k, v) -> if (k == "foxy.till.outbox") rowHoldsMoney(k, v) else isMoney(k) },
                cleared = r["cleared"] as? Boolean ?: false,
            )
            return old to items
        }

        /**
         * What the check page is given to run: the [invocation], its answer made
         * into JSON text by the page itself. `evaluateJavascript` then hands back
         * one string, and a lone surrogate in a value crosses as the `\uD800`
         * escape JSON.stringify writes for it, never through the WebView's own
         * conversion of a result, which takes strings to UTF-8 and would put a
         * replacement character in its place.
         */
        fun evaluated(script: String, args: Map<String, Any?>): String = "JSON.stringify(" + invocation(script, args) + ")"

        /** The answer of an [evaluated] script: the JSON text of a JSON string, read twice. */
        fun answerOfEvaluated(json: String?): Result<Map<String, Any?>> {
            val text = try { Json.parse(json ?: "null") as? String } catch (e: Exception) { return Result.failure(e) }
                ?: return Result.failure(IllegalStateException("no answer"))
            return answer(text)
        }

        /** An answer of `evaluateJavascript` (JSON text) as the object the script returned, or a failure. */
        @Suppress("UNCHECKED_CAST")
        fun answer(json: String?): Result<Map<String, Any?>> = runCatching {
            Json.parse(json ?: "null") as? Map<String, Any?> ?: throw IllegalStateException("no answer")
        }

        /**
         * Every item of the old store as the wallet sees it: without the check's
         * mark and the store's own keys, and with the wallet's schema and reserve
         * read from their kept names while the tombstone stands. The words an old
         * install kept are never returned, only said to be there (`wordsKey`; the
         * record of their move is never returned and says nothing).
         */
        const val EXPORT = """
var tomb = localStorage.getItem(tombstoneKey) === tombstone;
var own = {}; own[markKey] = 1; own[schemaKeptKey] = 1; own[reserveKeptKey] = 1; own[followKey] = 1;
var legacy = new Set(legacyKeys), items = [], words = false, left = 0;
for (var i = 0; i < localStorage.length; i++) {
  var k = localStorage.key(i);
  if (k === null) continue;
  if (own[k] === 1) continue;
  if (tomb && k === tombstoneKey) continue;
  if (tomb && k === reserveKey) continue;
  if (legacy.has(k)) { if (k === wordsKey) words = true; continue; }
  left++;
  items.push([k, localStorage.getItem(k)]);
}
if (tomb) {
  var kept = localStorage.getItem(schemaKeptKey);
  if (kept !== null) items.push([tombstoneKey, kept]);
  var reserve = localStorage.getItem(reserveKeptKey);
  if (reserve !== null) items.push([reserveKey, reserve]);
}
return { items: items, tombstone: tomb, follow: localStorage.getItem(followKey),
         schemaKept: localStorage.getItem(schemaKeptKey) !== null,
         reserveKept: localStorage.getItem(reserveKeptKey) !== null,
         legacyWords: words, cleared: tomb && left === 0 };
"""

        /**
         * The offer: the kept schema, the reserve moved (removed first, then
         * written under the kept name, so no room is needed twice), the
         * tombstone, then `follow = live `. Written again with only what is
         * missing when part of it landed. A refusal is caught and said.
         */
        const val OFFER = """
var did = [], error = null;
try {
  var tomb = localStorage.getItem(tombstoneKey) === tombstone;
  if (localStorage.getItem(schemaKeptKey) === null) {
    var schema = tomb ? keptSchema : localStorage.getItem(tombstoneKey);
    if (schema !== null && schema !== undefined) { localStorage.setItem(schemaKeptKey, schema); did.push('schemaKept'); }
  }
  var reserve = localStorage.getItem(reserveKey);
  if (reserve !== null) {
    localStorage.removeItem(reserveKey); did.push('reserveRemoved');
    localStorage.setItem(reserveKeptKey, reserve); did.push('reserveKept');
  }
  if (localStorage.getItem(reserveKey) === null && localStorage.getItem(schemaKeptKey) !== null) {
    if (!tomb) { localStorage.setItem(tombstoneKey, tombstone); did.push('tombstone'); }
    if (localStorage.getItem(followKey) === null) { localStorage.setItem(followKey, live); did.push('follow'); }
  }
} catch (e) {
  error = String((e && e.name) || e);
}
return { tombstone: localStorage.getItem(tombstoneKey) === tombstone,
         schemaKept: localStorage.getItem(schemaKeptKey) !== null,
         follow: localStorage.getItem(followKey),
         reserveLeft: localStorage.getItem(reserveKey) !== null,
         did: did, error: error };
"""

        /**
         * A stale spare made live again from the file's rows (`items`): `stale`
         * first, every other item removed, every row written under its old-store
         * name, `live ` last. Never on a store without its tombstone.
         */
        const val REFOLLOW = """
if (localStorage.getItem(tombstoneKey) !== tombstone) return { refused: 'no tombstone' };
var error = null, written = 0, removed = 0;
try {
  localStorage.setItem(followKey, 'stale');
  var keep = {}; keep[tombstoneKey] = 1; keep[markKey] = 1; keep[followKey] = 1; keep[schemaKeptKey] = 1;
  var names = [];
  for (var i = 0; i < localStorage.length; i++) { var k = localStorage.key(i); if (k !== null && keep[k] !== 1) names.push(k); }
  for (var j = 0; j < names.length; j++) { localStorage.removeItem(names[j]); removed++; }
  var legacy = new Set(legacyKeys);
  for (var n = 0; n < items.length; n++) {
    var key = items[n][0], value = items[n][1];
    if (legacy.has(key) || key === markKey || key === followKey || key === schemaKeptKey || key === reserveKeptKey) continue;
    if (key === tombstoneKey) key = schemaKeptKey;
    else if (key === reserveKey) key = reserveKeptKey;
    localStorage.setItem(key, value);
    written++;
  }
  localStorage.setItem(followKey, live);
} catch (e) {
  error = String((e && e.name) || e);
}
return { follow: localStorage.getItem(followKey), written: written, removed: removed, error: error };
"""

        /** Stage 3: `follow = gone `, then every other item removed but the tombstone and the check's mark. */
        const val CLEAR = """
if (localStorage.getItem(tombstoneKey) !== tombstone) return { refused: 'no tombstone' };
localStorage.setItem(followKey, gone);
var keep = {}; keep[tombstoneKey] = 1; keep[markKey] = 1; keep[followKey] = 1;
var names = [];
for (var i = 0; i < localStorage.length; i++) { var k = localStorage.key(i); if (k !== null && keep[k] !== 1) names.push(k); }
for (var j = 0; j < names.length; j++) localStorage.removeItem(names[j]);
return { removed: names.length, left: localStorage.length };
"""

        /** The spare stops following: the launch's own step (after the tombstone is written again, or over a wallet START EMPTY left behind). */
        const val SPARE_STALE = """
localStorage.setItem(followKey, 'stale');
return { follow: localStorage.getItem(followKey) };
"""

        /** The spare stops following because the check found it cannot be trusted; never on a store without its tombstone. */
        const val MARK_STALE = """
if (localStorage.getItem(tombstoneKey) === tombstone) localStorage.setItem(followKey, 'stale');
return { follow: localStorage.getItem(followKey) };
"""
    }
}
