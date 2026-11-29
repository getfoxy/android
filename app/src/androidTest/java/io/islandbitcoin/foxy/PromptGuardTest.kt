package io.islandbitcoin.foxy

import android.app.Activity
import android.content.DialogInterface
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.islandbitcoin.foxy.bridge.Prompt
import io.islandbitcoin.foxy.bridge.PromptQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The native yes dialog's guards (PromptQueue.dialogs): neither button takes a touch
 * that came through another window over it, a card question's yes takes no tap for
 * its first [Prompt.ARM_AFTER_MS], and a dialog cancelled (Back, a tap outside) is a no.
 */
@RunWith(AndroidJUnit4::class)
class PromptGuardTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun waitFor(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (condition()) return true
            SystemClock.sleep(50)
        }
        return false
    }

    @Test
    fun aCardQuestionsYesWaitsAndTakesNoTouchThroughAnotherWindow() {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            var activity: Activity? = null
            s.onActivity { activity = it }
            val answers = CopyOnWriteArrayList<Boolean>()
            val show = PromptQueue.dialogs { activity }
            instrumentation.runOnMainSync {
                show.show(Prompt("Reset this card?", "A test.", "Cancel", "Reset", destructive = true, armAfterMs = Prompt.ARM_AFTER_MS)) {
                    answers.add(it)
                }
            }
            instrumentation.runOnMainSync {
                val d = PromptQueue.showing!!
                assertTrue(d.window!!.decorView.filterTouchesWhenObscured)
                assertTrue(d.getButton(DialogInterface.BUTTON_POSITIVE).filterTouchesWhenObscured)
                assertTrue(d.getButton(DialogInterface.BUTTON_NEGATIVE).filterTouchesWhenObscured)
                assertFalse("the yes takes no tap at once", d.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled)
                assertTrue("the no does", d.getButton(DialogInterface.BUTTON_NEGATIVE).isEnabled)
            }
            assertTrue("the yes takes a tap after its moment", waitFor(Prompt.ARM_AFTER_MS + 2_000) {
                var on = false
                instrumentation.runOnMainSync { on = PromptQueue.showing?.getButton(DialogInterface.BUTTON_POSITIVE)?.isEnabled == true }
                on
            })
            // Back and a tap outside both cancel the dialog: a no
            instrumentation.runOnMainSync { PromptQueue.showing!!.cancel() }
            assertTrue(waitFor(2_000) { answers.isNotEmpty() })
            assertEquals(listOf(false), answers.toList())
        }
    }
}
