package io.islandbitcoin.foxy.bridge

/**
 * What a price source's answer must be before Foxy uses it (Foxy/Bridge/PriceRules.swift, iOS 2a76e127; red team
 * 2026-11-22 NET-H3, FSU-M1, FSU-H2): a price was taken if it was above nought, so "inf" from one source was a price, and
 * the chart's candles were handed on as they came, where one "NaN" made the page's JSON unreadable.
 */
object PriceRules {
    /** The dollars for one bitcoin Foxy takes from a source: finite, within the range the page keeps to (5,000 to 1,000,000). */
    const val LOWEST = 5_000.0
    const val HIGHEST = 1_000_000.0

    fun usable(price: Double): Boolean = price.isFinite() && price >= LOWEST && price <= HIGHEST

    /** One candle for the chart, time and close, or null when either is not a finite number or the close is not above nought. */
    fun candle(time: Double?, close: Double?): Pair<Double, Double>? {
        if (time == null || close == null || !time.isFinite() || !close.isFinite() || close <= 0) return null
        return time to close
    }
}
