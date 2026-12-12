package io.islandbitcoin.foxy.notify

import io.islandbitcoin.foxy.notify.QuestionLeft.Act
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
}
