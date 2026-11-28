package io.islandbitcoin.foxy.flashcard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * The card session over the radio (flashcard/NfcCardLink.kt), as a state
 * machine with the radio, the card, the sheet and the main looper faked: the
 * rules of CardLink.swift's `NFCCardLink` (getfoxy/iOS 8df0bb1) with Android's
 * parts. What the page hears (`found`, `_card` stages), what the sheet shows,
 * when reader mode is on, and what is let go, for each way a session goes: a
 * card, no card, Cancel, the wait running out, the card leaving, the page
 * closing it, looking again, and Foxy put away.
 */
class NfcCardLinkTest {
    private class FakeMain : CardMain {
        val posted = ArrayDeque<Runnable>()
        val timers = ArrayList<Triple<Long, Runnable, BooleanArray>>()

        override fun post(action: Runnable) {
            posted.add(action)
        }

        override fun later(ms: Long, action: Runnable): () -> Unit {
            val cancelled = booleanArrayOf(false)
            timers.add(Triple(ms, action, cancelled))
            return { cancelled[0] = true }
        }

        fun drain() {
            while (posted.isNotEmpty()) posted.removeFirst().run()
        }

        /** The timers armed and not cancelled. */
        fun armed() = timers.filter { !it.third[0] }

        fun fire() {
            val due = armed()
            due.forEach { it.third[0] = true }
            due.forEach { it.second.run() }
            drain()
        }

        /** Only the timers armed for [ms]. */
        fun fire(ms: Long) {
            val due = armed().filter { it.first == ms }
            due.forEach { it.third[0] = true }
            due.forEach { it.second.run() }
            drain()
        }
    }

    private class FakeRadio : CardRadio {
        var nfc = true
        var refuses = false
        var looking: ((CardTag) -> Unit)? = null
        var starts = 0
        var stops = 0

        override fun available() = nfc
        override fun start(found: (CardTag) -> Unit): Boolean {
            if (refuses) return false
            starts++
            looking = found
            return true
        }

        override fun stop() {
            if (looking != null) stops++
            looking = null
        }

        fun hold(tag: CardTag) = looking!!.invoke(tag)
    }

    private class FakeTag(override val speaksCommands: Boolean = true, val connects: Boolean = true) : CardTag {
        var connected = false
        var closed = false
        val heard = ArrayList<String>()
        var answer: (ByteArray) -> ByteArray = { byteArrayOf(0x90.toByte(), 0x00) }

        override fun connect() {
            if (!connects) throw IOException("would not connect")
            connected = true
        }

        override fun transceive(apdu: ByteArray): ByteArray {
            if (closed) throw IOException("closed")
            heard.add(CardGate.hex(apdu))
            return answer(apdu)
        }

        override fun close() {
            closed = true
        }
    }

    private class FakeSheet : CardSheet {
        val said = ArrayList<String>()
        var cancel: (() -> Unit)? = null
        var up = false

        override fun open(text: String, cancel: () -> Unit) {
            up = true
            this.cancel = cancel
            said.add("open: $text")
        }

        override fun show(text: String) {
            said.add("show: $text")
        }

        override fun finish(text: String) {
            up = false
            said.add("finish: $text")
        }

        override fun fail(text: String) {
            up = false
            said.add("fail: $text")
        }

        override fun dismiss() {
            up = false
            said.add("dismiss")
        }
    }

    private val main = FakeMain()
    private val radio = FakeRadio()
    private val sheet = FakeSheet()
    /** The blocking work runs at once; its result reaches the main looper through a post, as on a phone. */
    private val link = NfcCardLink(radio, sheet, main, Executor { it.run() }, closer = Executor { it.run() })
    private val progress = ArrayList<String>()
    private var gone = 0
    private val found = ArrayList<CardLinkError?>()

    init {
        link.onProgress = { stage, text -> progress.add("$stage: $text") }
        link.onGone = { gone++ }
    }

    private fun begin(text: String = "Tap behind the phone.") {
        link.begin(text) { found.add(it) }
        main.drain()
    }

    private fun connected(): FakeTag {
        begin()
        val tag = FakeTag()
        radio.hold(tag)
        main.drain()
        return tag
    }

    @Test
    fun aPhoneWithNoNfcIsToldSoAndNoSheetGoesUp() {
        radio.nfc = false
        begin()
        assertEquals(listOf(CardLinkError.UNAVAILABLE), found)
        assertTrue("no sheet", sheet.said.isEmpty())
        assertEquals("no reader mode", 0, radio.starts)
        assertTrue("nothing pushed: the session never opened", progress.isEmpty())
    }

    @Test
    fun readerModeThatWillNotStartIsUnavailable() {
        radio.refuses = true
        begin()
        assertEquals(listOf(CardLinkError.UNAVAILABLE), found)
        assertEquals(listOf("open: Tap behind the phone.", "dismiss"), sheet.said)
        assertEquals(1, gone)
    }

    @Test
    fun aCardHeldUpIsConnectedAndThePageIsToldOnce() {
        begin("Hold your card")
        assertEquals(listOf("open: Hold your card"), sheet.said)
        assertEquals(1, radio.starts)
        assertEquals("the wait for a card is a minute", listOf(NfcCardLink.WAIT_MS), main.armed().map { it.first })
        assertTrue("nobody told yet", found.isEmpty())
        val tag = FakeTag()
        radio.hold(tag)
        main.drain()
        assertTrue(tag.connected)
        assertEquals(listOf<CardLinkError?>(null), found)
        assertEquals(listOf("connected: Reading the card"), progress)
        assertEquals("show: Reading the card", sheet.said.last())
        assertTrue("the wait is over", main.armed().isEmpty())
        assertTrue("the sheet stays up", sheet.up)
        // a second card while this one is in hand is let go, and nobody is told anything
        val other = FakeTag()
        radio.hold(other)
        main.drain()
        assertTrue(other.closed)
        assertFalse(other.connected)
        assertEquals(1, found.size)
    }

    @Test
    fun aCommandIsCarriedAndItsAnswerComesBack() {
        val tag = connected()
        tag.answer = { byteArrayOf(0x01, 0x14, 0x90.toByte(), 0x00) }
        var got: Pair<ByteArray?, CardLinkError?>? = null
        link.send(CardGate.bytes("00a404000bf04341534855434152440100")!!) { a, w -> got = a to w }
        main.drain()
        assertEquals(listOf("00a404000bf04341534855434152440100"), tag.heard)
        assertEquals("01149000", CardGate.hex(got!!.first!!))
        assertNull(got!!.second)
    }

    @Test
    fun aCardThatLeavesMidCommandIsLostAndSaidSo() {
        val tag = connected()
        tag.answer = { throw IOException("Tag was lost.") }
        var why: CardLinkError? = null
        link.send(byteArrayOf(0xB0.toByte(), 0x11, 0, 0, 4)) { a, w -> assertNull(a); why = w }
        main.drain()
        assertEquals(CardLinkError.LOST, why)
        assertEquals("lost: the tag was lost", progress.last())
        assertTrue("the card is let go", tag.closed)
        assertTrue("the sheet stays up: the page decides (cardAgain or cardEnd)", sheet.up)
        assertEquals(0, gone)
        // nothing more goes to a card that has gone
        var after: CardLinkError? = null
        link.send(byteArrayOf(0xB0.toByte(), 0x11, 0, 0, 4)) { _, w -> after = w }
        main.drain()
        assertEquals(CardLinkError.LOST, after)
        assertEquals("the second was never carried", 1, tag.heard.size)
    }

    @Test
    fun anAnswerTooShortToHoldAStatusIsALostCard() {
        val tag = connected()
        tag.answer = { byteArrayOf(0x90.toByte()) }
        var why: CardLinkError? = null
        link.send(byteArrayOf(0xB0.toByte(), 0x11, 0, 0, 4)) { _, w -> why = w }
        main.drain()
        assertEquals(CardLinkError.LOST, why)
    }

    @Test
    fun somethingThatIsNotACardThatSpeaksCommandsIsPassedOver() {
        begin()
        val tag = FakeTag(speaksCommands = false)
        radio.hold(tag)
        main.drain()
        assertFalse(tag.connected)
        assertTrue("still waiting", found.isEmpty())
        assertEquals("show: ${NfcCardLink.ONE_CARD}", sheet.said.last())
        assertEquals("Hold one card to the back of the phone", NfcCardLink.ONE_CARD)
        // then a card
        radio.hold(FakeTag())
        main.drain()
        assertEquals(listOf<CardLinkError?>(null), found)
    }

    @Test
    fun aCardThatWillNotConnectIsLeftAndTheSheetGoesOnLooking() {
        begin()
        val glitched = FakeTag(connects = false)
        radio.hold(glitched)
        main.drain()
        assertTrue(found.isEmpty())
        assertTrue(sheet.up)
        // REL-CONN-43: let go, and reader mode off and on again 150 ms later, so the card resting there is found afresh
        assertTrue("let go", glitched.closed)
        assertEquals(1, radio.stops)
        assertEquals("the minute's wait, and the 150 ms", listOf(NfcCardLink.WAIT_MS, NfcCardLink.CYCLE_MS), main.armed().map { it.first })
        main.fire(NfcCardLink.CYCLE_MS)
        assertEquals(2, radio.starts)
        radio.hold(FakeTag())
        main.drain()
        assertEquals(listOf<CardLinkError?>(null), found)
    }

    @Test
    fun readerModeIsCycledAtMostTwiceRunningForCardsThatWillNotConnect() {
        begin()
        repeat(3) {
            radio.hold(FakeTag(connects = false))
            main.drain()
            main.fire(NfcCardLink.CYCLE_MS)
        }
        assertEquals("cycled twice, not a third time", 3, radio.starts)
        assertEquals(2, radio.stops)
        assertTrue(found.isEmpty())
        assertTrue("still looking", radio.looking != null)
        // a card that connects begins the count again
        radio.hold(FakeTag())
        main.drain()
        assertEquals(listOf<CardLinkError?>(null), found)
    }

    @Test
    fun aCycleForALookThatEndedStartsNothing() {
        begin()
        radio.hold(FakeTag(connects = false))
        main.drain()
        link.end(null, null)
        main.fire(NfcCardLink.CYCLE_MS)
        assertEquals("reader mode is not turned back on for a session that has ended", 1, radio.starts)
    }

    @Test
    fun lookingAgainAnswersTheOlderWaitInterruptedAndTheSessionGoesOn() {
        val card = connected()
        assertEquals(listOf<CardLinkError?>(null), found)
        link.again("Hold it here again") { found.add(it) }
        // the page asks again before the card came back: the first again is answered, the second waits
        link.again("And again") { found.add(it) }
        assertEquals(listOf(null, CardLinkError.INTERRUPTED), found)
        assertTrue(sheet.up)
        assertTrue(card.closed)
        radio.hold(FakeTag())
        main.drain()
        assertEquals(listOf(null, CardLinkError.INTERRUPTED, null), found)
    }

    // MARK: a batch (PERF-CARD-08)

    private val ok = byteArrayOf(0x90.toByte(), 0x00)
    private fun apdu(ins: Int, n: Int = 0) = byteArrayOf(0xB0.toByte(), ins.toByte(), 0, n.toByte(), 0)

    @Test
    fun aBatchIsOneTaskOnIoAndOnePostBack() {
        var tasks = 0
        val counted = NfcCardLink(radio, sheet, main, Executor { tasks++; it.run() }, closer = Executor { it.run() })
        counted.begin("Tap") { found.add(it) }
        main.drain()
        val tag = FakeTag()
        radio.hold(tag)
        main.drain()
        tasks = 0
        var got: Pair<List<ByteArray>, CardLinkError?>? = null
        counted.sendBatch((1..8).map { apdu(0x17, it) }, allows = { true }) { a, why -> got = a to why }
        assertEquals("one task for the whole batch", 1, tasks)
        assertEquals("one post back", 1, main.posted.size)
        assertNull("nothing told before the main thread", got)
        main.drain()
        assertEquals(8, got!!.first.size)
        assertNull(got!!.second)
        assertEquals((1..8).map { CardGate.hex(apdu(0x17, it)) }, tag.heard)
    }

    @Test
    fun aBatchStopsAtTheFirstAnswerThatIsNot9000AndAtACommandItMayNotSend() {
        val tag = connected()
        var n = 0
        tag.answer = { if (n++ == 2) byteArrayOf(0x6A, 0x80.toByte()) else ok }
        var got: Pair<List<ByteArray>, CardLinkError?>? = null
        link.sendBatch((1..5).map { apdu(0x30, it) }, allows = { true }) { a, why -> got = a to why }
        main.drain()
        assertEquals(listOf("9000", "9000", "6a80"), got!!.first.map { CardGate.hex(it) })
        assertNull(got!!.second)
        assertEquals("nothing after the refusal reached the card", 3, tag.heard.size)
        // each command is asked of the gate just before it goes: the one it refuses, and all after, never go
        tag.heard.clear()
        tag.answer = { ok }
        link.sendBatch(listOf(apdu(0x17, 1), apdu(0x40), apdu(0x17, 2)), allows = { (it[1].toInt() and 0xff) != 0x40 }) { a, why -> got = a to why }
        main.drain()
        assertEquals(1, got!!.first.size)
        assertEquals(listOf(CardGate.hex(apdu(0x17, 1))), tag.heard)
    }

    @Test
    fun aCardLostMidBatchIsLetGoAndSaidLost() {
        val tag = connected()
        var n = 0
        tag.answer = { if (n++ == 1) throw IOException("gone") else ok }
        var got: Pair<List<ByteArray>, CardLinkError?>? = null
        link.sendBatch((1..4).map { apdu(0x30, it) }, allows = { true }) { a, why -> got = a to why }
        main.drain()
        assertEquals(1, got!!.first.size)
        assertEquals(CardLinkError.LOST, got!!.second)
        assertTrue("let go", tag.closed)
        assertEquals("lost: the tag was lost", progress.last())
        // and a batch with no card is lost at once
        var none: CardLinkError? = null
        link.sendBatch(listOf(apdu(0x30)), allows = { true }) { _, why -> none = why }
        assertEquals(CardLinkError.LOST, none)
    }

    @Test
    fun aBatchSendsNothingMoreOnceTheCardIsLookedForAgain() {
        val tag = connected()
        var n = 0
        // the page looks for the card again while the batch is on the card (on the phone, from the main thread meanwhile)
        tag.answer = {
            if (n++ == 1) link.again("Again") { found.add(it) }
            ok
        }
        var got: Pair<List<ByteArray>, CardLinkError?>? = null
        link.sendBatch((1..4).map { apdu(0x30, it) }, allows = { true }) { a, why -> got = a to why }
        main.drain()
        assertEquals("the command on the card when it moved was the last", 2, tag.heard.size)
        assertEquals(CardLinkError.LOST, got!!.second)
    }

    /** A card that stops answering mid-command: transceive blocks until the card is closed, as IsoDep's does. */
    private class StuckTag : CardTag {
        override val speaksCommands = true
        val closedAt = java.util.concurrent.atomic.AtomicLong(0)
        val unblockedAt = java.util.concurrent.atomic.AtomicLong(0)
        private val closedLatch = java.util.concurrent.CountDownLatch(1)
        val inside = java.util.concurrent.CountDownLatch(1)

        override fun connect() {}

        override fun transceive(apdu: ByteArray): ByteArray {
            inside.countDown()
            // IsoDep's own timeout is 10 s; the test's is 3
            val closed = closedLatch.await(3, java.util.concurrent.TimeUnit.SECONDS)
            unblockedAt.set(System.nanoTime())
            throw IOException(if (closed) "closed" else "timed out")
        }

        override fun close() {
            closedAt.compareAndSet(0, System.nanoTime())
            closedLatch.countDown()
        }
    }

    /** The main looper for a test on real threads: posts from any thread, run on the test's as they come. */
    private class ThreadMain : CardMain {
        val posted = java.util.concurrent.LinkedBlockingQueue<Runnable>()

        override fun post(action: Runnable) {
            posted.add(action)
        }

        override fun later(ms: Long, action: Runnable): () -> Unit = {}

        /** Runs what is posted until [done], three seconds at the most. */
        fun until(done: () -> Boolean) {
            val end = System.currentTimeMillis() + 3_000
            while (!done() && System.currentTimeMillis() < end) {
                posted.poll(20, java.util.concurrent.TimeUnit.MILLISECONDS)?.run()
            }
        }
    }

    @Test
    fun theEndCutsShortACommandBlockedOnTheCardAndTheNextTapConnects() {
        val io = Executors.newSingleThreadExecutor { Thread(it, "foxy-card") }
        val looper = ThreadMain()
        try {
            val real = NfcCardLink(radio, sheet, looper, io)
            real.begin("Tap") { found.add(it) }
            val stuck = StuckTag()
            radio.hold(stuck)
            looper.until { found.isNotEmpty() }
            assertEquals(listOf<CardLinkError?>(null), found)
            var said: Pair<ByteArray?, CardLinkError?>? = null
            real.send(byteArrayOf(0xB0.toByte(), 0x01, 0, 0, 0)) { a, why -> said = a to why }
            assertTrue(stuck.inside.await(2, java.util.concurrent.TimeUnit.SECONDS))
            val ended = System.nanoTime()
            real.end(null, "Done")
            val until = System.currentTimeMillis() + 3_000
            while (stuck.unblockedAt.get() == 0L && System.currentTimeMillis() < until) Thread.sleep(1)
            val took = (stuck.unblockedAt.get() - ended) / 1e6
            assertTrue("the command was cut short in $took ms", stuck.unblockedAt.get() != 0L && took < 100)
            looper.until { said != null }
            assertEquals(CardLinkError.LOST, said?.second)
            // the next tap: io is free, and the card connects
            found.clear()
            real.begin("Tap") { found.add(it) }
            val next = FakeTag()
            radio.hold(next)
            looper.until { found.isNotEmpty() }
            assertTrue("connected on the next begin", next.connected)
            assertEquals(listOf<CardLinkError?>(null), found)
        } finally {
            io.shutdownNow()
        }
    }

    @Test
    fun nobodyHoldsACardUpForAMinute() {
        begin()
        main.fire()
        assertEquals(listOf(CardLinkError.TIMED_OUT), found)
        assertEquals(listOf("lost: the session timed out"), progress)
        assertEquals("dismiss", sheet.said.last())
        assertEquals(1, radio.stops)
        assertEquals(1, gone)
        // a card that turns up afterwards is nobody's
        val late = FakeTag()
        radio.looking?.invoke(late)
        main.drain()
        assertEquals(1, found.size)
    }

    @Test
    fun cancelOnTheSheetEndsTheSessionCancelled() {
        begin()
        sheet.cancel!!()
        main.drain()
        assertEquals(listOf(CardLinkError.CANCELLED), found)
        assertEquals(listOf("lost: the session was cancelled"), progress)
        assertEquals("dismiss", sheet.said.last())
        assertEquals(1, radio.stops)
        assertTrue("no timer left", main.armed().isEmpty())
        assertEquals(1, gone)
    }

    @Test
    fun cancelWithACardInHandLosesTheCard() {
        val tag = connected()
        sheet.cancel!!()
        main.drain()
        assertEquals("told once, when the card connected", listOf<CardLinkError?>(null), found)
        assertEquals("lost: the session was cancelled", progress.last())
        assertTrue(tag.closed)
        assertEquals(1, gone)
        var why: CardLinkError? = null
        link.send(byteArrayOf(0xB0.toByte(), 0x11, 0, 0, 4)) { _, w -> why = w }
        assertEquals(CardLinkError.LOST, why)
    }

    @Test
    fun thePageClosesItWithATickAndAWord() {
        val tag = connected()
        link.end(null, "Done.")
        main.drain()
        assertEquals("end: Done.", progress.last())
        assertEquals("finish: Done.", sheet.said.last())
        assertTrue(tag.closed)
        assertEquals(1, radio.stops)
        assertEquals(1, gone)
        assertEquals("no lost said for a session the page closed", 0, progress.count { it.startsWith("lost") })
        var why: CardLinkError? = null
        link.send(byteArrayOf(0xB0.toByte(), 0x11, 0, 0, 4)) { _, w -> why = w }
        assertEquals(CardLinkError.LOST, why)
        // closed twice: nothing more
        link.end(null, "again")
        assertEquals(1, gone)
        assertEquals("finish: Done.", sheet.said.last())
    }

    @Test
    fun thePageClosesItWithAReasonInRed() {
        connected()
        link.end("The card's PIN was wrong", "ignored")
        assertEquals("end: The card's PIN was wrong", progress.last())
        assertEquals("fail: The card's PIN was wrong", sheet.said.last())
    }

    @Test
    fun thePageTakesDownASheetStillWaiting() {
        begin()
        link.end("Cancelled", null)
        assertEquals("the wait is answered cancelled", listOf(CardLinkError.CANCELLED), found)
        assertEquals(listOf("end: Cancelled"), progress)
        assertEquals("fail: Cancelled", sheet.said.last())
        assertTrue(main.armed().isEmpty())
    }

    @Test
    fun theCardIsLookedForAgainWithTheSheetStillUp() {
        val first = connected()
        first.answer = { throw IOException("gone") }
        link.send(byteArrayOf(0xB0.toByte(), 0x11, 0, 0, 4)) { _, _ -> }
        main.drain()
        val again = ArrayList<CardLinkError?>()
        link.again("Hold the card here again") { again.add(it) }
        main.drain()
        assertEquals("show: Hold the card here again", sheet.said.last())
        assertEquals("reader mode off and on, so a card still in the field is found afresh", 2, radio.starts)
        assertEquals(1, radio.stops)
        assertEquals("a new minute", listOf(NfcCardLink.WAIT_MS), main.armed().map { it.first })
        val second = FakeTag()
        radio.hold(second)
        main.drain()
        assertEquals(listOf<CardLinkError?>(null), again)
        assertTrue(second.connected)
        link.send(byteArrayOf(0xB0.toByte(), 0x11, 0, 0, 4)) { _, _ -> }
        main.drain()
        assertEquals(1, second.heard.size)
    }

    @Test
    fun aCardFoundByAnEarlierLookIsLetGo() {
        begin()
        val earlier = radio.looking!!
        val again = ArrayList<CardLinkError?>()
        link.again("again") { again.add(it) }
        val stale = FakeTag()
        earlier(stale)
        main.drain()
        assertTrue(stale.closed)
        assertFalse(stale.connected)
        assertTrue(again.isEmpty())
    }

    @Test
    fun againAfterTheSessionEndedIsCancelled() {
        connected()
        link.end(null, "Done.")
        var why: CardLinkError? = null
        link.again("again") { why = it }
        assertEquals(CardLinkError.CANCELLED, why)
    }

    @Test
    fun aCardThatLeavesAndComesBackUnaskedIsNotTakenUp() {
        val tag = connected()
        tag.answer = { throw IOException("gone") }
        link.send(byteArrayOf(0xB0.toByte(), 0x11, 0, 0, 4)) { _, _ -> }
        main.drain()
        val back = FakeTag()
        radio.hold(back)
        main.drain()
        assertFalse("taken up only when the page asks again (cardAgain)", back.connected)
        assertTrue(back.closed)
    }

    @Test
    fun theLineChangesAsThePageSays() {
        connected()
        link.say("Keep the card there")
        link.say("")
        assertEquals("show: Keep the card there", sheet.said.last())
        assertEquals("say: Keep the card there", progress.last())
        assertEquals(1, progress.count { it.startsWith("say") })
    }

    @Test
    fun foxyPutAwayWhileTheSheetWaitsEndsTheWait() {
        begin()
        link.putAway()
        assertEquals(listOf(CardLinkError.CANCELLED), found)
        assertEquals(listOf("end: Foxy was put away"), progress)
        assertEquals("fail: Foxy was put away", sheet.said.last())
        assertEquals(1, radio.stops)
        assertEquals(1, gone)
    }

    @Test
    fun foxyPutAwayWithACardInHandLosesTheCard() {
        val tag = connected()
        link.putAway()
        assertEquals("lost: the session was cancelled", progress.last())
        assertEquals("dismiss", sheet.said.last())
        assertTrue(tag.closed)
        assertEquals(1, gone)
        link.putAway()
        assertEquals("once", 1, gone)
    }

    /**
     * iOS 76377ef8's hold-through: after SIGN the page keeps the card held while the mint swaps (3 s typical, at most
     * 8 s), then writes the change in the same session (about 0.5 s a piece), asking cardAgain if the card moved. With a
     * card in hand nothing on Android's side runs out: no timer is armed (the minute's wait for a card ends at the
     * connect, and a test build's sheet line arms its own only once the session ends), reader mode's presence check only
     * asks whether the card is still there (ReaderModeRadio.PRESENCE_CHECK_MS), and IsoDep's timeout is one command's.
     * Putting Foxy away still ends it, as iOS's wentAway. This held before 76377ef8: pinned, nothing changed.
     */
    @Test
    fun aCardHeldThroughTheMintsSwapStaysInHandUntilFoxyIsPutAway() {
        for (clocked in listOf(false, true)) {
            val main = FakeMain()
            val radio = FakeRadio()
            val sheet = FakeSheet()
            val link = NfcCardLink(radio, sheet, main, Executor { it.run() }, clocked = clocked, closer = Executor { it.run() })
            var gone = 0
            val found = ArrayList<CardLinkError?>()
            val progress = ArrayList<String>()
            link.onGone = { gone++ }
            link.onProgress = { stage, text -> progress.add("$stage: $text") }
            link.begin("Hold your card") { found.add(it) }
            main.drain()
            val tag = FakeTag()
            radio.hold(tag)
            main.drain()
            var signed: ByteArray? = null
            link.send(CardGate.bytes("8053000000")!!) { a, _ -> signed = a }
            main.drain()
            assertEquals("9000", CardGate.hex(signed!!))
            // the mint's swap, up to 8.5 s, then a piece about every 0.5 s: nothing armed can end the session meanwhile
            assertTrue("clocked=$clocked: no timer while a card is in hand", main.armed().isEmpty())
            link.say("Keep holding. Adding $0.53 change.")
            val pieces = 12
            val answers = ArrayList<ByteArray?>()
            repeat(pieces) { link.send(CardGate.bytes("8054000000")!!) { a, _ -> answers.add(a) } }
            main.drain()
            assertEquals(pieces, answers.filterNotNull().size)
            assertTrue(main.armed().isEmpty())
            assertFalse("still in hand", tag.closed)
            assertEquals(0, gone)
            assertEquals("told once, at the connect", listOf<CardLinkError?>(null), found)
            assertTrue(sheet.up)
            assertEquals("show: Keep holding. Adding $0.53 change.", sheet.said.last())
            // one command may wait far longer than a piece; a card moved is looked for again for a minute
            assertTrue(ReaderModeRadio.TRANSCEIVE_MS >= 2_000)
            assertTrue(NfcCardLink.WAIT_MS > 8_500 + 500L * pieces)
            // put away (as iOS's wentAway): the card is let go and the page hears it lost
            link.putAway()
            assertTrue(tag.closed)
            assertEquals(1, gone)
            assertEquals("lost: the session was cancelled", progress.last())
            assertEquals("dismiss", sheet.said.last())
        }
    }

    /** An io thread as an ExecutorService shuts down: work already queued still runs, new work is refused. */
    private class ShutIo : Executor {
        val queued = ArrayDeque<Runnable>()
        var shut = false

        override fun execute(command: Runnable) {
            if (shut) throw RejectedExecutionException("shut down")
            queued.add(command)
        }

        fun runQueued() {
            while (queued.isNotEmpty()) queued.removeFirst().run()
        }
    }

    @Test
    fun aConnectThatCompletesAfterTheHostShutItsIoLetsTheCardGoWithoutACrash() {
        val io = ShutIo()
        val late = NfcCardLink(radio, sheet, main, io, closer = Executor { it.run() })
        late.begin("Tap") { found.add(it) }
        main.drain()
        val tag = FakeTag()
        radio.hold(tag)
        main.drain()
        assertEquals("the connect is on the io thread", 1, io.queued.size)
        // the page goes (WebHost.destroy: pageGone, then the io thread shut down) while the card is connecting
        late.end(null, null)
        io.shut = true
        io.runQueued()
        main.drain() // the connect's answer: no longer this look's, and io refuses the close
        assertTrue("the card is let go all the same", tag.closed)
        assertEquals(listOf<CardLinkError?>(CardLinkError.CANCELLED), found)
    }

    @Test
    fun aCardDeliveredJustBeforeTheRadioStoppedIsLetGoWhenIoIsShutDown() {
        val io = Executors.newSingleThreadExecutor()
        val late = NfcCardLink(radio, sheet, main, io, closer = Executor { it.run() })
        late.begin("Tap") { found.add(it) }
        main.drain()
        val deliver = radio.looking!!
        val tag = FakeTag()
        deliver(tag) // on the radio's thread, posted to main
        late.end(null, null)
        io.shutdown()
        main.drain()
        assertTrue(tag.closed)
        assertFalse(tag.connected)
    }

    @Test
    fun aCommandWithIoShutDownIsALostCard() {
        val io = ShutIo()
        val late = NfcCardLink(radio, sheet, main, io, closer = Executor { it.run() })
        late.begin("Tap") { found.add(it) }
        main.drain()
        val tag = FakeTag()
        radio.hold(tag)
        main.drain()
        io.runQueued()
        main.drain()
        assertEquals(listOf<CardLinkError?>(null), found)
        io.shut = true
        var said: Pair<ByteArray?, CardLinkError?>? = null
        late.send(byteArrayOf(0xB0.toByte(), 0x11, 0, 0, 4)) { a, why -> said = a to why }
        assertNull(said!!.first)
        assertEquals(CardLinkError.LOST, said!!.second)
        assertTrue("never carried", tag.heard.isEmpty())
        assertTrue("let go", tag.closed)
    }

    // MARK: a command that waited behind a batch (outside audit B4-H02, iOS 636142cf)

    /**
     * A command the page sent beside a batch waits on io behind it. The page looks for the card again while the batch is
     * on the card, and the old card's close (on a thread of its own on a phone) has not landed when io reaches the
     * command. It is not sent, to the card looked for again or to the one found next, and it is answered lost.
     */
    @Test
    fun aCommandThatWaitedBehindABatchIsNotSentToACardLookedForSince() {
        val io = ShutIo()
        val closes = ArrayDeque<Runnable>()
        val queued = NfcCardLink(radio, sheet, main, io, closer = Executor { closes.add(it) })
        queued.begin("Tap") { found.add(it) }
        main.drain()
        val tag = FakeTag()
        radio.hold(tag)
        main.drain()
        io.runQueued()
        main.drain()
        assertEquals(listOf<CardLinkError?>(null), found)
        // the page looks again while the batch's first command is on the card (on a phone, the main thread meanwhile)
        tag.answer = {
            if (tag.heard.size == 1) queued.again("Hold the card here again") { found.add(it) }
            ok
        }
        var batch: Pair<List<ByteArray>, CardLinkError?>? = null
        queued.sendBatch(listOf(apdu(0x30, 1), apdu(0x30, 2)), allows = { true }) { a, why -> batch = a to why }
        var said: Pair<ByteArray?, CardLinkError?>? = null
        queued.send(apdu(0x11, 4)) { a, why -> said = a to why }
        assertEquals("both wait on io", 2, io.queued.size)
        io.runQueued()
        main.drain()
        assertEquals("only the batch's first command reached the card", listOf(CardGate.hex(apdu(0x30, 1))), tag.heard)
        assertEquals(CardLinkError.LOST, batch!!.second)
        assertNull("the command that waited was sent to the card looked for again", said!!.first)
        assertEquals(CardLinkError.LOST, said!!.second)
        // the card found next hears nothing of it either
        val next = FakeTag()
        radio.hold(next)
        main.drain()
        io.runQueued()
        main.drain()
        assertEquals(listOf<CardLinkError?>(null, null), found)
        assertTrue(next.connected)
        assertTrue(next.heard.isEmpty())
        closes.forEach { it.run() }
        assertTrue("the old card is let go", tag.closed)
    }

    /**
     * Looking for the card again cuts short a command blocked on the last card and answers it lost then, not at IsoDep's
     * 10 s (iOS 636142cf's `settlePending` in `again`): Android had it, the card let go is closed at once on its own thread.
     */
    @Test
    fun lookingAgainCutsShortACommandBlockedOnTheLastCard() {
        val io = Executors.newSingleThreadExecutor { Thread(it, "foxy-card") }
        val looper = ThreadMain()
        try {
            val real = NfcCardLink(radio, sheet, looper, io)
            real.begin("Tap") { found.add(it) }
            val stuck = StuckTag()
            radio.hold(stuck)
            looper.until { found.isNotEmpty() }
            assertEquals(listOf<CardLinkError?>(null), found)
            var said: Pair<ByteArray?, CardLinkError?>? = null
            real.send(apdu(0x11, 4)) { a, why -> said = a to why }
            assertTrue(stuck.inside.await(2, java.util.concurrent.TimeUnit.SECONDS))
            val asked = System.nanoTime()
            real.again("Hold the card here again") { found.add(it) }
            looper.until { said != null }
            val took = (System.nanoTime() - asked) / 1e6
            assertEquals(CardLinkError.LOST, said?.second)
            assertTrue("answered lost $took ms after the look again", took < 1_000)
            real.end(null, null)
        } finally {
            io.shutdownNow()
        }
    }

    // MARK: a sheet asked for while the last is going down (iOS a4f847f3, b7a96dc8: SheetOpening)

    /**
     * iOS refuses a session begun while its last sheet is still going down, so its change sheet waits for that end and half
     * a second (`SheetOpening`). Android has no system sheet to refuse one: Foxy's own takes the last sheet down as the
     * next opens ([CardSheetView]), and reader mode goes on in the same call. So a change sheet asked for while the pay
     * sheet's tick still shows opens at once: no wait, and no timer but the minute's wait for a card.
     */
    @Test
    fun aSheetAskedForWhileTheLastIsGoingDownOpensAtOnce() {
        val pay = connected()
        link.end(null, "Paid")
        assertEquals("finish: Paid", sheet.said.last())
        assertNull("the pay sheet's reader mode is off", radio.looking)
        // the change sheet, on a new link as the bridge makes one for each cardBegin, while the tick still holds
        val change = NfcCardLink(radio, sheet, main, Executor { it.run() }, closer = Executor { it.run() })
        val asked = ArrayList<CardLinkError?>()
        change.begin("Hold the card again for your change") { asked.add(it) }
        assertEquals("open: Hold the card again for your change", sheet.said.last())
        assertTrue(sheet.up)
        assertTrue("reader mode on in the same call", radio.looking != null)
        assertEquals("no wait for the last sheet: only the minute's", listOf(NfcCardLink.WAIT_MS), main.armed().map { it.first })
        assertTrue("nothing posted to open it later", main.posted.isEmpty())
        radio.hold(FakeTag())
        main.drain()
        assertEquals(listOf<CardLinkError?>(null), asked)
        assertTrue(pay.closed)
    }

    private fun part(s: String, from: String, to: String): String {
        val a = s.indexOf(from)
        assertTrue("no \"$from\"", a >= 0)
        val b = s.indexOf(to, a + from.length)
        assertTrue("no \"$to\" after \"$from\"", b >= 0)
        return s.substring(a + from.length, b)
    }

    /** Foxy's own sheet (CardSheetView, a View the JVM cannot draw): the next takes the last down, and the last's hold never takes down the next. */
    @Test
    fun foxysOwnSheetTakesTheLastDownAsTheNextOpens() {
        val s = java.io.File("src/main/java/io/islandbitcoin/foxy/flashcard/CardSheetView.kt").readText()
        val open = part(s, "override fun open(text: String, cancel: () -> Unit) {", "override fun show(")
        assertTrue("the next sheet waits for, or is drawn under, the last", open.trimStart().startsWith("remove()"))
        val closing = part(s, "private fun closing(next: CardSheetModel?) {", "private fun cancelled()")
        assertTrue("the last sheet's hold takes down a sheet not its own", closing.contains("main.postDelayed({ if (root === shown) remove() }"))
        val remove = part(s, "private fun remove() {", "\n    }\n")
        assertTrue("the last sheet's hold outlives it", remove.contains("main.removeCallbacksAndMessages(null)"))
        assertTrue("what waits for the last sheet to go is not told", remove.contains("waiting.forEach { it() }"))
    }
}
