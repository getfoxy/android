package io.islandbitcoin.foxy.webstore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Android red team's N2 (2026-11-19, at b1bde18, its proof RedTeamNativeOnlyTest.kt made to assert): the native-only
 * launch follows iOS's two rules for a damaged or cut-back file (Foxy/WebStore/StoreStages.swift `decide`, d7a00a41):
 *  - a damaged file is set aside and replaced only when its stage is read, is 0 or 1, and no hint stands beside it; one
 *    whose stage cannot be read is the "damaged" stop, never a bring-in of the old store over it;
 *  - a good file that says less than the hint (reached 0 or 1, hint 2 or 3) is not a new phone's: the "damaged" stop.
 */
class StoreNativeOnlyDamagedTest {
    private val oldWithMoney = StoreStages.Old(money = true)
    private fun plan(file: StoreStages.FileState, reached: Int?, hint: Int?) =
        StoreStages.decideNativeOnly(StoreStages.Found(build = StoreStages.BUILD, file = file, reached = reached, hint = hint, old = oldWithMoney))

    @Test
    fun aDamagedFileWhoseStageCannotBeReadIsTheStop() {
        for (hint in listOf(null, 0, 1, 2, 3)) {
            val p = plan(StoreStages.FileState.BAD, null, hint)
            assertEquals("hint $hint", "stop", p.open)
            assertEquals("hint $hint", "damaged", p.stop)
            assertFalse(p.bringIn)
            assertFalse(p.setAside)
        }
        // the one damaged file set aside: a copy a build before made, its stage read as 0 or 1, no hint
        for (r in listOf(0, 1)) {
            val p = plan(StoreStages.FileState.BAD, r, null)
            assertTrue("reached $r", p.setAside && p.bringIn)
            assertEquals("stop", plan(StoreStages.FileState.BAD, r, 1).open)
        }
    }

    @Test
    fun aGoodFileCutBackBelowTheHintIsTheStop() {
        for (r in listOf(null, 0, 1)) for (hint in listOf(2, 3)) {
            val p = plan(StoreStages.FileState.GOOD, r, hint)
            assertEquals("reached $r hint $hint", "stop", p.open)
            assertEquals("damaged", p.stop)
            assertEquals(null, p.commitReached)
        }
        // the control: the wallet at its stage
        assertEquals(null, plan(StoreStages.FileState.GOOD, 3, 3).stop)
        assertEquals(3, plan(StoreStages.FileState.GOOD, 2, 2).commitReached)
    }
}
