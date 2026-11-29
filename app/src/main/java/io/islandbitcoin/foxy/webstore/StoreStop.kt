package io.islandbitcoin.foxy.webstore

/**
 * The store's stop screen as the host runs it (Foxy/WebStore/StoreStop.swift):
 * which button it shows, what the button's read of the seed counts as, the
 * read before START EMPTY, and the page going away when a session is stopped.
 * The host gives the screen, the read and the page as plain calls ([Host]);
 * everything decided is here, where the JVM tests run it.
 */
class StoreStop(private val launch: StoreLaunch, private val host: Host) {

    /**
     * One read of the seed, with the person's approval. FOUND: the words came
     * back, and the seed's side has heard them (StoreSeedTag.seen). ABSENT: the
     * seed's storage answered that no seed is on the phone at all. FAILED: no
     * answer about the seed (a cancelled prompt, a refusal). A failed read is
     * never taken as "no seed".
     */
    enum class Read { FOUND, ABSENT, FAILED }

    /** What the host does when asked. Every call is made on the main thread. */
    interface Host {
        /**
         * The stop screen: its words, its one button (null: none), and what a tap
         * on the button does. START EMPTY is put behind the system's own
         * confirmation by the host before `tapped` runs.
         */
        fun show(words: String, button: String?, tapped: () -> Unit)
        /** One more line under the button: what the button could not do. */
        fun line(text: String)
        /** One read of the seed, off the main thread; the answer on the main thread. */
        fun readSeed(answer: (Read) -> Unit)
        /** The read answered that no seed is on the phone at all: the seed's side is told (StoreSeedTag.seenNone). */
        fun noSeed()
        /** The old store's spare stops following, before START EMPTY sets anything aside; `then` on the main thread. */
        fun markStale(then: () -> Unit)
        /** The page goes and the check page takes its place: a session stopped after the page loaded. */
        fun pageGone()
        /** The launch is run again. */
        fun again()
        /** Work that blocks (START EMPTY's new file), off the main thread; `then` on the main thread with its answer. */
        fun work(job: () -> Boolean, then: (Boolean) -> Unit)
    }

    companion object {
        const val CHECK_FAILED_LINE = "The words could not be read, so nothing was opened. If this phone has no screen lock, set one in Settings. Then tap CHECK."
        const val START_EMPTY_READ_FAILED_LINE = "The words could not be read, so nothing was changed. Tap START EMPTY to try again."
        const val START_EMPTY_FAILED_LINE = "START EMPTY could not be done now. Close Foxy and open it again: it is finished then."

        const val CHECK = "CHECK"
        const val START_EMPTY = "START EMPTY"
    }

    /** A session stopped by a seed read that is not the file's: the page goes, then the stop is shown. `current`: whether this launch is still the host's. */
    fun wire(current: () -> Boolean) {
        launch.sessionStopped = { words ->
            if (current()) {
                host.pageGone()
                show(words)
            }
        }
    }

    /** The stop screen, with the one button the launch names (StoreLaunch.stopButton). */
    fun show(words: String) {
        when (launch.stopButton) {
            CHECK -> host.show(words, CHECK) { check() }
            START_EMPTY -> host.show(words, START_EMPTY) { startEmpty() }
            else -> host.show(words, null) {}
        }
    }

    /**
     * CHECK: one approved read of the seed, then the launch again, which decides
     * with what was read. Where the read answers that no seed is on the phone at
     * all, the seed's side is told first. A read that failed decides nothing:
     * the line says why and what to do.
     */
    fun check() {
        host.readSeed { read ->
            when (read) {
                Read.FOUND -> host.again()
                Read.ABSENT -> { host.noSeed(); host.again() }
                Read.FAILED -> host.line(CHECK_FAILED_LINE)
            }
        }
    }

    /** START EMPTY, once the system's confirmation was given. The new file is born with the seed's tag, so where it is not known the seed is read once first. */
    fun startEmpty() {
        if (!launch.startEmptyNeedsRead) return go(noSeed = false)
        host.readSeed { read ->
            when {
                read == Read.ABSENT -> go(noSeed = true)
                !launch.startEmptyNeedsRead -> go(noSeed = false)
                else -> host.line(START_EMPTY_READ_FAILED_LINE)
            }
        }
    }

    private fun go(noSeed: Boolean) {
        // the old store holds the wallet left behind: it stops following first, so nothing makes a file from it later
        host.markStale {
            host.work({ launch.startEmpty(noSeed) }) { ok -> if (ok) host.again() else host.line(START_EMPTY_FAILED_LINE) }
        }
    }
}
