package io.islandbitcoin.foxy.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit I3: native dialogs wait their turn, and one gone without an answer is a no. Ported from PromptQueueTests.swift. */
class PromptQueueTest {
    /** Stands in for Android: records what is shown, and taps for the test. */
    class Screen {
        val shown = mutableListOf<String>()
        val up = mutableSetOf<String>()
        val dismissed = mutableListOf<String>()
        val taps = mutableMapOf<String, (Boolean) -> Unit>()
        var nothingToShowOn = false

        val show = PromptQueue.Show { prompt, answer ->
            if (nothingToShowOn) return@Show null
            val title = prompt.title
            shown.add(title)
            up.add(title)
            taps[title] = { yes ->
                up.remove(title)
                answer(yes)
            }
            PromptQueue.Shown {
                up.remove(title)
                dismissed.add(title)
                // a dialog taken down without a button: Android's dismiss listener says no
                answer(false)
            }
        }

        fun tap(title: String, yes: Boolean) = taps[title]?.invoke(yes)
    }

    private fun prompt(title: String) = Prompt(title, "", "No", "Yes", false)

    @Test
    fun oneDialogAtATimeInTheOrderAsked() {
        val screen = Screen()
        val q = PromptQueue(screen.show)
        val heard = mutableListOf<String>()
        q.ask(prompt("Allow Foxy to contact x?")) { heard.add("host $it") }
        q.ask(prompt("Replace this wallet's seed?")) { heard.add("replace $it") }
        q.ask(prompt("Continue without Tor?")) { heard.add("tor $it") }
        assertEquals("a second dialog went up over the first", listOf("Allow Foxy to contact x?"), screen.shown)
        assertEquals(2, q.waitingCount)
        screen.tap("Allow Foxy to contact x?", true)
        assertEquals("Replace this wallet's seed?", screen.shown.last())
        assertEquals(1, screen.up.size)
        screen.tap("Replace this wallet's seed?", false)
        screen.tap("Continue without Tor?", true)
        assertEquals(listOf("host true", "replace false", "tor true"), heard)
        assertFalse(q.isShowing)
    }

    /** iOS a7cf8426 (LOCK-H2): Foxy put away answers every prompt no and takes the one on screen down. */
    @Test
    fun putAwayAnswersEveryPromptNoAndTakesTheDialogDown() {
        val screen = Screen()
        val q = PromptQueue(screen.show)
        val heard = mutableListOf<String>()
        q.ask(prompt("A")) { heard.add("a $it") }
        q.ask(prompt("B")) { heard.add("b $it") }
        q.ask(prompt("C")) { heard.add("c $it") }
        q.cancelAll()
        assertEquals(listOf("a false", "b false", "c false"), heard)
        assertEquals("the waiting ones were never shown", listOf("A"), screen.shown)
        assertEquals(listOf("A"), screen.dismissed)
        assertTrue(screen.up.isEmpty())
        assertFalse(q.isShowing)
        assertEquals(0, q.waitingCount)
        // a tap still on its way to the dialog taken down counts for nothing
        screen.taps["A"]?.invoke(true)
        assertEquals(3, heard.size)
        // and the queue still works afterwards
        q.ask(prompt("D")) { heard.add("d $it") }
        screen.tap("D", true)
        assertEquals("d true", heard.last())
    }

    @Test
    fun answersCountOnce() {
        val screen = Screen()
        val q = PromptQueue(screen.show)
        val heard = mutableListOf<Boolean>()
        q.ask(prompt("A")) { heard.add(it) }
        screen.tap("A", false)
        screen.taps["A"]?.invoke(true)
        assertEquals(listOf(false), heard)
    }

    @Test
    fun nothingToShowOnIsANo() {
        val screen = Screen().apply { nothingToShowOn = true }
        val q = PromptQueue(screen.show)
        val heard = mutableListOf<Boolean>()
        q.ask(prompt("A")) { heard.add(it) }
        q.ask(prompt("B")) { heard.add(it) }
        assertEquals(listOf(false, false), heard)
        assertFalse(q.isShowing)
    }

    @Test
    fun cancellingOneThatWaitsAnswersNoAndNeverShowsIt() {
        val screen = Screen()
        val q = PromptQueue(screen.show)
        val heard = mutableListOf<String>()
        q.ask(prompt("A")) { heard.add("A $it") }
        val b = q.ask(prompt("B")) { heard.add("B $it") }
        b.cancel()
        assertEquals(listOf("B false"), heard)
        screen.tap("A", true)
        assertEquals(listOf("A"), screen.shown)
        assertEquals(listOf("B false", "A true"), heard)
    }

    @Test
    fun cancellingTheOneShownTakesItDownAndALateTapDoesNotCount() {
        val screen = Screen()
        val q = PromptQueue(screen.show)
        val heard = mutableListOf<String>()
        val a = q.ask(prompt("Replace this wallet's seed?")) { heard.add("replace $it") }
        q.ask(prompt("B")) { heard.add("B $it") }
        a.cancel()
        assertEquals(listOf("Replace this wallet's seed?"), screen.dismissed)
        assertEquals(listOf("replace false"), heard)
        assertEquals("B", screen.shown.last())
        screen.taps["Replace this wallet's seed?"]?.invoke(true)
        assertEquals(listOf("replace false"), heard)
    }

    @Test
    fun aDialogGoneWithoutAButtonIsANoAndTheNextComesUp() {
        val answers = mutableMapOf<String, (Boolean) -> Unit>()
        val shown = mutableListOf<String>()
        val q = PromptQueue { p, answer ->
            shown.add(p.title)
            answers[p.title] = answer
            PromptQueue.Shown {}
        }
        val heard = mutableListOf<String>()
        q.ask(prompt("Continue without Tor?")) { heard.add("tor $it") }
        q.ask(prompt("B")) { heard.add("B $it") }
        // what the dialog's dismiss listener does on Back, a tap outside, or the activity going
        answers.getValue("Continue without Tor?")(false)
        assertEquals(listOf("tor false"), heard)
        assertEquals(listOf("Continue without Tor?", "B"), shown)
        answers.getValue("B")(true)
        assertEquals(listOf("tor false", "B true"), heard)
    }

    /** Audit 2026-11-23, AND-H3: while Foxy is away a question is answered no and never shown; the page going takes every one down. */
    @Test
    fun whileAwayAQuestionIsANoAndTheDestroyedPageLeavesNoneUp() {
        val shown = mutableListOf<String>()
        val q = PromptQueue { p, _ -> shown.add(p.title); PromptQueue.Shown {} }
        val heard = mutableListOf<String>()
        q.closeForAway()
        q.ask(prompt("Allow a new host?")) { heard.add("host $it") }
        assertEquals(listOf("host false"), heard)
        assertTrue("never shown over the lock", shown.isEmpty())
        assertFalse(q.isShowing)
        q.reopen()
        q.ask(prompt("A")) {}
        assertEquals(listOf("A"), shown)
        // the activity went with A up and never said dismissed: WebHost.destroy cancels, and the next one comes up
        assertTrue(q.isShowing)
        val src = java.io.File("src/main/java/io/islandbitcoin/foxy/web/WebHost.kt").readText()
        assertTrue("destroy takes every question down", "services.prompts.cancelAll()" in src.substringAfter("fun destroy()").substringBefore("\n    }"))
        assertTrue("put away closes the queue", "services.prompts.closeForAway()" in src.substringAfter("override fun letGo()").substringBefore("\n    }"))
        assertTrue("back opens it", "services.prompts.reopen()" in src.substringAfter("override fun cameBack()").substringBefore("\n    }"))
        q.cancelAll()
        assertFalse(q.isShowing)
        q.ask(prompt("B")) {}
        assertEquals(listOf("A", "B"), shown)
    }

    @Test
    fun aDangerousYesIsRedAndEveryOtherButtonTheOrange() {
        // ENG-665: the dialog is the page's card (Theme.Foxy.Dialog); the yes of a replace or a delete is the page's red, as iOS's `.destructive`
        assertEquals(io.islandbitcoin.foxy.R.style.Theme_Foxy_Dialog, PromptQueue.THEME)
        val delete = Prompt("Delete all data?", "m", "Cancel", "Delete", destructive = true)
        val allow = Prompt("Allow a new host?", "m", "Cancel", "Allow", destructive = false)
        assertEquals(io.islandbitcoin.foxy.R.color.danger, PromptQueue.yesColour(delete))
        assertEquals(io.islandbitcoin.foxy.R.color.accent, PromptQueue.yesColour(allow))
    }
}
