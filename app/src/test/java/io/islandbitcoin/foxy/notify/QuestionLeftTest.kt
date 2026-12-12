package io.islandbitcoin.foxy.notify

import io.islandbitcoin.foxy.bridge.PlatformRules
import io.islandbitcoin.foxy.notify.QuestionLeft.Act
import io.islandbitcoin.foxy.notify.QuestionLeft.Question
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A system question left in Foxy's task (notify/QuestionLeft.kt, the keeper's rule of 2026-12-12): a cold launch never pays
 * for it, and an unanswered question is not put again at the next launch. Fails at 12e3807, where none of it exists.
 */
class QuestionLeftTest {
    @Test
    fun aLaunchOnTopOfALeftQuestionStartsAgainInACleanTaskOnce() {
        // Force stop or a crash with the question up: the task keeps it as its base, MainActivity is not the root
        assertEquals(Act.FRESH_TASK, QuestionLeft.atCreate(taskRoot = false, restored = false, questionWasOpen = false, cleanedAlready = false))
        assertEquals("whatever was saved", Act.FRESH_TASK, QuestionLeft.atCreate(taskRoot = false, restored = true, questionWasOpen = true, cleanedAlready = false))
        // never twice for one launch: a task that is somehow still not clean is lived with, not looped on
        assertEquals(Act.NONE, QuestionLeft.atCreate(taskRoot = false, restored = false, questionWasOpen = false, cleanedAlready = true))
    }

    @Test
    fun aQuestionRestoredFromRecentsIsClosed() {
        assertEquals(Act.CLEAR_ABOVE, QuestionLeft.atCreate(taskRoot = true, restored = true, questionWasOpen = true, cleanedAlready = false))
    }

    @Test
    fun anOrdinaryLaunchDoesNothing() {
        assertEquals(Act.NONE, QuestionLeft.atCreate(taskRoot = true, restored = false, questionWasOpen = false, cleanedAlready = false))
        assertEquals("restored with no question up", Act.NONE, QuestionLeft.atCreate(taskRoot = true, restored = true, questionWasOpen = false, cleanedAlready = false))
        assertEquals("the clean start itself", Act.NONE, QuestionLeft.atCreate(taskRoot = true, restored = false, questionWasOpen = false, cleanedAlready = true))
    }

    @Test
    fun anEmptyResultIsUnansweredNotRefused() {
        assertNull(QuestionLeft.answer(emptyMap()))
        assertTrue(QuestionLeft.answer(mapOf("android.permission.POST_NOTIFICATIONS" to true))!!)
        assertFalse(QuestionLeft.answer(mapOf("android.permission.POST_NOTIFICATIONS" to false))!!)
    }

    /** MainActivity asks the rule in onCreate after FLAG_SECURE and before any page work, and saves the question's state. */
    @Test
    fun mainActivityAsksTheRuleBeforeThePageIsMade() {
        val main = File("src/main/java/io/islandbitcoin/foxy/MainActivity.kt").readText()
        val create = main.substringAfter("override fun onCreate(savedInstanceState: Bundle?)")
        val rule = create.indexOf("QuestionLeft.atCreate(")
        assertTrue("onCreate asks QuestionLeft", rule > 0)
        assertTrue("after FLAG_SECURE", create.indexOf("FLAG_SECURE") in 0 until rule)
        assertTrue("before the page is made", rule < create.indexOf("WebHost("))
        assertTrue("with isTaskRoot", "taskRoot = isTaskRoot" in create)
        assertTrue("a fresh task clears the old one", "Intent.FLAG_ACTIVITY_CLEAR_TASK" in create)
        assertTrue("a restored question is finished from above", "Intent.FLAG_ACTIVITY_CLEAR_TOP" in create)
        // (review of notify-ask, nit 1) the restart forwards the intent it came with (a card tap's extra), marks it so it
        // never restarts again, and goes no further in the first instance
        val restart = create.substringAfter("QuestionLeft.Act.FRESH_TASK ->").substringBefore("QuestionLeft.Act.CLEAR_ABOVE")
        assertTrue("the original intent is forwarded", "Intent(intent" in restart)
        assertTrue("the loop guard is set", ".putExtra(QuestionLeft.CLEANED, true)" in restart)
        assertTrue("the first instance is marked second", "second = true" in restart)
        assertTrue("and stops after finishing", Regex("""finish\(\)\s*\n\s*return""").containsMatchIn(restart))
        assertTrue("the question's state saved", "outState.putBoolean(QuestionLeft.OPEN" in main)
        assertTrue("an empty result is unanswered", "QuestionLeft.answer(result)" in main)
    }

    /** Each of Foxy's three system questions, up when the activity's state is saved, is what a restore from Recents closes. */
    @Test
    fun everyQuestionUpIsSavedAndClosedFromRecents() {
        assertEquals(emptyList<Question>(), QuestionLeft.up(camera = false, notifications = false, bluetooth = false))
        assertEquals(listOf(Question.CAMERA), QuestionLeft.up(camera = true, notifications = false, bluetooth = false))
        assertEquals(listOf(Question.NOTIFICATIONS), QuestionLeft.up(camera = false, notifications = true, bluetooth = false))
        assertEquals(listOf(Question.BLUETOOTH), QuestionLeft.up(camera = false, notifications = false, bluetooth = true))
        assertEquals(Question.values().toList(), QuestionLeft.up(camera = true, notifications = true, bluetooth = true))
        for (q in Question.values()) {
            // saved with the question up, restored: closed; the rule is the same whichever question it was
            val saved = QuestionLeft.up(camera = q == Question.CAMERA, notifications = q == Question.NOTIFICATIONS, bluetooth = q == Question.BLUETOOTH)
            assertEquals(q.name, Act.CLEAR_ABOVE, QuestionLeft.atCreate(taskRoot = true, restored = true, questionWasOpen = saved.isNotEmpty(), cleanedAlready = false))
            assertEquals(q.name, Act.FRESH_TASK, QuestionLeft.atCreate(taskRoot = false, restored = false, questionWasOpen = false, cleanedAlready = false))
        }
        assertEquals("camera,bluetooth", QuestionLeft.names(listOf(Question.CAMERA, Question.BLUETOOTH)))
    }

    /**
     * One question on screen at a time (review of ask-left, M2): Android answers a request made while another question is up
     * at once and empty, which would read as unanswered though nobody saw it. The first home screen's notification ask
     * meeting a Bluetooth ask: the Bluetooth question waits, and is put once the notification one is answered.
     */
    @Test
    fun aSecondQuestionWaitsForTheFirstToBeAnswered() {
        val one = QuestionLeft.OneAtATime()
        val put = ArrayList<Question>()
        one.ask(Question.NOTIFICATIONS) { put += Question.NOTIFICATIONS }
        one.ask(Question.BLUETOOTH) { put += Question.BLUETOOTH }
        one.ask(Question.CAMERA) { put += Question.CAMERA }
        assertEquals("only the first is put", listOf(Question.NOTIFICATIONS), put)
        assertEquals(Question.NOTIFICATIONS, one.showing)
        one.answered(Question.BLUETOOTH)
        assertEquals("another question's answer does not take the first down", listOf(Question.NOTIFICATIONS), put)
        one.answered(Question.NOTIFICATIONS)
        assertEquals(listOf(Question.NOTIFICATIONS, Question.BLUETOOTH), put)
        assertEquals(Question.BLUETOOTH, one.showing)
        one.answered(Question.BLUETOOTH)
        assertEquals(listOf(Question.NOTIFICATIONS, Question.BLUETOOTH, Question.CAMERA), put)
        one.answered(Question.CAMERA)
        assertNull(one.showing)
        // a restored activity's answer, with nothing up here: nothing happens, and the next ask goes up at once
        one.answered(Question.CAMERA)
        one.ask(Question.CAMERA) { put += Question.CAMERA }
        assertEquals(4, put.size)
    }

    /** The scanner never opens the camera on an unanswered question: no camera, and the scan is cancelled, not "turn it on in Settings". */
    @Test
    fun anUnansweredCameraQuestionCancelsTheScan() {
        assertNull(QuestionLeft.cameraRefusal(true))
        assertEquals(PlatformRules.CAMERA_DENIED, QuestionLeft.cameraRefusal(false))
        assertEquals(PlatformRules.SCAN_CANCELLED, QuestionLeft.cameraRefusal(null))
    }

    /** MainActivity puts every question up one at a time, saves whichever is up, and each launcher reads an empty result as unanswered. */
    @Test
    fun mainActivityTreatsEveryQuestionTheSame() {
        val main = File("src/main/java/io/islandbitcoin/foxy/MainActivity.kt").readText()
        for (q in listOf("CAMERA", "NOTIFICATIONS", "BLUETOOTH")) {
            assertTrue("$q is put up one at a time", "asking.ask(Question.$q) {" in main)
            assertTrue("$q's answer lets the next one up", "asking.answered(Question.$q)" in main)
            assertTrue("$q's result read the same way", "answered(Question.$q, result)" in main)
        }
        assertEquals("the questions' launchers are started only through OneAtATime", 3, Regex("""(camera|notifications|bluetooth)Launcher\.launch\(""").findAll(main).count())
        assertEquals(3, Regex("""asking\.ask\(Question\.[A-Z]+\) \{ (camera|notifications|bluetooth)Launcher\.launch\(""").findAll(main).count())
        assertFalse("no launcher reads an empty result as a refusal", "ActivityResultContracts.RequestPermission()" in main)
        val save = main.substringAfter("override fun onSaveInstanceState(outState: Bundle)").substringBefore("override fun onStart")
        assertTrue("every question's waiters are looked at", "cameraAsked.isNotEmpty()" in save && "notificationsAsked.isNotEmpty()" in save && "bluetoothAsked.isNotEmpty()" in save)
        val web = File("src/main/java/io/islandbitcoin/foxy/web/WebHost.kt").readText()
        assertTrue("the scanner reads an unanswered camera question", "QuestionLeft.cameraRefusal(" in web)
    }

    /** (review L1 of ask-left) a launch that throws leaves no question "up": the next one waiting goes up at once. */
    @Test
    fun aLaunchThatThrowsJamsNothing() {
        val one = QuestionLeft.OneAtATime()
        val went = mutableListOf<String>()
        try {
            one.ask(QuestionLeft.Question.CAMERA) { throw IllegalStateException("launcher not registered") }
        } catch (e: IllegalStateException) {
            went += "threw"
        }
        assertEquals(null, one.showing)
        one.ask(QuestionLeft.Question.BLUETOOTH) { went += "bluetooth" }
        assertEquals(listOf("threw", "bluetooth"), went)
        assertEquals(QuestionLeft.Question.BLUETOOTH, one.showing)
    }
}
