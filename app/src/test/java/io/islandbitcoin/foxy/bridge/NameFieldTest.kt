package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * NAME CARD's keyboard on Android (iOS build 3 `nameFieldStart`, NameFieldRules.sane): never a field of the phone's own,
 * always a refusal, so the page keeps and focuses its own field; where iOS would lay its field the keyboard is raised a
 * moment later; refused for not being in front, the page is told `_nameAgain` on the return.
 */
class NameFieldTest {
    private val dir = TestSupport.tempDir("namefield")
    private val env = SeedEnvironment(
        savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null },
        counters = CounterStore(dir), candidates = SeedCandidates(), wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE }, migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
    )
    private val host = FakeHost()
    private var now = 1_000_000L
    private val bridge = FoxyBridge(host, { env }, Executor { it.run() }, false, clock = { now })

    private fun ask(id: String, x: Int = 24, y: Int = 200, w: Int = 300, h: Int = 40, bx: Int = 16, by: Int = 190, bw: Int = 320, bh: Int = 60) =
        bridge.onMessage(
            """{"action":"nameFieldStart","id":"$id","x":$x,"y":$y,"w":$w,"h":$h,"bx":$bx,"by":$by,"bw":$bw,"bh":$bh,"max":24}""",
            true, FoxyBridge.ORIGIN,
        )

    private fun error(id: String): String? = host.evaluated.single { it.contains("_scanResult(\"$id\"") }.let { js ->
        @Suppress("UNCHECKED_CAST")
        (Json.parse("[" + js.substringAfter("_scanResult(").removeSuffix(")") + "]") as List<String?>)[2]
    }

    private fun runLater() {
        val due = host.later.toList()
        host.later.clear()
        due.forEach { it.second.run() }
    }

    @Test
    fun theRulesAreIosRules() {
        val f = NameField.Box(24.0, 200.0, 300.0, 40.0)
        val b = NameField.Box(16.0, 190.0, 320.0, 60.0)
        assertTrue(NameField.sane(f, b, 390.0, 844.0))
        assertFalse("too narrow", NameField.sane(f.copy(w = 29.0), b, 390.0, 844.0))
        assertFalse("too short", NameField.sane(f.copy(h = 9.0), b, 390.0, 844.0))
        assertFalse("a box taller than 160", NameField.sane(f, b.copy(h = 161.0), 390.0, 844.0))
        assertFalse("a box outside the view", NameField.sane(f, b.copy(x = 80.0), 390.0, 844.0))
        assertTrue("two points out of the box is in", NameField.sane(f.copy(x = 14.0), b, 390.0, 844.0))
        assertFalse("three is not", NameField.sane(f.copy(x = 13.0), b, 390.0, 844.0))
        assertFalse("not a number", NameField.sane(f.copy(x = Double.NaN), b, 390.0, 844.0))
    }

    @Test
    fun aGoodAskIsRefusedSoThePageKeepsItsFieldAndTheKeyboardComesUp() {
        ask("n1")
        assertEquals(NameField.PAGE_FIELD, error("n1"))
        assertEquals(0, host.keyboardRaised)
        runLater()
        assertEquals(1, host.keyboardRaised)
        assertTrue("nothing typed passes through native code", host.evaluated.none { it.contains("_nameTyped") })
    }

    @Test
    fun aBadPlaceOrAScreenUpRaisesNothing() {
        ask("n2", w = 10)
        assertEquals(NameField.NOT_HERE, error("n2"))
        host.alertUp = true
        ask("n3")
        assertEquals(NameField.SCREEN_UP, error("n3"))
        runLater()
        assertEquals(0, host.keyboardRaised)
    }

    @Test
    fun refusedWhileAwayThePageIsToldOnTheReturnOnce() {
        host.front = false
        ask("n4")
        assertEquals(NameField.NOT_IN_FRONT, error("n4"))
        runLater()
        assertEquals(0, host.keyboardRaised)
        host.front = true
        bridge.cameBack()
        assertEquals(1, host.evaluated.count { it.contains("._nameAgain(") })
        bridge.cameBack()
        assertEquals("once", 1, host.evaluated.count { it.contains("._nameAgain(") })
    }

    @Test
    fun aStopDropsTheReturnsAsk() {
        host.front = false
        ask("n5")
        bridge.onMessage("""{"action":"nameFieldStop","id":"s1"}""", true, FoxyBridge.ORIGIN)
        bridge.cameBack()
        assertEquals(0, host.evaluated.count { it.contains("._nameAgain(") })
    }

    /** Review 2026-11-24, M1: the page asks again after every refusal (20 times, 0.8 s apart); the keyboard comes up once a visit. */
    @Test
    fun theKeyboardIsRaisedOnceAVisitHoweverOftenThePageAsks() {
        repeat(20) { n ->
            ask("r$n")
            runLater()
            now += 800
        }
        assertEquals("once, not twenty times", 1, host.keyboardRaised)
        // NAME CARD again later, with no stop said in between: a new visit
        now += NameField.NEW_VISIT_MS + 1
        ask("later"); runLater()
        assertEquals(2, host.keyboardRaised)
        host.keyboardRaised = 1
        // a new visit (the page took the field away) raises it again, once
        bridge.onMessage("""{"action":"nameFieldStop","id":"st"}""", true, FoxyBridge.ORIGIN)
        repeat(3) { n -> ask("v$n"); runLater() }
        assertEquals(2, host.keyboardRaised)
        // and so does Foxy coming back, and a new page
        bridge.cameBack()
        ask("b1"); runLater(); ask("b2"); runLater()
        assertEquals(3, host.keyboardRaised)
        bridge.pageGone()
        ask("g1"); runLater()
        assertEquals(4, host.keyboardRaised)
    }
}
