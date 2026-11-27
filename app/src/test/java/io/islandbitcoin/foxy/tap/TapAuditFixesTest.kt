package io.islandbitcoin.foxy.tap

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Bluetooth tap items of the 2026-11-23 audit (internal), each against the code that had it:
 * a held link that gives up (TAP-C1 a), the payment's answer waited for not forever (TAP-C1 b), a
 * message that will not read leaving nothing behind (TAP-C1 c), the receiver's second stop and its
 * change leg (TAP-H1 c, the timed-out change), the GATT server's one notification slot (TAP-H3 c),
 * a service that will not go up, and the payer's held link let go with the radio.
 */
class TapAuditFixesTest {
    private val stopped = TapPayerLink.Handover.Lost("That phone stopped answering before it said what became of the payment.")

    @Test
    fun aMessageThatWillNotReadAfterTheLinkEndsItAndThePaymentIsSaidLost() {
        val air = TapAir()
        air.paid = { _, _ -> }
        air.link()
        var how: TapPayerLink.Handover? = null
        air.payer.send("{\"proofs\":[]}") { how = it }
        air.settle()
        // a frame that says it is empty: before, retry() did nothing once linked and the payer hung
        air.payer.notified(byteArrayOf(0, 0))
        assertEquals(stopped, how)
        assertEquals("a message that would not read", air.gaveUp)
        assertEquals(listOf(TapStage.GONE, TapStage.SEARCHING), air.payerStages.takeLast(2))
    }

    @Test
    fun thePaymentsAnswerIsWaitedForNotForever() {
        val air = TapAir()
        air.paid = { _, _ -> }
        air.link()
        // the receiver's own 504 at 25 s never reaches the payer
        air.payerAway = true
        var how: TapPayerLink.Handover? = null
        val body = "{\"proofs\":[]}"
        air.payer.send(body) { how = it }
        air.settle()
        air.advance(TapPayerLink.resultWait(body) - 0.1)
        assertNull(how)
        air.advance(0.2)
        assertEquals(stopped, how)
        assertEquals("no answer to the payment", air.gaveUp)
    }

    @Test
    fun anAskingThatNeverComesBackEndsTheLink() {
        val air = TapAir()
        air.paid = { _, _ -> }
        air.link()
        var how: TapPayerLink.Handover? = null
        air.payer.send("{\"proofs\":[]}") { how = it }
        air.settle()
        assertTrue(air.receiver.sendAsking())
        air.settle()
        air.payerAway = true
        air.advance(TapPayerLink.PERSON_WAIT - 0.1)
        assertNull(how)
        air.advance(0.2)
        assertEquals(stopped, how)
        assertEquals("they never came back from asking a person", air.gaveUp)
    }

    @Test
    fun aMessageThatWillNotReadLeavesNothingBehindIt() {
        val bytes = TapProtocol.Bytes()
        assertEquals(TapProtocol.Bytes.Result.Bad, bytes.add(byteArrayOf(0, 0)))
        assertEquals(0, bytes.buffer.size)
        val got = bytes.add(byteArrayOf(0, 3, 1, 2, 3))
        assertTrue("the next message reads from its own first byte", got is TapProtocol.Bytes.Result.Done)
        assertArrayEquals(byteArrayOf(1, 2, 3), (got as TapProtocol.Bytes.Result.Done).body)
    }

    @Test
    fun aSecondStopWhileTheFirstWaitsChangesNothing() {
        val air = TapAir()
        var answerLater: ((Int, String) -> Unit)? = null
        air.paid = { _, answer -> answerLater = answer }
        air.link()
        var how: TapPayerLink.Handover? = null
        air.payer.send("{\"proofs\":[]}") { how = it }
        air.settle()
        assertFalse(air.receiver.stop())
        air.advance(3.0)
        assertFalse("the screen left twice: the payment is still waited for", air.receiver.stop())
        assertFalse(air.receiverClosed)
        answerLater!!(200, "")
        air.settle()
        assertTrue(how is TapPayerLink.Handover.Answered)
    }

    @Test
    fun aChangeLegThatTimedOutHoldsNothingBusy() {
        val air = TapAir()
        air.keepChange = { _, _ -> }
        air.link()
        air.pay("{\"proofs\":[{\"amount\":32}]}")
        val words = ArrayList<ChangeHandover.Word>()
        air.receiver.handOverChange("cashuBchange") { words.add(it) }
        assertTrue(air.receiver.busy)
        air.advance(TapReceiverLink.CHANGE_ANSWER_WAIT + 0.1)
        assertEquals(listOf(ChangeHandover.Word.NOT_HANDED), words)
        assertFalse("the payer is still near, but nothing is owed any more", air.receiver.busy)
    }

    @Test
    fun anotherPhonesNotificationSentFreesNothingAndAFailedOneGoesAgain() {
        val air = GattAir(mtu = 23)
        air.link()
        val p = air.bluetooth.peripheral
        p.holdSent = true
        air.paid = { _, answer -> answer(200, "") }
        var how: TapPayerLink.Handover? = null
        air.payer.send("{\"proofs\":[]}") { how = it }
        air.settle()
        val before = p.notifications.size
        val inAir = p.notifications.last()
        // another phone's late word: the piece in the air is still the payer's
        p.sentSays("payer-2", TapGatt.SUCCESS)
        air.settle()
        assertEquals("nothing more went", before, p.notifications.size)
        // Android says the payer's did not go: the same bytes go again
        p.sentSays("payer-1", 257)
        air.settle()
        assertEquals(before + 1, p.notifications.size)
        assertEquals(inAir.first, p.notifications.last().first)
        assertArrayEquals(inAir.third, p.notifications.last().third)
        // (review of 2026-11-23, T4) still failing after the resends: the rest of that message is not sent with a hole in it
        repeat(TapGattServer.MOST_RESENDS - 1) {
            p.sentSays("payer-1", 257)
            air.settle()
        }
        assertEquals("resent ${TapGattServer.MOST_RESENDS} times in all", before + TapGattServer.MOST_RESENDS, p.notifications.size)
        val whole = p.notifications.size
        p.sentSays("payer-1", 257)
        air.settle()
        assertEquals("nothing more of that message", whole, p.notifications.size)
        assertTrue(air.diary.any { it.contains("the rest of that message") })
        assertTrue("the payer was not told it whole", how !is TapPayerLink.Handover.Answered)
    }

    /** Review T3: a late callback for a piece the stall clock gave up on is not taken for the piece in the air now. */
    @Test
    fun aLateCallbackForAnAbandonedPieceResendsNothing() {
        val air = GattAir(mtu = 23)
        air.link()
        val p = air.bluetooth.peripheral
        p.holdSent = true
        air.paid = { _, answer -> answer(200, "") }
        air.payer.send("{\"proofs\":[]}") {}
        air.settle()
        // the stack never answers: the stall clock goes on to the next piece
        // the stack says nothing of the first piece; the stall clock goes on, and the next piece goes
        p.forgetSent()
        air.advance(TapGattServer.NOTIFY_STALL + 0.2)
        val now = p.notifications.size
        // then the first piece's failure comes, late: it is not the piece in the air now, so nothing is sent again
        p.sentSays("payer-1", 257)
        air.settle()
        assertEquals("the late failure resends nothing: it was the abandoned piece's", now, p.notifications.size)
        // and it is never swallowed (outside red team 2, RT-TAP-H4): a piece did not go, so the message is not sent with a hole
        assertTrue(air.diary.any { it.contains("the rest of that message") })
    }

    /** Review T5: a service Android refuses at once is tried again, then the page is told. */
    @Test
    fun aServiceRefusedAtOnceIsTriedAgainThenThePageIsTold() {
        val air = GattAir()
        air.receiver.start()
        air.bluetooth.peripheral.addRefused = true
        air.receiver.arm()
        air.settle()
        assertTrue(air.stages.isEmpty())
        air.advance(TapGattServer.OFF_AIR_RETRY + 0.1)
        assertEquals(2, air.bluetooth.peripheral.addCalls)
        assertEquals(listOf(TapStage.UNSUPPORTED), air.stages)
    }

    /** Review T7: an earlier change leg's clock does not clear a later leg's change owed. */
    @Test
    fun anEarlierChangeLegsClockLeavesALaterOneOwed() {
        val air = TapAir()
        air.keepChange = { _, _ -> }
        air.link()
        air.pay("{\"proofs\":[{\"amount\":32}]}")
        air.receiver.handOverChange("cashuBfirst") {}
        air.advance(TapReceiverLink.CHANGE_ANSWER_WAIT - 1.0)
        air.receiver.handOverChange("cashuBsecond") {}
        air.advance(1.1)
        assertTrue("the second leg is still owed", air.receiver.busy)
    }

    /** Review T1: a held link that ends with the word that the change was kept still going out sends it first. */
    @Test
    fun aHeldLinkEndingSendsTheChangeKeptFirst() {
        val air = TapAir()
        var keepLater: ((Boolean) -> Unit)? = null
        air.keepChange = { _, keep -> keepLater = keep }
        air.link()
        air.pay("{\"proofs\":[{\"amount\":32}]}")
        val words = ArrayList<ChangeHandover.Word>()
        air.receiver.handOverChange("cashuBchange") { words.add(it) }
        air.settle()
        // the receiver says something that will not read while the page is still writing the change down
        air.payer.notified(byteArrayOf(0, 0))
        assertNull("not let go yet", air.gaveUp)
        keepLater!!(true)
        air.settle()
        assertEquals("the receiver heard the change was kept", listOf(ChangeHandover.Word.KEPT), words)
        assertEquals("then the link is let go", "a message that would not read", air.gaveUp)
    }

    /** Review T2: a held link whose receiver went is let go, so the payer looks again. */
    @Test
    fun aHeldLinkWhoseReceiverWentIsLetGo() {
        val air = TapAir()
        air.link()
        air.connected = false
        air.payer.disconnected("gone")
        assertEquals("disconnected", air.gaveUp)
        assertEquals(listOf(TapStage.GONE, TapStage.SEARCHING), air.payerStages.takeLast(2))
    }

    /** Review T6: the payment's answer wait starts at its first piece written, not at send. */
    @Test
    fun theAnswerWaitStartsAtTheFirstPieceWritten() {
        val air = TapAir()
        air.paid = { _, _ -> }
        air.link()
        air.payerAway = true
        // a word of the price leg is in the air and not yet acknowledged: the payment waits behind it
        air.holdWrites = true
        assertTrue(air.payer.sendQuote("{\"v\":2}"))
        var how: TapPayerLink.Handover? = null
        val body = "{\"proofs\":[]}"
        air.payer.send(body) { how = it }
        // none of the payment written yet: no clock yet
        air.advance(TapPayerLink.resultWait(body) + 1.0)
        assertNull(how)
    }

    @Test
    fun aServiceThatWillNotGoUpIsTriedAgainThenThePageIsTold() {
        val air = GattAir()
        air.receiver.start()
        air.bluetooth.peripheral.addOk = false
        air.receiver.arm()
        air.settle()
        assertEquals(1, air.bluetooth.peripheral.addCalls)
        assertTrue(air.stages.isEmpty())
        air.advance(TapGattServer.OFF_AIR_RETRY + 0.1)
        assertEquals("tried once more", 2, air.bluetooth.peripheral.addCalls)
        assertEquals("then the page is told", listOf(TapStage.UNSUPPORTED), air.stages)
    }

    /**
     * FOXY-MED-83: a receiver the page stopped, whose link stays only for the payment crossing, never goes back on the air
     * for the request it closed: the radio coming on again, or its service added again, advertises nothing.
     */
    @Test
    fun aStoppingReceiverDoesNotGoBackOnTheAir() {
        val air = TapAir()
        air.paid = { _, _ -> }
        air.link()
        air.payer.send("{\"proofs\":[]}") { }
        air.settle()
        assertTrue(air.receiver.busy)
        assertFalse("a payment is crossing: the link stays", air.receiver.stop())
        val advertises = air.advertiseCalls
        air.receiver.radioState(null)
        air.receiver.serviceAdded()
        air.settle()
        assertEquals("on the air again for a request the page closed", advertises, air.advertiseCalls)
    }
}
