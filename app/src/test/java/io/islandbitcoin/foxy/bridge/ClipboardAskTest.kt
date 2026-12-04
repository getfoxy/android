package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * The clipboard's guard (ClipboardAsk; iOS PagePasteGuard.swift `ClipboardAsk` and FoxyBridge.swift `handleClipboard`,
 * b31/paste-prompt F6 and b32/paste-active): read only with Foxy in front (started, its window focused) and nothing of
 * Foxy's over the page, quiet for two seconds after an empty read, and an ask made a moment before the focus is back (the
 * biometric prompt going) held for it, three seconds at most, one at a time, with the whole guard asked again before the read.
 */
class ClipboardAskTest {
    private val dir = TestSupport.tempDir("clipask")
    private var unlockAnswer: String? = null
    private val env = SeedEnvironment(
        savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null },
        counters = CounterStore(dir), candidates = SeedCandidates(), wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE }, migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
        unlock = { _, _ -> unlockAnswer },
    )
    private val host = FakeHost().apply { clipboard = "lnbc80n1fromtheclipboard" }
    private var now = 50_000L
    private val bridge = FoxyBridge(host, { env }, Executor { it.run() }, false, clock = { now })

    private fun send(json: String) = bridge.onMessage(json, true, FoxyBridge.ORIGIN)
    private fun ask(id: String) = send("""{"action":"clipboard","id":"$id"}""")

    private fun replies(id: String): List<Triple<String?, String?, String?>> = host.evaluated.filter { it.contains("._scanResult(") }.map { js ->
        @Suppress("UNCHECKED_CAST")
        val list = Json.parse("[" + js.substringAfter("_scanResult(").removeSuffix(")") + "]") as List<String?>
        Triple(list[0], list[1], list[2])
    }.filter { it.first == id }

    private fun reply(id: String) = replies(id).single()

    /** Foxy in front once (its window focused), then the focus taken by something of the system's (a prompt, the shade). */
    private fun focusTakenAfterBeingInFront() {
        bridge.windowFocused()
        host.focused = false
    }

    @Test
    fun theRulesAreIOSs() {
        assertEquals(2_000L, ClipboardAsk.QUIET_MS)
        assertEquals(3_000L, ClipboardAsk.FRONT_WAIT_MS)
        assertEquals("Foxy is not in front", ClipboardAsk.refusal(false, false, false, 0, 1))
        assertEquals("a screen of Foxy's own is over the page", ClipboardAsk.refusal(true, true, false, 0, 1))
        assertEquals("a read is already out", ClipboardAsk.refusal(true, false, true, 0, 1))
        assertEquals("the last read came back empty a moment ago", ClipboardAsk.refusal(true, false, false, 2, 1))
        assertNull(ClipboardAsk.refusal(true, false, false, 1, 1))
        val read = ClipboardAsk.Step.Read
        val wait = ClipboardAsk.Step.Wait
        assertEquals(read, ClipboardAsk.onAsk(true, null, false, false, true, true))
        assertEquals(wait, ClipboardAsk.onAsk(false, null, false, false, false, false))
        assertEquals(ClipboardAsk.Step.Empty("a read is already waiting for Foxy to be in front"), ClipboardAsk.onAsk(true, null, true, false, false, false))
        assertEquals(ClipboardAsk.Step.Empty("x"), ClipboardAsk.onAsk(false, "x", false, false, false, false))
        for (case in listOf(Triple(true, false, false), Triple(false, true, false), Triple(false, false, true))) {
            assertEquals(ClipboardAsk.Step.Empty(ClipboardAsk.NOT_IN_FRONT), ClipboardAsk.onAsk(false, null, false, case.first, case.second, case.third))
        }
        assertEquals(read, ClipboardAsk.onFront(true, null, 100, 3_100, false, false, false))
        assertEquals(ClipboardAsk.Step.Empty("Foxy did not come to the front in time"), ClipboardAsk.onFront(true, null, 100, 3_101, false, false, false))
        assertEquals(ClipboardAsk.Step.Empty("Foxy did not come to the front in time"), ClipboardAsk.onFront(true, null, 100, 99, false, false, false))
        assertEquals(ClipboardAsk.Step.Empty(ClipboardAsk.NOT_IN_FRONT), ClipboardAsk.onFront(false, null, 100, 200, false, false, false))
        assertEquals(ClipboardAsk.Step.Empty("Foxy went to the background"), ClipboardAsk.onFront(true, null, 100, 200, true, false, false))
        assertEquals(ClipboardAsk.Step.Empty("Foxy's lock is still up"), ClipboardAsk.onFront(true, null, 100, 200, false, true, false))
        assertEquals(ClipboardAsk.Step.Empty("Foxy's lock is still up"), ClipboardAsk.onFront(true, null, 100, 200, false, false, true))
        assertEquals(ClipboardAsk.Step.Empty("y"), ClipboardAsk.onFront(true, "y", 100, 200, false, false, false))
    }

    @Test
    fun anAskBeforeTheFocusIsBackWaitsForItAndIsReadThen() {
        focusTakenAfterBeingInFront()
        ask("a")
        assertTrue("held, not answered", replies("a").isEmpty())
        assertEquals("and nothing read without the focus", 0, host.clipboardReads)
        assertEquals(listOf(ClipboardAsk.FRONT_WAIT_MS), host.later.map { it.first })
        now += 1_700
        host.focused = true
        bridge.windowFocused()
        assertEquals(Triple("a", "lnbc80n1fromtheclipboard", null), reply("a"))
        assertEquals(1, host.clipboardReads)
        // its time-out, later, ends nothing: answered once
        host.later.single().second.run()
        assertEquals(1, replies("a").size)
    }

    @Test
    fun anAskTheFocusNeverCameBackForIsAnsweredEmptyInThreeSeconds() {
        focusTakenAfterBeingInFront()
        ask("a")
        host.later.single().second.run()
        assertEquals(Triple("a", "", null), reply("a"))
        // the focus back after that reads nothing for it
        host.focused = true
        bridge.windowFocused()
        assertEquals(1, replies("a").size)
        assertEquals(0, host.clipboardReads)
        // and the focus back after the three seconds, before the timer ran, is too late as well
        host.focused = false
        ask("b")
        now += ClipboardAsk.FRONT_WAIT_MS + 1
        host.focused = true
        bridge.windowFocused()
        assertEquals(Triple("b", "", null), reply("b"))
        assertEquals(0, host.clipboardReads)
    }

    @Test
    fun inTheBackgroundOrJustBackFromItAnAskIsAnsweredAtOnce() {
        // a new page before Foxy was ever in front: nothing held
        host.focused = false
        ask("first")
        assertEquals(Triple("first", "", null), reply("first"))
        bridge.windowFocused()
        host.front = false
        ask("a")
        assertEquals(Triple("a", "", null), reply("a"))
        // back from the background, started but the window not focused yet: the page's lock is going up, so not held
        bridge.clipboardAway()
        host.front = true
        ask("b")
        assertEquals(Triple("b", "", null), reply("b"))
        assertTrue("nothing held", host.later.isEmpty())
        assertEquals(0, host.clipboardReads)
        // focused once: a focus taken after that is held for again
        bridge.windowFocused()
        ask("c")
        assertTrue(replies("c").isEmpty())
    }

    @Test
    fun oneAskIsHeldAtMostAndGoingAwayOrThePageGoingAnswersIt() {
        focusTakenAfterBeingInFront()
        ask("a")
        ask("b")
        assertEquals("a second is answered at once", Triple("b", "", null), reply("b"))
        assertTrue(replies("a").isEmpty())
        bridge.clipboardAway()
        assertEquals("Foxy went to the background", Triple("a", "", null), reply("a"))
        bridge.windowFocused()
        host.focused = false
        ask("c")
        bridge.pageGone()
        assertEquals("the page went", Triple("c", "", null), reply("c"))
        host.focused = true
        bridge.windowFocused()
        assertEquals(0, host.clipboardReads)
    }

    @Test
    fun underFoxysLockNothingIsHeld() {
        focusTakenAfterBeingInFront()
        ask("a")
        // the lock's prompt, answered no while the ask was held: the lock is still up
        host.biometricAnswer = "no"
        send("""{"action":"biometric","id":"f1","reason":"Unlock Foxy"}""")
        host.focused = true
        bridge.windowFocused()
        assertEquals(Triple("a", "", null), reply("a"))
        // and after that no, nothing is held at all
        host.focused = false
        ask("b")
        assertEquals(Triple("b", "", null), reply("b"))
        // a yes (the seed's own prompt here) and the next is held, and read when the focus is back
        unlockAnswer = "yes"
        send("""{"action":"biometric","id":"f2","reason":"Unlock Foxy"}""")
        assertEquals(Triple("f2", "yes", null), reply("f2"))
        now += 1_000
        ask("c")
        assertTrue(replies("c").isEmpty())
        host.focused = true
        bridge.windowFocused()
        assertEquals(Triple("c", "lnbc80n1fromtheclipboard", null), reply("c"))
        assertEquals(1, host.clipboardReads)
    }

    /**
     * iOS FaceLockSeen (the review of b32/paste-active, L2, Build 30): a biometric no holds every ask off until a yes, but
     * only until Foxy goes to the background; on the way back the lock is asked afresh, and an ask is held again.
     */
    @Test
    fun aNoBeforeATripAwayHoldsNothingAfterIt() {
        focusTakenAfterBeingInFront()
        host.biometricAnswer = "no"
        send("""{"action":"biometric","id":"f1","reason":"Unlock Foxy"}""")
        host.focused = false
        ask("a")
        assertEquals("after the no, nothing is held", Triple("a", "", null), reply("a"))
        bridge.clipboardAway()
        host.focused = true
        bridge.windowFocused()
        host.focused = false
        now += 1_000
        ask("b")
        assertTrue("held again: the no was before the trip away", replies("b").isEmpty())
        host.focused = true
        bridge.windowFocused()
        assertEquals(Triple("b", "lnbc80n1fromtheclipboard", null), reply("b"))
    }

    @Test
    fun anEmptyReadQuietsTheNextTwoSeconds() {
        bridge.windowFocused()
        host.clipboard = ""
        ask("a")
        assertEquals(Triple("a", "", null), reply("a"))
        assertEquals(1, host.clipboardReads)
        host.clipboard = "cashuBnow"
        now += 1_999
        ask("b")
        assertEquals("answered empty without reading", Triple("b", "", null), reply("b"))
        assertEquals(1, host.clipboardReads)
        now += 1
        ask("c")
        assertEquals(Triple("c", "cashuBnow", null), reply("c"))
        assertEquals(2, host.clipboardReads)
        // a phrase reads as empty, and quiets too
        host.clipboard = TestSupport.SAVED
        ask("d")
        assertEquals(Triple("d", "", null), reply("d"))
        host.clipboard = "cashuBlater"
        ask("e")
        assertEquals(Triple("e", "", null), reply("e"))
        assertEquals(3, host.clipboardReads)
    }

    @Test
    fun nothingIsReadUnderAScreenOrAQuestionOfFoxysOwn() {
        bridge.windowFocused()
        host.screenUp = true
        ask("a")
        assertEquals(Triple("a", "", null), reply("a"))
        host.screenUp = false
        host.alertUp = true
        ask("b")
        assertEquals(Triple("b", "", null), reply("b"))
        // nor held for the focus while one is up
        host.focused = false
        ask("c")
        assertEquals(Triple("c", "", null), reply("c"))
        assertEquals(0, host.clipboardReads)
    }
}
