package io.islandbitcoin.foxy.flashcard

/**
 * How long a person held the card to the phone, and how long the phone's own sheet took around it
 * (Foxy/Flashcard/SheetClock.swift, iOS 94ad8e11, 2026-11-21).
 *
 * [CardTimes] measures each command the card answered. What the person feels is the sheet: how long it took to come
 * up, how long the card was in the field before the tick, how long the phone kept the card after its last answer, and
 * how long the sheet took to go once it was told to. One line a sheet, written as the sheet goes:
 *
 *   [foxy] card sheet: shown 3 ms; card after 1830 ms; held 2104 ms (to its last answer 1950, then 154 to the tick);
 *   gone 1220 ms after the tick; 23 commands; looked again 0; ended ok
 *
 * "held" is from the card first felt to the tick (or the "!"), the time a person must keep it there. "then N to the
 * tick" is the phone's own work after the card had said all it had to say. Timed with a monotonic clock (iOS: the
 * uptime clock); no command, answer, amount or key is in it. Only in a test build, as [CardTimes] is.
 *
 * Android's moments, against iOS's (NfcCardLink wires them):
 * - open: `begin`, before Foxy's sheet is drawn (iOS: `begin`, before the system's session starts).
 * - shown: reader mode on (`enableReaderMode` returned) with Foxy's own sheet already added over the page. iOS's is
 *   `tagReaderSessionDidBecomeActive`, the system sheet slid up; Android has no system sheet, so this is near 0 ms
 *   and says only how long reader mode took to switch on.
 * - card felt: reader mode's `onTagDiscovered` callback, on the radio's thread, for the card the link then connected
 *   (iOS: after `connect` answered; Android's moment is earlier by the IsoDep connect).
 * - last answer: each IsoDep `transceive` returned, on the thread that carried it.
 * - the tick: the page's `cardEnd` (ok or the "!"), or Foxy put away while the sheet waited.
 * - gone: Foxy's sheet off the screen, after its tick or reason is held ([CardSheetModel.FINISH_MS],
 *   [CardSheetModel.FAIL_MS]) or at once when dismissed. iOS's is `didInvalidateWithError`, the system sheet gone.
 *   A sheet ended under the page (Cancel, the minute's wait, no radio) has no tick: "ended" names why.
 *
 * The line is taken once ([take], iOS 09536b0b): whichever way the sheet ends (the page's tick or "!", Cancel, the
 * wait, Foxy put away, a new sheet over it, or a sheet that never says it has gone), the first to take it writes it and
 * the clock is empty after. "gone not seen" is a sheet whose going was never seen: Foxy's sheet thrown away with its
 * activity before its hold ended, so [CardSheet.whenGone] never came; NfcCardLink waits [NfcCardLink.KEPT_MS] for it.
 */
class SheetClock(private val clock: () -> Long = System::nanoTime) {
    var opened = 0L
        private set
    var shown = 0L
        private set
    var felt = 0L
        private set
    var lastAnswer = 0L
        private set
    var told = 0L
        private set
    var commands = 0
        private set
    var looks = 0
        private set
    var how = ""
        private set

    fun now(): Long = clock()

    fun open(at: Long = now()) {
        shown = 0; felt = 0; lastAnswer = 0; told = 0; commands = 0; looks = 0; how = ""
        opened = at
    }

    fun becameShown(at: Long = now()) {
        if (shown == 0L) shown = at
    }

    fun cardFelt(at: Long = now()) {
        if (felt == 0L) felt = at
    }

    fun answered(at: Long = now()) {
        lastAnswer = at
        commands++
    }

    fun lookedAgain() {
        looks++
    }

    /** The sheet told to close: `how` is "ok" (the tick), "error" (the "!") or "put away". */
    fun closing(how: String, at: Long = now()) {
        if (told == 0L) {
            told = at
            this.how = how
        }
    }

    /** The line, once: null when there is no sheet on the clock or its line has been taken. The clock is empty after. */
    fun take(gone: Long = now(), why: String? = null, seen: Boolean = true): String? {
        if (opened <= 0L) return null
        val out = line(gone, why, seen)
        open(at = 0L)
        return out
    }

    /**
     * The line, written when the sheet has gone (`gone`); `why` is the reason when the page did not close it. `seen`
     * false: the sheet's going was never seen, so there is no "gone" figure, only that it was not seen.
     */
    fun line(gone: Long = now(), why: String? = null, seen: Boolean = true): String {
        val parts = ArrayList<String>()
        parts.add(ms(opened, shown)?.let { "shown $it ms" } ?: "never shown")
        parts.add(ms(if (shown > 0) shown else opened, felt)?.let { "card after $it ms" } ?: "no card")
        if (felt > 0) {
            ms(felt, if (told > 0) told else gone)?.let { h ->
                var held = "held $h ms"
                if (told > 0) {
                    val a = ms(felt, lastAnswer)
                    val t = ms(lastAnswer, told)
                    if (a != null && t != null) held += " (to its last answer $a, then $t to the tick)"
                }
                parts.add(held)
            }
        }
        if (!seen) parts.add("gone not seen") else ms(told, gone)?.let { parts.add("gone $it ms after the tick") }
        parts.add("$commands commands")
        parts.add("looked again $looks")
        parts.add("ended " + if (told > 0) how else (why ?: "by Android"))
        return "[foxy] card sheet: " + parts.joinToString("; ")
    }

    private companion object {
        fun ms(from: Long, to: Long): Long? {
            if (from <= 0 || to < from) return null
            return Math.round((to - from) / 1e6)
        }
    }
}
