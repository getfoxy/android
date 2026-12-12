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

    private class Memory : QuestionLeft.Record.Store {
        val map = HashMap<String, String>()
        override fun get(key: String) = map[key]
        override fun put(key: String, value: String) {
            map[key] = value
        }
        override fun remove(key: String) {
            map.remove(key)
        }
    }

    /**
     * An unanswered question is recorded as not answered, per question: one put by an earlier run of Foxy and never
     * answered (the process went with it up), or one that came back empty; an answer either way clears it.
     */
    @Test
    fun anUnansweredQuestionIsRecordedPerQuestion() {
        for (q in Question.values()) {
            val store = Memory()
            val first = QuestionLeft.Record(store, run = "run-1")
            assertFalse(q.name, first.left(q))
            first.asked(q)
            assertFalse("${q.name}: up in this run, not left", first.left(q))
            Question.values().filter { it != q }.forEach { assertFalse("${it.name} untouched by ${q.name}", first.left(it)) }
            // the process ended with it up (Force stop, a crash, killed in the background)
            val next = QuestionLeft.Record(store, run = "run-2")
            assertTrue("${q.name}: left by the run before", next.left(q))
            next.asked(q)
            assertFalse(next.left(q))
            next.answered(q, null)
            assertTrue("${q.name}: came back empty in this run", next.left(q))
            next.answered(q, false)
            assertFalse("${q.name}: refused is an answer", next.left(q))
            next.asked(q)
            next.answered(q, true)
            assertFalse("${q.name}: granted is an answer", QuestionLeft.Record(store, run = "run-3").left(q))
        }
    }

    /** The scanner never opens the camera on an unanswered question: no camera, and the scan is cancelled, not "turn it on in Settings". */
    @Test
    fun anUnansweredCameraQuestionCancelsTheScan() {
        assertNull(QuestionLeft.cameraRefusal(true))
        assertEquals(PlatformRules.CAMERA_DENIED, QuestionLeft.cameraRefusal(false))
        assertEquals(PlatformRules.SCAN_CANCELLED, QuestionLeft.cameraRefusal(null))
    }

    /** MainActivity records every question it asks and every answer, saves whichever is up, and each launcher reads an empty result as unanswered. */
    @Test
    fun mainActivityTreatsEveryQuestionTheSame() {
        val main = File("src/main/java/io/islandbitcoin/foxy/MainActivity.kt").readText()
        for (q in listOf("CAMERA", "NOTIFICATIONS", "BLUETOOTH")) {
            assertTrue("$q asked is recorded", "questions.asked(Question.$q)" in main)
            assertTrue("$q answered is recorded", "answered(Question.$q, result)" in main)
        }
        assertTrue("an empty result is unanswered, and recorded", "QuestionLeft.answer(result)" in main && "questions.answered(q, granted)" in main)
        assertFalse("no launcher reads an empty result as a refusal", "ActivityResultContracts.RequestPermission()" in main)
        val save = main.substringAfter("override fun onSaveInstanceState(outState: Bundle)").substringBefore("override fun onStart")
        assertTrue("every question's waiters are looked at", "cameraAsked.isNotEmpty()" in save && "notificationsAsked.isNotEmpty()" in save && "bluetoothAsked.isNotEmpty()" in save)
        assertTrue("the record is read only when a question is asked (no work on launch)", "private val questions by lazy" in main)
        val web = File("src/main/java/io/islandbitcoin/foxy/web/WebHost.kt").readText()
        assertTrue("the scanner reads an unanswered camera question", "QuestionLeft.cameraRefusal(" in web)
    }
}
