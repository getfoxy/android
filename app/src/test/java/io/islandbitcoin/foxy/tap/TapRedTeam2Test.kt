package io.islandbitcoin.foxy.tap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Outside red team 2 (2026-11-24), the link's findings as validated: RT-TAP-C1 (a held link said lost went on sending the
 * payment), H1 (an asking before the payment armed the 90 s answer clock), H2 (a payment of one piece had no answer clock),
 * H3 (an earlier change leg's clock took back the later leg's answer), H4 (one lost notification callback slowed every
 * later piece and swallowed failures), H5 (a stop that cut off the word that the change was kept; a failed question that
 * left the count one ahead), and the payer's session taking terms after it paid.
 */
class TapRedTeam2Test {
    /** C1: the answer clock runs out with the payment's pieces still queued: none of them goes after the payment is said lost. */
    @Test
    fun aHeldLinkSaidLostSendsNoMoreOfThePayment() {
        val air = TapAir(mtu = 23)
        air.paid = { _, _ -> }
        air.link()
        air.holdWrites = true
        val body = "{\"proofs\":[{\"amount\":1,\"secret\":\"" + "a".repeat(400) + "\"}]}"
        var how: TapPayerLink.Handover? = null
        air.payer.send(body) { how = it }
        air.settle()
        val before = air.written.size
        air.advance(TapPayerLink.resultWait(body) + 1.0)
        assertTrue("said lost", how is TapPayerLink.Handover.Lost)
        assertNotNull("and the link let go at once: nothing of the change's to wait for", air.gaveUp)
        air.releaseWrites()
        air.settle()
        assertEquals("no more of the payment written", before, air.written.size)
    }

    /** H1: a person deciding the price for longer than 90 s seals no 504: the payment that follows is taken and answered. */
    @Test
    fun anAskingBeforeThePaymentArmsNoAnswerClock() {
        val air = TapAir()
        air.link()
        assertTrue(air.receiver.sendAsking())
        air.settle()
        assertTrue("a stop is not held by a price card's asking", !air.receiver.busy)
        air.advance(TapReceiverLink.ASKING_WAIT + 5.0)
        val how = air.pay("{\"proofs\":[]}")
        assertEquals("the receiver's page got the payment", 1, air.payments.size)
        assertTrue("and answered it: $how", how is TapPayerLink.Handover.Answered)
    }

    /** H2: a payment of one piece has its answer clock too; before, only the page's own 40 s wait ended it. */
    @Test
    fun aOnePiecePaymentHasItsAnswerClock() {
        // a write long enough for the whole padded payment in one piece
        val air = TapAir(mtu = 9_000)
        air.paid = { _, _ -> }
        air.link()
        val body = "{\"proofs\":[]}"
        var how: TapPayerLink.Handover? = null
        val before = air.written.size
        air.payer.send(body) { how = it }
        air.settle()
        assertEquals("one piece", before + 1, air.written.size)
        // the receiver's answer never reaches this phone (its own clock's 504 is lost on the air too)
        air.payerAway = true
        air.advance(TapPayerLink.resultWait(body) + 1.0)
        assertTrue("said lost at the clock: $how", how is TapPayerLink.Handover.Lost)
    }

    /** H3: the first leg's clock running out while a second leg waits leaves the second leg its own answer. */
    @Test
    fun anEarlierLegsClockLeavesTheLaterLegItsAnswer() {
        val air = TapAir()
        val keeps = ArrayList<(Boolean) -> Unit>()
        air.keepChange = { _, keep -> keeps.add(keep) }
        air.link()
        air.pay("{\"proofs\":[{\"amount\":32}]}")
        val first = ArrayList<ChangeHandover.Word>()
        val second = ArrayList<ChangeHandover.Word>()
        air.receiver.handOverChange("cashuBfirst") { first.add(it) }
        air.settle()
        air.advance(TapReceiverLink.CHANGE_ANSWER_WAIT - 1.0)
        air.receiver.handOverChange("cashuBsecond") { second.add(it) }
        air.settle()
        air.advance(1.1)
        assertEquals("the first leg ran out", listOf(ChangeHandover.Word.NOT_HANDED), first)
        assertEquals(2, keeps.size)
        keeps[1](true)
        air.settle()
        assertEquals("the second leg hears its own KEPT", listOf(ChangeHandover.Word.KEPT), second)
        assertEquals("the first is told nothing more", listOf(ChangeHandover.Word.NOT_HANDED), first)
    }

    /** H4: one notification whose callback never comes costs one second, not a second for every later piece. */
    @Test
    fun oneLostCallbackDoesNotSlowEveryLaterPiece() {
        val air = GattAir(mtu = 23)
        air.link()
        assertNotNull(air.offer)
        val p = air.bluetooth.peripheral
        p.holdSent = true
        assertTrue(air.receiver.sendTerms("{\"v\":2,\"req\":\"" + "x".repeat(300) + "\"}"))
        air.settle()
        val first = p.notifications.size
        // the first piece's callback never comes: the stall clock goes on to the second
        p.forgetSent()
        air.advance(TapGattServer.NOTIFY_STALL + 0.1)
        assertEquals(first + 1, p.notifications.size)
        // the second piece's callback comes, and is taken for the first's
        p.releaseSent("payer-1")
        air.settle()
        // from here callbacks come as they should; the second stalls once, and then every piece goes at once
        p.holdSent = false
        air.advance(TapGattServer.NOTIFY_STALL + 0.1)
        val after = p.notifications.size
        air.advance(0.05)
        assertTrue("the rest went without a stall each ($after then ${p.notifications.size})", p.notifications.size >= first + 5)
    }

    /** H5: a stop while the page writes the change down waits for the word that it was kept, then closes. */
    @Test
    fun aStopWaitsForTheWordThatTheChangeWasKept() {
        val air = TapAir()
        var keep: ((Boolean) -> Unit)? = null
        air.keepChange = { _, k -> keep = k }
        air.link()
        air.pay("{\"proofs\":[{\"amount\":32}]}")
        val words = ArrayList<ChangeHandover.Word>()
        air.receiver.handOverChange("cashuBchange") { words.add(it) }
        air.settle()
        assertNotNull(keep)
        air.payer.stop()
        air.settle()
        assertTrue("not closed while the change is written down", !air.payerClosed)
        keep!!(true)
        air.settle()
        assertEquals(listOf(ChangeHandover.Word.KEPT), words)
        assertTrue("then closed", air.payerClosed)
    }

    /** H5: a question (M12) that did not go took its place in the count: with no answer waited for, the held link goes. */
    @Test
    fun aQuestionThatDidNotGoLetsTheHeldLinkGo() {
        val air = TapAir()
        air.link()
        val how = air.pay("{\"proofs\":[]}")
        assertTrue(how is TapPayerLink.Handover.Answered)
        assertNull(air.gaveUp)
        air.failWrites = 1
        air.payer.askAgain()
        air.settle()
        assertNotNull("let go: the next word would not open at the receiver", air.gaveUp)
    }

    /** Terms after the payment went are not heard: they are before the payment, never after. */
    @Test
    fun termsAfterThePaymentAreNotHeard() {
        val air = TapAir()
        air.paid = { _, _ -> }
        air.link()
        var how: TapPayerLink.Handover? = null
        air.payer.send("{\"proofs\":[]}") { how = it }
        air.settle()
        assertNull(how)
        assertTrue("the receiver sends no terms once the payment is here", !air.receiver.sendTerms("{\"v\":2,\"req\":\"creqAlater\"}"))
        air.settle()
        assertTrue("no terms heard after paying", air.terms.isEmpty())
        assertNull("the link goes on", air.gaveUp)
    }

    /** A stop waiting when the payment arrives cannot cut it: its deadline moves out to the payment's answer (iOS review of rt2). */
    @Test
    fun aStopWaitingWhenThePaymentArrivesWaitsForItsAnswer() {
        val air = TapAir(mtu = 23)
        var answer: ((Int, String) -> Unit)? = null
        air.paid = { _, a -> answer = a }
        air.link()
        air.holdWrites = true
        var how: TapPayerLink.Handover? = null
        val body = "{\"proofs\":[{\"amount\":1,\"secret\":\"" + "a".repeat(200) + "\"}]}"
        air.payer.send(body) { how = it }
        air.settle()
        // one piece lands: the payment is arriving, so a stop waits for it
        air.releaseWrites()
        air.holdWrites = true
        air.settle()
        assertTrue("a stop mid-arrival waits", !air.receiver.stop())
        // the rest lands twenty seconds on, past most of the stop's first deadline
        air.advance(20.0)
        air.releaseWrites()
        air.settle()
        assertNotNull("the payment arrived", answer)
        air.advance(15.0)
        assertTrue("still up for the payment crossing", !air.receiverClosed)
        answer!!(200, "")
        air.settle()
        assertTrue("answered: $how", how is TapPayerLink.Handover.Answered)
    }

    /**
     * L2 (REVIEW-rt2): the last piece of a message is given up on, nothing is in the air when its failure comes late, and
     * the failure is still not swallowed: the message is said to have a hole.
     */
    @Test
    fun aLateFailureWithNothingInTheAirIsStillAHole() {
        val air = GattAir(mtu = 512)
        air.link()
        assertNotNull(air.offer)
        val p = air.bluetooth.peripheral
        p.holdSent = true
        assertTrue(air.receiver.sendTerms("{\"v\":2}"))
        air.settle()
        // no callback comes: the stall clock gives up on each piece in turn, until nothing is left in the air
        var sent = -1
        var rounds = 0
        while (sent != p.notifications.size) {
            sent = p.notifications.size
            p.forgetSent()
            air.advance(TapGattServer.NOTIFY_STALL + 0.1)
            rounds++
        }
        assertTrue("every piece went within the credit's memory ($rounds rounds)", rounds * (TapGattServer.NOTIFY_STALL + 0.1) < TapGattServer.STALE_KEPT)
        // then the first piece's failure comes, late
        p.sentSays("payer-1", 257)
        air.settle()
        assertTrue("told: a piece did not go", air.diary.any { it.contains("the rest of that message") })
        assertEquals("and nothing resent", sent, p.notifications.size)
    }

    /**
     * L2 (REVIEW-rt2): a failure for an abandoned piece that comes later than [TapGattServer.STALE_FOR] is still known for a
     * late one: the piece in the air now (which may have gone) is not resent, and the message is said to have a hole.
     */
    @Test
    fun aFailureLaterThanTheCreditResendsNothing() {
        val air = GattAir(mtu = 23)
        air.link()
        assertNotNull(air.offer)
        val p = air.bluetooth.peripheral
        p.holdSent = true
        assertTrue(air.receiver.sendTerms("{\"v\":2,\"req\":\"" + "x".repeat(300) + "\"}"))
        air.settle()
        // no callback comes for any piece: the stall clock moves on, one piece a second
        var t = 0.0
        while (t < TapGattServer.STALE_FOR + 1.2) {
            p.forgetSent()
            air.advance(0.5)
            t += 0.5
        }
        val now = p.notifications.size
        assertTrue("a piece is in the air", now >= 3)
        // the first piece's failure, late: not the piece in the air's
        p.sentSays("payer-1", 257)
        air.settle()
        assertEquals("the piece in the air is not resent", now, p.notifications.size)
        assertTrue(air.diary.any { it.contains("the rest of that message") })
    }
}
