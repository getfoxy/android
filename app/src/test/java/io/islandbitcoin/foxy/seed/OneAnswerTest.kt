package io.islandbitcoin.foxy.seed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** FOXY-MED-93: a seed screen answers the queue once, and a screen finished from outside answers with its close's. */
class OneAnswerTest {
    @Test
    fun theFinishsAnswerIsGivenOnceWhenTheScreenIsGone() {
        val one = OneAnswer()
        val said = ArrayList<String>()
        assertTrue(one.set { said.add("done") })
        assertFalse("only the first counts", one.set { said.add("second") })
        assertTrue("nothing before the screen is gone", said.isEmpty())
        one.gone { said.add("close") }
        assertEquals(listOf("done"), said)
        one.gone { said.add("close") }
        assertEquals("once", listOf("done"), said)
    }

    @Test
    fun aScreenFinishedFromOutsideAnswersWithItsClose() {
        val one = OneAnswer()
        val said = ArrayList<String>()
        // the close sets the answer its back button gives, as each screen's close() does through finish(answer)
        one.gone { one.set { said.add("closed") } }
        assertEquals(listOf("closed"), said)
        assertTrue(one.given)
    }

    @Test
    fun aScreenThatShowedNothingOwesNothing() {
        val one = OneAnswer()
        one.gone(null)
        assertTrue(one.given)
        assertFalse("and nothing is set after it", one.set { })
    }
}
