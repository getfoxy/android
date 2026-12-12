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

    // MARK: Flash's price (iOS Build 34, one price at Forge; ParsersTests.swift at 9c904b80, case for case)

    private fun read(text: String) = PriceRules.flash(Json.parse(text))

    @Test
    fun flashsAnswerIsCentsASatAtItsOffset() {
        val got = read("""{"data":{"realtimePrice":{"btcSatPrice":{"base":46670968750,"offset":12},"denominatorCurrency":"USD","timestamp":1796962646}}}""")!!
        assertEquals(46_670.96875, got.first, 0.0001)
        assertEquals(1_796_962_646L, got.second)
        // the same price written at another offset
        assertEquals(46_670.97, read("""{"data":{"realtimePrice":{"btcSatPrice":{"base":4667097,"offset":8},"denominatorCurrency":"USD","timestamp":1}}}""")!!.first, 0.001)
        // handed to the page as plain decimals and whole seconds, as its flashText reads them (no exponent, no sign)
        assertEquals("46670.96875 1796962646", PriceRules.flashText(got.first, got.second))
        for (usd in listOf(5_000.0, 999_999.99, 1_000_000.0, 46_670.97)) {
            assertTrue(Regex("""^\d+(\.\d+)?$""").matches(PriceRules.flashText(usd, 1).substringBefore(' ')))
        }
    }

    @Test
    fun aHostileFlashAnswerIsRefused() {
        fun answer(base: String, offset: String, cur: String = "\"USD\"", ts: String = "1796962646") =
            """{"data":{"realtimePrice":{"btcSatPrice":{"base":$base,"offset":$offset},"denominatorCurrency":$cur,"timestamp":$ts}}}"""
        assertNull("huge: $46.7 billion a bitcoin", read(answer("46670968750000", "12")))
        assertNull("zero", read(answer("0", "12")))
        assertNull("negative", read(answer("-46670968750", "12")))
        assertNull("a negative offset", read(answer("46670968750", "-12")))
        assertNull("an offset past 20", read(answer("46670968750", "40")))
        assertNull("a base that is not whole", read(answer("46670968750.5", "12")))
        assertNull("a base as a string", read(answer("\"46670968750\"", "12")))
        assertNull("a base that is true", read(answer("true", "12")))
        assertNull("an offset that is true", read(answer("46670968750", "true")))
        assertNull("another currency", read(answer("46670968750", "12", cur = "\"EUR\"")))
        assertNull("no time", read(answer("46670968750", "12", ts = "0")))
        assertNull("a time that is not a number", read(answer("46670968750", "12", ts = "\"soon\"")))
        assertNull("an errors answer", read("""{"errors":[{"message":"no"}],"data":{"realtimePrice":{"btcSatPrice":{"base":46670968750,"offset":12},"denominatorCurrency":"USD","timestamp":1}}}"""))
        assertNull("no data", read("""{"data":null}"""))
        assertNull("not an object", read("""[1,2,3]"""))
        // and Android's own: an errors key even as null (iOS reads NSNull as named), a time that is not whole, a base past 1e18
        assertNull(read("""{"errors":null,"data":{"realtimePrice":{"btcSatPrice":{"base":46670968750,"offset":12},"denominatorCurrency":"USD","timestamp":1}}}"""))
        assertNull(read(answer("46670968750", "12", ts = "1796962646.5")))
        assertNull(read(answer("1e19", "25")))
        assertNull("an offset that is not whole", read(answer("46670968750", "12.5")))
    }
}
