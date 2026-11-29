package io.islandbitcoin.foxy.bridge

/**
 * NAME CARD's keyboard (iOS build 3 `nameFieldStart`/`nameFieldStop`, NameFieldRules.swift, NameFieldHost.swift).
 *
 * iOS lays a text field of its own over the page's, because a WKWebView raises its keyboard only for a field focused
 * inside a touch. Android lays no field: the page's own field stays the one typed into, and the phone only raises the
 * keyboard for it. So `nameFieldStart` is always answered with a refusal (the page then focuses its own field, as it
 * does where there is no phone), and, where iOS would have laid its field (the same rectangle rules, Foxy in front, no
 * native question up), the host is asked to raise the keyboard a moment later, once the page has focused its field.
 * Nothing typed passes through native code, so `_nameTyped`, `_nameDone` and `_nameGone` are never pushed on Android.
 */
object NameField {
    /** iOS NameFieldRules.slack: the field may stand this far outside its box. */
    const val SLACK = 2.0

    /** The box no taller than this (iOS NameFieldRules.sane). */
    const val MOST_BOX_HEIGHT = 160.0

    /** After the refusal, the page focuses its own field; the keyboard is raised once it has. */
    const val RAISE_AFTER_MS = 300L

    /** The page asks again 0.8 s after each refusal; an ask after this long with none is a new visit to NAME CARD. */
    const val NEW_VISIT_MS = 3_000L

    const val NOT_HERE = "That is not where a name field goes."
    const val NOT_IN_FRONT = "Foxy is not in front."
    const val SCREEN_UP = "A screen of the phone's is up."

    /** The answer where the rules pass: Android keeps the page's own field, and raises its keyboard. */
    const val PAGE_FIELD = "Android keeps the page's own field and raises its keyboard."

    data class Box(val x: Double, val y: Double, val w: Double, val h: Double) {
        val finite: Boolean get() = x.isFinite() && y.isFinite() && w.isFinite() && h.isFinite()
        fun contains(o: Box, slack: Double = 0.0): Boolean =
            o.x >= x - slack && o.y >= y - slack && o.x + o.w <= x + w + slack && o.y + o.h <= y + h + slack
    }

    private fun num(body: Map<String, Any?>, k: String): Double = (body[k] as? Number)?.toDouble() ?: Double.NaN

    fun field(body: Map<String, Any?>) = Box(num(body, "x"), num(body, "y"), num(body, "w"), num(body, "h"))
    fun box(body: Map<String, Any?>) = Box(num(body, "bx"), num(body, "by"), num(body, "bw"), num(body, "bh"))

    /** iOS NameFieldRules.sane: the field wider than 30 and taller than 10, inside its box within two points; the box no taller than 160, inside the view. */
    fun sane(field: Box, box: Box, viewW: Double, viewH: Double): Boolean {
        if (!field.finite || !box.finite || !viewW.isFinite() || !viewH.isFinite()) return false
        val view = Box(0.0, 0.0, viewW, viewH)
        return field.w >= 30 && field.h >= 10 &&
            box.h <= MOST_BOX_HEIGHT && box.w <= viewW &&
            view.contains(box) && box.contains(field, SLACK)
    }

    /** Why the keyboard is not raised, or null where it may be. */
    fun refusal(body: Map<String, Any?>, page: Pair<Double, Double>?, inFront: Boolean, screenUp: Boolean): String? {
        val size = page ?: return NOT_HERE
        if (!sane(field(body), box(body), size.first, size.second)) return NOT_HERE
        if (!inFront) return NOT_IN_FRONT
        if (screenUp) return SCREEN_UP
        return null
    }
}
