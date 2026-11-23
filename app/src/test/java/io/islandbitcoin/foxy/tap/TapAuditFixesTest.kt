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
        // (the fake stack delivered the first copy anyway, so what the payer makes of two is not this test's)
        assertTrue(how == null || how is TapPayerLink.Handover)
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
}
