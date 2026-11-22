package io.islandbitcoin.foxy.flashcard

import io.islandbitcoin.foxy.debug.Log
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * A card sheet's one line (flashcard/SheetClock.kt, Foxy/Flashcard/SheetClock.swift at iOS 94ad8e11), and where
 * NfcCardLink marks its moments on Android: reader mode on (shown), reader mode's callback (the card felt), each IsoDep
 * answer, the page's cardEnd (the tick) and Foxy's sheet off the screen (gone). A release build writes nothing.
 */
class SheetClockTest {
    private val ms = 1_000_000L

    @After
    fun quiet() {
        Log.console = null
    }

    @Test
    fun theLineSaysEachStretchInMilliseconds() {
        val c = SheetClock { 0L }
        c.open(at = 1_000 * ms)
        c.becameShown(at = 1_412 * ms)
        c.becameShown(at = 1_900 * ms)
        c.cardFelt(at = 3_242 * ms)
        c.cardFelt(at = 3_500 * ms)
        c.answered(at = 4_000 * ms)
        c.answered(at = 5_192 * ms)
        c.lookedAgain()
        c.closing("ok", at = 5_346 * ms)
        c.closing("error", at = 6_000 * ms)
        assertEquals(
            "[foxy] card sheet: shown 412 ms; card after 1830 ms; held 2104 ms (to its last answer 1950, then 154 to the tick); " +
                "gone 1220 ms after the tick; 2 commands; looked again 1; ended ok",
            c.line(gone = 6_566 * ms),
        )
    }

    @Test
    fun aSheetWithNoCardAndNoTickSaysWhy() {
        val c = SheetClock { 0L }
        c.open(at = 10 * ms)
        assertEquals("[foxy] card sheet: never shown; no card; 0 commands; looked again 0; ended by Android", c.line(gone = 20 * ms))
        c.becameShown(at = 12 * ms)
        assertEquals("[foxy] card sheet: shown 2 ms; no card; 0 commands; looked again 0; ended nobody held a card up",
            c.line(gone = 20 * ms, why = "nobody held a card up"))
    }

    @Test
    fun aCardHeldWithNoTickIsHeldToTheSheetGoing() {
        val c = SheetClock { 0L }
        c.open(at = 10 * ms)
        c.becameShown(at = 10 * ms)
        c.cardFelt(at = 110 * ms)
        c.answered(at = 150 * ms)
        assertEquals("[foxy] card sheet: shown 0 ms; card after 100 ms; held 300 ms; 1 commands; looked again 0; ended cancelled on the sheet",
            c.line(gone = 410 * ms, why = "cancelled on the sheet"))
    }

    @Test
    fun openingAgainForgetsTheLastSheet() {
        val c = SheetClock { 0L }
        c.open(at = 1 * ms)
        c.cardFelt(at = 2 * ms)
        c.answered(at = 3 * ms)
        c.closing("ok", at = 4 * ms)
        c.open(at = 100 * ms)
        assertEquals(0L, c.felt)
        assertEquals(0, c.commands)
        assertEquals("", c.how)
        assertEquals(100 * ms, c.opened)
    }

    // ---- taken once (SheetClockTests.swift, iOS 09536b0b)

    private fun closedByThePage(): SheetClock {
        val c = SheetClock { 0L }
        c.open(at = 1_000 * ms)
        c.becameShown(at = 1_412 * ms)
        c.cardFelt(at = 3_242 * ms)
        c.answered(at = 4_000 * ms)
        c.answered(at = 5_192 * ms)
        c.closing("ok", at = 5_346 * ms)
        return c
    }

    @Test
    fun theLineIsTakenOnce() {
        val c = closedByThePage()
        assertEquals(
            "[foxy] card sheet: shown 412 ms; card after 1830 ms; held 2104 ms (to its last answer 1950, then 154 to the tick); " +
                "gone 1220 ms after the tick; 2 commands; looked again 0; ended ok",
            c.take(gone = 6_566 * ms),
        )
        // the fallback and a new sheet after it: nothing more
        assertEquals(null, c.take(gone = 7_000 * ms))
        assertEquals(null, c.take(why = "a new sheet opened", seen = false))
        assertEquals(0L, c.opened)
        assertEquals(null, SheetClock { 0L }.take())
    }

    @Test
    fun goneNotSeenHasNoGoneFigure() {
        val line = closedByThePage().take(gone = 11_346 * ms, seen = false) ?: ""
        assertTrue(line, line.contains("held 2104 ms"))
        assertTrue(line, line.contains("; gone not seen;"))
        assertFalse(line, line.contains("after the tick;"))
        assertTrue(line, line.endsWith("ended ok"))
    }

    @Test
    fun closingIsTheFirstWord() {
        val c = SheetClock { 0L }
        c.open(at = 1_000 * ms)
        c.closing("put away", at = 2_000 * ms)
        c.closing("ok", at = 3_000 * ms)
        assertTrue((c.take(gone = 3_500 * ms) ?: "").endsWith("ended put away"))
    }

    // ---- the moments on Android's link

    private class Main : CardMain {
        val posted = ArrayDeque<Runnable>()
        val waiting = ArrayList<Pair<Long, Runnable>>()
        override fun post(action: Runnable) {
            posted.add(action)
        }
        override fun later(ms: Long, action: Runnable): () -> Unit {
            val entry = ms to action
            waiting.add(entry)
            return { waiting.remove(entry) }
        }
        fun runLater(ms: Long) {
            waiting.filter { it.first == ms }.forEach { waiting.remove(it); it.second.run() }
        }
        fun drain() {
            while (posted.isNotEmpty()) posted.removeFirst().run()
        }
    }

    private class Radio : CardRadio {
        var looking: ((CardTag) -> Unit)? = null
        override fun available() = true
        override fun start(found: (CardTag) -> Unit): Boolean {
            looking = found
            return true
        }
        override fun stop() {
            looking = null
        }
    }

    private class Tag(val tick: () -> Unit) : CardTag {
        override val speaksCommands = true
        override fun connect() = tick()
        override fun transceive(apdu: ByteArray): ByteArray {
            tick()
            return byteArrayOf(0x90.toByte(), 0x00)
        }
        override fun close() {}
    }

    /** A sheet that goes only when told to, as Foxy's goes after its tick is held. */
    private class Sheet : CardSheet {
        var waiting: (() -> Unit)? = null
        override fun open(text: String, cancel: () -> Unit) {}
        override fun show(text: String) {}
        override fun finish(text: String) {}
        override fun fail(text: String) {}
        override fun dismiss() {}
        override fun whenGone(action: () -> Unit) {
            waiting = action
        }
        fun go() = waiting!!.invoke().also { waiting = null }
    }

    private fun session(clocked: Boolean, end: (NfcCardLink) -> Unit): Pair<List<String>, Sheet> {
        val lines = ArrayList<String>()
        Log.console = { lines.add(it) }
        var now = 1_000 * ms
        val tick = { now += 100 * ms }
        val main = Main()
        val radio = Radio()
        val sheet = Sheet()
        val link = NfcCardLink(radio, sheet, main, Executor { it.run() }, clocked = clocked, clockSource = { now })
        link.begin("Tap behind the phone.") {}
        tick()
        radio.looking!!.invoke(Tag(tick))
        main.drain()
        repeat(3) { link.send(byteArrayOf(0xB0.toByte(), 0x11, 0, 0)) { _, _ -> } ; main.drain() }
        tick()
        end(link)
        tick(); tick()
        sheet.waiting?.let { sheet.go() }
        return lines.filter { it.startsWith("[foxy] card sheet:") } to sheet
    }

    @Test
    fun theLinkWritesOneLineOnceTheSheetHasGone() {
        val (lines, _) = session(clocked = true) { it.end(null, "Done.") }
        // begun at 1000; shown at once (reader mode on); felt at 1100 (the callback, before connect's 100);
        // three answers, the last at 1500; the tick at 1600; gone at 1800
        assertEquals(
            listOf("[foxy] card sheet: shown 0 ms; card after 100 ms; held 500 ms (to its last answer 400, then 100 to the tick); " +
                "gone 200 ms after the tick; 3 commands; looked again 0; ended ok"),
            lines,
        )
    }

    @Test
    fun theLineWaitsForTheSheetToGo() {
        val lines = ArrayList<String>()
        Log.console = { lines.add(it) }
        val main = Main()
        val radio = Radio()
        val sheet = Sheet()
        val link = NfcCardLink(radio, sheet, main, Executor { it.run() }, clocked = true)
        link.begin("x") {}
        link.end("The card's PIN was wrong", null)
        assertFalse("not while the reason is still shown", lines.any { it.startsWith("[foxy] card sheet:") })
        sheet.go()
        val line = lines.single { it.startsWith("[foxy] card sheet:") }
        assertTrue(line, line.endsWith("ended error"))
    }

    @Test
    fun foxyPutAwayWhileTheSheetWaitedEndsPutAway() {
        val lines = ArrayList<String>()
        Log.console = { lines.add(it) }
        val sheet = Sheet()
        val link = NfcCardLink(Radio(), sheet, Main(), Executor { it.run() }, clocked = true)
        link.begin("x") {}
        link.putAway()
        sheet.go()
        val line = lines.single { it.startsWith("[foxy] card sheet:") }
        assertTrue(line, line.contains("; no card; gone "))
        assertTrue(line, line.endsWith(" ms after the tick; 0 commands; looked again 0; ended put away"))
    }

    @Test
    fun aReleaseBuildWritesNoLine() {
        val (lines, sheet) = session(clocked = false) { it.end(null, "Done.") }
        assertEquals(emptyList<String>(), lines)
        assertEquals("nothing waits for the sheet to go", null, sheet.waiting)
    }

    @Test
    fun aSheetThatNeverSaysItHasGoneIsWrittenGoneNotSeen() {
        val lines = ArrayList<String>()
        Log.console = { lines.add(it) }
        val main = Main()
        val sheet = Sheet()
        val link = NfcCardLink(Radio(), sheet, main, Executor { it.run() }, clocked = true)
        link.begin("x") {}
        link.end(null, "Done.")
        assertFalse(lines.any { it.startsWith("[foxy] card sheet:") })
        // Foxy's sheet thrown away before its hold ended: whenGone never comes
        main.runLater(NfcCardLink.KEPT_MS)
        val line = lines.single { it.startsWith("[foxy] card sheet:") }
        assertTrue(line, line.contains("; gone not seen;"))
        assertTrue(line, line.endsWith("ended ok"))
        assertTrue(lines.contains("[card] sheet: Foxy's sheet said nothing of its end in 6 s"))
        // and the sheet going after all writes nothing more
        sheet.go()
        assertEquals(1, lines.count { it.startsWith("[foxy] card sheet:") })
    }

    @Test
    fun theSheetGoingStopsTheFallback() {
        val lines = ArrayList<String>()
        Log.console = { lines.add(it) }
        val main = Main()
        val sheet = Sheet()
        val link = NfcCardLink(Radio(), sheet, main, Executor { it.run() }, clocked = true)
        link.begin("x") {}
        link.end(null, "Done.")
        sheet.go()
        assertTrue("the fallback is taken back", main.waiting.none { it.first == NfcCardLink.KEPT_MS })
        val line = lines.single { it.startsWith("[foxy] card sheet:") }
        assertFalse(line, line.contains("gone not seen"))
    }

    @Test
    fun aNewSheetOverAnUnendedOneWritesTheOldOneFirst() {
        val lines = ArrayList<String>()
        Log.console = { lines.add(it) }
        val link = NfcCardLink(Radio(), Sheet(), Main(), Executor { it.run() }, clocked = true)
        link.begin("x") {}
        link.begin("y") {}
        val line = lines.single { it.startsWith("[foxy] card sheet:") }
        assertTrue(line, line.endsWith("gone not seen; 0 commands; looked again 0; ended a new sheet opened"))
    }
}
