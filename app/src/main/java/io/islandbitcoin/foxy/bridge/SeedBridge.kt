package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FoxyLang
import io.islandbitcoin.foxy.R
import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.keychain.BIP39
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.CashuID
import io.islandbitcoin.foxy.keychain.CardOwner
import io.islandbitcoin.foxy.keychain.CardOwnerC
import io.islandbitcoin.foxy.keychain.CounterRules
import io.islandbitcoin.foxy.keychain.NUT13
import io.islandbitcoin.foxy.keychain.P2PK
import io.islandbitcoin.foxy.keychain.RestoreWindow
import io.islandbitcoin.foxy.keychain.SeedActions
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedReply
import io.islandbitcoin.foxy.keychain.SeedVault
import io.islandbitcoin.foxy.seed.RetryPause
import io.islandbitcoin.foxy.seed.ScreenQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The seed, counter and lock-key actions on the bridge (Foxy/Bridge/NativeSeedBridge.swift):
 * the argument checks, ported with their tests, then the action on ONE
 * single-thread executor, which is what makes a reservation atomic and keeps a
 * seed change from interleaving with a reservation. Every reservation is
 * written before its reply (CounterStore). One seed change at a time.
 *
 * The executor is made before the message listener is registered (MainActivity),
 * so no message can arrive before there is somewhere to run it.
 *
 * P3 adds the seed's own screens (seedShow, seedEnter: one at a time, none while
 * a native question is up, none within 10 s of a read of the words that
 * failed), adopting typed words and wiping (each behind a native question and
 * then the device owner, one seed change at a time), and the protection in
 * front of the seed (NativeSeedBridge.swift:260-270, 425-604).
 */
class SeedBridge(
    private val environment: () -> SeedEnvironment,
    private val executor: Executor,
    private val resolve: (id: String, text: String?, error: String?) -> Unit,
    private val host: PageHost? = null,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** The keeper's yeses and the card's own answers in a session (cardOwnerApprove, cardOwnerSign), shared with the card session. */
    private val cardGate: CardOwnerGate = CardOwnerGate(CardKept.Memory(), clock),
    /** Where the screen lock is asked after a card question's yes: its own thread, so it holds up no counter the seed executor is reserving. */
    private val cardOwnerExecutor: Executor = Executor { r -> Thread(r, "foxy-card-owner").start() },
) {
    sealed class Check<out T> {
        data class Ok<T>(val value: T) : Check<T>()
        data class Refuse(val why: String) : Check<Nothing>()
    }

    companion object {
        /** The P1 seed actions: every one answers in every build. */
        val ACTIONS = setOf(
            "seedStatus", "seedCreate", "seedMigrate",
            "countersImport", "counterReserve", "counterReserveAt", "counterAdvance", "counterSnapshot",
            "restoreSecrets",
            "p2pkReserve", "p2pkPubkeys", "p2pkKey",
        )

        /** The P3 seed actions: the screens, adopting and wiping, the protection. */
        val P3_ACTIONS = setOf(
            "seedShow", "seedEnter", "seedAdopt", "seedCandidateForget", "seedWipe", "seedProtection", "seedProtect",
        )

        /**
         * A card's owner key (ENG-666): its public half, and signatures for a fixed list
         * of labels ([CardOwner]). Seed actions, on the seed executor, as iOS has them
         * in `nativeSeedActions`; served from P3 on. (The card's signed time,
         * `cardTime`, went with Build 26.)
         */
        val CARD_ACTIONS = setOf("cardOwnerKey", "cardOwnerSign", "cardOwnerApprove", "cardOwnerC")

        /**
         * The Ecash ID's keys and signatures (CashuID): seed actions, on the seed
         * executor, as iOS has them in `nativeSeedActions`; served from P3 on. The
         * inbox's three are [CashuIdBridge]'s.
         */
        val CASHU_ID_ACTIONS = setOf("cashuIdPublic", "cashuIdSign", "cashuIdSignUnblinded", "cashuIdTag", "cashuIdEphemeral")

        /** A card question with no answer by then is a no (NativeSeedBridge.swift `cardOwnerAnswerWait`). */
        const val CARD_OWNER_ANSWER_WAIT_MS = 50_000L

        /** Another card question is still up (NativeSeedBridge.swift `cardOwnerBusy`). */
        const val CARD_OWNER_BUSY = "Another change to a card is still waiting for an answer. Nothing was changed."

        /** Any card question, refused for a while after a no (NativeSeedBridge.swift `cardOwnerPaused`, Build 27: every card question). */
        const val CARD_OWNER_PAUSED = "A change to a card was just turned down. Try again in a moment. Nothing was changed."

        /** After a card question answered no (or not at all), every card question is refused this long (`cardOwnerPause`). */
        const val CARD_OWNER_PAUSE_MS = CardOwner.PAUSE_MS

        const val BUSY_SCREEN = "a seed screen is already open"
        const val PAUSED = "try again in a moment"
        const val NO_PRESENTER = "Nothing to present the screen from."

        /** How long seedAdopt waits for a yes to replacing the seed; no answer by then is no (audit I3). */
        const val SEED_ANSWER_WAIT_MS = 120_000L

        /** After a read of the words that failed, seedShow is refused this long (review L1). */
        const val SHOW_PAUSE_MS = 10_000L

        /**
         * The two seed alerts, word for word as iOS has them (FoxyBridge.swift:177-185),
         * "iPhone" made "phone". seedAdopt asks the first before typed words replace a
         * saved seed, seedWipe the second before the seed is deleted and a new one made.
         */
        const val REPLACE_TITLE = "Replace this wallet's seed?"
        const val REPLACE_MESSAGE = "Only replace it with words you wrote down yourself. Whoever gave you these words can take everything this wallet receives."
        const val DELETE_TITLE = "Delete this wallet's seed?"
        const val DELETE_MESSAGE = "The twelve words are removed from this phone, with everything else Foxy holds. Only a written copy of them can bring the money back."

        /** seedMigrate's alert, before words an older Foxy kept in its page are saved where no seed is saved (iOS migrateSeedTitle). */
        const val MIGRATE_TITLE = "Save this wallet's seed?"
        const val MIGRATE_MESSAGE = "An older Foxy on this phone kept this wallet's words in the app. Save them only if you made this wallet yourself. Whoever gave you a wallet's words can take everything it receives."

        /** What Android says when it asks for the device owner after the alert's yes (M8). */
        const val REPLACE_REASON = "Replace this wallet's seed"
        const val MIGRATE_REASON = "Save this wallet's seed"
        const val DELETE_REASON = "Delete this wallet's seed"

        /**
         * A seed alert's message, and on a phone with no screen lock a sentence
         * saying nothing else will be asked: there is nothing to ask there, so the
         * change goes ahead on the alert alone (a deliberate decision, as iOS).
         */
        fun noPasscodeNote(message: String, what: String, passcodeSet: Boolean): String {
            if (passcodeSet) return message
            val note = when (what) {
                "replaced" -> FoxyLang.string(
                    R.string.seed_no_lock_replaced,
                    "This phone has no screen lock, so nothing else will be asked before the seed is replaced.",
                )
                "deleted" -> FoxyLang.string(
                    R.string.seed_no_lock_deleted,
                    "This phone has no screen lock, so nothing else will be asked before the seed is deleted.",
                )
                "saved" -> FoxyLang.string(
                    R.string.seed_no_lock_saved,
                    "This phone has no screen lock, so nothing else will be asked before the seed is saved.",
                )
                else -> "This phone has no screen lock, so nothing else will be asked before the seed is $what."
            }
            return "$message $note"
        }

        /** seedAdopt and seedCandidateForget {candidate}: a non-empty string of at most 64 bytes. */
        fun candidateCheck(body: Map<String, Any?>): Check<String> {
            val candidate = body["candidate"] as? String ?: return Check.Refuse("bad request")
            if (candidate.isEmpty() || candidate.toByteArray(Charsets.UTF_8).size > 64) return Check.Refuse("bad request")
            return Check.Ok(candidate)
        }

        /** seedProtect {mode}: "device" or "none". */
        fun protectCheck(body: Map<String, Any?>): Check<String> = when (val mode = body["mode"]) {
            SeedVault.DEVICE, SeedVault.NONE -> Check.Ok(mode as String)
            else -> Check.Refuse("bad request")
        }

        const val LARGEST_SECRETS_BATCH = 1000
        const val MOST_MIGRATE_BYTES = 1000
        const val BUSY = "Another change to the seed is still waiting. Nothing was changed."
        /** seedAdopt's answer when something was thrown part way: not on the page's before-the-write list. */
        const val ADOPT_STOPPED = "the change to the seed stopped part way"

        /**
         * A JavaScript number that is a whole number JavaScript holds exactly. Not a
         * boolean, and not a string: [Json] makes every number a Double and every
         * boolean a Boolean, as WebKit's NSNumber told them apart.
         */
        fun exactInteger(value: Any?): Long? {
            val d = value as? Double ?: return null
            if (!d.isFinite() || d != Math.floor(d) || Math.abs(d) > 9_007_199_254_740_991.0) return null
            return d.toLong()
        }

        /** A hex keyset id, 00 and 16 characters or 01 and 66, lowercased, with its version. */
        fun keyset(value: Any?): Pair<String, Int>? {
            val id = value as? String ?: return null
            val version = NUT13.keysetVersion(id) ?: return null
            return id.lowercase() to version
        }

        /** A counter from the page: a whole number from 0 to 2^53 − 1. */
        fun counterValue(value: Any?): Long? {
            val n = exactInteger(value) ?: return null
            return if (n >= 0) n else null
        }

        private fun count(value: Any?, range: IntRange): Int? {
            val n = exactInteger(value) ?: return null
            return if (n >= range.first && n <= range.last) n.toInt() else null
        }

        /** counterReserve {keysetId, count}: count 0 (a peek) to 1000. */
        fun counterReserveCheck(body: Map<String, Any?>): Check<SeedActions.CounterRequest> {
            val k = keyset(body["keysetId"]) ?: return Check.Refuse("bad request")
            val n = count(body["count"], 0..LARGEST_SECRETS_BATCH) ?: return Check.Refuse("bad request")
            return Check.Ok(SeedActions.CounterRequest(k.first, k.second, 0, n))
        }

        /** counterReserveAt's and restoreSecrets' range: count 1 to 1000, every counter one the version has. */
        fun counterRangeCheck(body: Map<String, Any?>): Check<SeedActions.CounterRequest> {
            val k = keyset(body["keysetId"]) ?: return Check.Refuse("bad request")
            val start = counterValue(body["start"]) ?: return Check.Refuse("bad request")
            val n = count(body["count"], 1..LARGEST_SECRETS_BATCH) ?: return Check.Refuse("bad request")
            if (!NUT13.countersFit(k.second, start, n)) return Check.Refuse("bad request")
            return Check.Ok(SeedActions.CounterRequest(k.first, k.second, start, n))
        }

        fun counterReserveAtCheck(body: Map<String, Any?>) = counterRangeCheck(body)

        /** restoreSecrets {keysetId, start, count, candidate?}; a null candidate is none. */
        fun restoreSecretsCheck(body: Map<String, Any?>): Check<SeedActions.RestoreRequest> {
            val range = when (val r = counterRangeCheck(body)) {
                is Check.Refuse -> return r
                is Check.Ok -> r.value
            }
            val candidate = body["candidate"]
            return when {
                candidate == null -> Check.Ok(SeedActions.RestoreRequest(range, null))
                candidate is String && candidate.isNotEmpty() && candidate.toByteArray(Charsets.UTF_8).size <= 64 ->
                    Check.Ok(SeedActions.RestoreRequest(range, candidate))
                else -> Check.Refuse("bad request")
            }
        }

        /** counterAdvance {keysetId, next}. */
        fun counterAdvanceCheck(body: Map<String, Any?>): Check<SeedActions.AdvanceRequest> {
            val k = keyset(body["keysetId"]) ?: return Check.Refuse("bad request")
            val next = counterValue(body["next"]) ?: return Check.Refuse("bad request")
            return Check.Ok(SeedActions.AdvanceRequest(k.first, next))
        }

        /** p2pkReserve {count}: 0 (a peek) to 64. */
        fun p2pkReserveCheck(body: Map<String, Any?>): Check<Int> {
            val n = count(body["count"], 0..P2PK.MOST_RESERVED) ?: return Check.Refuse("bad request")
            return Check.Ok(n)
        }

        /** p2pkPubkeys {start, count}: count 1 to 300, none past 20,000. */
        fun p2pkPubkeysCheck(body: Map<String, Any?>): Check<SeedActions.P2PKRange> {
            val start = counterValue(body["start"]) ?: return Check.Refuse("bad request")
            val n = count(body["count"], 1..P2PK.MOST_SCANNED) ?: return Check.Refuse("bad request")
            if (!P2PK.scanFits(start, n)) return Check.Refuse("bad request")
            return Check.Ok(SeedActions.P2PKRange(start, n))
        }

        /**
         * p2pkPubkeys {start, count, use: "quote"}: count 1 to 300, every index a normal BIP-32 child. No 20,000: the quote
         * keys' index has none (CounterStore.p2pkQuoteReserve), and the page walks back from the newest it knows.
         */
        fun p2pkQuotePubkeysCheck(body: Map<String, Any?>): Check<SeedActions.P2PKRange> {
            val start = counterValue(body["start"]) ?: return Check.Refuse("bad request")
            val n = count(body["count"], 1..P2PK.MOST_SCANNED) ?: return Check.Refuse("bad request")
            if (!P2PK.quoteScanFits(start, n)) return Check.Refuse("bad request")
            return Check.Ok(SeedActions.P2PKRange(start, n))
        }

        /**
         * The optional `use` of a p2pk action (iOS Build 33): absent, null or "lock" for a lock key (NUT-13's path), "quote"
         * for a mint quote's NUT-20 key ([P2PK.Use]). Anything else is refused, never read as a lock.
         */
        fun p2pkUseCheck(body: Map<String, Any?>): Check<P2PK.Use> = when (body["use"]) {
            null, "lock" -> Check.Ok(P2PK.Use.LOCK)
            "quote" -> Check.Ok(P2PK.Use.QUOTE)
            else -> Check.Refuse("bad request")
        }

        /** p2pkKey {index}: an index a normal BIP-32 child has. */
        fun p2pkKeyCheck(body: Map<String, Any?>): Check<Long> {
            val index = counterValue(body["index"]) ?: return Check.Refuse("bad request")
            if (index > P2PK.LAST_INDEX) return Check.Refuse("bad request")
            return Check.Ok(index)
        }

        /** countersImport {counters: {id: n}}: every entry good, or the whole import refused. */
        fun countersImportCheck(body: Map<String, Any?>): Check<Map<String, Long>> {
            val given = body["counters"] as? Map<*, *> ?: return Check.Refuse("bad request")
            if (given.size > CounterRules.MOST_KEYSETS) return Check.Refuse("bad request")
            val out = HashMap<String, Long>()
            for ((id, value) in given) {
                val k = keyset(id) ?: return Check.Refuse("bad request")
                val n = counterValue(value) ?: return Check.Refuse("bad request")
                out[k.first] = maxOf(out[k.first] ?: 0, n)
            }
            return Check.Ok(out)
        }

        /** The most ids seedAdopt's `counters` (or `reach`) may name before anything is merged (iOS b19/money, review N8). */
        const val MOST_ADOPT_COUNTERS_READ = 4096

        /**
         * seedAdopt's {counters: {id: n}} (NativeSeedBridge.swift `seedAdoptCountersCheck`): an object of at most
         * [MOST_ADOPT_COUNTERS_READ] entries, every id a 00 or 01 hex keyset id and every value a safe integer, or it is
         * refused; then one per slot and the [CounterRules.MOST_KEYSETS] highest ([RestoreWindow.countersBySlot]), so more
         * ids than that never refuse the adoption. `reach` is checked the same way, handed in under `counters`.
         */
        fun seedAdoptCountersCheck(body: Map<String, Any?>): Check<Map<String, Long>> {
            val given = body["counters"] as? Map<*, *> ?: return Check.Refuse("bad request")
            if (given.size > MOST_ADOPT_COUNTERS_READ) return Check.Refuse("bad request")
            val out = HashMap<String, Long>()
            for ((id, value) in given) {
                val k = keyset(id) ?: return Check.Refuse("bad request")
                val n = counterValue(value) ?: return Check.Refuse("bad request")
                out[k.first] = maxOf(out[k.first] ?: 0, n)
            }
            return Check.Ok(RestoreWindow.countersBySlot(out, CounterRules.MOST_KEYSETS))
        }

        /**
         * cardOwnerKey {key}: a card's compressed public key, 66 hex characters (either
         * case) for 33 bytes that start 02 or 03. Nothing is read until it has passed
         * (NativeSeedBridge.swift `cardOwnerKeyCheck`).
         */
        fun cardOwnerKeyCheck(body: Map<String, Any?>): Check<ByteArray> {
            val key = CardOwner.key(body["key"]) ?: return Check.Refuse("bad request")
            return Check.Ok(key)
        }

        /**
         * cardOwnerSign {key, label, nonce, value}: the key as above; the label exactly one
         * of change-pin, set-limit, set-owner, set-card, load and reset; the nonce 32 hex
         * characters; the value hex of the shape that label takes (empty for load and
         * reset). [CardOwner.signRequest] holds the rules.
         */
        fun cardOwnerSignCheck(body: Map<String, Any?>): Check<CardOwner.SignRequest> {
            val request = CardOwner.signRequest(body) ?: return Check.Refuse("bad request")
            return Check.Ok(request)
        }

        /**
         * Which of this phone's IDs an Ecash ID action is about: a whole number below
         * 2^31, and 0 when the page names none (every request made before there were
         * several IDs). Null for anything else.
         */
        fun cashuIdIndex(value: Any?): Long? {
            if (value == null) return 0
            val n = exactInteger(value) ?: return null
            return if (n >= 0 && n < CashuID.INDEX_LIMIT) n else null
        }

        /** A compressed point as the page hands one over: 66 hex characters (either case), 02 or 03 first. The curve is the seed's question. */
        fun pointText(value: Any?): ByteArray? {
            val text = value as? String ?: return null
            if (text.length != 66) return null
            val bytes = Bytes.fromHex(text) ?: return null
            return if (CashuID.isPoint(bytes)) bytes else null
        }

        /** cashuIdPublic {index?}. */
        fun cashuIdPublicCheck(body: Map<String, Any?>): Check<Long> =
            cashuIdIndex(body["index"])?.let { Check.Ok(it) } ?: Check.Refuse("bad request")

        /**
         * cashuIdSign {pieces: [{secret, e}], index?}: 1 to 100 pieces, each a NUT-10
         * P2PK secret of at most 1,024 characters that does not ask for SIG_ALL, with
         * the E it carried as a point. Whether each is locked to this ID's blinding by
         * its E is the seed's question (CashuID.sign), asked after.
         */
        fun cashuIdSignCheck(body: Map<String, Any?>): Check<SeedActions.CashuIdSignRequest> {
            val list = body["pieces"] as? List<*> ?: return Check.Refuse("bad request")
            if (list.isEmpty() || list.size > CashuID.MOST_SECRETS) return Check.Refuse("bad request")
            val pieces = ArrayList<CashuID.Piece>()
            for (item in list) {
                val piece = item as? Map<*, *> ?: return Check.Refuse("bad request")
                val secret = piece["secret"] as? String ?: return Check.Refuse("bad request")
                if (CashuID.lockOf(secret) == null) return Check.Refuse("bad request")
                val e = pointText(piece["e"]) ?: return Check.Refuse("bad request")
                pieces.add(CashuID.Piece(secret, e))
            }
            val index = cashuIdIndex(body["index"]) ?: return Check.Refuse("bad request")
            return Check.Ok(SeedActions.CashuIdSignRequest(pieces, index))
        }

        /** cashuIdSignUnblinded {secrets, index?}: 1 to 100 NUT-10 P2PK secrets that do not ask for SIG_ALL. */
        fun cashuIdSignUnblindedCheck(body: Map<String, Any?>): Check<SeedActions.CashuIdSignUnblindedRequest> {
            val list = body["secrets"] as? List<*> ?: return Check.Refuse("bad request")
            if (list.isEmpty() || list.size > CashuID.MOST_SECRETS) return Check.Refuse("bad request")
            val secrets = ArrayList<String>()
            for (item in list) {
                val secret = item as? String ?: return Check.Refuse("bad request")
                if (CashuID.lockOf(secret) == null) return Check.Refuse("bad request")
                secrets.add(secret)
            }
            val index = cashuIdIndex(body["index"]) ?: return Check.Refuse("bad request")
            return Check.Ok(SeedActions.CashuIdSignUnblindedRequest(secrets, index))
        }

        /** cashuIdTag {peer, e, index?}: two points, the other wallet's ID and the E the tag is bound to. */
        fun cashuIdTagCheck(body: Map<String, Any?>): Check<SeedActions.CashuIdTagRequest> {
            val peer = pointText(body["peer"]) ?: return Check.Refuse("bad request")
            val e = pointText(body["e"]) ?: return Check.Refuse("bad request")
            val index = cashuIdIndex(body["index"]) ?: return Check.Refuse("bad request")
            return Check.Ok(SeedActions.CashuIdTagRequest(peer, e, index))
        }

        /**
         * cashuIdEphemeral {to, index, locktime}: the receiver's ID as a point (`to`, not
         * `id`, which names the request), the payment's index below 2^32 and its
         * locktime in whole seconds.
         */
        fun cashuIdEphemeralCheck(body: Map<String, Any?>): Check<SeedActions.CashuIdEphemeralRequest> {
            val id = pointText(body["to"]) ?: return Check.Refuse("bad request")
            val index = exactInteger(body["index"])?.takeIf { it in 0..0xFFFF_FFFFL } ?: return Check.Refuse("bad request")
            val locktime = exactInteger(body["locktime"])?.takeIf { it >= 0 } ?: return Check.Refuse("bad request")
            return Check.Ok(SeedActions.CashuIdEphemeralRequest(id, index, locktime))
        }

        /** seedMigrate {words}: a BIP-39 phrase, one string or an array, joined with single spaces. */
        fun seedMigrateCheck(body: Map<String, Any?>, wordlist: List<String>): Check<String> {
            val words: List<String> = when (val given = body["words"]) {
                is String -> {
                    if (given.toByteArray(Charsets.UTF_8).size > MOST_MIGRATE_BYTES) return Check.Refuse("bad request")
                    given.split(Regex("(?U)\\s+")).filter { it.isNotEmpty() }.map { it.lowercase() }
                }
                is List<*> -> {
                    if (given.size > 24) return Check.Refuse("bad request")
                    given.map { (it as? String ?: return Check.Refuse("bad request")).trim().lowercase() }
                }
                else -> return Check.Refuse("bad request")
            }
            if (!BIP39.isValid(words, wordlist)) return Check.Refuse("bad request")
            return Check.Ok(words.joinToString(" "))
        }
    }

    private val seedChanging = AtomicBoolean(false)

    /**
     * The words screen's pause after a failed read (L1). One bridge serves a
     * WebView for its life, and a page loaded again in it keeps the bridge,
     * so a script cannot reset the pause by reloading. Main thread.
     */
    private val showPause = RetryPause(SHOW_PAUSE_MS)

    /** After a card question answered no: one asked in the dialog alone waits (NativeSeedBridge.swift `cardOwnerPause`). Main thread. */
    private val cardOwnerPause = RetryPause(CARD_OWNER_PAUSE_MS)

    /** The seed screens, one at a time, none while a native question is up. Main thread. */
    private val screens = ScreenQueue({ host?.alertShowing() ?: false }, { ms, r -> host?.later(ms) { r() } })

    fun handles(action: String) = action in ACTIONS || action in P3_ACTIONS || action in CARD_ACTIONS || action in CASHU_ID_ACTIONS

    /** Foxy went away, the page went, or the seed changed: every seed screen closes, and those waiting are answered as closed. Main thread. */
    fun closeScreens() {
        screens.cancelAll()
        host?.closeSeedScreen()
    }

    fun handle(action: String, id: String, body: Map<String, Any?>) {
        when (action) {
            "seedStatus" -> {
                val quiet = body["quiet"] as? Boolean ?: false
                onSeedQueue(id) { SeedActions.status(it, quiet) }
            }
            "seedCreate" -> {
                if (!beginSeedChange(id)) return
                executor.execute {
                    val made = guarded { SeedActions.create(environment()) }
                    endSeedChange(id, made)
                }
            }
            "seedMigrate" -> {
                val wordlist = environment().wordlist() ?: return resolve(id, null, "the wordlist could not be checked")
                val phrase = when (val c = seedMigrateCheck(body, wordlist)) {
                    is Check.Refuse -> return resolve(id, null, c.why)
                    is Check.Ok -> c.value
                }
                if (!beginSeedChange(id)) return
                executor.execute {
                    // FOXY-HIGH-24: a write asks first, as seedAdopt and iOS do; a compare asks nothing
                    val reply = guarded {
                        val env = environment()
                        SeedActions.migrate(phrase, env) {
                            val asked = Prompt(
                                FoxyLang.string(R.string.seed_migrate_title, MIGRATE_TITLE),
                                noPasscodeNote(FoxyLang.string(R.string.seed_migrate_message, MIGRATE_MESSAGE), "saved", env.passcodeSet()),
                                FoxyLang.string(R.string.common_cancel, "Cancel"),
                                FoxyLang.string(R.string.seed_migrate_confirm, "Save"),
                                destructive = true,
                            )
                            // a yes in an alert is one tap from a lure: the device owner too, asked by Android
                            confirmAndWait(asked) && (host?.deviceOwnerApproves(MIGRATE_REASON) ?: false)
                        }
                    }
                    endSeedChange(id, reply)
                }
            }
            "countersImport" -> run(id, countersImportCheck(body)) { r, env -> SeedActions.countersImport(r, env) }
            "counterSnapshot" -> onSeedQueue(id) { SeedActions.counterSnapshot(it) }
            "counterAdvance" -> run(id, counterAdvanceCheck(body)) { r, env -> SeedActions.counterAdvance(r, env) }
            "counterReserve" -> run(id, counterReserveCheck(body)) { r, env -> SeedActions.counterReserve(r, env) }
            "counterReserveAt" -> run(id, counterReserveAtCheck(body)) { r, env -> SeedActions.counterReserveAt(r, env) }
            "restoreSecrets" -> run(id, restoreSecretsCheck(body)) { r, env -> SeedActions.restoreSecrets(r, env) }
            "p2pkReserve", "p2pkPubkeys", "p2pkKey" -> when (val u = p2pkUseCheck(body)) {
                is Check.Refuse -> resolve(id, null, u.why)
                is Check.Ok -> {
                    val use = u.value
                    when (action) {
                        "p2pkReserve" -> run(id, p2pkReserveCheck(body)) { r, env -> SeedActions.p2pkReserve(r, env, use) }
                        "p2pkPubkeys" -> run(id, if (use == P2PK.Use.QUOTE) p2pkQuotePubkeysCheck(body) else p2pkPubkeysCheck(body)) { r, env ->
                            SeedActions.p2pkPubkeys(r, env, use)
                        }
                        else -> run(id, p2pkKeyCheck(body)) { r, env -> SeedActions.p2pkKey(r, env, use) }
                    }
                }
            }
            "seedShow" -> seedShow(id, body["verify"] as? Boolean ?: false)
            "seedEnter" -> seedEnter(id)
            "seedAdopt" -> seedAdopt(id, body)
            "seedCandidateForget" -> when (val c = candidateCheck(body)) {
                is Check.Refuse -> resolve(id, null, c.why)
                is Check.Ok -> {
                    val reply = SeedActions.candidateForget(c.value, environment())
                    resolve(id, reply.text, reply.error)
                }
            }
            "seedWipe" -> seedWipe(id)
            "seedProtection" -> onSeedQueue(id) { SeedActions.protection(it) }
            "seedProtect" -> run(id, protectCheck(body)) { mode, env -> SeedActions.setProtection(env, mode) }
            "cardOwnerKey" -> cardOwnerKey(id, body)
            "cardOwnerSign" -> cardOwnerSign(id, body)
            "cardOwnerApprove" -> cardOwnerApprove(id, body)
            "cardOwnerC" -> cardOwnerC(id, body)
            "cashuIdPublic" -> run(id, cashuIdPublicCheck(body)) { index, env -> SeedActions.cashuIdPublic(env, index) }
            "cashuIdSign" -> run(id, cashuIdSignCheck(body)) { r, env -> SeedActions.cashuIdSign(r.pieces, r.index, env) }
            "cashuIdSignUnblinded" -> run(id, cashuIdSignUnblindedCheck(body)) { r, env -> SeedActions.cashuIdSignUnblinded(r.secrets, r.index, env) }
            "cashuIdTag" -> run(id, cashuIdTagCheck(body)) { r, env -> SeedActions.cashuIdTag(r.peer, r.e, r.index, env) }
            "cashuIdEphemeral" -> run(id, cashuIdEphemeralCheck(body)) { r, env -> SeedActions.cashuIdEphemeral(r.id, r.index, r.locktime, env) }
            else -> resolve(id, null, "Unknown action: $action")
        }
    }

    private fun <T> run(id: String, check: Check<T>, action: (T, SeedEnvironment) -> SeedReply) {
        when (check) {
            is Check.Refuse -> resolve(id, null, check.why)
            is Check.Ok -> onSeedQueue(id) { action(check.value, it) }
        }
    }

    private fun onSeedQueue(id: String, action: (SeedEnvironment) -> SeedReply) {
        executor.execute {
            val reply = guarded { action(environment()) }
            resolve(id, reply.text, reply.error)
        }
    }

    /** No action may leave a request unanswered: anything thrown is a fixed refusal, never its message. */
    private fun guarded(failed: String = "the seed could not be read", action: () -> SeedReply): SeedReply = try {
        action()
    } catch (e: Throwable) {
        Log.line("[foxy] seed action failed (${e.javaClass.simpleName})")
        SeedReply.refuse(failed)
    }

    /** One seed change at a time: a second, while one waits, is refused rather than stacked. */
    private fun beginSeedChange(id: String): Boolean {
        if (!seedChanging.compareAndSet(false, true)) {
            Log.line("[foxy] seed change refused: another is still waiting")
            resolve(id, null, BUSY)
            return false
        }
        return true
    }

    /** The change is over: the next may begin, and then the page hears. */
    private fun endSeedChange(id: String, reply: SeedReply) {
        // a card's owner keys noted for the old seed are not the new one's (outside red team 2, B3-H7)
        if (reply.error == null) cardGate.seedChanged()
        seedChanging.set(false)
        resolve(id, reply.text, reply.error)
    }

    // MARK: A card's owner commands (Build 26: NativeSeedBridge.swift `handleCardOwnerSign`, `handleCardOwnerApprove`)

    /**
     * {key} → {"pub"}: the owner public key for the card at `key`, 130 hex characters; the private half is derived from
     * the seed and never leaves. The key answered is noted for the card ([CardOwnerGate.noteOwnerKey]) before the page
     * hears it: a claim is this phone's only where it gives the card that key (CardOwner.claimIsOurs, iOS 8e70e8d6, B3-H7).
     */
    private fun cardOwnerKey(id: String, body: Map<String, Any?>) {
        val key = when (val c = cardOwnerKeyCheck(body)) {
            is Check.Refuse -> return resolve(id, null, c.why)
            is Check.Ok -> c.value
        }
        executor.execute {
            val reply = guarded { SeedActions.cardOwnerKey(key, environment()) }
            CardOwner.ownerKeyAnswered(reply.text)?.let { cardGate.noteOwnerKey(key, it) }
            resolve(id, reply.text, reply.error)
        }
    }

    /**
     * {key, label, nonce, value, refundIndex?} → {"sig"}. Load, which is every top-up,
     * signs with no yes, but only for the card held in a session open now, as it gave its
     * key in this tap ([CardOwnerGate.loadSigns], iOS 64b732e3). Every other label signs only by [CardOwnerGate.allows]:
     * against the keeper's yes given before the card was held up ([cardOwnerApprove]),
     * which it uses up, or by the rules that need none (a rate with the card's own
     * figures, a card's first limits, a record at the card's own mint and unit, a
     * lift's put-back). A new owner key that is no key is refused before anything else;
     * a record's refund key is checked to be this phone's (SeedActions.cardOwnerSign).
     * Nothing is asked during the tap. Anything else is [CardOwner.DECLINED].
     */
    private fun cardOwnerSign(id: String, body: Map<String, Any?>) {
        val request = when (val c = cardOwnerSignCheck(body)) {
            is Check.Refuse -> return resolve(id, null, c.why)
            is Check.Ok -> c.value
        }
        if (request.label == CardOwner.Label.LOAD) {
            /* a load is signed only for the card held, in a session open now, as it gave its key in this tap: never for a key and
             * nonce with no card in the field (iOS 64b732e3, red team 2026-11-22 M5); read on the main thread, as the rule is */
            val load = Runnable {
                if (!cardGate.loadSigns(request)) {
                    Log.line("[foxy] card: load not signed: it is not for the card held in an open session")
                    resolve(id, null, CardOwner.DECLINED)
                } else {
                    onSeedQueue(id) { SeedActions.cardOwnerSign(request, it) }
                }
            }
            val h = host
            return if (h == null) load.run() else h.post(load)
        }
        // a new owner key that is no key is refused before anything else
        if (request.label == CardOwner.Label.SET_OWNER && !CardOwner.isOwnerKey(request.value)) return resolve(id, null, "bad request")
        val decide = Runnable {
            if (!cardGate.allows(request)) {
                resolve(id, null, CardOwner.DECLINED)
            } else {
                onSeedQueue(id) { SeedActions.cardOwnerSign(request, it) }
            }
        }
        // on the main thread, where the card's answers are carried (CardBridge), so the rule reads them in order
        val h = host
        if (h == null) decide.run() else h.post(decide)
    }

    /**
     * {key, pinKey, pinSig} → {"envelope", "check"}, or {key, c} → {"n"}: the card's c from the words (CardOwnerC.kt),
     * only for the card held, as it gave its key in this tap (GET_KEY): s is sealed to that card's own PIN key, whose
     * signature by the card key [CardOwnerC.cRequest] checks, so s is never sealed to a key the page chose. {key, n} →
     * {"c"}: the c of an n, with no card (a phone restored from the words). s is never answered. Refused with "bad
     * request" before the seed is read (NativeSeedBridge.swift `handleCardOwnerC`, Build 27).
     */
    private fun cardOwnerC(id: String, body: Map<String, Any?>) {
        val request = CardOwnerC.cRequest(body) ?: return resolve(id, null, "bad request")
        val decide = Runnable {
            if (request.needsCard && cardGate.seen.key?.contentEquals(request.card) != true) {
                Log.line("[foxy] card: its c not worked out: it is not for the card held, as it gave its key in this tap")
                resolve(id, null, "bad request")
            } else {
                onSeedQueue(id) { SeedActions.cardOwnerC(request, it) }
            }
        }
        // on the main thread, where the card's answers are carried (CardBridge)
        val h = host
        if (h == null) decide.run() else h.post(decide)
    }

    /**
     * {label, …} → {"approved": true}, or [CardOwner.DECLINED]: the keeper's yes to one
     * owner's command, asked at the screen where it begins and before the card session
     * (CardOwner.approval for what each label names). The phone's own dialog, its words
     * built from what the approval holds (CardOwner.question); then, for set-owner,
     * set-card, change-pin and reset, the screen lock asked fresh (a prompt of its own,
     * never the seed's key already opened); set-limit asks the dialog alone. Every card question's
     * yes takes no tap for a moment after it is up, and none is asked for 10 seconds after any card
     * question was answered no (CardOwner.armAfter, pausedAfterNo; iOS Build 27). One question
     * at a time, and no answer in 50 seconds is a no. A yes lasts for the next card session
     * or 90 seconds, whichever ends first; a move (`keep`) is kept on the phone for its
     * card until the card takes the record it signs.
     */
    private fun cardOwnerApprove(id: String, body: Map<String, Any?>) {
        val approval = CardOwner.approval(body, cardGate.now())
        val question = approval?.let { CardOwner.question(it) }
        if (approval == null || question == null) return resolve(id, null, "bad request")
        // nothing to ask on is no yes
        val h = host ?: return resolve(id, null, CardOwner.DECLINED)
        h.post {
            if (cardGate.asking) {
                Log.line("[foxy] card: a question refused; another is still waiting for an answer")
                return@post resolve(id, null, CARD_OWNER_BUSY)
            }
            // any card question, just after one was answered no: a page cannot put it straight back up
            if (CardOwner.pausedAfterNo(question) && cardOwnerPause.refuses(cardGate.now())) {
                Log.line("[foxy] card: a question refused; a change to a card was just turned down")
                return@post resolve(id, null, CARD_OWNER_PAUSED)
            }
            cardGate.asking = true
            // a yes is for the page that asked: one that has started loading again since is given none
            val page = cardGate.page
            val answered = AtomicBoolean(false)
            val finish: (Boolean) -> Unit = { yes ->
                h.post {
                    cardGate.asking = false
                    // a no, or no answer, or the screen lock not given: the dialog alone is not asked again for a moment
                    if (!yes) cardOwnerPause.start(cardGate.now())
                    // the command's own yes, and its lift's where it named one (CardOwner.split); a move the
                    // phone could not keep is no yes, so the page is never told approved for a yes not held
                    if (yes && cardGate.page == page && cardGate.approved(approval)) {
                        resolve(id, SeedActions.json(mapOf("approved" to true)), null)
                    } else {
                        resolve(id, null, CardOwner.DECLINED)
                    }
                }
            }
            // its yes takes no tap until the dialog has been up a moment (Prompt.armAfterMs)
            val prompt = Prompt(
                question.title,
                question.message,
                FoxyLang.string(R.string.common_cancel, "Cancel"),
                question.yes,
                destructive = true,
                armAfterMs = CardOwner.armAfter(question),
            )
            val cancel = h.ask(prompt) { yes ->
                // a late tap after the 50 seconds counts for nothing
                if (!answered.compareAndSet(false, true)) return@ask
                Log.line("[foxy] card: \"${question.title}\" answered ${if (yes) question.yes else "Cancel"}")
                when {
                    !yes -> finish(false)
                    !question.askOwner -> finish(true)
                    // the screen lock, now, asked fresh: not the seed's key already opened, nor an unlock still warm
                    else -> cardOwnerExecutor.execute {
                        val owner = try {
                            h.deviceOwnerApproves(question.reason)
                        } catch (e: Throwable) {
                            Log.line("[foxy] card: the screen lock could not be asked (${e.javaClass.simpleName})")
                            false
                        }
                        finish(owner)
                    }
                }
            }
            h.later(CARD_OWNER_ANSWER_WAIT_MS) {
                if (!answered.compareAndSet(false, true)) return@later
                Log.line("[foxy] card: no answer in ${CARD_OWNER_ANSWER_WAIT_MS / 1000}s, taken as no")
                cancel()
                finish(false)
            }
        }
    }

    // MARK: The seed's own screens (P3)

    /** The answer carries no `delete`: nothing on the words' screen asks for DELETE ALL DATA (iOS 14a33466). */
    private fun verified(v: Boolean, revealed: Boolean? = null): String =
        SeedActions.json(buildMap {
            put("verified", v)
            if (revealed != null) put("revealed", revealed)
        })

    /**
     * {verify} → {"verified", "revealed"} once the screen is closed
     * (NativeSeedBridge.swift `handleSeedShow`). The words are read on the seed
     * executor, under the device protection's prompt, and go only to the
     * screen. Refused while a seed screen waits or is open, and for 10 s after
     * a read that failed, so a script cannot line up prompts (L1).
     */
    private fun seedShow(id: String, verify: Boolean) {
        val h = host ?: return resolve(id, null, NO_PRESENTER)
        if (screens.busy) return resolve(id, null, BUSY_SCREEN)
        if (showPause.refuses(clock())) return resolve(id, null, PAUSED)
        screens.enqueue(onCancel = { resolve(id, verified(false), null) }) { finished ->
            val turn = screens.generation
            // on the queue every seed change runs on, so the read never races a replace or a wipe (L4)
            executor.execute {
                val saved = try {
                    environment().wordsForScreen()
                } catch (e: Throwable) {
                    Log.line("[foxy] seed screen: the words could not be read (${e.javaClass.simpleName})")
                    SeedVault.Answer.Failed("the seed could not be read")
                }
                h.post {
                    // closed while it read (Foxy put away, the page gone, a seed change): no screen
                    if (screens.generation != turn) {
                        resolve(id, verified(false), null)
                        return@post finished()
                    }
                    val words = when (saved) {
                        SeedVault.Answer.Absent -> {
                            resolve(id, null, "no seed")
                            return@post finished()
                        }
                        is SeedVault.Answer.Failed -> {
                            showPause.start(clock())
                            resolve(id, null, "the seed could not be read")
                            return@post finished()
                        }
                        is SeedVault.Answer.Found -> saved.words.split(" ")
                    }
                    if (words.size !in setOf(12, 15, 18, 21, 24)) {
                        resolve(id, null, "the seed could not be read")
                        return@post finished()
                    }
                    val shown = h.showWords(words, verify) { done, revealed ->
                        resolve(id, verified(done, revealed), null)
                        finished()
                    }
                    if (!shown) {
                        resolve(id, null, NO_PRESENTER)
                        finished()
                    }
                }
            }
        }
    }

    /** {} → {"candidate": id} for a checked phrase, or "cancelled" (NativeSeedBridge.swift `handleSeedEnter`). */
    private fun seedEnter(id: String) {
        val h = host ?: return resolve(id, null, NO_PRESENTER)
        if (screens.busy) return resolve(id, null, BUSY_SCREEN)
        val env = environment()
        // refused before the screen, rather than after the words are typed
        if (env.candidates.count >= SeedCandidates.MOST) return resolve(id, null, "too many candidates")
        val wordlist = env.wordlist() ?: return resolve(id, null, "the wordlist could not be checked")
        screens.enqueue(onCancel = { resolve(id, null, "cancelled") }) { finished ->
            val shown = h.enterWords(wordlist) { phrase ->
                try {
                    if (phrase == null) return@enterWords resolve(id, null, "cancelled")
                    // checked on the screen; checked again before it is kept
                    if (!BIP39.isValid(phrase.split(" "), wordlist)) return@enterWords resolve(id, null, "the words could not be read")
                    val candidate = try {
                        environment().candidates.add(phrase)
                    } catch (e: Exception) {
                        return@enterWords resolve(id, null, SeedActions.problem(e))
                    }
                    resolve(id, SeedActions.json(mapOf("candidate" to candidate)), null)
                } finally {
                    finished()
                }
            }
            if (!shown) {
                resolve(id, null, NO_PRESENTER)
                finished()
            }
        }
    }

    // MARK: Adopting typed words, and wiping (P3)

    /**
     * {candidate} → {"adopted": false, "same": true} for the saved words;
     * otherwise the Replace alert (no answer in 120 s is no) and then the device
     * owner, then {"adopted": true} or "Nothing was changed.". On the seed
     * executor for the whole change, alert included: no counter is reserved
     * against either seed between the yes and the counters going aside.
     */
    private fun seedAdopt(id: String, body: Map<String, Any?>) {
        val candidate = when (val c = candidateCheck(body)) {
            is Check.Refuse -> return resolve(id, null, c.why)
            is Check.Ok -> c.value
        }
        if (candidate !in environment().candidates) return resolve(id, null, "unknown candidate")
        /* The counters the page's scans proved, where it sends them: what the phone raises to (review R6). A key that is
         * there with anything but an object (null included, as WebKit's NSNull is there) is refused, as on iOS. */
        var counters: Map<String, Long>? = null
        if (body.containsKey("counters")) {
            when (val c = seedAdoptCountersCheck(body)) {
                is Check.Refuse -> return resolve(id, null, c.why)
                is Check.Ok -> counters = c.value
            }
        }
        // how far the page's walks proved each keyset is the mint's own: what the reach is raised to (review X1)
        var reach: Map<String, Long>? = null
        if (body.containsKey("reach")) {
            when (val r = seedAdoptCountersCheck(mapOf("counters" to body["reach"]))) {
                is Check.Refuse -> return resolve(id, null, r.why)
                is Check.Ok -> reach = r.value
            }
        }
        if (!beginSeedChange(id)) return
        executor.execute {
            /* Something thrown part way may have come after the vault's write: never answered with a refusal the page
             * takes as "before the write" (SeedActions.ADOPT_REFUSED_BEFORE_WRITE, which holds "the seed could not be
             * read"), so the page keeps every proof it holds for the old seed (iOS round 3, H1-bis). */
            val reply = guarded(ADOPT_STOPPED) {
                val env = environment()
                SeedActions.adopt(candidate, env, counters, reach) {
                    val asked = Prompt(
                        FoxyLang.string(R.string.seed_replace_title, REPLACE_TITLE),
                        noPasscodeNote(FoxyLang.string(R.string.seed_replace_message, REPLACE_MESSAGE), "replaced", env.passcodeSet()),
                        FoxyLang.string(R.string.common_cancel, "Cancel"),
                        FoxyLang.string(R.string.seed_replace_confirm, "Replace"),
                        destructive = true,
                    )
                    // a yes a pasted lure led someone to is not enough: the device owner, asked by Android (M8)
                    confirmAndWait(asked) && (host?.deviceOwnerApproves(REPLACE_REASON) ?: false)
                }
            }
            endSeedChange(id, reply)
        }
    }

    /**
     * {} → the Delete alert and then the device owner, then
     * {"wiped": true, "created": true}; no to either: "Nothing was erased."
     * (NativeSeedBridge.swift `handleSeedWipe`). The only delete the bridge
     * has, and it always makes a new seed: a delete with no new seed beside it
     * would let a script follow it with a seed of its own choosing.
     */
    private fun seedWipe(id: String) {
        val h = host ?: return resolve(id, null, "Nothing was erased.")
        if (!beginSeedChange(id)) return
        val asked = Prompt(
            FoxyLang.string(R.string.seed_delete_title, DELETE_TITLE),
            noPasscodeNote(FoxyLang.string(R.string.seed_delete_message, DELETE_MESSAGE), "deleted", environment().passcodeSet()),
            FoxyLang.string(R.string.common_cancel, "Cancel"),
            FoxyLang.string(R.string.seed_delete_confirm, "Delete"),
            destructive = true,
        )
        h.ask(asked) { yes ->
            if (!yes) return@ask endSeedChange(id, SeedReply.refuse("Nothing was erased."))
            executor.execute {
                // the seed change always ends, whatever throws: a throw left seedChanging set, and every seed change BUSY until restart (audit 2026-11-23)
                var reply = SeedReply.refuse("Nothing was erased.")
                try {
                    // the words are recoverable only from paper once they are gone: the device owner too, as for a replace
                    if (h.deviceOwnerApproves(DELETE_REASON)) {
                        reply = guarded { SeedActions.wipe(environment()) }
                        // (Build 34) DELETE ALL DATA turns SOMETHING NEW off, and what it kept goes (SomethingNew.walletDeleted)
                        if (reply.text != null) io.islandbitcoin.foxy.notify.SomethingNew.walletDeleted()
                    }
                } catch (e: RuntimeException) {
                    // only the owner's question can throw here (guarded catches the wipe's own): nothing was erased
                    Log.line("[foxy] seed wipe: the owner's question failed (${e.javaClass.simpleName}); nothing erased")
                } finally {
                    endSeedChange(id, reply)
                }
            }
        }
    }

    /**
     * The Replace alert, from the seed executor, which waits for the answer
     * up to [SEED_ANSWER_WAIT_MS]; after that the answer is no and the alert
     * is taken down so a late tap cannot count (audit I3). Never on the main
     * thread, which draws it.
     */
    private fun confirmAndWait(prompt: Prompt): Boolean {
        val h = host ?: return false
        val answered = CountDownLatch(1)
        val yes = AtomicBoolean(false)
        val cancel = AtomicReference<(() -> Unit)?>(null)
        h.post {
            cancel.set(h.ask(prompt) { said ->
                yes.set(said)
                answered.countDown()
            })
        }
        if (!answered.await(SEED_ANSWER_WAIT_MS, TimeUnit.MILLISECONDS)) {
            h.post { cancel.get()?.invoke() }
            Log.line("[foxy] seed change: no answer in ${SEED_ANSWER_WAIT_MS / 1000}s, taken as no")
            return false
        }
        // which button, in the log: the answer carries no secret
        Log.line("[foxy] seed change: \"${prompt.title}\" answered ${if (yes.get()) prompt.yes else prompt.no}")
        return yes.get()
    }
}
