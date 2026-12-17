package io.islandbitcoin.foxy.bridge

/**
 * The P3 doors' rules, apart from Android so the JVM tests hold them
 * (FoxyBridge.swift; SECURITY-INVARIANTS.md S24, S25): the rectangle the page
 * may put a camera pane at, the fixed words native says
 * (the scanner's prompt, the biometric reason, the notifications), the four
 * company sites, and the notification throttle. Nothing the page writes is ever
 * shown or opened: it picks from these lists, or gets the default, or a refusal.
 */
object PlatformRules {
    /** A rectangle in the page's CSS pixels, as the page measured it. */
    data class Rect(val x: Double, val y: Double, val w: Double, val h: Double) {
        val finite: Boolean get() = x.isFinite() && y.isFinite() && w.isFinite() && h.isFinite()
    }

    /** `{x, y, w, h}` from a message; a missing or non-number field is 0, as iOS reads it. */
    fun rect(body: Map<String, Any?>): Rect = Rect(
        body["x"] as? Double ?: 0.0,
        body["y"] as? Double ?: 0.0,
        body["w"] as? Double ?: 0.0,
        body["h"] as? Double ?: 0.0,
    )

    // MARK: The camera pane (previewStart)

    const val NO_CAMERA_VIEW = "Nothing to show the camera in."

    /**
     * Why a camera pane may not go at `r` in a page `viewW` × `viewH`, or null:
     * finite, larger than 40 × 40, and on screen, inside the page with a pixel
     * of slack (FoxyBridge.swift:1099-1141; audit I7: a pane parked out of sight
     * ran the camera with only the system indicator to show it).
     */
    fun previewProblem(r: Rect, viewW: Double, viewH: Double): String? {
        if (!r.finite || r.w <= 40 || r.h <= 40) return "That pane is too small for a camera (${r.w.toInt()}x${r.h.toInt()})."
        val inside = r.x >= -1 && r.y >= -1 && r.x + r.w <= viewW + 1 && r.y + r.h <= viewH + 1
        if (!inside) {
            return "The camera pane must be on screen (at ${r.x.toInt()},${r.y.toInt()} " +
                "${r.w.toInt()}x${r.h.toInt()} in ${viewW.toInt()}x${viewH.toInt()})."
        }
        return null
    }

    // MARK: Fixed words

    /** The scanner's wording, from this list or none (FoxyBridge.swift:1083). */
    val SCANNER_PROMPTS = setOf(
        "Scan an ecash token",
        "Scan the mint address",
        "Scan what they sent",
        "Scan an Ecash ID",
    )

    fun scannerPrompt(asked: Any?): String {
        val text = asked as? String ?: ""
        return if (text in SCANNER_PROMPTS) text else ""
    }

    /**
     * The biometric prompt's reason: one of these, never the page's own words (FoxyBridge.swift `biometricReasons`). Every
     * step the page puts its lock in front of says which (the till's, adding a mint, a PIN, the Ecash IDs; iOS 2d4b0d57,
     * POS-M7), the trailing full stop left off; anything else is asked as "Unlock Foxy".
     */
    val BIOMETRIC_REASONS = listOf(
        "Unlock Foxy", "Leave POS mode",
        "To open the till", "To close the till", "To show the cashier codes",
        "To work a till at a new mint", "To add a mint", "To add this mint", "To use this mint",
        "To keep it at a new mint", "To set a PIN", "To change your PIN", "To see your Ecash IDs",
        // iOS Build 34: SEND ALL, before it sends
        "Send everything",
    )

    fun biometricReason(asked: Any?): String {
        val text = asked as? String ?: ""
        return if (text in BIOMETRIC_REASONS) text else "Unlock Foxy"
    }

    /** A notification's title, always. */
    const val NOTIFY_TITLE = "Foxy"
    const val UNKNOWN_NOTIFICATION = "unknown notification kind"

    /** The words of a notification of `kind`, or null for a kind native does not know (a fake "you received 0.05 BTC" is a lure). */
    fun notificationText(kind: Any?): String? = when (kind) {
        "sent" -> "Payment sent"
        "received" -> "Payment received"
        else -> null
    }

    /** At most one notification every 3 s: more than 3 s since the last one shown (FoxyBridge.swift:1271-1276). */
    const val NOTIFY_EVERY_MS = 3_000L

    /** The throttle, on a monotonic clock in ms. Main thread. */
    class NotifyThrottle(private val clock: () -> Long) {
        private var last: Long? = null

        /** True, and the time noted, when a notification may be shown now. */
        fun allow(): Boolean {
            val now = clock()
            val before = last
            if (before != null && now - before <= NOTIFY_EVERY_MS) return false
            last = now
            return true
        }
    }

    /**
     * Five web addresses and no others: the GET DOLLARS screen's four, and
     * `foxycard`, Foxy's own page that the card's learn-more screen opens. The
     * page says which by name, so nothing it holds can become a URL Foxy opens
     * (FoxyBridge.swift:1154-1160). Opened in the phone's browser, outside Foxy
     * and outside Tor.
     */
    val COMPANY_SITES = mapOf(
        "cashapp" to "https://cash.app",
        "strike" to "https://strike.me",
        "river" to "https://river.com",
        "flash" to "https://getflash.io",
        "foxycard" to "https://getfoxy.io/cashucard",
    )

    const val NOT_A_COMPANY = "Not one of the listed sites."
    const val BROWSER_WOULD_NOT_OPEN = "The browser would not open."
    const val NO_SETTINGS = "No settings page to open."
    const val SETTINGS_WOULD_NOT_OPEN = "Settings would not open."

    fun companySite(which: Any?): String? = (which as? String)?.let { COMPANY_SITES[it] }

    // MARK: Share

    const val NOTHING_TO_SHARE = "Nothing to share."
    const val ALREADY_OPEN = "Something else is already open."

    // MARK: Scanner

    const val NO_SCANNER_VIEW = "Nothing to present the scanner from."
    const val NO_CAMERA = "No camera available."
    const val CAMERA_DENIED = "Camera access is off. Turn it on in Settings."
    const val SCAN_CANCELLED = "Cancelled."
}
