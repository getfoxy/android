package io.islandbitcoin.foxy.tap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Outside audit M02 (iOS 69d90b6f, TapRadioTests): the receiver takes only its own service's answer. After a Bluetooth
 * reset the receiver puts the same service up again on a new GATT server; an `onServiceAdded` for the service handed to
 * the server from before the reset could still arrive after it. It set `added` with no service up, and the receiver went
 * on the air advertising a service nobody could find, until TAP was pressed again.
 *
 * [FakePeripheral] hands every answer back later and never drops one, as a platform glue that does not filter would.
 */
class TapServiceAnswerTest {
    /** iOS TapRadioTests.testAStaleServiceAnswerAfterAResetCountsForNothing, the type alone. */
    @Test
    fun aStaleServiceAnswerAfterAResetCountsForNothing() {
        val before = Any()
        val after = Any()
        val answer = TapAddAnswer<Any>()
        assertFalse("an answer counted with nothing handed over", answer.answers(before))
        answer.ask(before)
        answer.forget()
        assertFalse("the answer for a service from before the reset counted", answer.answers(before))
        answer.ask(after)
        assertFalse("a stale answer stood in for the new service's", answer.answers(before))
        assertTrue(answer.answers(after))
        assertFalse("one answer counted twice", answer.answers(after))
    }

    /** An answer with nothing handed over (the server never asked, or the add was refused at once) counts for nothing. */
    @Test
    fun anAnswerForNothingHandedOverPutsNothingOnTheAir() {
        val air = GattAir()
        air.receiver.start()
        val p = air.bluetooth.peripheral
        air.receiver.server.serviceAdded(p, true)
        air.receiver.arm()
        assertEquals("the unasked answer was taken: no service put up", 1, p.addCalls)
        assertEquals(0, p.startCalls)
        air.settle()
        assertTrue(p.onAir)
    }

    /** TAP pressed, the first server's answer still owed, and the radio reset: the second server is up. */
    private fun resetWithAnAnswerOwed(air: GattAir, putAway: Boolean = false, firstOk: Boolean = true): Pair<FakePeripheral, FakePeripheral> {
        air.receiver.start()
        val before = air.bluetooth.peripheral
        before.addOk = firstOk
        air.receiver.arm()
        assertEquals("the service handed to the first server", 1, before.addCalls)
        if (putAway) air.receiver.foreground(false)
        air.bluetooth.setPower(TapBluetooth.Power.OFF)
        air.bluetooth.setPower(TapBluetooth.Power.ON)
        assertEquals("a new GATT server after the reset", 2, air.bluetooth.opened.size)
        assertTrue(before.closed)
        return before to air.bluetooth.peripheral
    }

    @Test
    fun anAnswerFromBeforeAResetPutsNothingOnTheAir() {
        val air = GattAir()
        val (_, after) = resetWithAnAnswerOwed(air, putAway = true)
        assertEquals("put away: nothing handed to the new server yet", 0, after.addCalls)
        // the first server's answer arrives now, for a service the radio dropped
        air.settle()
        air.receiver.foreground(true)
        assertEquals("the stale answer was taken as the new server's: no service put up", 1, after.addCalls)
        assertEquals("on the air before its service is up", 0, after.startCalls)
        air.settle()
        assertEquals(air.receiver.link.service, after.layout?.service)
        assertTrue(after.onAir)
        assertEquals(TapStage.SEARCHING, air.stages.last())
        assertTrue(air.diary.any { it.contains("an answer for a service from before the radio went; ignored") })
    }

    @Test
    fun anAnswerFromBeforeAResetDoesNotStartTheNewServersAdvertising() {
        val air = GattAir()
        val (_, after) = resetWithAnAnswerOwed(air)
        assertEquals("the service handed to the new server", 1, after.addCalls)
        assertEquals("both answers owed, the stale one first", 2, air.bluetooth.pending.size)
        air.bluetooth.pending.removeFirst()()
        assertEquals("advertising before the new server's service is up", 0, after.startCalls)
        // the new server's own answer: now on the air
        air.settle()
        assertEquals(1, after.startCalls)
        assertTrue(after.onAir)
        assertEquals(TapStage.SEARCHING, air.stages.last())
    }

    @Test
    fun aFailureFromBeforeAResetIsNotTakenAsTheNewServicesFailure() {
        val air = GattAir()
        val (_, after) = resetWithAnAnswerOwed(air, firstOk = false)
        // the first server's no, for a service the radio dropped
        air.bluetooth.pending.removeFirst()()
        // the retry clock of a failure would hand the new server a second service while its first is still owed an answer
        air.clock.advance(TapGattServer.OFF_AIR_RETRY + 0.1)
        assertEquals("a second service handed over while the first is owed its answer", 1, after.addCalls)
        air.settle()
        air.advance(TapGattServer.OFF_AIR_RETRY + 0.1)
        assertEquals(1, after.addCalls)
        assertTrue(after.onAir)
        assertFalse("the page told this phone cannot take a tap", air.stages.contains(TapStage.UNSUPPORTED))
        assertEquals(TapStage.SEARCHING, air.stages.last())
    }
}
