package io.islandbitcoin.foxy.scanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PERF-APP-09: the decoder's frames are 1080p, three in four are read in their
 * middle square without the inverted search, and every fourth whole with it.
 */
class ScanFramesTest {
    @Test
    fun theAnalysisAsksFor1080pNot4K() {
        assertEquals(1920, ScanCamera.ANALYSIS_WIDTH)
        assertEquals(1080, ScanCamera.ANALYSIS_HEIGHT)
    }

    @Test
    fun everyFourthFrameIsReadWholeAndInverted() {
        for (frame in 0L until 12L) {
            val p = ScanFrames.plan(frame, 1920, 1080)
            if (frame % 4 == 0L) {
                assertEquals(ScanFrames.Plan(0, 0, 1920, 1080, true), p)
            } else {
                assertFalse("frame $frame looks for light-on-dark too", p.invert)
            }
        }
    }

    @Test
    fun theOtherFramesAreTheMiddleSquareThreeQuartersOfTheShorterSide() {
        val p = ScanFrames.plan(1, 1920, 1080)
        assertEquals(810, p.right - p.left)
        assertEquals(810, p.bottom - p.top)
        assertEquals("centred across", (1920 - 810) / 2, p.left)
        assertEquals("centred down", (1080 - 810) / 2, p.top)
        // a portrait buffer is cut the same way, inside it
        val q = ScanFrames.plan(2, 1080, 1920)
        assertTrue(q.left >= 0 && q.top >= 0 && q.right <= 1080 && q.bottom <= 1920)
        assertEquals(810, q.right - q.left)
        assertEquals(810, q.bottom - q.top)
    }

    @Test
    fun aFrameWithNoSizeIsReadWhole() {
        assertEquals(ScanFrames.Plan(0, 0, 0, 0, true), ScanFrames.plan(3, 0, 0))
        assertEquals(ScanFrames.Plan(0, 0, 0, 0, true), ScanFrames.plan(3, -5, 10).copy(right = 0, bottom = 0))
    }
}
