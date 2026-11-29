package io.islandbitcoin.foxy.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** iOS 2a76e127 (NET-H3, FSU-M1, FSU-H2), ported from ParsersTests.swift: a price finite and in range, a NaN candle left out. */
class PriceRulesTest {
    @Test
    fun aPriceMustBeFiniteAndInTheRangeThePageKeeps() {
        assertFalse(PriceRules.usable(Double.POSITIVE_INFINITY))
        assertFalse(PriceRules.usable(Double.NaN))
        assertFalse(PriceRules.usable(0.5))
        assertFalse(PriceRules.usable(4_999.0))
        assertFalse(PriceRules.usable(1_000_001.0))
        assertTrue(PriceRules.usable(76_900.0))
    }

    @Test
    fun aCandleWithANaNIsLeftOutSoTheChartCanBeWritten() {
        assertNull(PriceRules.candle(1.0, Double.NaN))
        assertNull(PriceRules.candle(Double.POSITIVE_INFINITY, 70_000.0))
        assertNull(PriceRules.candle(1.0, null))
        assertEquals(3.0 to 71_000.0, PriceRules.candle(3.0, 71_000.0))
        val rows = NetBridge.candleRows("""{"error":[],"result":{"XXBTZUSD":[[1,"1","2","0.5","NaN","0","0",1],[2,"1","2","0.5","Infinity","0","0",1],[3,"1","2","0.5","71000","0","0",1]],"last":1}}""")
        assertEquals(listOf(3.0 to 71_000.0), rows)
        assertEquals("[[3,71000]]", NetBridge.candleJson(rows!!))
    }
}
