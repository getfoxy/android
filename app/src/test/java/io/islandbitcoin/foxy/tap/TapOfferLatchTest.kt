package io.islandbitcoin.foxy.tap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Outside audit B4-H01 (iOS 6b61cd6f, TapLink.swift `TapOffered`): once receiver A's offer is in, A's four digits are on
 * this screen. A Bluetooth reset, the held link dropping, or the payment's clock running out each let that link go and
 * looked again, and the look linked to whatever Foxy receiver was touching: a new link with its own session, and the
 * payment the page then handed over went over it, sealed for phone B while A's code was on the screen. Now nothing links
 * again in a listen that has an offer, and a payment is sealed only with the session the offer came over. Before an offer
 * a reset still looks again (REL-CONN-12).
 */
class TapOfferLatchTest {
    private val body = "{\"proofs\":[]}"

    /** iOS testAnOfferTakenLinksNobodyElseAndSealsOnlyItsOwnSession: the latch's rule on its own. */
    @Test
    fun anOfferTakenLinksNobodyElseAndSealsOnlyItsOwnSession() {
        val a = TapSession(TapSession.Role.PAYER, UUID.randomUUID())
        val b = TapSession(TapSession.Role.PAYER, UUID.randomUUID())
        val offered = TapOffered<TapSession>()
        // before an offer: links may start (a reset looks again, REL-CONN-12), and nothing may be sealed yet
        assertTrue(offered.mayLink)
        assertFalse(offered.seals(a))
        offered.take(a)
        // after it: no new link; A's session seals, B's (made after a reset or a dropped word) and none at all do not
        assertFalse("a payer re-linked after its offer's code was on the screen", offered.mayLink)
        assertTrue(offered.seals(a))
        assertFalse("the payment was sealed to a receiver whose code was never shown", offered.seals(b))
        assertFalse(offered.seals(null))
    }

    /** A's offer is in; then A is far and B is touching. */
    private fun offeredByA(): Triple<PayerAir, AirReceiver, AirReceiver> {
        val air = PayerAir()
        val a = air.receiver("AA:01")
        a.rssi = -30
        a.onAir()
        air.payer.start()
        air.settle()
        air.hear(3.0)
        assertNotNull("no offer from A: ${air.diary.joinToString("\n")}", air.offer)
        assertTrue(air.payer.holding)
        a.rssi = -100
        val b = air.receiver("BB:02")
        b.rssi = -30
        b.onAir()
        return Triple(air, a, b)
    }

    private fun connects(air: PayerAir) = air.centrals.flatMap { it.connects }

    private fun assertNobodyElse(air: PayerAir, b: AirReceiver, road: String) {
        assertEquals("$road: the payer linked again after A's offer", listOf("AA:01"), connects(air))
        assertEquals("$road: a second offer reached the page", 1, air.offers)
        assertFalse("$road: B showed a code", TapStage.CODE in b.stages)
        val how = air.pay(body)
        assertTrue("$road: the payment was handed over a link whose code was never shown: $how", how is TapPayerLink.Handover.Lost)
        assertTrue("$road: B was paid", b.payments.isEmpty())
    }

    @Test
    fun aBluetoothResetAfterTheOfferLinksNobodyElse() {
        val (air, _, b) = offeredByA()
        air.bluetooth.setPower(TapBluetooth.Power.OFF)
        air.settle()
        air.bluetooth.setPower(TapBluetooth.Power.ON)
        air.settle()
        air.hear(5.0)
        assertFalse("the radio back after an offer starts no scan", air.c.scanning)
        assertNobodyElse(air, b, "a Bluetooth reset")
    }

    @Test
    fun theHeldLinkDroppingAfterTheOfferLinksNobodyElse() {
        val (air, a, b) = offeredByA()
        air.c.drop(a.address)
        air.settle()
        air.hear(5.0)
        assertFalse(air.payer.holding)
        assertNobodyElse(air, b, "a dropped link")
    }

    @Test
    fun thePaymentsClockRunningOutLinksNobodyElse() {
        val (air, a, b) = offeredByA()
        // A takes the payment and its answer never comes back: the payment's clock gives the held link up
        air.c.deaf.add(a.address)
        val first = air.pay(body, TapPayerLink.resultWait(body) + 2.0)
        assertTrue("$first", first is TapPayerLink.Handover.Lost)
        air.hear(5.0)
        assertNobodyElse(air, b, "the payment's clock")
    }

    /** REL-CONN-12 kept: before any offer, a Bluetooth reset still looks again, and a receiver touching links and is paid. */
    @Test
    fun aResetBeforeAnOfferStillLooksAgain() {
        val air = PayerAir()
        air.payer.start()
        air.settle()
        air.bluetooth.setPower(TapBluetooth.Power.OFF)
        air.settle()
        air.bluetooth.setPower(TapBluetooth.Power.ON)
        air.settle()
        assertTrue("the radio back before an offer scans again", air.c.scanning)
        val a = air.receiver("AA:01")
        a.rssi = -30
        a.onAir()
        air.hear(3.0)
        assertNotNull(air.offer)
        val how = air.pay(body)
        assertTrue("$how", how is TapPayerLink.Handover.Answered)
        assertEquals(listOf(body), a.payments)
    }

    /**
     * Audit M06 (iOS 6b61cd6f): a late failure from a phone the payer is not on dropped the link in hand. Android's
     * callbacks already answer only the target; this pins it: none of them touches the held link.
     */
    @Test
    fun callbacksFromAPhoneThatIsNotTheTargetLeaveTheHeldLinkAlone() {
        val (air, a, _) = offeredByA()
        val stray = "CC:03"
        air.payer.connectFailed(stray)
        air.payer.servicesFound(stray, null)
        air.payer.wrote(stray, TapCrypto.inCharacteristic(a.receiver.link.service), "ATT error 14")
        air.payer.disconnected(stray, "gone")
        air.settle()
        assertTrue("the held link was let go for another phone's callback", air.payer.holding)
        val how = air.pay(body)
        assertTrue("$how", how is TapPayerLink.Handover.Answered)
        assertEquals(listOf(body), a.payments)
    }
}
