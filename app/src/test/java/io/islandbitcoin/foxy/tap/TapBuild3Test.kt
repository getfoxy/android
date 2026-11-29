package io.islandbitcoin.foxy.tap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tap link's rules from iOS build 3 (red team 2026-11-22 TAP-H4, TAP-M1, TAP-M2; external audit and review of
 * 2026-11-23), ported from FoxyTests/LowsaTapTests.swift where Android has the same logic, and run against the two link
 * halves over [TapAir] where iOS could only read its source.
 */
class TapBuild3Test {
    // MARK: the pure rules (TapPlace, TapAgain)

    @Test
    fun aSecondStopWaitsOnTheFirst() {
        assertEquals(TapPlace.StopStep.NOW, TapPlace.stopStep(busy = false, stopping = false))
        assertEquals(TapPlace.StopStep.NOW, TapPlace.stopStep(busy = false, stopping = true))
        assertEquals(TapPlace.StopStep.WAIT, TapPlace.stopStep(busy = true, stopping = false))
        assertEquals(TapPlace.StopStep.STILL_WAITING, TapPlace.stopStep(busy = true, stopping = true))
    }

    @Test
    fun thePayersDrainEndClosesOnlyItsOwnDrain() {
        assertTrue(TapPlace.drainEndCloses(closing = true, run = 3, current = 3))
        assertFalse("the write went out: closed already", TapPlace.drainEndCloses(closing = false, run = 3, current = 3))
        assertFalse("an earlier drain's clock", TapPlace.drainEndCloses(closing = true, run = 2, current = 3))
    }

    @Test
    fun sayItAgainIsRationedAndCapped() {
        val again = TapAgain()
        assertTrue(again.allow(100.0, 0, 4000))
        assertFalse("twice in a second", again.allow(101.0, 0, 4000))
        assertTrue(again.allow(102.5, 0, 4000))
        assertFalse("past the cap", again.allow(110.0, 255 * 1024, 4000))
        assertTrue("a refusal does not count as said", again.allow(110.0, 100 * 1024, 4000))
    }

    @Test
    fun theAnswerKeyLivesAsLongAsTheAskingClock() {
        val paid = 1000.0
        val result = TapReceiverLink.RESULT_WAIT
        val asking = TapReceiverLink.ASKING_WAIT
        assertEquals(0.0, TapPlace.answerKeyLeft(paid + result + 5, paid, null), 0.001)
        assertEquals(result + 5 - 10, TapPlace.answerKeyLeft(paid + 10, paid, null), 0.001)
        val asked = paid + 10
        assertEquals(asked + asking + 5 - (paid + 30), TapPlace.answerKeyLeft(paid + 30, paid, asked), 0.001)
        assertTrue("a yes at 35 s finds its key", TapPlace.answerKeyLeft(paid + 35, paid, asked) > 0)
        assertTrue(TapPlace.answerKeyLeft(asked + asking + 5, paid, asked) <= 0)
        // an M9 before the payment (the price card) is not this payment's
        assertTrue(TapPlace.answerKeyLeft(paid + result + 5, paid, paid - 5) <= 0)
    }

    @Test
    fun anAskingSentWhileAStopWaitsPushesTheStopOut() {
        val result = TapReceiverLink.RESULT_WAIT
        val asking = TapReceiverLink.ASKING_WAIT
        assertEquals(100 + result + 2, TapPlace.stopUntil(100.0, false, null), 0.001)
        assertEquals(100 + asking + 2, TapPlace.stopUntil(100.0, true, null), 0.001)
        assertEquals(110 + asking + 2, TapPlace.stopUntil(110.0, true, 100 + result + 2), 0.001)
        assertEquals("never brought in", 500.0, TapPlace.stopUntil(110.0, false, 500.0), 0.001)
    }

    @Test
    fun aBadTextMessageLetsGoOfItsBytes() {
        val text = TapProtocol.Assembler.forPayment()
        assertEquals(TapProtocol.Assembler.Result.Bad, text.add(byteArrayOf(0, 0)))
        assertEquals(0, text.buffer.size)
        assertEquals(TapProtocol.Assembler.Result.Done("A"), text.add(byteArrayOf(0, 1, 0x41)))
    }

    // MARK: the receiver

    /** A second stop while the first waits is told when the first is (TAP-H4): its `whenIdle` was dropped. */
    @Test
    fun aSecondStopsWhenIdleIsToldWithTheFirsts() {
        val air = TapAir()
        air.paid = { _, _ -> }
        air.link()
        air.pay("{\"proofs\":[]}")
        var first = 0
        var second = 0
        assertFalse(air.receiver.stop { first++ })
        air.advance(3.0)
        assertFalse(air.receiver.stop { second++ })
        air.advance(TapReceiverLink.RESULT_WAIT + TapReceiverLink.AFTER_RESULT + 1)
        assertTrue(air.receiverClosed)
        assertEquals(1, first)
        assertEquals("the second stop was never told", 1, second)
    }

    /** The teardown two seconds after M6 tells the waiting stops (iOS 2d716b19): they waited for the stop's own deadline. */
    @Test
    fun theTeardownAfterTheAnswerTellsTheWaitingStops() {
        val air = TapAir()
        var answer: ((Int, String) -> Unit)? = null
        air.paid = { _, a -> answer = a }
        air.link()
        air.pay("{\"proofs\":[]}")
        var told = 0
        assertFalse(air.receiver.stop { told++ })
        air.advance(1.0)
        answer!!(200, "")
        air.advance(TapReceiverLink.AFTER_RESULT + 0.1)
        assertTrue(air.receiverClosed)
        assertEquals("a finished receiver held to the stop's deadline", 1, told)
    }

    /**
     * An M9 sent while a stop waits pushes the stop out to its own clock (iOS a98b8458), and a stop that begins once a
     * person is asked waits the asking clock (iOS a9d554cd): a yes at 35 s still reaches the payer.
     */
    @Test
    fun anAskingWhileAStopWaitsKeepsTheLinkForTheAnswer() {
        val air = TapAir()
        var answer: ((Int, String) -> Unit)? = null
        air.paid = { _, a -> answer = a }
        air.link()
        var how: TapPayerLink.Handover? = null
        air.payer.send("{\"proofs\":[]}") { how = it }
        air.settle()
        var told = 0
        assertFalse(air.receiver.stop { told++ })
        air.advance(10.0)
        assertTrue(air.receiver.sendAsking())
        air.advance(25.0)
        assertFalse("the stop let go at 27 s under a person still reading", air.receiverClosed)
        assertEquals(0, told)
        answer!!(200, "")
        air.settle()
        assertTrue(how is TapPayerLink.Handover.Answered)
        air.advance(TapReceiverLink.AFTER_RESULT + 0.1)
        assertTrue(air.receiverClosed)
        assertEquals(1, told)
    }

    @Test
    fun aStopThatBeginsOnceAPersonIsAskedWaitsTheAskingClock() {
        val air = TapAir()
        air.paid = { _, _ -> }
        air.link()
        air.pay("{\"proofs\":[]}")
        assertTrue(air.receiver.sendAsking())
        air.settle()
        assertFalse(air.receiver.stop())
        air.advance(TapReceiverLink.RESULT_WAIT + 5)
        assertFalse(air.receiverClosed)
        air.advance(TapReceiverLink.ASKING_WAIT)
        assertTrue(air.receiverClosed)
    }

    /** A payer's M12 is answered once in two seconds (TAP-M2): each one queued every message since its counter again. */
    @Test
    fun sayItAgainIsAnsweredOnceInTwoSeconds() {
        var payerSession: TapSession? = null
        val air = TapAir(payerSession = { s -> TapSession(TapSession.Role.PAYER, s) {}.also { payerSession = it } })
        air.link()
        // the result goes while the payer is away, so there is something to say again
        air.payerAway = true
        air.pay("{\"proofs\":[]}")
        val made = payerSession!!
        fun ask(): Int {
            val before = air.notified.size
            val frame = TapProtocol.framed(made.sealAgain()!!)!!
            assertTrue(air.receiver.write(TapAir.PAYER, listOf(frame)))
            return air.notified.size - before
        }
        assertTrue("the result is said again", ask() > 0)
        assertEquals("asked again within two seconds", 0, ask())
        air.clock.advance(TapAgain.GAP + 0.1)
        assertTrue(ask() > 0)
    }

    // MARK: the payer

    /**
     * A person deciding before any payment is the price card: only said to the page; the person clock and the once-only
     * guard start with one heard after the payment (iOS 81ee1474).
     */
    @Test
    fun thePriceCardDoesNotUseUpThePaymentsWait() {
        val air = TapAir()
        air.paid = { _, _ -> }
        air.link()
        assertTrue(air.receiver.sendAsking())
        air.settle()
        assertEquals(TapStage.ASKING, air.payerStages.last())
        air.advance(5.0)
        assertNull(air.gaveUp)
        var how: TapPayerLink.Handover? = null
        air.payer.send("{\"proofs\":[]}") { how = it }
        air.settle()
        assertTrue(air.receiver.sendAsking())
        air.settle()
        // the payment's own 35 s would have said it lost: a person is deciding on it, and that is waited for
        air.advance(TapPayerLink.RESULT_WAIT + 10)
        assertNull("the asking after the payment was ignored as a second one", how)
        assertNull(air.gaveUp)
    }

    /** A stop while the payer's drain runs waits for it (TAP-H4): it closed at once and cut the word off. */
    @Test
    fun aSecondStopWaitsForTheDrain() {
        val air = TapAir()
        air.link()
        air.holdWrites = true
        assertTrue(air.payer.sendQuote("{\"price\":1}"))
        air.settle()
        air.payer.stop()
        air.payer.stop()
        assertFalse("the second stop cut the word off", air.payerClosed)
    }

    /** The drain's end closes the link whatever is still going out (iOS 3800889d): it began another two seconds, for as long as the write hung. */
    @Test
    fun theDrainsEndClosesTheLinkWhileAWriteHangs() {
        val air = TapAir()
        air.link()
        air.holdWrites = true
        assertTrue(air.payer.sendQuote("{\"price\":1}"))
        air.settle()
        air.payer.stop()
        assertFalse(air.payerClosed)
        air.advance(TapPayerLink.CLOSE_WAIT + 0.1)
        assertTrue("a hung write held the link open", air.payerClosed)
    }

    /** A drain that ends by its write going out closes the link at once, as before. */
    @Test
    fun aDrainWhoseWordGoesOutClosesThen() {
        val air = TapAir()
        air.link()
        air.holdWrites = true
        assertTrue(air.payer.sendQuote("{\"price\":1}"))
        air.settle()
        air.payer.stop()
        air.releaseWrites()
        air.settle()
        assertTrue(air.payerClosed)
    }
}
