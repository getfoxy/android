package io.islandbitcoin.foxy.notify

import io.islandbitcoin.foxy.TestSupport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * SOMETHING NEW on the phone (notify/SomethingNew.kt), iOS's SomethingNewTests at fe25a351 ported with stand-ins for the
 * system's notifications and the job: off by default and never running when off; the first home screen's one ask once,
 * "skip" where allowed already (Android 12 and older, or granted: D3); refused; turned off, what was kept goes and the job
 * with it; DELETE ALL DATA turns it off; a notification only for what is new, never twice for the same finding. What iOS
 * sends its relay (the token, /r, /u) has no Android counterpart (D8): nothing about the switch leaves the phone here.
 */
class SomethingNewTest {
    class Center : SomethingNew.Center {
        var state = SomethingNew.Center.Status.NOT_DETERMINED
        var grants = true
        /** The question left unanswered (cancelled): Android keeps it undecided. */
        var unanswered = false
        var asked = 0
        var posted = 0
        override fun status() = state
        override fun request(done: (Boolean) -> Unit) {
            asked++
            if (unanswered) return done(false)
            state = if (grants) SomethingNew.Center.Status.AUTHORIZED else SomethingNew.Center.Status.DENIED
            done(grants)
        }

        override fun post() {
            posted++
        }
    }

    class Jobs : SomethingNew.Jobs {
        var scheduled = 0
        var cancelled = 0
        override fun schedule() {
            scheduled++
        }

        override fun cancel() {
            cancelled++
        }
    }

    private val center = Center()
    private val jobs = Jobs()
    private lateinit var dir: File
    private var now = 1_000_000L

    @Before
    fun setUp() {
        dir = TestSupport.tempDir("foxy-new-tests")
        SomethingNew.store = object : SomethingNew.Store { override var on = false }
        SomethingNew.kept = SomethingNewRules.KeptFile(File(File(dir, "SomethingNew"), "kept.json"))
        SomethingNew.center = center
        SomethingNew.jobs = jobs
        SomethingNew.refusedAt = null
        SomethingNew.clock = { now }
        // (outside audit #2/#3) a seed tag of the test's own, and the kept file's work in place
        SomethingNew.seedTag = { "test-seed" }
        SomethingNew.worker = { it.run() }
    }

    @After
    fun tearDown() {
        SomethingNew.store = object : SomethingNew.Store { override var on = false }
        SomethingNew.kept = null
        SomethingNew.center = null
        SomethingNew.jobs = null
        SomethingNew.refusedAt = null
        SomethingNew.clock = { System.nanoTime() / 1_000_000 }
        SomethingNew.seedTag = { null }
        dir.deleteRecursively()
    }

    private fun answer(op: String): String {
        var got = "none"
        SomethingNew.handle(op) { got = it }
        return got
    }

    private val look = SomethingNewRules.Look(
        (System.currentTimeMillis() / 86_400_000L).toInt(),
        listOf(SomethingNewRules.Req(1, List(48) { "ab".repeat(32) })), emptyList(),
    )

    @Test
    fun offByDefaultAndNeverRunsWhenOff() {
        assertFalse(SomethingNew.enabled)
        assertEquals("off", answer("status"))
        assertEquals("", answer("bogus"))
        var ran: Boolean? = null
        SomethingNewWake.wake("test", FakeEnv()) { ran = it }
        assertEquals("off: the run ends at once, with nothing done", false, ran)
        assertEquals(0, center.posted)
        assertEquals(0, jobs.scheduled)
    }

    /**
     * The page at iOS d149cb04 posts `somethingNew` "lookDrop" when a new Ecash ID is shown (outside audit #2 H10). iOS
     * answers "ok" whether on or off, and (outside audit #3 AND-H7, iOS 33c8587e `lookNextDropped`) the kept look's next-day
     * REQs, made for the IDs before the new one, go; today's stay. The switch and the job are as they were.
     */
    @Test
    fun lookDropIsAnsweredOkAndDropsTheNextDaysReqs() {
        assertEquals("off", "ok", answer("lookDrop"))
        assertEquals("ok", answer("first"))
        val req = SomethingNewRules.Req(2, List(48) { "cd".repeat(32) })
        SomethingNew.keepLook(look.copy(tomorrow = listOf(req), next = "n"))
        assertEquals(1, SomethingNew.lookAsks(look.day + 1).size)
        assertEquals("on", "ok", answer("lookDrop"))
        val after = SomethingNew.kept!!.load()!!.look!!
        assertEquals("the next day's go", emptyList<SomethingNewRules.Req>(), after.tomorrow)
        assertEquals(null, after.next)
        assertTrue(SomethingNew.lookAsks(look.day + 1).isEmpty())
        assertEquals("today's stay", 1, SomethingNew.lookAsks(look.day).size)
        assertTrue(SomethingNew.enabled)
        assertEquals(1, jobs.scheduled)
        assertEquals(0, jobs.cancelled)
    }

    /** Outside audit #3 AND-H4 (iOS SomethingNewTests.testAnotherSeedsLookIsNeverSent, OPEN-H5): Replace Seed, and the old seed's look, wraps and told hashes go; the salt stays. */
    @Test
    fun anotherSeedsLookIsNeverSent() {
        assertEquals("ok", answer("first"))
        SomethingNew.keepLook(look)
        assertTrue(SomethingNew.tell(listOf("q:1")))
        val salt = SomethingNew.kept!!.load()!!.salt
        assertEquals(1, SomethingNew.lookAsks(look.day).size)
        SomethingNew.seedTag = { "another-seed" }
        SomethingNew.seedIs("another-seed")
        assertTrue("never the old seed's REQs", SomethingNew.lookAsks(look.day).isEmpty())
        val k = SomethingNew.kept!!.load()!!
        assertEquals(salt, k.salt)
        assertTrue(k.told.isEmpty() && k.look == null)
        // and a wake with the seed known only then (no seedChanged heard): the same
        SomethingNew.seedTag = { "test-seed" }
        SomethingNew.keepLook(look)
        SomethingNew.seedTag = { "third-seed" }
        assertTrue(SomethingNew.lookAsks(look.day).isEmpty())
    }

    /** Outside audit #3 AND-H4 (iOS SomethingNewTests.testAnEarlierBuildsFileKeepsWhatWasReadAndTold, review R2). */
    @Test
    fun anEarlierBuildsFileKeepsWhatWasReadAndTold() {
        assertEquals("ok", answer("first"))
        assertTrue(SomethingNew.tell(listOf("q:1")))
        SomethingNew.wrapRead("e".repeat(64))
        SomethingNew.flushWraps()
        val k = SomethingNew.kept!!.load()!!.copy(seed = null, look = look)
        SomethingNew.kept!!.save(k)
        assertFalse("an earlier build's file names no seed", SomethingNew.kept!!.file.readText().contains("\"seed\""))
        SomethingNew.keepLook(look)
        val after = SomethingNew.kept!!.load()!!
        assertEquals("test-seed", after.seed)
        assertEquals(listOf("e".repeat(64)), after.wraps)
        assertEquals(k.told, after.told)
        assertFalse("nothing told again", SomethingNew.tell(listOf("q:1")))
        assertEquals(1, SomethingNew.lookAsks(look.day).size)
    }

    /**
     * Outside audit #3 AND-H4, the audit's IOS-H1 form: with the seed not known at the wake (no tag), the kept look is not
     * sent, though it was kept under a seed: lookAsks asks lookReqs(underSeed(k, tag), day, tag), never the look alone.
     */
    @Test
    fun withTheSeedNotKnownNothingIsSent() {
        assertEquals("ok", answer("first"))
        SomethingNew.keepLook(look)
        assertEquals(1, SomethingNew.lookAsks(look.day).size)
        SomethingNew.seedTag = { null }
        assertTrue("no seed known: no REQ", SomethingNew.lookAsks(look.day).isEmpty())
        assertEquals("and the look stays for when it is known", "test-seed", SomethingNew.kept!!.load()!!.seed)
        SomethingNew.seedTag = { "test-seed" }
        assertEquals(1, SomethingNew.lookAsks(look.day).size)
    }

    /**
     * Outside audit #3 AND-H7, beyond iOS: a listen of the look's day whose next day is planned for other IDs (its hash
     * differs from the look's `next`) drops the next day's REQs; today's stay. The same next plan leaves them.
     */
    @Test
    fun aListenWithAnotherNextPlanDropsTomorrow() {
        assertEquals("ok", answer("first"))
        val req = SomethingNewRules.Req(2, List(48) { "cd".repeat(32) })
        SomethingNew.keepLook(look.copy(plan = "p", tomorrow = listOf(req), next = "n"))
        SomethingNew.planSeen(look.day, "p", "n")
        assertEquals("the same next plan: kept", 1, SomethingNew.lookAsks(look.day + 1).size)
        SomethingNew.planSeen(look.day, "p", "another")
        assertTrue("another next plan: tomorrow's go", SomethingNew.lookAsks(look.day + 1).isEmpty())
        assertEquals("today's stay", 1, SomethingNew.lookAsks(look.day).size)
    }

    /** Outside audit #3 LOW: OPEN SETTINGS after another permission's ask (the camera, Bluetooth) is no longer SOMETHING NEW's. */
    @Test
    fun anotherPermissionsAskEndsTheRefusal() {
        center.state = SomethingNew.Center.Status.DENIED
        assertEquals("refused", answer("on"))
        assertTrue(SomethingNew.notificationSettingsWanted())
        SomethingNew.otherPermissionAsked()
        assertFalse(SomethingNew.notificationSettingsWanted())
        // every OPEN SETTINGS source of the page's host clears it before it asks (the camera's scan and preview, Bluetooth)
        val root = generateSequence(File(".").absoluteFile) { it.parentFile }.first { File(it, "app/src/main").isDirectory }
        val host = File(root, "app/src/main/java/io/islandbitcoin/foxy/web/WebHost.kt").readText()
        for (ask in listOf("permissions.camera {", "permissions.bluetooth(")) {
            var at = host.indexOf(ask)
            assertTrue(ask, at > 0)
            while (at > 0) {
                assertTrue("$ask is asked after otherPermissionAsked", host.substring(maxOf(0, at - 400), at).contains("otherPermissionAsked()"))
                at = host.indexOf(ask, at + 1)
            }
        }
    }

    @Test
    fun theFirstAskOnceTurnsItOnAndSchedulesTheJob() {
        assertEquals("ok", answer("first"))
        assertEquals("the system's question", 1, center.asked)
        assertTrue(SomethingNew.enabled)
        assertEquals(1, jobs.scheduled)
        assertEquals("on", answer("status"))
    }

    @Test
    fun alreadyAllowedTheFirstAskLeavesItOff() {
        // Android 12 and older, or POST_NOTIFICATIONS granted already: no question, and off until the switch (D3)
        center.state = SomethingNew.Center.Status.AUTHORIZED
        assertEquals("skip", answer("first"))
        assertFalse(SomethingNew.enabled)
        assertEquals(0, center.asked)
        assertEquals(0, jobs.scheduled)
        assertEquals("the switch turns it on", "ok", answer("on"))
        assertTrue(SomethingNew.enabled)
        assertEquals(1, jobs.scheduled)
    }

    @Test
    fun refusedAndOpenSettingsIsTheNotificationsOneForTenMinutes() {
        center.grants = false
        assertFalse(SomethingNew.notificationSettingsWanted())
        assertEquals("refused", answer("on"))
        assertFalse(SomethingNew.enabled)
        assertTrue("OPEN SETTINGS under NOTIFICATIONS ARE OFF: the app's notification settings", SomethingNew.notificationSettingsWanted())
        center.state = SomethingNew.Center.Status.DENIED
        assertEquals("refused in Settings: the page says how to allow it", "refused", answer("on"))
        assertEquals(1, center.asked)
        assertEquals("refused", answer("first"))
        assertEquals(0, jobs.scheduled)
        now += SomethingNew.SETTINGS_FOR_MS
        assertFalse("ten minutes on, OPEN SETTINGS is the app's page again", SomethingNew.notificationSettingsWanted())
    }

    /**
     * The keeper's rule (2026-12-12, QuestionLeft): the first home screen's question left unanswered spends the page's one ask
     * by itself (the page marks it asked first, as on iOS) but not Android's question: it stays undecided, and the next step
     * that needs it, the switch turned on, asks it again. Nothing here asks by itself.
     */
    @Test
    fun anUnansweredFirstAskIsAskedAgainOnlyWhenTheSwitchIsTurnedOn() {
        center.unanswered = true
        assertEquals("unanswered: off, as a no", "refused", answer("first"))
        assertEquals(1, center.asked)
        assertFalse(SomethingNew.enabled)
        assertEquals(SomethingNew.Center.Status.NOT_DETERMINED, center.status())
        assertEquals("nothing asks by itself after it", "off", answer("status"))
        assertEquals(1, center.asked)
        center.unanswered = false
        assertEquals("the switch asks the system again", "ok", answer("on"))
        assertEquals(2, center.asked)
        assertTrue(SomethingNew.enabled)
    }

    @Test
    fun turnedOffWhatWasKeptGoesAndTheJobWithIt() {
        assertEquals("ok", answer("on"))
        SomethingNew.keepLook(look)
        SomethingNew.wrapRead("e".repeat(64))
        SomethingNew.flushWraps()
        assertEquals(1, SomethingNew.lookAsks(look.day).size)
        assertEquals(setOf("e".repeat(64)), SomethingNew.wrapsRead)
        assertEquals("ok", answer("off"))
        assertFalse(SomethingNew.enabled)
        assertEquals(1, jobs.cancelled)
        assertTrue("the look's REQs and the wraps read go with it", SomethingNew.lookAsks(look.day).isEmpty() && SomethingNew.wrapsRead!!.isEmpty())
        assertFalse(SomethingNew.kept!!.file.exists())
    }

    @Test
    fun nothingIsKeptWhileOff() {
        SomethingNew.keepLook(look)
        SomethingNew.wrapRead("e".repeat(64))
        SomethingNew.flushWraps()
        assertEquals(0, SomethingNew.keepHeld(listOf(SomethingNewRules.Held("a".repeat(64), "{}"))))
        assertFalse(SomethingNew.tell(listOf("q:x")))
        assertFalse(SomethingNew.kept!!.file.exists())
        assertTrue(SomethingNew.heldNow().isEmpty())
    }

    /** Review of P4, L2: a write that passed the switch's check just before a turn-off never makes the kept file again. */
    @Test
    fun aTurnOffBetweenTheCheckAndTheWriteWritesNothing() {
        // on for the first look at the switch (the caller's), off by the time the lock is held (turnOff landed between)
        fun offAfterOneLook() = object : SomethingNew.Store {
            var looks = 0
            override var on: Boolean
                get() = looks++ == 0
                set(_) {}
        }
        SomethingNew.store = offAfterOneLook()
        SomethingNew.keepLook(look)
        SomethingNew.store = offAfterOneLook()
        assertEquals(0, SomethingNew.keepHeld(listOf(SomethingNewRules.heldEvent(mapOf("id" to "a".repeat(64), "pubkey" to "b".repeat(64),
            "sig" to "c".repeat(128), "created_at" to 1.0, "kind" to 1059.0, "content" to "", "tags" to emptyList<Any>()))!!)))
        SomethingNew.store = offAfterOneLook()
        assertFalse(SomethingNew.tell(listOf("q:x")))
        SomethingNew.store = object : SomethingNew.Store { override var on = true }
        SomethingNew.wrapRead("e".repeat(64))
        SomethingNew.store = offAfterOneLook()
        SomethingNew.flushWraps()
        assertFalse("nothing made the file again", SomethingNew.kept!!.file.exists())
        assertEquals(0, center.posted)
    }

    @Test
    fun deleteAllDataTurnsItOff() {
        answer("on")
        assertTrue(SomethingNew.tell(listOf("q:the-quote")))
        assertTrue(SomethingNew.kept!!.file.exists())
        SomethingNew.walletDeleted()
        assertFalse(SomethingNew.enabled)
        assertFalse(SomethingNew.kept!!.file.exists())
        assertEquals(1, jobs.cancelled)
        // nothing on and nothing kept: nothing to do
        SomethingNew.walletDeleted()
        assertEquals(1, jobs.cancelled)
    }

    @Test
    fun theKeptFileHoldsNoQuoteId() {
        answer("on")
        SomethingNew.keepLook(look)
        assertTrue(SomethingNew.tell(listOf("q:the-quote-id")))
        val text = SomethingNew.kept!!.file.readText()
        assertFalse("only a salted hash of what was told", text.contains("the-quote-id"))
        assertTrue("in noBackupFilesDir's SomethingNew folder", SomethingNew.kept!!.file.path.endsWith("SomethingNew/kept.json"))
    }

    @Test
    fun aNotificationOnlyForWhatIsNew() {
        answer("on")
        assertFalse("nothing found: no notification", SomethingNew.tell(emptyList()))
        assertEquals(0, center.posted)
        assertTrue(SomethingNew.tell(listOf("q:abc")))
        assertEquals(1, center.posted)
        assertFalse("the same finding: not again", SomethingNew.tell(listOf("q:abc")))
        assertTrue(SomethingNew.tell(listOf("q:abc", "w:" + "1".repeat(64))))
        assertEquals(2, center.posted)
        answer("off")
        assertFalse("off: never", SomethingNew.tell(listOf("c:FX-1:3")))
        assertEquals(2, center.posted)
    }

    @Test
    fun aPlanSeenDropsALookKeptForAnotherPlan() {
        answer("on")
        val p1 = SomethingNewRules.planHash("a")
        SomethingNew.keepLook(look.copy(plan = p1, next = ""))
        SomethingNew.planSeen(look.day, p1)
        assertEquals(1, SomethingNew.lookAsks(look.day).size)
        SomethingNew.planSeen(look.day, SomethingNewRules.planHash("b"))
        assertTrue(SomethingNew.lookAsks(look.day).isEmpty())
    }
}
