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

    /**
     * (iOS Build 34) Flash's price, the one Forge uses (iOS docs/THREAT-MODEL.md §9, item 11). Asked of Flash's public GraphQL
     * with no login, no cookie and no variables: the same request from every Foxy, so it names nothing about the phone.
     */
    const val FLASH_URL = "https://api.flashapp.me/graphql"
    const val FLASH_QUERY = """{"query":"query{realtimePrice{btcSatPrice{base offset} denominatorCurrency timestamp}}"}"""

    /**
     * Flash's answer read as dollars for one bitcoin and Flash's own time for it (seconds since 1970), or null (iOS
     * PriceRules.flash at 9c904b80).
     *
     * btcSatPrice is US cents for one sat, written base / 10^offset: base 46670968750 at offset 12 is 0.0467 cents a sat,
     * $46,671 a bitcoin (cents a sat x 10^8 sats / 100 cents = x 10^6). Refused: an `errors` answer, a currency that is not
     * USD, a base or offset that is not a whole number (a JSON true is not one, nor a string), an offset outside 0 to 20, no
     * time, and a figure outside [usable]. How old the time may be is the page's question (it has the clock the rest of the
     * price uses).
     */
    fun flash(json: Any?): Pair<Double, Long>? {
        val top = json as? Map<*, *> ?: return null
        // `errors` named at all, even as null, is an errors answer, as iOS reads it (a JSON null there is NSNull, not nil)
        if (top.containsKey("errors")) return null
        val rp = (top["data"] as? Map<*, *>)?.get("realtimePrice") as? Map<*, *> ?: return null
        val sat = rp["btcSatPrice"] as? Map<*, *> ?: return null
        if (rp["denominatorCurrency"] != "USD") return null
        val base = whole(sat["base"]) ?: return null
        val offset = whole(sat["offset"]) ?: return null
        val at = whole(rp["timestamp"]) ?: return null
        if (offset < 0 || offset > 20 || base <= 0 || at <= 0) return null
        val usd = base / Math.pow(10.0, offset) * 1_000_000
        if (!usable(usd)) return null
        return usd to at.toLong()
    }

    /** A JSON number that is a whole, finite number (Json makes every number a Double, and a true or false a Boolean, which is not one). */
    private fun whole(v: Any?): Double? {
        val d = v as? Double ?: return null
        if (!d.isFinite() || d != Math.rint(d) || Math.abs(d) >= 1e18) return null
        return d
    }

    /** What the phone hands the page for Flash's price: "<dollars a bitcoin> <Flash's time in seconds>", plain decimals. */
    fun flashText(usd: Double, at: Long): String = NetBridge.priceText(usd) + " " + at

    /** One candle for the chart, time and close, or null when either is not a finite number or the close is not above nought. */
    fun candle(time: Double?, close: Double?): Pair<Double, Double>? {
        if (time == null || close == null || !time.isFinite() || !close.isFinite() || close <= 0) return null
        return time to close
    }
}
