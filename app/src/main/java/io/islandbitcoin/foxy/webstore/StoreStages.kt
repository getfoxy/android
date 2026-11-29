package io.islandbitcoin.foxy.webstore

/**
 * The three stages of the move from the WebView's localStorage to the native
 * file, behind one constant, and every launch decision as a pure function of
 * what was found (Foxy/WebStore/StoreStages.swift).
 *
 * - **Build stage** ([BUILD]): how far this build may move a phone forward.
 * - **Reached** (`meta.reached` in the file): the stage a phone has got to.
 * - **Mode** of a launch: 3 if reached is 3, 2 if reached is 2, else 1.
 *
 * A phone never moves back. A build whose constant is lower than what the
 * phone has reached runs the phone's mode: all three modes are in every build.
 * Mode 1: the old store is the truth and the file a copy, compared at launch.
 * Mode 2: the file is the truth and the old store a spare. Mode 3: the file
 * alone, with the larger limit.
 */
object StoreStages {

    /** The one line the later builds change (the staged move; a native-only launch, [decideNativeOnly], reads none of it). */
    const val BUILD = 1

    /**
     * Whether this build's launch is native-only (iOS Build 27): the file is the wallet's only store from the first
     * launch, made by bringing every key of the WebView's old store into it in one write, and the old store is never
     * written again. The page of iOS ca41d6c9 knows no other: with the app's bridge and no store it refuses to start.
     */
    const val NATIVE_ONLY = true
    /** The last stage any build of this one knows. A file or a hint past it was written by a newer build. */
    const val LAST_STAGE = 3

    // the old store's own keys

    /** "This store is not the truth any more." Build 26 reads it as a newer schema and refuses every write. */
    const val TOMBSTONE_KEY = "foxy.schema"
    const val TOMBSTONE = "1000"
    /** The wallet's own schema number, moved aside when the tombstone is written. */
    const val SCHEMA_KEPT_KEY = "foxy.schema.kept"
    /** The wallet's reserve, moved under the kept name with the tombstone, so Build 26 finds none. */
    const val RESERVE_KEY = "foxy.store.reserve"
    const val RESERVE_KEPT_KEY = "foxy.store.reserve.kept"
    /** Whether the old store has followed every write since the hand-over. Five characters each. */
    const val FOLLOW_KEY = "foxy.follow"
    const val LIVE = "live "
    const val STALE = "stale"
    const val GONE = "gone "
    /** The keys the page object hides from the wallet. */
    val OWN_KEYS: Set<String> = setOf(SCHEMA_KEPT_KEY, RESERVE_KEPT_KEY, FOLLOW_KEY)

    const val UNREADABLE_BEFORE_MESSAGE = 3

    enum class FileState { MISSING, UNREADABLE, BAD, GOOD;
        val word: String get() = name.lowercase()
        companion object { fun of(word: String): FileState? = values().firstOrNull { it.word == word } }
    }

    /** The old store, as the check page's first read saw it. */
    data class Old(
        val tombstone: Boolean = false,
        val follow: String? = null,
        val schemaKept: Boolean = false,
        val reserveKept: Boolean = false,
        /**
         * `foxy.seed.v1` is there: words an older install kept in the page. The record of a move
         * (`foxy.seed.v1.toPhone`) is not words, and does not count.
         */
        val legacyWords: Boolean = false,
        /** It holds money or history (a pile, the log, words) under the wallet's own keys. */
        val money: Boolean = false,
        /** Nothing but the tombstone, the follow key and the check's mark is left. */
        val cleared: Boolean = false,
        /**
         * It holds money or history the file lacks: words, or a key of the wallet ([holdsMore]) whose value is not
         * the file's. Read only of a good file.
         */
        val holdsMore: Boolean = false,
    )

    data class Found(
        val build: Int,
        val file: FileState,
        /** The file's `meta.reached`: when good, and when a bad file's could still be read. */
        val reached: Int? = null,
        val old: Old = Old(),
        /** A launch of a new app process (never a reload of the page alone). */
        val newProcess: Boolean = true,
        /** Unreadable launches in a row, this one included. */
        val unreadableStreak: Int = 0,
        /** Recorded in the file: a new process once found the old store cleared (stage 3). */
        val oldCleared: Boolean = false,
        /** The comparison's answer: the stores were equal before the correction. null before it ran. */
        val equal: Boolean? = null,
        /** `FoxyStore/hint` beside the file, null when absent. */
        val hint: Int? = null,
        /** The phone was unlocked before the open and still at its end. */
        val unlocked: Boolean = true,
        /** "same", "different", "unknown" or "none" ([StoreSeedTag.against]). */
        val seedTag: String = "none",
        /** The file was made by the spare rule (`meta.fromSpare`). */
        val fileFromSpare: Boolean = false,
        /** The file was made by START EMPTY (`meta.startedEmpty`). */
        val startedEmpty: Boolean = false,
        /** The file carries a seed tag. */
        val fileTagged: Boolean = false,
        /** The file holds money or history: a pile with pieces in it, or the log ([holdsMoney]). */
        val fileMoney: Boolean = false,
        /** The wallet was erased (ERASE) since the last comparison: a file left holding money is not kept. */
        val erased: Boolean = false,
        /**
         * Native-only: the old store, read now, is not the store the file was brought in from (its print differs from
         * the file's `broughtFrom`) and holds money: an older build wrote it since.
         */
        val oldChanged: Boolean = false,
    )

    data class Plan(
        /** "go", "wait" (back to the lock screen: nothing decided), "cannotOpen", or "stop" ([stop] says why). */
        val open: String = "go",
        /**
         * "damaged", "twoWallets", "seedChanged", "seedUnknown", or "newer" (a newer build wrote the file or its
         * hint: no button, nothing changed).
         */
        val stop: String? = null,
        /** Rename the bad file aside first. */
        val setAside: Boolean = false,
        /** Start a new empty file (after the rename, never before). */
        val newFile: Boolean = false,
        /** The new file's reached, committed with it: 1 under the spare rule. */
        val newReached: Int = 0,
        /** A card for the person: "damagedSpare". */
        val card: String? = null,
        val mode: Int = 1,
        /** "today", "spare" or "none". */
        val check: String = "today",
        /** Read the old store, compare, report and correct the file. */
        val compare: Boolean = false,
        /** "none", "offer", "confirm", "reoffer" or "compareFirst". */
        val handover: String = "none",
        /** "none", "advance" (commit reached 3, then clear), "clear". */
        val stage3: String = "none",
        val rewriteTombstone: Boolean = false,
        val spareStale: Boolean = false,
        val noteCleared: Boolean = false,
        /** Go on without the file this session: plain localStorage, no copy, the file untouched. */
        val noFile: Boolean = false,
        val rollback: Boolean = false,
        val forgetCleared: Boolean = false,
        /**
         * At stage 1: a good file that holds money while the old store holds none (the old store lost) is set
         * aside, kept and said, and a new file is filled from the old store. It is never corrected to empty.
         */
        val keptMoney: Boolean = false,
        /**
         * Native-only: the new file is filled with every key the old store holds, in the one write that gives it
         * reached 3 (the bring-in). The old store is not written.
         */
        val bringIn: Boolean = false,
        /** Native-only: a good file at reached 2 (a test build's) is given reached 3, and nothing else changes. */
        val commitReached: Int? = null,
    )

    fun mode(reached: Int): Int = if (reached >= 3) 3 else if (reached == 2) 2 else 1

    /** What the old store's keys say a phone had reached, when the file cannot say. */
    fun reachedFromOld(old: Old): Int {
        if (!old.tombstone || old.follow == null) return 0
        return if (old.follow == GONE) 3 else 2
    }

    /** Keys whose value says nothing of money or history: a difference in them is never something the file lacks. */
    val NEVER_MORE: Set<String> = setOf(RESERVE_KEY, "foxy.price.last", "foxy.price.line", "foxy.intro.seen", "foxy.intro.day",
        "foxy.mint.health")

    /**
     * Whether the old store holds money or history the file lacks: words, or a key of the wallet with a value (not
     * empty) that is not the file's. `fileSums` are the file's sums by key ([NativeStore.sums]).
     */
    fun holdsMore(old: List<Pair<String, String>>, legacyWords: Boolean, fileSums: Map<String, ByteArray>): Boolean {
        if (legacyWords) return true
        for ((k, v) in old) {
            if (OldStore.walletName(k) == null || k in NEVER_MORE || k in NativeStore.NEVER_COPIED || v in OldStore.EMPTY_VALUES) continue
            val kb = StoreText.keyBytes(k) ?: continue
            val fs = fileSums[k]
            if (fs == null || !fs.contentEquals(StoreText.sum(kb, StoreText.encode(v)))) return true
        }
        return false
    }

    /** Whether rows hold money or history: a pile, the log, or words, with a value that is not empty. */
    fun holdsMoney(rows: List<Pair<String, String>>): Boolean =
        rows.any { OldStore.isMoney(it.first) && it.second !in OldStore.EMPTY_VALUES }

    /**
     * Every launch decision of a native-only build (iOS Build 27's file alone, with Android's bring-in). Mode 3 or
     * nothing: there is no session without the file, since the page refuses to start without its store.
     *  - a file that cannot be read now: wait, and after [UNREADABLE_BEFORE_MESSAGE] launches in a row the message;
     *  - a file or hint a newer build wrote: the stop, nothing changed;
     *  - no file, the hint saying none was ever the wallet: a new file, the old store brought in whole (`bringIn`),
     *    unless the old store still holds words an older install kept in the page (stop `oldWords`: a bring-in would
     *    leave them behind);
     *  - no file where one was the wallet (hint 2 or more), a damaged one at reached 2 or 3 or whose stage cannot be read,
     *    or a good one that says less than the hint (reached 0 or 1, hint 2 or 3): the stop (`damaged`, START EMPTY its
     *    one button), never a bring-in over a wallet that moved on;
     *  - a copy from a build before (a good one at reached 0 or 1 with no hint of 2 or more; a damaged one whose stage is
     *    read as 0 or 1 with no hint at all): set aside, and a new file brought in from the old store, which was the
     *    wallet's truth then;
     *  - a good file at reached 2 or 3: the wallet, held to its seed tag (`seedChanged`, `seedUnknown` as in the staged
     *    rule), and stopped (`twoWallets`) when the old store was written after it was brought in ([Found.oldChanged]:
     *    an older build ran on this phone since); reached 2 is given 3.
     */
    fun decideNativeOnly(f: Found): Plan {
        if (f.file == FileState.UNREADABLE) {
            return Plan(open = if (f.unreadableStreak >= UNREADABLE_BEFORE_MESSAGE) "cannotOpen" else "wait")
        }
        if ((f.reached ?: 0) > LAST_STAGE || (f.hint ?: 0) > LAST_STAGE) return Plan(open = "stop", stop = "newer")
        val hint = f.hint ?: 0
        val bringIn = Plan(newFile = true, bringIn = true, mode = 3, check = "none")
        return when (f.file) {
            FileState.MISSING -> when {
                hint >= 2 -> Plan(open = "stop", stop = "damaged")
                f.old.legacyWords -> Plan(open = "stop", stop = "oldWords")
                else -> bringIn
            }
            /* iOS StoreStages.swift `decide` (red team N2, 2026-11-19): a damaged copy is set aside only when its stage is READ,
             * is 0 or 1, and no hint stands beside it; a damaged file whose stage cannot be read is the wallet's own (stop). */
            FileState.BAD -> {
                val reached = f.reached
                if (reached != null && reached <= 1 && f.hint == null && !f.old.legacyWords) bringIn.copy(setAside = true)
                else Plan(open = "stop", stop = "damaged")
            }
            else -> {
                val reached = f.reached ?: 0
                when {
                    /* a good file that says less than the hint (emptied, replaced, cut back by a restore, another app's file
                     * under the store's name) is not a new phone's: taken as damaged at the hint's stage, the stop (iOS) */
                    reached < 2 && hint >= 2 -> Plan(open = "stop", stop = "damaged")
                    reached <= 1 && hint < 2 && f.old.legacyWords -> Plan(open = "stop", stop = "oldWords")
                    reached <= 1 && hint < 2 -> bringIn.copy(setAside = true)
                    f.seedTag == "unknown" -> Plan(open = "stop", stop = "seedUnknown")
                    f.seedTag == "different" -> Plan(open = "stop", stop = "seedChanged")
                    f.oldChanged -> Plan(open = "stop", stop = "twoWallets")
                    else -> Plan(mode = 3, check = "none", commitReached = if (reached < 3) 3 else null)
                }
            }
        }
    }

    /**
     * The print of an old store as it was brought in: SHA-256 over every key and value, sorted, each followed by a zero
     * code unit. A later launch that reads another print knows an older build wrote the old store since.
     */
    fun oldPrint(items: List<Pair<String, String>>): String {
        val d = java.security.MessageDigest.getInstance("SHA-256")
        for ((k, v) in items.sortedWith(compareBy({ it.first }, { it.second }))) {
            // code unit by code unit, so a lone surrogate counts as itself
            for (c in k + "\u0000" + v + "\u0000") { d.update((c.code shr 8).toByte()); d.update(c.code.toByte()) }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    /** Every launch decision. */
    fun decide(found: Found): Plan {
        var f = found
        if (f.file == FileState.UNREADABLE) {
            // the second time, unlocked, on a phone whose truth is still the old store: Build 26 exactly, without the file
            if (f.unreadableStreak >= 2 && f.unlocked && !f.old.tombstone && (f.hint ?: 0) < 2) {
                return Plan(noFile = true, mode = 1, check = "today")
            }
            val fileMayBeTheTruth = f.old.tombstone || (f.hint ?: 0) >= 2
            return Plan(open = if (f.unreadableStreak >= UNREADABLE_BEFORE_MESSAGE && fileMayBeTheTruth) "cannotOpen" else "wait")
        }
        // a stage past the last this build knows: a newer build wrote it. Nothing is set aside or made, no button
        if ((f.reached ?: 0) > LAST_STAGE || (f.hint ?: 0) > LAST_STAGE) {
            return Plan(open = "stop", stop = "newer")
        }
        // a good file that says less than the phone has reached is not a new phone's: taken as a bad file of that stage
        if (f.file == FileState.GOOD && (f.reached ?: 0) <= 1) {
            val oldSaysMore = f.old.tombstone && (f.old.follow == STALE || f.old.follow == GONE)
            val hintSaysMore = (f.hint ?: 0) >= 2 && !f.fileFromSpare
            if (oldSaysMore || hintSaysMore) {
                f = f.copy(file = FileState.BAD, reached = maxOf(f.hint ?: 0, reachedFromOld(f.old)))
            }
        }
        var p = Plan()
        val reached: Int = when (f.file) {
            FileState.GOOD -> f.reached ?: 0
            FileState.BAD -> { p = p.copy(setAside = true); f.reached ?: maxOf(f.hint ?: 0, reachedFromOld(f.old)) }
            else -> maxOf(f.hint ?: 0, reachedFromOld(f.old))
        }

        if (f.file != FileState.GOOD) {
            return when {
                // the old store is the truth: a new file, filled by the correction
                reached <= 1 -> p.copy(newFile = true, mode = 1, compare = true)
                // the spare rule: an earlier copy, a card, and the hand-over again from the offered state
                reached == 2 && f.old.tombstone && f.old.follow == LIVE ->
                    p.copy(newFile = true, newReached = 1, card = "damagedSpare", mode = 1, compare = true)
                else -> p.copy(open = "stop", stop = "damaged")
            }
        }

        // a good file
        if (reached >= 2 && (f.seedTag == "unknown" || (f.seedTag == "none" && f.fileTagged && !f.old.tombstone && f.old.money))) {
            return p.copy(open = "stop", stop = "seedUnknown")
        }
        if (reached >= 2 && !f.old.tombstone && f.old.money && f.seedTag != "same") {
            return p.copy(open = "stop", stop = "twoWallets")
        }
        if (reached >= 2 && f.seedTag == "different") {
            return p.copy(open = "stop", stop = "seedChanged")
        }
        if (reached >= 2 && !f.old.tombstone) {
            /* An old store back without its tombstone that holds money or history the file lacks is never written
             * over: the tombstone written again would let the next launch make it the file's spare (removing the rest)
             * or clear it. The same seed does not make it a rollback: an older build's ERASE and the same words
             * restored there give the same seed, and the money that build took is in the old store alone. */
            if (f.old.holdsMore || (f.old.money && f.seedTag != "same")) {
                return p.copy(open = "stop", stop = "twoWallets")
            }
            // the same seed and nothing the file lacks: a rollback or a replaced old store, the file still the truth
            if (f.seedTag == "same") p = p.copy(rollback = f.old.money)
            p = p.copy(rewriteTombstone = true)
            if (reached == 2) p = p.copy(spareStale = true)
            if (reached >= 3 && f.oldCleared) p = p.copy(forgetCleared = true)
        }
        if (f.startedEmpty && reached >= 2 && f.old.tombstone && f.old.follow == LIVE) {
            // the old store holds the wallet START EMPTY left behind: never this file's spare
            p = p.copy(spareStale = true)
        }
        if (f.build >= 3 && reached == 2 && (f.old.tombstone || p.rewriteTombstone) && !p.spareStale) {
            return p.copy(stage3 = "advance", mode = 3, check = "spare")
        }
        p = p.copy(mode = mode(reached))
        return when (p.mode) {
            1 -> if (f.fileMoney && !f.old.money && !f.erased) {
                /* The old store is the truth and holds no money or history, while the file does: the old store was
                 * lost. The file is the one copy left, so it is kept, set aside, and a new file follows the old store,
                 * as the build before the store runs on it. ERASE empties both, so after it nothing is kept. */
                p.copy(check = "today", compare = true, setAside = true, newFile = true, keptMoney = true)
            } else {
                p.copy(check = "today", compare = true, handover = handover(f, reached))
            }
            2 -> p.copy(check = "spare")
            else -> if (f.oldCleared && !p.forgetCleared) {
                p.copy(check = "none")
            } else {
                var q = p.copy(check = "spare")
                if (f.old.tombstone && !f.old.cleared) q = q.copy(stage3 = "clear")
                else if (f.old.tombstone && f.old.cleared && f.newProcess) q = q.copy(noteCleared = true)
                q
            }
        }
    }

    private fun handover(f: Found, reached: Int): String {
        if (f.build < 2 || reached != 1) return "none"
        if (!f.old.tombstone) {
            if (f.old.legacyWords) return "none"
            val equal = f.equal ?: return "compareFirst"
            return if (equal) "offer" else "none"
        }
        // the tombstone is there: all three keys at the first read of a new process
        if (!f.old.schemaKept || f.old.follow == null) return "reoffer"
        if (!f.newProcess) return "none"
        val equal = f.equal ?: return "compareFirst"
        return if (equal) "confirm" else "none"
    }
}
