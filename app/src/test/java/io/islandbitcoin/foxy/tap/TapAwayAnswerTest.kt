package io.islandbitcoin.foxy.tap

import io.islandbitcoin.foxy.bridge.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review of b4/radio round 2, M1 on Android: a payment handed over by tap and Foxy put away before the answer was heard.
 * Android's clock runs on while Foxy is away, so the payment's 35 s came due there and said it lost; the page then sent the
 * same token over the request's own way, and the person saw NOT PAID for a payment the receiver had taken. Now the return
 * decides: the ask-again (M12) and its own six seconds, or, with no ask-again, lost after [TapPayerLink.ASK_AGAIN_ROOM].
 */
class TapAwayAnswerTest {
    private val body = "{\"proofs\":\"" + "x".repeat(900) + "\"}"

    private fun TapPayerLink.Handover?.ok(): Boolean {
        val a = this as? TapPayerLink.Handover.Answered ?: return false
        return (Json.parse(a.text) as Map<*, *>)["ok"] == true
    }

    @Test
    fun anAnswerMissedWhileFoxyWasAwayFortySecondsIsAskedForOnTheReturn() {
        val air = TapAir()
        air.link()
        var how: TapPayerLink.Handover? = null
        air.payer.send(body) { how = it }
        air.payerAway = true                       // put away: the receiver's M6 goes unheard
        air.payer.foreground(false)
        air.settle()
        assertEquals("the receiver took it", listOf(body), air.payments)
        air.advance(40.0)                          // past the payment's 35 s, while away
        assertNull("the payment was said lost while Foxy was away", how)
        air.payerAway = false
        air.payer.foreground(true)
        air.advance(0.4)                           // TapBridge WOKE_AFTER
        air.payer.askAgain()
        air.settle()
        assertTrue("the answer said again after the return is the one heard: $how", how.ok())
    }

    @Test
    fun withNoAskAgainAfterTheReturnItIsLostOnceItsRoomIsUp() {
        val air = TapAir()
        air.link()
        var how: TapPayerLink.Handover? = null
        air.payer.send(body) { how = it }
        air.payerAway = true
        air.payer.foreground(false)
        air.advance(120.0)
        assertNull(how)
        air.payer.foreground(true)                 // and no ask-again goes out
        air.advance(TapPayerLink.ASK_AGAIN_ROOM - 0.5)
        assertNull("lost before the ask-again had its room", how)
        air.advance(1.0)
        assertTrue("never lost: $how", how is TapPayerLink.Handover.Lost)
    }

    @Test
    fun inFrontAllAlongAnUnansweredPaymentIsLostAtItsClockAsBefore() {
        val air = TapAir()
        air.link()
        var how: TapPayerLink.Handover? = null
        air.payer.send(body) { how = it }
        air.payerAway = true                       // the answer lost on the air, Foxy in front
        air.settle()
        air.advance(TapPayerLink.resultWait(body) + 0.5)
        assertTrue("not lost at its clock: $how", how is TapPayerLink.Handover.Lost)
    }
}
