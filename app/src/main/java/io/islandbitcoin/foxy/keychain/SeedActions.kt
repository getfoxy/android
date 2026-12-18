package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.debug.Log

/**
 * What the seed and counter actions need from the phone (Foxy/Keychain/SeedActions.swift,
 * `SeedEnvironment`). The app's is built in [SeedBridge] from [SeedVault], the
 * counter file and the migration window; the unit tests build one around a
 * vault of their own, so every reply can be checked for words (S2).
 */
class SeedEnvironment(
    /** The saved seed, kept for the visit or read. */
    val savedSeed: () -> SeedVault.SecretsSeed,
    /** Whether a seed is there, reading nothing: true, false, or null when the Keystore would not say. */
    val seedPresent: () -> Boolean?,
    /** SeedVault.write with replace false (P1 replaces nothing): null when written. */
    val write: (words: String) -> String?,
    val counters: CounterStore,
    val candidates: SeedCandidates,
    val wordlist: () -> List<String>?,
    val generate: (wordlist: List<String>) -> String,
    val migrationWindowOpen: () -> Boolean,
    val closeMigrationWindow: (why: String) -> Unit,
    /** Where countersImport records that it has answered. */
    val flags: Flags,
    /** A phone with a screen lock. "passcode": false is said only on one without. */
    var passcodeSet: () -> Boolean = { true },
    /**
     * SeedVault.write with replace (seedAdopt, P3): null when written.
     * `confirm` is asked only when a different seed is saved; the candidate
     * `keep` survives the write's forgetting (review M6).
     */
    val writeReplacing: (words: String, keep: String?, confirm: () -> Boolean) -> String? = { _, _, _ -> "The saved seed was not replaced." },
    /** SeedVault.delete: true only when no seed is left (seedWipe, P3). */
    val delete: () -> Boolean = { false },
    /** What the person asked to stand in front of the seed: "device" or "none" (SeedVault.protection). */
    val protection: () -> String = { SeedVault.NONE },
    /** SeedVault.setProtection: null when the seed is where the mode says. */
    val setProtection: (mode: String) -> String? = { "the seed could not be read" },
    /** SeedVault.wordsForScreen: the words for seedShow's own screen, never the page. */
    val wordsForScreen: () -> SeedVault.Answer = { SeedVault.Answer.Failed("there is no vault") },
    /** AND-H6: the saved seed is behind a screen lock that was taken off, and can never be read here again (SeedVault.lockRemoved). */
    val seedLockRemoved: () -> Boolean = { false },
    /** SeedVault.unlock: the PIN lock's biometric opening a `device` seed; null when there is none to open. */
    val unlock: (reason: String, credential: Boolean) -> String? = { _, _ -> null },
    /**
     * The seed's tag side (webstore/StoreSeedTag, the note beside the vault): told here of a seed read for something
     * else (never read for this alone, so never a prompt of its own), and of every seed made, replaced or deleted
     * ([seedChanged], null), in the same step. The app's is there whether the native store wakes or sleeps, so
     * [currentTag] knows the tag without a prompt; the store, once awake, hears the same through its link.
     */
    val seedSeen: ((NUT13.Seed) -> Unit)? = null,
    /**
     * True: the seed read is not the one the native store's file was made under
     * while the file is the wallet's truth (StoreSeedTag.refuses): nothing is
     * derived from it for that wallet, and the session is stopped.
     */
    val seedRefused: ((NUT13.Seed) -> Boolean)? = null,
    val seedChanged: ((NUT13.Seed?) -> Unit)? = null,
    /**
     * CounterStore.moveAside, for a seed that has just been replaced (SeedEnvironment.setCountersAside). The tests
     * stand in one that fails, which is the case `adopt` must survive.
     */
    val setCountersAside: (CounterStore) -> Unit = { it.moveAside() },
    /** Told each step of a seed change as it is done (SeedActions.STEP_…); the tests stop the "process" there. */
    val step: (String) -> Unit = {},
    /**
     * The tag of the seed on the phone when it is known without reading the seed or asking the person anything
     * (webstore/StoreSeedTag.current: this process's own knowledge, or the note the seed files' stat vouches for), null
     * otherwise. The counter actions that read no seed settle the files with it ([SeedActions.settleCounters]); null,
     * they read the seed instead. seedWipe settles only with it. Null by default, as iOS's FoxyTests have it.
     */
    val currentTag: () -> String? = { null },
    /**
     * An ERASE's new wallet starts as a new installation's does, with nothing in front of its seed (SeedVault protection
     * none): the page, wiped too, offers SECURE FOXY again, and kept at device the phone said otherwise (iOS dd2bedf2,
     * STR-M7). SeedVault.resetProtection.
     */
    val resetProtection: () -> Unit = {},
    /**
     * Every 3.3 card's viewing key let go (FoxyServices.wipeCardViewKeys; iOS SeedEnvironment.forgetCardViews, H14), for the
     * two ways the old wallet's keys outlived it that [seedChanged] does not hear (iOS outside review of Build 32, L9): an
     * adoption the vault would not answer for, and a create that finds no seed. A card's secret is not touched. Nothing by
     * default, so a test reaches no files.
     */
    val forgetCardViews: () -> Unit = {},
    /** Every 24-hour Cashu-code Nostr inbox key (`RequestKeys`) let go when the seed is created, replaced or deleted. */
    val forgetRequestKeys: () -> Unit = {},
)

/** An action's answer to the page: JSON text, or a plain error. Never both. */
data class SeedReply(val text: String?, val error: String?) {
    companion object {
        fun answer(text: String) = SeedReply(text, null)
        fun refuse(error: String) = SeedReply(null, error)
    }
}

/**
 * The seed, counter and lock-key actions after their input checks, apart from
 * the bridge: a port of SeedActions.swift's P1 half (status, create, migrate,
 * the counters, restore, P2PK). A reply is one of the agreed JSON objects or a
 * fixed message: no words, and no seed, ever (S2).
 */
object SeedActions {
    data class CounterRequest(val keysetId: String, val version: Int, val start: Long, val count: Int)
    data class RestoreRequest(val range: CounterRequest, val candidate: String?)
    data class AdvanceRequest(val keysetId: String, val next: Long)
    data class P2PKRange(val start: Long, val count: Int)

    class Refusal(message: String) : Exception(message)

    fun json(obj: Map<String, Any?>): String = Json.write(obj)

    fun countersReply(counters: Map<String, Long>): String = json(mapOf("counters" to counters))

    fun problem(error: Throwable): String = when (error) {
        is Refusal -> error.message ?: "refused"
        is CounterStore.Failure -> error.text
        is SeedCandidates.Failure -> error.message ?: "unknown candidate"
        // an index no window reaches, and one past 2^31, are the same answer
        is P2PK.Failure.BadIndex -> "outside the lock-key window"
        // an Ecash ID's one-time key (CashuID)
        is CashuID.Failure.NotLocked -> NOT_LOCKED
        is CashuID.Failure.BadPoint, is CashuID.Failure.BadTweak -> NOT_A_PAYMENT
        // an invalid BIP-32 child or r = 0, about 1 in 2^127, never a different key instead
        else -> "the secrets could not be derived"
    }

    /** The steps of a seed change ([SeedEnvironment.step]), for the tests that cut one off at each (SeedAdoptOrderTest). */
    /** seedMigrate's answer when its alert or the device owner said no: before the write, so the window stays open (iOS). */
    const val MIGRATE_DECLINED = "Nothing was changed."
    const val STEP_SEED_CHECKED = "seedChecked"
    const val STEP_WRITTEN = "written"
    const val STEP_SET_ASIDE = "setAside"
    const val STEP_MARKED = "marked"
    const val STEP_RAISED = "raised"
    const val STEP_REACHED = "reached"
    const val STEP_DELETED = "deleted"
    /** seedWipe: the files settled for the saved seed, before the delete. */
    const val STEP_SETTLED = "settled"

    /**
     * seedAdopt's answer when the vault would not say whether the words were written: the prefix every refusal after
     * the write has ("the seed was replaced, but"), so a page that knows only that keeps what it holds.
     */
    const val REPLACED_UNCHECKED = "the seed was replaced, but the keychain could not say so"

    /**
     * seedAdopt's refusals that come before its vault write, word for word (iOS tests/fixtures/native-rules.json
     * `adoptBeforeWrite`; the page's ADOPT_BEFORE_WRITE). The page takes only these, "same", and the vault's own "The
     * keychain did not answer (…), so nothing was written." as nothing replaced; every refusal after the write begins
     * "the seed was replaced, but", and any other answer is taken as maybe written (review 2026-11-20 round 3, H1-bis).
     * A refusal added before the write goes here too, or the page marks every proof for it, which is safe.
     */
    val ADOPT_REFUSED_BEFORE_WRITE: List<String> = listOf(
        "bad request", "unknown candidate", "the seed could not be read", "Nothing was changed.",
        "Another change to the seed is still waiting. Nothing was changed.",
        CounterStore.Failure.Unreadable().text, CounterStore.Failure.Unwritable().text,
        CounterStore.Failure.TooManyKeysets().text,
    )

    /** What a seed read is answered with while the native store's file, the wallet's truth, was made under another seed. */
    const val NOT_THE_STORES_SEED = "the words on this phone are not the ones this wallet's store was made with"

    private fun readSavedSeed(env: SeedEnvironment): NUT13.Seed = when (val s = env.savedSeed()) {
        is SeedVault.SecretsSeed.Found -> {
            // the store hears the read, and refuses it in the same step when its file was made under another seed
            env.seedSeen?.invoke(s.seed)
            if (env.seedRefused?.invoke(s.seed) == true) throw Refusal(NOT_THE_STORES_SEED)
            s.seed
        }
        SeedVault.SecretsSeed.Absent -> throw Refusal("no seed")
        SeedVault.SecretsSeed.Failed -> throw Refusal("the seed could not be read")
    }

    /**
     * The saved seed, for a use of the counter, lock-key or reach files with it: those files are made the seed's first
     * ([CounterStore.belongTo]), so files another seed's change left behind are never counted on for this one
     * (docs/SEED-ADOPT-ORDER.md).
     */
    private fun seedForCounters(env: SeedEnvironment): NUT13.Seed {
        val seed = readSavedSeed(env)
        env.counters.belongTo(seed)
        return seed
    }

    /**
     * The saved seed for a lock-key walk (p2pkPubkeys) and the key a walk opened (p2pkKey): the files made the seed's where
     * they can be, as [seedForCounters] does, but a counter or index file that cannot be read, or made the seed's, does not
     * stop them: they read neither, and a walk is the only way a locked token whose row is gone is opened (iOS 30630c93,
     * STR-L1). What a walk served goes with any seed change ([CounterStore.moveAside]).
     */
    internal fun seedForWalk(env: SeedEnvironment): NUT13.Seed {
        val seed = readSavedSeed(env)
        try {
            env.counters.belongTo(seed)
        } catch (e: Exception) {
            Log.line("[foxy] lock keys: the files are not settled for the seed (${problem(e)}); the walk goes on")
        }
        return seed
    }

    /**
     * For the counter actions that derive nothing (counterSnapshot, a peek, counterAdvance, countersImport): the files
     * made the saved seed's before they are read or moved, as for the ones that derive (review 2026-11-20 F1). With the
     * seed's tag known without a prompt ([SeedEnvironment.currentTag]) the seed is not read; otherwise it is, as a
     * reserve reads it ("no seed" without one).
     */
    fun settleCounters(env: SeedEnvironment) {
        val tag = env.currentTag()
        if (tag != null && CounterStore.isTag(tag)) env.counters.belongTo(tag) else seedForCounters(env)
    }

    /** The files now count for `words`' seed ([CounterStore.markSeed]), tried twice; false when that could not be written. */
    private fun markSeed(env: SeedEnvironment, words: String): Boolean {
        val seed = try { NUT13.seed(words) } catch (e: NUT13.Failure) { return false }
        try {
            val tag = SeedTag.of(seed) ?: return false
            for (attempt in 1..2) {
                try {
                    env.counters.markSeed(tag)
                    return true
                } catch (e: CounterStore.Failure) {
                    Log.line("[foxy] seed: whose counters these are was not written (${problem(e)}, attempt $attempt)")
                }
            }
            return false
        } finally {
            seed.wipe()
        }
    }

    /** The store's side hears a seed made or replaced (words), or deleted (null). */
    private fun changed(env: SeedEnvironment, words: String?) {
        val hook = env.seedChanged ?: return
        if (words == null) return hook(null)
        val seed = try { NUT13.seed(words) } catch (e: NUT13.Failure) { null }
        try { hook(seed) } finally { seed?.wipe() }
    }

    // MARK: Seed status and creation

    /** seedStatus { quiet } → {"exists": true|false}. Quiet reads nothing (no prompt, ever). */
    fun status(env: SeedEnvironment, quiet: Boolean = false): SeedReply {
        val noPasscode = !env.passcodeSet()
        fun exists(e: Boolean) = SeedReply.answer(json(if (noPasscode) mapOf("exists" to e, "passcode" to false) else mapOf("exists" to e)))
        if (quiet) {
            return when (env.seedPresent()) {
                true -> {
                    env.closeMigrationWindow("a seed is saved")
                    exists(true)
                }
                false -> exists(false)
                null -> SeedReply.refuse("the seed could not be read")
            }
        }
        return when (env.savedSeed()) {
            is SeedVault.SecretsSeed.Found -> {
                env.closeMigrationWindow("a seed is saved")
                exists(true)
            }
            SeedVault.SecretsSeed.Absent -> exists(false)
            SeedVault.SecretsSeed.Failed -> SeedReply.refuse("the seed could not be read")
        }
    }

    /** seedCreate {} → {"created": true}, or "a seed already exists". Never writes over a saved seed. */
    fun create(env: SeedEnvironment): SeedReply {
        when (env.savedSeed()) {
            is SeedVault.SecretsSeed.Found -> return SeedReply.refuse("a seed already exists")
            SeedVault.SecretsSeed.Failed -> return SeedReply.refuse("the seed could not be read")
            SeedVault.SecretsSeed.Absent -> {}
        }
        /* No seed: no wallet owns a card viewing key left on the phone. An ERASE cut off between its delete and its wipe of
         * the keys left the old wallet's for the next one to read (iOS outside review of Build 32, L9; H14). Here, before
         * anything can refuse: the write below is not the only way out of this function. */
        env.forgetCardViews()
        env.forgetRequestKeys()
        val wordlist = env.wordlist() ?: return SeedReply.refuse("the wordlist could not be checked")
        // counters, a lock-key index or a reach with no seed beside them belong to a seed that is gone; the new one starts from zero
        val leftover = env.counters.holdsAnything()
        if (leftover) {
            try {
                env.counters.moveAside()
            } catch (e: Exception) {
                return SeedReply.refuse(problem(e))
            }
        }
        val words = try {
            env.generate(wordlist)
        } catch (e: Exception) {
            return SeedReply.refuse("the seed could not be made")
        }
        env.write(words)?.let { return SeedReply.refuse(it) }
        env.step(STEP_WRITTEN)
        /* Not refused when this fails twice: the seed is saved, and "not made" would be untrue. Nothing counts on
         * meanwhile: the files are set aside and empty, and every counter action, those that derive nothing included,
         * settles them for the saved seed first (CounterStore.belongTo, settleCounters). */
        if (!markSeed(env, words)) Log.line("[foxy] seed: made and saved; whose counters these are is written at the seed's first use")
        env.step(STEP_MARKED)
        changed(env, words)
        Log.line("[foxy] seed: made on the phone and saved")
        env.closeMigrationWindow("a seed was made on the phone")
        return SeedReply.answer(json(mapOf("created" to true)))
    }

    // MARK: Moving words the page still holds

    /** The decision, apart from the vault: never over a different seed, compared either way, written only with the window open. */
    fun decideMigration(
        phrase: String,
        windowOpen: Boolean,
        saved: SeedVault.SecretsSeed,
        write: (String) -> String?,
    ): SeedMigrationWindow.Outcome {
        val compared = when (saved) {
            SeedVault.SecretsSeed.Failed -> SeedMigrationWindow.Saved.Failed
            SeedVault.SecretsSeed.Absent -> SeedMigrationWindow.Saved.Absent
            is SeedVault.SecretsSeed.Found -> {
                val typed = try {
                    NUT13.seed(phrase)
                } catch (e: NUT13.Failure) {
                    return SeedMigrationWindow.Outcome.Refused("the words could not be read")
                }
                try {
                    SeedMigrationWindow.Saved.Found(saved.seed.sameBytes(typed))
                } finally {
                    typed.wipe()
                }
            }
        }
        return when (val step = SeedMigrationWindow.step(windowOpen, compared)) {
            is SeedMigrationWindow.Step.Answer -> {
                if (step.outcome == SeedMigrationWindow.Outcome.Different) {
                    Log.line("[foxy] seed migrate: the page held words of a different seed than the saved one; nothing was changed")
                }
                step.outcome
            }
            SeedMigrationWindow.Step.Write -> {
                val problem = write(phrase) ?: return SeedMigrationWindow.Outcome.Migrated
                // a seed saved between the read and the write: still the different-seed answer
                if (problem.startsWith("A different seed")) {
                    Log.line("[foxy] seed migrate: a different seed was saved meanwhile; nothing was changed")
                    SeedMigrationWindow.Outcome.Different
                } else {
                    SeedMigrationWindow.Outcome.Refused(problem)
                }
            }
        }
    }

    fun migrateReply(outcome: SeedMigrationWindow.Outcome): SeedReply = when (outcome) {
        SeedMigrationWindow.Outcome.Migrated -> SeedReply.answer(json(mapOf("migrated" to true)))
        SeedMigrationWindow.Outcome.Same -> SeedReply.answer(json(mapOf("migrated" to false, "same" to true)))
        SeedMigrationWindow.Outcome.Different -> SeedReply.answer(json(mapOf("migrated" to false, "different" to true)))
        is SeedMigrationWindow.Outcome.Refused -> SeedReply.refuse(outcome.why)
    }

    /**
     * seedMigrate {words}, checked → migrated, same or different. Only with no seed saved is anything written: files here
     * then are a seed's that is gone (an ERASE cut off after its delete), set aside before the write as seedCreate does,
     * so the words written never count on from them; their own seed takes them back when it returns (round 2, L4).
     *
     * `confirmWrite` is asked before words are written, and only then: the alert and the device owner that seedAdopt
     * asks (the bridge's; iOS SeedActions.migrate). Without it a script in the page, in the window and with no seed
     * saved, could make words it knew the wallet's seed (FOXY-HIGH-24). A no is "Nothing was changed.", which leaves
     * the window open. Written, the files are marked for the words and the seed's tag side is told, as seedCreate does.
     */
    fun migrate(phrase: String, env: SeedEnvironment, confirmWrite: () -> Boolean): SeedReply {
        var written: String? = null
        val outcome = decideMigration(phrase, env.migrationWindowOpen(), env.savedSeed()) { words ->
            if (!confirmWrite()) return@decideMigration MIGRATE_DECLINED
            if (env.counters.holdsAnything()) {
                try {
                    env.counters.moveAside()
                } catch (e: Exception) {
                    return@decideMigration problem(e)
                }
            }
            env.write(words).also { if (it == null) written = words }
        }
        written?.let { words ->
            env.step(STEP_WRITTEN)
            if (!markSeed(env, words)) Log.line("[foxy] seed migrate: saved; whose counters these are is written at the seed's first use")
            env.step(STEP_MARKED)
            changed(env, words)
        }
        if (outcome == SeedMigrationWindow.Outcome.Migrated) Log.line("[foxy] seed migrate: the page's old words are now the saved seed")
        if (SeedMigrationWindow.closes(outcome)) env.closeMigrationWindow("seedMigrate answered")
        return migrateReply(outcome)
    }

    // MARK: Counters

    fun countersImport(incoming: Map<String, Long>, env: SeedEnvironment): SeedReply = try {
        settleCounters(env)
        SeedReply.answer(countersReply(env.counters.importOnce(incoming, env.flags)))
    } catch (e: Exception) {
        SeedReply.refuse(problem(e))
    }

    /**
     * counterSnapshot {} → {"counters": {...}, "reach": {slot: end}}: the reach is how far a restore from typed words
     * read each slot (CounterStore.reach; iOS b19/money 78f609a6).
     */
    fun counterSnapshot(env: SeedEnvironment): SeedReply = try {
        settleCounters(env)
        val counters = env.counters.snapshot()
        val reach = env.counters.reachAll()
        SeedReply.answer(json(mapOf("counters" to counters, "reach" to reach)))
    } catch (e: Exception) {
        SeedReply.refuse(problem(e))
    }

    fun counterAdvance(request: AdvanceRequest, env: SeedEnvironment): SeedReply = try {
        settleCounters(env)
        val stored = env.counters.advance(request.keysetId, request.next)
        SeedReply.answer(json(mapOf("keysetId" to request.keysetId, "next" to stored)))
    } catch (e: Exception) {
        SeedReply.refuse(problem(e))
    }

    /** counterReserve {keysetId, count}: `next ..< next + count`, written before it is answered. */
    fun counterReserve(request: CounterRequest, env: SeedEnvironment): SeedReply = try {
        if (request.count <= 0) {
            // a peek: nothing moved, and nothing derived; the seed read only where its tag is not known
            settleCounters(env)
            val next = env.counters.reserve(request.keysetId, request.version, 0)
            SeedReply.answer(NUT13.reply(request.keysetId, next, emptyList()))
        } else {
            // the seed before the counters: without one, none are used up
            val seed = seedForCounters(env)
            val start = env.counters.reserve(request.keysetId, request.version, request.count)
            val pairs = NUT13.derive(seed, request.keysetId, start, request.count)
            SeedReply.answer(NUT13.reply(request.keysetId, start, pairs))
        }
    } catch (e: Exception) {
        SeedReply.refuse(problem(e))
    }

    /** counterReserveAt {keysetId, start, count}: exactly that range, checked before the seed is read. */
    fun counterReserveAt(request: CounterRequest, env: SeedEnvironment): SeedReply = try {
        val current = env.counters.next(request.keysetId)
        if (current > request.start) throw CounterStore.Failure.AlreadyIssued()
        if (CounterRules.reserveAt(current, request.start) != CounterRules.Move.ALLOWED) throw CounterStore.Failure.TooFarAhead()
        val seed = seedForCounters(env)
        env.counters.reserveAt(request.keysetId, request.version, request.start, request.count)
        val pairs = NUT13.derive(seed, request.keysetId, request.start, request.count)
        SeedReply.answer(NUT13.reply(request.keysetId, request.start, pairs))
    } catch (e: Exception) {
        SeedReply.refuse(problem(e))
    }

    // MARK: Restore

    /** restoreSecrets: counters unchanged; the saved seed only inside the restore window. */
    fun restoreSecrets(request: RestoreRequest, env: SeedEnvironment): SeedReply {
        val range = request.range
        return try {
            val seed = if (request.candidate != null) {
                env.candidates.serve(request.candidate, range.keysetId, range.start, range.count)
            } else {
                // as far as the counter, or as far as an adopted restore already read (CounterStore.reach)
                fun inside() = RestoreWindow.savedSeedAllowed(range.start, range.count,
                    maxOf(env.counters.next(range.keysetId), env.counters.reach(range.keysetId)))
                if (!inside()) throw Refusal("outside the restore window")
                // and again once the files are the seed's: another seed's counters and reach widen nothing
                val seed = seedForCounters(env)
                if (!inside()) throw Refusal("outside the restore window")
                seed
            }
            val pairs = NUT13.derive(seed, range.keysetId, range.start, range.count)
            // a candidate's seed widens nothing for the saved seed's counters (iOS c04e0180, B3-H8; audit 2026-11-23 AND-H5)
            if (request.candidate == null) env.counters.noteServed(range.keysetId, range.start + range.count)
            SeedReply.answer(NUT13.reply(range.keysetId, range.start, pairs))
        } catch (e: Exception) {
            SeedReply.refuse(problem(e))
        }
    }

    // MARK: The keys a payment request locks ecash to

    fun p2pkReserve(count: Int, env: SeedEnvironment, use: P2PK.Use = P2PK.Use.LOCK): SeedReply = try {
        /* `use`: a lock key's path or a quote key's (iOS Build 33), each from its own index (CounterStore.p2pkQuoteReserve:
         * the quote keys' has no pace and no 20,000); the answer says which */
        val quote = use == P2PK.Use.QUOTE
        if (count <= 0) {
            // a peek, settled as counterReserve's is
            settleCounters(env)
            val next = if (quote) env.counters.p2pkQuoteReserve(0) else env.counters.p2pkReserve(0)
            SeedReply.answer(P2PK.pubkeysReply(next, next, emptyList(), use))
        } else {
            // the seed before the index: without one, no index is used up
            val seed = seedForCounters(env)
            val start = if (quote) env.counters.p2pkQuoteReserve(count) else env.counters.p2pkReserve(count)
            val keys = P2PK.publicKeys(seed, start, count, use)
            SeedReply.answer(P2PK.pubkeysReply(start, start + count, keys, use))
        }
    } catch (e: Exception) {
        SeedReply.refuse(problem(e))
    }

    /** p2pkPubkeys: moving nothing, and not stopped by an index file that cannot be read. */
    fun p2pkPubkeys(range: P2PKRange, env: SeedEnvironment, use: P2PK.Use = P2PK.Use.LOCK): SeedReply = try {
        /* The saved seed, with the files made its own where they can be; a counter or index file that cannot be read must
         * not stop a walk that reads neither (STR-L1). A seed change resets what was served either way. */
        val seed = seedForWalk(env)
        val keys = P2PK.publicKeys(seed, range.start, range.count, use)
        // (each use's own index and its own served end: a quote walk opens no lock key)
        val quote = use == P2PK.Use.QUOTE
        val next = try {
            if (quote) env.counters.p2pkQuoteNext() else env.counters.p2pkNext()
        } catch (e: Exception) {
            0L
        }
        if (quote) env.counters.noteQuoteServed(range.start + range.count) else env.counters.noteP2PKServed(range.start + range.count)
        SeedReply.answer(P2PK.pubkeysReply(range.start, next, keys, use))
    } catch (e: Exception) {
        SeedReply.refuse(problem(e))
    }

    /** p2pkKey: the private half, inside the window; a scan's half of it needs no file. */
    fun p2pkKey(index: Long, env: SeedEnvironment, use: P2PK.Use = P2PK.Use.LOCK): SeedReply = try {
        // (a quote key's window is its own index's and its own walks', iOS Build 33)
        val quote = use == P2PK.Use.QUOTE
        fun served() = if (quote) env.counters.highestQuoteServed() else env.counters.highestP2PKServed()
        fun inside(): Boolean {
            if (P2PK.keyAllowed(index, 0, served())) return true
            val next = if (quote) env.counters.p2pkQuoteNext() else env.counters.p2pkNext()
            return P2PK.keyAllowed(index, next, served())
        }
        if (!inside()) throw Refusal("outside the lock-key window")
        /* Inside what a scan walked this session: the saved seed is enough, and a counter or index file that cannot be read
         * (or made the seed's) does not stop it (STR-L1). The walk was this seed's: a seed change clears what was served.
         * Otherwise the files are made the seed's first, as every use of them is. */
        val seed = if (index < served()) seedForWalk(env) else seedForCounters(env)
        // and again once the index is the seed's
        if (!inside()) throw Refusal("outside the lock-key window")
        val pair = P2PK.key(seed, index, use)
        /* A key asked for at an index a scan found is one this seed used: the index file moved past it, so the key is still
         * answered after a relaunch and no new request reuses it (iOS 22faadb6, STR-H5). Not written is not refused. */
        try {
            if (quote) env.counters.p2pkQuoteConfirm(index) else env.counters.p2pkConfirm(index)
        } catch (e: Exception) {
            Log.line("[foxy] ${if (quote) "quote" else "lock"} keys: the index was not moved past a key a scan found (${problem(e)})")
        }
        try {
            SeedReply.answer(P2PK.keyReply(pair, use))
        } finally {
            pair.wipe()
        }
    } catch (e: Exception) {
        SeedReply.refuse(problem(e))
    }

    // MARK: A card's owner key (SeedActions.swift:458-499)

    /**
     * cardOwnerKey {key} → {"pub"}: the owner PUBLIC key for the card whose
     * compressed public key is `key`, 65 bytes uncompressed as 130 lowercase hex
     * characters ([CardOwner]). The page gives it to the card at set-up, with
     * SET_OWNER. It depends on the seed and the key and nothing else, so no
     * counter moves and no window applies. Only the public half is answered.
     */
    fun cardOwnerKey(key: ByteArray, env: SeedEnvironment): SeedReply {
        // the bridge refuses this first; here too, so no caller reads the seed for a key that is not one
        if (!CardOwner.isCardKey(key)) return SeedReply.refuse("bad request")
        return try {
            val seed = readSavedSeed(env)
            val pub = CardOwner.publicKey(seed, key)
            SeedReply.answer(json(mapOf("pub" to Bytes.hex(pub))))
        } catch (e: Exception) {
            SeedReply.refuse(problem(e))
        }
    }

    /**
     * cardOwnerC {key, pinKey, pinSig} → {"envelope", "check"}, {key, c} → {"n"}, or {key, n} → {"c"}: the card's c from
     * these words (CardOwnerC.kt; SeedActions.swift `cardOwnerC`, Build 27). The first: s for the card, sealed to its PIN
     * key (whose signature by the card key was checked before this), and the sixteen bytes a claim ends with; s itself
     * is never answered. The second: which n from 1 the c the card gave back is, 0 where none. The third: the c of an n
     * (a phone restored from the words). No counter moves and no window applies.
     */
    fun cardOwnerC(request: CardOwnerC.CRequest, env: SeedEnvironment): SeedReply {
        if (!CardOwner.isCardKey(request.card)) return SeedReply.refuse("bad request")
        return try {
            val seed = readSavedSeed(env)
            val s = CardOwnerC.ownerS(seed, request.card)
            try {
                when (request) {
                    is CardOwnerC.CRequest.Seal -> {
                        val envelope = CardOwnerC.envelope(s, request.pinKey)
                        SeedReply.answer(json(mapOf("envelope" to Bytes.hex(envelope), "check" to Bytes.hex(CardOwnerC.cCheck(s)))))
                    }
                    is CardOwnerC.CRequest.Find -> SeedReply.answer(json(mapOf("n" to (CardOwnerC.cNumber(s, request.c) ?: 0L))))
                    is CardOwnerC.CRequest.Derive -> SeedReply.answer(json(mapOf("c" to Bytes.hex(CardOwnerC.ownerC(s, request.n)))))
                }
            } finally {
                Bytes.wipe(s)
            }
        } catch (e: Exception) {
            SeedReply.refuse(problem(e))
        }
    }

    /**
     * cardOwnerSign {key, label, nonce, value} → {"sig"}: the owner key's
     * signature, DER as lowercase hex, over "CashuCard/" and the label, the nonce
     * and the value. The label is one of six and the value has the shape that
     * label takes; anything else is refused before the seed is read, so the page
     * cannot have the key sign LOCK_CARD, a time, or anything else it invents.
     *
     * Which requests need the keeper's yes first is the bridge's (CardOwnerGate).
     * A new owner key must be a point on P-256. A record (set-card) is signed only
     * when the key its money goes back to is this phone's own: the lock key this
     * seed derives at the index the request names (P2PK), an index inside the lock keys the wallet walks
     * (P2PK.LAST_SCANNED). Any other key, none, or
     * no index is [CardOwner.DECLINED] (SeedActions.swift `cardOwnerSign`, Build 26).
     */
    fun cardOwnerSign(request: CardOwner.SignRequest, env: SeedEnvironment): SeedReply {
        // the bridge checks every shape first; here too, so a request built another way reads no seed
        if (!request.isWellFormed) return SeedReply.refuse("bad request")
        if (request.label == CardOwner.Label.SET_OWNER && !CardOwner.isOwnerKey(request.value)) return SeedReply.refuse("bad request")
        // a record is signed only when the key its money goes back to is this phone's own (SeedActions.swift `cardOwnerSign`)
        if (request.label == CardOwner.Label.SET_CARD && request.refundIndex == null) return SeedReply.refuse(CardOwner.DECLINED)
        // a refund key past the lock keys the wallet walks (P2PK.LAST_SCANNED) is one it would never find again
        val walked = request.refundIndex
        if (request.label == CardOwner.Label.SET_CARD && walked != null && walked >= P2PK.LAST_SCANNED) return SeedReply.refuse(CardOwner.DECLINED)
        return try {
            val seed = readSavedSeed(env)
            val index = request.refundIndex
            if (request.label == CardOwner.Label.SET_CARD && index != null) {
                val mine = P2PK.publicKeys(seed, index, 1).firstOrNull()
                if (mine == null || !request.value.copyOfRange(1, 34).contentEquals(mine)) {
                    Log.line("[foxy] card: a record whose refund key is not this phone's was not signed")
                    return SeedReply.refuse(CardOwner.DECLINED)
                }
            }
            val sig = CardOwner.signature(request, seed)
            SeedReply.answer(json(mapOf("sig" to Bytes.hex(sig))))
        } catch (e: Exception) {
            SeedReply.refuse(problem(e))
        }
    }

    // MARK: The Ecash ID (CashuID, NativeSeedBridge.swift's ID actions)

    /** What the page is told when a secret is not locked to this ID's blinding (iOS's words). */
    const val NOT_LOCKED = "That ecash is not locked to this Ecash ID."
    const val NOT_A_PAYMENT = "That is not a payment to this Ecash ID."

    /** cashuIdSign's request, checked (SeedBridge.cashuIdSignCheck): the pieces, and which ID they were paid to. */
    class CashuIdSignRequest(val pieces: List<CashuID.Piece>, val index: Long = 0)

    /** cashuIdSignUnblinded's request: the secrets alone, and the ID. */
    class CashuIdSignUnblindedRequest(val secrets: List<String>, val index: Long = 0)

    /** cashuIdTag's request: the other ID, the E the tag is bound to, and which of this phone's IDs makes it. */
    class CashuIdTagRequest(val peer: ByteArray, val e: ByteArray, val index: Long = 0)

    /** cashuIdEphemeral's request: the receiver's ID, the payment's index (below 2^32) and its locktime. */
    class CashuIdEphemeralRequest(val id: ByteArray, val index: Long, val locktime: Long)

    private fun idIndexFits(index: Long) = index >= 0 && index < CashuID.INDEX_LIMIT

    /**
     * cashuIdPublic {index} → {"id", "nostr", "sig", "recovery"}: ID `index`'s public
     * key, its delivery key's x-only public key, the ID key's signature binding the
     * two, and the recovery key's x-only public key. No counter moves; nothing
     * private is answered.
     */
    fun cashuIdPublic(env: SeedEnvironment, index: Long = 0): SeedReply {
        if (!idIndexFits(index)) return SeedReply.refuse("bad request")
        return try {
            SeedReply.answer(CashuID.publicReply(CashuID.publicKeys(readSavedSeed(env), index)))
        } catch (e: Exception) {
            SeedReply.refuse(problem(e))
        }
    }

    /**
     * cashuIdSign {pieces: [{secret, e}]} → {"sigs"}: signatures by each piece's
     * one-time key, over secrets whose lock key is this ID blinded by that piece's
     * E and nothing else. The key itself is never answered.
     */
    fun cashuIdSign(pieces: List<CashuID.Piece>, index: Long, env: SeedEnvironment): SeedReply {
        if (pieces.isEmpty() || pieces.size > CashuID.MOST_SECRETS || !idIndexFits(index) ||
            !pieces.all { CashuID.isPoint(it.e) && CashuID.lockOf(it.secret) != null }) return SeedReply.refuse("bad request")
        return try {
            SeedReply.answer(CashuID.signReply(CashuID.sign(readSavedSeed(env), pieces, index)))
        } catch (e: Exception) {
            SeedReply.refuse(problem(e))
        }
    }

    /**
     * cashuIdSignUnblinded {secrets} → {"sigs"}: signatures by the ID key itself,
     * over secrets locked to the ID as it is, for the one delivery the receiver
     * chose to take anyway. Logged every time it signs; the key is never answered.
     */
    fun cashuIdSignUnblinded(secrets: List<String>, index: Long, env: SeedEnvironment): SeedReply {
        if (secrets.isEmpty() || secrets.size > CashuID.MOST_SECRETS || !idIndexFits(index) ||
            !secrets.all { CashuID.lockOf(it) != null }) return SeedReply.refuse("bad request")
        return try {
            val sigs = CashuID.signUnblinded(readSavedSeed(env), secrets, index)
            Log.line("[foxy] ecash id: the ID key of ID $index itself signed ${sigs.size} piece(s) of one delivery paid to it unblinded, on the receiver's TAKE IT ANYWAY")
            SeedReply.answer(CashuID.signReply(sigs))
        } catch (e: Exception) {
            SeedReply.refuse(problem(e))
        }
    }

    /** cashuIdTag {peer, e} → {"tag"}: the payer's name on a delivery, proved; the same on both sides. */
    fun cashuIdTag(peer: ByteArray, e: ByteArray, index: Long, env: SeedEnvironment): SeedReply {
        if (!CashuID.isPoint(peer) || !CashuID.isPoint(e) || !idIndexFits(index)) return SeedReply.refuse("bad request")
        return try {
            SeedReply.answer(CashuID.tagReply(CashuID.tag(readSavedSeed(env), peer, e, index)))
        } catch (x: Exception) {
            SeedReply.refuse(problem(x))
        }
    }

    /** cashuIdEphemeral {to, index, locktime} → {"base"}: what one payment's throwaway keys come from; the paying key is never answered. */
    fun cashuIdEphemeral(id: ByteArray, index: Long, locktime: Long, env: SeedEnvironment): SeedReply {
        if (!CashuID.isPoint(id) || index < 0 || index > 0xFFFF_FFFFL || locktime < 0) return SeedReply.refuse("bad request")
        return try {
            SeedReply.answer(CashuID.baseReply(CashuID.payBase(readSavedSeed(env), id, index, locktime)))
        } catch (e: Exception) {
            SeedReply.refuse(problem(e))
        }
    }

    /**
     * The delivery keys of the IDs at `indexes`, in that order, the seed read once:
     * for the inbox that listens on all of them, and for nothing else. Native only:
     * no action answers them. The caller wipes them.
     */
    fun cashuIdDeliverySecrets(env: SeedEnvironment, indexes: List<Long>): List<ByteArray> {
        val seed = readSavedSeed(env)
        val out = ArrayList<ByteArray>()
        try {
            for (index in indexes) out.add(CashuID.secret(seed, CashuID.deliveryPath(index)))
        } catch (e: Exception) {
            out.forEach { Bytes.wipe(it) }
            throw e
        }
        return out
    }

    /** The recovery key's private half, for the inbox that reads this phone's own copies back. Native only. The caller wipes it. */
    fun cashuIdRecoverySecret(env: SeedEnvironment): ByteArray = CashuID.secret(readSavedSeed(env), CashuID.RECOVERY_PATH)

    // MARK: Adopting typed words, and wiping (P3)

    /**
     * seedAdopt {candidate} → {"adopted": false, "same": true} for the saved
     * seed's words; otherwise, where a different seed is saved,
     * `confirmReplace` (the Replace alert, then the device owner), then
     * {"adopted": true} or "Nothing was changed." (SeedActions.swift:517-563).
     *
     * Either way each counter is raised to at least 1000 short of the end the
     * typed words were served for its keyset (review M2): the end of the last
     * batch of a scan that held a signature. The candidate is kept, so scans
     * still running with it can finish (M6).
     *
     * `counters`, where the page sends them: the counters its scans proved, which are raised to instead, each no
     * further than its keyset was served ([RestoreWindow.adoptedCounters] with `proved`, iOS b19/money, review R6).
     *
     * `reach`, where the page sends it: how far its walks proved each keyset is the mint's own. Only that raises the
     * reach ([CounterStore.raiseReach]), each no further than its slot was served: a mint's made-up answers pushed the
     * served end to 20,000, and the saved seed then handed out secrets that far (review X1).
     */
    fun adopt(
        candidate: String,
        env: SeedEnvironment,
        counters: Map<String, Long>? = null,
        reach: Map<String, Long>? = null,
        confirmReplace: () -> Boolean,
    ): SeedReply {
        val words = env.candidates.phrase(candidate) ?: return SeedReply.refuse("unknown candidate")
        val typed = try {
            env.candidates.seed(candidate)
        } catch (e: SeedCandidates.Failure) {
            return SeedReply.refuse("unknown candidate")
        }
        val ends = env.candidates.servedEnds(candidate)
        val reachTo = RestoreWindow.adoptedCounters(ends, reach ?: emptyMap())
        val served = if (counters != null) RestoreWindow.adoptedCounters(ends, counters) else RestoreWindow.adoptedCounters(ends)
        val savedNow = env.savedSeed()
        when (val saved = savedNow) {
            /* The seed behind a screen lock that was taken off (AND-H6) can never be read again here: the typed words may
             * go over it, after the Replace dialog and the device owner, as over a different seed. Its counters, named for
             * a seed this phone cannot read, are set aside after the write as another seed's are. */
            SeedVault.SecretsSeed.Failed -> if (!env.seedLockRemoved()) return SeedReply.refuse("the seed could not be read")
            is SeedVault.SecretsSeed.Found -> if (saved.seed.sameBytes(typed)) {
                try {
                    env.counters.belongTo(saved.seed)
                    env.counters.raise(served)
                } catch (e: Exception) {
                    return SeedReply.refuse(problem(e))
                }
                env.counters.raiseReach(reachTo)
                /* words the person typed on the phone's own restore screen (only seedEnter makes a candidate): a restore the
                 * phone started, so for a while a walk's find may move the lock index far (B4-H13, the keeper 2026-12-02, 6b).
                 * Only at the candidate's first adoption: the candidate is kept after it, and adopting it again must not
                 * reopen the hour (iOS review b30/security L1). */
                if (env.candidates.firstAdoption(candidate)) env.counters.restoreStarted()
                return SeedReply.answer(json(mapOf("adopted" to false, "same" to true)))
            } else {
                /* The files named for the seed saved now, and the record brought up to them as they are, before it is
                 * replaced: cut off after the write, the next use of the new seed finds them another seed's, unchanged
                 * since, and sets them aside (docs/SEED-ADOPT-ORDER.md). An older build's files, named by nothing, would
                 * otherwise be taken as the new seed's, and so would the file a write cut off between its record and its
                 * rename left. */
                try {
                    env.counters.belongTo(saved.seed)
                } catch (e: Exception) {
                    return SeedReply.refuse(problem(e))
                }
            }
            SeedVault.SecretsSeed.Absent -> {}
        }
        env.step(STEP_SEED_CHECKED)
        /* The reach is moved out of the way before the write, after the person's yes (review 2026-11-20 F): one that can
         * go neither way refuses the adoption with nothing changed, and one out of the way cannot stop the set-aside. A
         * write that does not happen puts it back. */
        var parkFailed = false
        fun park(): Boolean = try {
            env.counters.parkReach()
            true
        } catch (e: Exception) {
            parkFailed = true
            false
        }
        if (savedNow is SeedVault.SecretsSeed.Absent && env.counters.holdsAnything()) {
            /* No seed saved: whatever is here is a seed's that is gone (an ERASE cut off after its delete), set aside
             * before the write, as seedCreate does, so nothing of it can be taken for the words written. */
            try {
                env.counters.moveAside()
            } catch (e: Exception) {
                return SeedReply.refuse(problem(e))
            }
        }
        // SeedVault.write asks only when a different seed is saved; a page script can ask for this, not answer it
        var declined = false
        val written = env.writeReplacing(words, candidate) {
            val yes = confirmReplace()
            declined = !yes
            yes && park()
        }
        if (parkFailed) return SeedReply.refuse(CounterStore.Failure.Unwritable().text)
        if (declined) {
            env.counters.unparkReach()
            return SeedReply.refuse("Nothing was changed.")
        }
        if (written != null) {
            env.counters.unparkReach()
            /* The vault, read again after a problem, would not say what it holds (SeedVault.UNKNOWN_OUTCOME): taken as
             * written, so the page keeps what it holds as the old seed's (round 3, H1-bis). The counter files stay named
             * for the seed saved before: whichever seed is there at its next use sets them aside or takes them back. */
            if (written.startsWith(SeedVault.UNKNOWN_OUTCOME)) {
                Log.line("[foxy] seed: typed words may have been written; the vault would not say")
                // the new seed is likely written: the old one's card viewing keys go as on success (H14; iOS Build 32, L9).
                // A card's keys are learned again at its next tap.
                env.forgetCardViews()
                env.forgetRequestKeys()
                return SeedReply.refuse("$REPLACED_UNCHECKED (${written.removePrefix(SeedVault.UNKNOWN_OUTCOME)})")
            }
            return SeedReply.refuse(written)
        }
        env.step(STEP_WRITTEN)
        env.seedChanged?.invoke(typed)
        env.closeMigrationWindow("typed words were adopted")
        /* The old seed's counters must not count on under the new one. Set aside is how they go; when that fails they
         * are deleted instead, counter file and lock-key index both (SeedActions.swift `adopt`). Left where they were,
         * the new seed's next ecash took the old seed's high counters, and a restore from the new words, which scans from
         * zero, never reached them. Only when they can be neither set aside nor deleted is this refused, and then
         * nothing more is done with them. */
        var deleted = false
        try {
            env.setCountersAside(env.counters)
        } catch (e: Exception) {
            if (!env.counters.discard()) {
                Log.line("[foxy] seed: replaced by typed words; the old counters could be neither set aside nor deleted")
                return SeedReply.refuse("the seed was replaced, but its old counters could be neither set aside nor deleted")
            }
            deleted = true
        }
        env.step(STEP_SET_ASIDE)
        // only now named for the new seed: from here the files count for it
        val tag = SeedTag.of(typed)
        try {
            env.counters.markSeed(tag ?: throw CounterStore.Failure.Unwritable())
        } catch (e: Exception) {
            return SeedReply.refuse("the seed was replaced, but its counters could not be raised")
        }
        env.step(STEP_MARKED)
        try {
            env.counters.raise(served)
        } catch (e: Exception) {
            return SeedReply.refuse("the seed was replaced, but its counters could not be raised")
        }
        env.step(STEP_RAISED)
        env.counters.raiseReach(reachTo)
        if (env.candidates.firstAdoption(candidate)) env.counters.restoreStarted()
        env.step(STEP_REACHED)
        Log.line(
            if (deleted) "[foxy] seed: replaced by typed words; the old counters could not be set aside, so they were deleted, and the new ones raised to what was served"
            else "[foxy] seed: replaced by typed words; the old counters set aside, the new ones raised to what was served"
        )
        return SeedReply.answer(json(mapOf("adopted" to true)))
    }

    /** seedCandidateForget {candidate} → {"forgotten": true}, known or not. */
    fun candidateForget(candidate: String, env: SeedEnvironment): SeedReply {
        env.candidates.forget(candidate)
        return SeedReply.answer(json(mapOf("forgotten" to true)))
    }

    /**
     * seedWipe, after both yeses: the seed deleted and checked gone, then its
     * counters set aside, every candidate dropped and a new seed made, in that
     * order (SeedActions.swift:586-600). A seed that would not go stops it
     * before anything else moves.
     */
    fun wipe(env: SeedEnvironment): SeedReply {
        /* The files settled for the saved seed first, as seedAdopt does before its write (round 2, M2): a record not as
         * the files are (a write cut off between its record and its rename, or an older build's write) left them named
         * `unknown` by the set-aside below, and the seed, restored later, never had them back. Only with the
         * seed's tag known without a prompt (StoreSeedTag.current): an ERASE asks for the biometric or the screen lock
         * once, and reading the seed here would ask again (round 3, L-b). And never a refusal (round 3, L-a): a tag not
         * known, a record that cannot be written, a file that cannot be read, a full disk: logged, and the ERASE goes
         * on. The set-aside then names what it cannot vouch for `unknown`, which loses no money. */
        val tag = env.currentTag()
        if (tag != null && CounterStore.isTag(tag)) {
            try {
                env.counters.belongTo(tag)
            } catch (e: Exception) {
                Log.line("[foxy] seed: wiping; the counters not settled first (${problem(e)})")
            }
        } else {
            Log.line("[foxy] seed: wiping; the counters not settled first (the seed's tag is not known without asking)")
        }
        env.step(STEP_SETTLED)
        if (!env.delete()) return SeedReply.refuse("the seed could not be deleted")
        env.step(STEP_DELETED)
        changed(env, null)
        env.candidates.forgetAll()
        env.resetProtection()
        try {
            env.counters.moveAside()
        } catch (e: Exception) {
            return SeedReply.refuse("the seed was deleted, but its counters could not be set aside")
        }
        val made = create(env)
        made.error?.let { return SeedReply.refuse("the seed was deleted, but a new one was not made: $it") }
        return SeedReply.answer(json(mapOf("wiped" to true, "created" to true)))
    }

    // MARK: What stands in front of the seed (P3)

    /** seedProtection {} → {"mode": "device"|"none", "passcode": true|false}. Asks the person for nothing. */
    fun protection(env: SeedEnvironment): SeedReply =
        SeedReply.answer(json(mapOf("mode" to env.protection(), "passcode" to env.passcodeSet())))

    /** seedProtect {mode}, checked → {"mode": …}: the SECURE FOXY card's answer. */
    fun setProtection(env: SeedEnvironment, mode: String): SeedReply {
        env.setProtection(mode)?.let { return SeedReply.refuse(it) }
        return SeedReply.answer(json(mapOf("mode" to env.protection())))
    }
}
