package io.islandbitcoin.foxy.tap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The paying phone's radio when Android's Bluetooth is having a bad day (REL-CONN-40, REL-CONN-41, PERF-APP-10):
 * connects that fail with GATT 133 are rested before the next, a busy write is tried again, a discovery Android
 * would not start is tried once more, the signal reading goes beside the queue, a link let go is closed once it is
 * down, a scan Android refuses at once is started again, the scan's budget counts on the clock that goes on in sleep,
 * the link asks for the high priority while busy, each write fits the MTU, and a receiver with no model is not
 * waited on for one.
 */
class TapRadioReliabilityTest {
    private fun drain(clock: FakeClock) {
        while (clock.runDue()) Unit
    }

    // MARK: the queue

    @Test
    fun aWriteAndroidCallsBusyIsTriedAgainAfter50100And200Ms() {
        val clock = FakeClock()
        val q = TapGattQueue(clock)
        val tries = ArrayList<Double>()
        val failed = ArrayList<String>()
        var answers = listOf(TapGattQueue.BUSY, TapGattQueue.BUSY, TapGattQueue.TOOK)
        val t0 = clock.now()
        q.addCoded("a write", GattAnswer.WRITE, start = {
            tries.add(clock.now() - t0)
            answers.first().also { answers = answers.drop(1) }
        }, failed = { failed.add(it) })
        var next = false
        q.add("next", GattAnswer.READ, start = { next = true; true }, failed = { failed.add(it) })
        assertEquals("tried once, busy", 1, tries.size)
        assertFalse("what is behind it waits", next)
        assertFalse("an answer before it was taken is someone else's", q.done(GattAnswer.WRITE))
        clock.advance(0.05)
        assertEquals(2, tries.size)
        clock.advance(0.1)
        assertEquals(3, tries.size)
        assertEquals(listOf(0.0, 0.05, 0.15), tries.map { Math.round(it * 1000) / 1000.0 })
        assertEquals("a write", q.inFlight)
        assertTrue(q.done(GattAnswer.WRITE))
        assertTrue(next)
        assertEquals(emptyList<String>(), failed)
    }

    @Test
    fun aWriteStillBusyAfterThreeMoreTriesFails() {
        val clock = FakeClock()
        val q = TapGattQueue(clock)
        var tries = 0
        val failed = ArrayList<String>()
        q.addCoded("a write", GattAnswer.WRITE, start = { tries++; TapGattQueue.BUSY }, failed = { failed.add(it) })
        clock.advance(1.0)
        assertEquals("the first and three more", 4, tries)
        assertEquals(listOf("Android would not take a write"), failed)
        assertNull(q.inFlight)
    }

    @Test
    fun aWriteRefusedForAnotherReasonIsNotTriedAgain() {
        val clock = FakeClock()
        val q = TapGattQueue(clock)
        var tries = 0
        val failed = ArrayList<String>()
        q.addCoded("a write", GattAnswer.WRITE, start = { tries++; TapGattQueue.REFUSED }, failed = { failed.add(it) })
        clock.advance(1.0)
        assertEquals(1, tries)
        assertEquals(1, failed.size)
    }

    @Test
    fun aDiscoveryAndroidWouldNotStartIsTriedOnceMoreAfter150Ms() {
        val clock = FakeClock()
        val q = TapGattQueue(clock)
        val tries = ArrayList<Double>()
        val failed = ArrayList<String>()
        var takes = false
        val t0 = clock.now()
        q.add("discovery", GattAnswer.DISCOVERY, start = { tries.add(clock.now() - t0); takes }, failed = { failed.add(it) }, again = TapGattQueue.DISCOVERY_AGAIN)
        clock.advance(0.149)
        assertEquals(1, tries.size)
        takes = true
        clock.advance(0.002)
        assertEquals(2, tries.size)
        assertEquals("discovery", q.inFlight)
        assertTrue(q.done(GattAnswer.DISCOVERY))
        assertEquals(emptyList<String>(), failed)

        // refused twice: failed after the one more try
        val q2 = TapGattQueue(clock)
        var n = 0
        q2.add("discovery", GattAnswer.DISCOVERY, start = { n++; false }, failed = { failed.add(it) }, again = TapGattQueue.DISCOVERY_AGAIN)
        clock.advance(1.0)
        assertEquals(2, n)
        assertEquals(1, failed.size)
    }

    // MARK: the signal reading beside the queue

    @Test
    fun aSignalReadingThatNeverComesBackHoldsUpNoWrite() {
        val clock = FakeClock()
        val q = TapGattQueue(clock)
        val rssi = TapRssiRead(clock)
        var readings = 0
        var failed = 0
        rssi.ask(start = { readings++; true }, failed = { failed++ })
        var wrote = -1.0
        val t0 = clock.now()
        q.add("a write", GattAnswer.WRITE, start = { wrote = clock.now() - t0; true }, failed = {})
        assertEquals("the write went at once", 0.0, wrote, 0.0)
        // a second reading while one is out is answered failed, and nothing more is asked of Android
        rssi.ask(start = { readings++; true }, failed = { failed++ })
        drain(clock)
        assertEquals(1, readings)
        assertEquals(1, failed)
        clock.advance(TapRssiRead.TIMEOUT)
        assertEquals("given up on after 1.5 s", 2, failed)
        assertFalse(rssi.inFlight)
        assertFalse("its late answer is dropped", rssi.answered())
        // and the next one goes
        rssi.ask(start = { readings++; true }, failed = { failed++ })
        assertTrue(rssi.answered())
        clock.advance(5.0)
        assertEquals(2, failed)
    }

    @Test
    fun theSourceReadsTheSignalBesideTheQueue() {
        val src = mainSource("AndroidTapCentral.kt")
        assertFalse("no signal reading queued", src.contains("GattAnswer.RSSI"))
        assertTrue(src.contains("link.rssi.ask("))
    }

    // MARK: letting a link go

    @Test
    fun aLinkLetGoIsClosedOnceItIsDownAndNeverTwice() {
        val clock = FakeClock()
        val said = ArrayList<String>()
        val c = TapGattCloser(clock)
        c.drop(disconnect = { said.add("disconnect") }, close = { said.add("close") })
        assertEquals("disconnected now, not closed on the same tick", listOf("disconnect"), said)
        assertTrue(c.closing)
        clock.advance(0.2)
        c.disconnected()
        assertEquals(listOf("disconnect", "close"), said)
        clock.advance(1.0)
        c.disconnected()
        c.drop(disconnect = { said.add("disconnect") }, close = { said.add("close") })
        assertEquals("never twice", listOf("disconnect", "close"), said)
    }

    @Test
    fun aLinkThatNeverSaysItIsDownIsClosedAfterHalfASecond() {
        val clock = FakeClock()
        val said = ArrayList<String>()
        val c = TapGattCloser(clock)
        c.drop(disconnect = { said.add("disconnect") }, close = { said.add("close") })
        clock.advance(0.49)
        assertEquals(listOf("disconnect"), said)
        clock.advance(0.02)
        assertEquals(listOf("disconnect", "close"), said)
        c.disconnected()
        assertEquals(listOf("disconnect", "close"), said)
    }

    // MARK: the connection priority

    @Test
    fun aBusyLinkAsksForTheHighPriorityAndGoesBackToBalancedAfterTenIdleSeconds() {
        val clock = FakeClock()
        val asked = ArrayList<Boolean>()
        val pace = TapLinkPace(clock, { asked.add(it) })
        pace.busy()
        pace.busy()
        assertEquals("asked once", listOf(true), asked)
        clock.advance(9.0)
        pace.busy()
        clock.advance(9.9)
        assertEquals("busy again moves the idle clock", listOf(true), asked)
        clock.advance(0.2)
        assertEquals(listOf(true, false), asked)
        pace.busy()
        assertEquals(listOf(true, false, true), asked)
        pace.close()
        clock.advance(20.0)
        pace.busy()
        assertEquals("nothing asked of a link let go", listOf(true, false, true), asked)
    }

    @Test
    fun theSourceFindsTheServicesBeforeAskingTheMtu() {
        val src = mainSource("AndroidTapCentral.kt")
        val discover = src.substringAfter("override fun discover(device: String) {").substringBefore("\n    }")
        assertTrue(discover.contains("discoverServices()"))
        assertFalse("no MTU before the services", discover.contains("requestMtu"))
        assertTrue(src.contains("CONNECTION_PRIORITY_HIGH"))
    }

    // MARK: the scan

    @Test
    fun theScanBudgetCountsOnTheClockThatGoesOnInSleep() {
        val clock = FakeClock()
        var elapsed = 5000.0
        val budget = TapScanBudget(elapsed = { elapsed })
        var starts = 0
        val cycle = TapScanCycle(clock, budget, start = { starts++; true }, stop = {}, lost = {})
        repeat(TapScanBudget.MOST) {
            assertTrue(cycle.startScan())
            cycle.stopScan()
        }
        assertEquals(TapScanBudget.MOST, starts)
        // an hour asleep: the uptime clock (the payer's) stood still, the elapsed one did not
        elapsed += 3600.0
        assertTrue(cycle.startScan())
        assertEquals("started at once, not held for the budget", TapScanBudget.MOST + 1, starts)
        assertTrue(cycle.scanning)
    }

    @Test
    fun theScanRestsForALinkOnlyWhileTheBudgetHasRoomAndStartsAgainOnceItIsUp() {
        val clock = FakeClock()
        val budget = TapScanBudget(elapsed = { clock.now() })
        val events = ArrayList<String>()
        val cycle = TapScanCycle(clock, budget, start = { events.add("start"); true }, stop = { events.add("stop") }, lost = { events.add("lost") })
        cycle.startScan()
        assertTrue(cycle.pause())
        assertFalse(cycle.scanning)
        assertTrue(cycle.paused)
        cycle.resume()
        assertTrue(cycle.scanning)
        assertEquals(listOf("start", "stop", "start"), events)
        var pauses = 1
        while (cycle.pause()) {
            pauses++
            cycle.resume()
        }
        assertEquals("paused while the restart and one more fit in Android's five", 3, pauses)
        assertEquals(4, events.count { it == "start" })
        assertTrue("no room: the scan keeps going", cycle.scanning)
        // and a pause whose link never says anything ends by itself
        clock.advance(TapScanBudget.WINDOW + 1)
        assertTrue(cycle.pause())
        clock.advance(TapScanCycle.PAUSE_MOST)
        assertTrue(cycle.scanning)
        assertFalse(cycle.paused)
        assertEquals(0, events.count { it == "lost" })
        // a scan stopped while it rests is not started by the resume
        assertTrue(cycle.pause())
        cycle.stopScan()
        cycle.resume()
        assertFalse(cycle.scanning)
    }

    @Test
    fun aScanAndroidRefusesAtOnceIsTriedAgainAfterOneThenTwoSeconds() {
        val air = PayerAir()
        val r = air.receiver("AA:01")
        r.onAir()
        air.payer.start()
        air.settle()
        air.c.refuseScans = 2
        // put away and back: the payer starts its scan afresh, and Android refuses it on the spot, with no onScanFailed
        air.payer.foreground(false)
        air.payer.foreground(true)
        air.settle()
        assertFalse(air.c.scanning)
        assertTrue(air.diary.any { it.contains("Android would not start a scan; trying again in 1 s") })
        air.hear(1.05)
        assertFalse("the retry's own refusal is tried again too", air.c.scanning)
        assertTrue(air.diary.any { it.contains("trying again in 2 s") })
        air.hear(2.0)
        assertTrue(air.c.scanning)
        air.hear(4.0)
        assertNotNull(air.offer)
    }

    // MARK: connects that fail

    @Test
    fun aReceiverThatWillNotConnectIsRestedLongerEachTimeAndAfreshOnceItDoes() {
        val (air, _) = listening()
        air.c.refuse.add("AA:01")
        air.hear(9.0)
        val gaps = air.c.connectTimes.zipWithNext { a, b -> b - a }
        assertTrue("connected at least four times: ${air.c.connectTimes}", gaps.size >= 3)
        assertTrue("0.4 s, then 1, then 2.5: $gaps", gaps[0] >= 0.4 - 1e-9 && gaps[1] >= 1.0 - 1e-9 && gaps[2] >= 2.5 - 1e-9)
        assertTrue(air.diary.any { it.contains("not connected to again for 0.4 s") })
        air.c.refuse.clear()
        air.hear(8.0)
        assertNotNull(air.offer)
    }

    @Test
    fun aDiscoveryThatFailsRestsTheReceiverToo() {
        val (air, _) = listening()
        air.c.discoveryFails["AA:01"] = 2
        air.hear(1.0)
        val gaps = air.c.connectTimes.zipWithNext { a, b -> b - a }
        assertTrue(gaps.isNotEmpty() && gaps[0] >= 0.4 - 1e-9)
        air.hear(4.0)
        assertNotNull(air.offer)
    }

    // MARK: the writes and the model

    @Test
    fun eachWriteFitsTheMtuSoTheStackMakesNoLongWrite() {
        val (air, r) = listening()
        air.c.saysMtu = true
        air.hear(3.0)
        assertNotNull(air.offer)
        val body = "{\"proofs\":[" + (1..40).joinToString(",") { "{\"amount\":$it,\"secret\":\"${"ab".repeat(32)}\"}" } + "]}"
        val how = air.pay(body)
        assertTrue("answered: $how", how is TapPayerLink.Handover.Answered)
        assertEquals(1, r.payments.size)
        val writes = air.c.requests.filter { it.startsWith("write ") }.map { it.removePrefix("write ").toInt() }
        assertTrue(writes.isNotEmpty())
        assertTrue("each at most MTU - 3: $writes", writes.all { it <= air.mtu - 3 })
        assertTrue("no long write", air.c.requests.none { it.startsWith("prepare") || it == "execute" })
        assertEquals(182, TapPayer.writeLength(185))
        assertEquals(512, TapPayer.writeLength(517))
        assertEquals(20, TapPayer.writeLength(23))
    }

    @Test
    fun aReceiverThatServesNoModelGetsItsCardWithoutTheModelWait() {
        // an Android receiver serves no Device Information: the card goes up as soon as the link is ready
        val (air, r) = listening(rssi = -50)
        r.model = null
        r.linkRssi = -50
        val t0 = air.clock.now()
        var upAt: Double? = null
        repeat(30) {
            air.hear(0.1)
            if (upAt == null && TapStage.NEARBY in r.stages) upAt = air.clock.now() - t0
        }
        val at = upAt ?: error("no card on the receiver: ${air.diary.joinToString("\n")}")
        assertTrue("up in $at s, well before MODEL_WAIT", at < TapPayer.MODEL_WAIT)
    }

    // MARK: the receiver's notifications (REL-CONN-57)

    @Test
    fun aPieceTheRadioWillNotTakeAgainAtOnceGoesAMomentLaterAndThePaymentIsAnswered() {
        val air = GattAir(mtu = 23)
        air.link()
        val p = air.bluetooth.peripheral
        p.holdSent = true
        // the answer's first piece never reaches the payer (the fake hands every notification over; Android's failed one does not)
        air.payerAway = true
        var how: TapPayerLink.Handover? = null
        air.payer.send("{\"proofs\":[]}") { how = it }
        air.settle()
        air.payerAway = false
        val before = p.notifications.size
        val inAir = p.notifications.last()
        // Android says the piece did not go, and will not take it again on the spot
        p.refuseNotifications = 1
        p.sentSays("payer-1", 257)
        air.settle()
        assertEquals("not dropped, not sent yet", before, p.notifications.size)
        air.advance(TapGattServer.RESEND_WAIT + 0.01)
        assertEquals("the same piece, a moment later", before + 1, p.notifications.size)
        org.junit.Assert.assertArrayEquals(inAir.third, p.notifications.last().third)
        assertTrue(air.diary.none { it.contains("the rest of that message") })
        p.holdSent = false
        p.releaseSent("payer-1")
        air.advance(1.0)
        assertTrue("answered: $how\n" + air.diary.joinToString("\n"), how is TapPayerLink.Handover.Answered)
    }

    @Test
    fun aPieceLostForGoodPartWayThroughAMessageLetsThePayerGo() {
        val air = GattAir(mtu = 23)
        air.link()
        val p = air.bluetooth.peripheral
        p.holdSent = true
        var how: TapPayerLink.Handover? = null
        air.payer.send("{\"proofs\":[]}") { how = it }
        air.settle()
        // the first piece of the answer went; the second does not, however often it is sent
        p.releaseSent("payer-1")
        air.settle()
        repeat(TapGattServer.MOST_RESENDS + 1) {
            p.sentSays("payer-1", 257)
            air.settle()
        }
        assertTrue(air.diary.any { it.contains("the rest of that message") })
        assertEquals("the payer, holding half a frame, is let go", listOf("payer-1"), p.letGo)
        assertFalse(air.central.isConnected)
        assertTrue("told it is lost, never answered with a hole: $how", how is TapPayerLink.Handover.Lost)
    }

    @Test
    fun aMessageOfOnePieceLostLeavesTheLinkUp() {
        val air = GattAir(mtu = 512)
        air.link()
        val p = air.bluetooth.peripheral
        p.holdSent = true
        assertTrue(air.receiver.sendTerms("{\"v\":2}"))
        air.settle()
        repeat(TapGattServer.MOST_RESENDS + 1) {
            p.sentSays("payer-1", 257)
            air.settle()
        }
        assertTrue(air.diary.any { it.contains("the rest of that message") })
        assertEquals("nothing of it reached the payer: nothing to let go", emptyList<String>(), p.letGo)
        assertTrue(air.central.isConnected)
    }

    @Test
    fun anMtuSaidBeforeTheConnectIsKept() {
        val air = GattAir()
        air.onAir()
        val server = air.bluetooth.peripheral.server
        server.mtuChanged("payer-9", 185)
        server.connected("payer-9")
        assertEquals(182, server.notifyLength("payer-9"))
        server.connected("payer-8")
        assertEquals(20, server.notifyLength("payer-8"))
    }

    @Test
    fun aDoorByteLostForGoodIsOwedAgain() {
        val air = GattAir()
        air.onAir()
        air.central.connect()
        air.settle()
        val p = air.bluetooth.peripheral
        val layout = TapGatt.Layout(air.receiver.link.service)
        p.holdSent = true
        air.central.cccd(layout.nearLeft.uuid, TapGatt.NOTIFY_ON)
        air.settle()
        fun doorBytes() = p.notifications.count { it.second == layout.nearLeft.uuid }
        assertEquals(1, doorBytes())
        repeat(TapGattServer.MOST_RESENDS + 1) {
            p.sentSays("payer-1", 257)
            air.settle()
        }
        assertEquals("sent, resent three times, then owed and said again", 1 + TapGattServer.MOST_RESENDS + 1, doorBytes())
    }

    private fun listening(rssi: Int = -30): Pair<PayerAir, AirReceiver> {
        val air = PayerAir()
        val r = air.receiver("AA:01")
        r.rssi = rssi
        r.onAir()
        air.payer.start()
        air.settle()
        return air to r
    }

    private fun mainSource(name: String): String =
        java.io.File(System.getProperty("foxy.mainSrc") ?: "src/main/java", "io/islandbitcoin/foxy/tap/$name").readText()
}
