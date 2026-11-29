package io.islandbitcoin.foxy.bridge

/**
 * When the bridge's `clipboard` may read the clipboard (iOS PagePasteGuard.swift `ClipboardAsk`: b31/paste-prompt's review
 * F6 and b32/paste-active), the rules apart from Android so the JVM tests hold them.
 *
 * Every PASTE in the page reads through `clipboard` (the page's own PASTE buttons; the native paste control is gone, iOS
 * 36b8a82b). So the read is guarded as iOS guards it: only with Foxy in front and no screen of Foxy's own over the page, and
 * for [QUIET_MS] after a read that came back empty every ask is answered as an empty clipboard without reading. A refusal is
 * an empty answer, which the page already reads as "Nothing on the clipboard."
 *
 * In front, on Android, is the activity started and its window holding the input focus: Android 10 and later hand the
 * clipboard only to the app whose window has the focus (or the keyboard), and read without it the clipboard is empty. An ask
 * made while Foxy is started but not yet focused (the biometric prompt going away after a yes, the notification shade, a
 * system dialog) waits for the focus, [FRONT_WAIT_MS] at most, and then the whole guard is asked again before the read
 * (iOS b32/paste-active: the keeper's PASTE tapped as Face ID's sheet left was answered "Nothing on the clipboard."). Only a
 * focus taken and given back waits: in the background, or not yet focused since Foxy was last there (the page's lock goes up
 * on that return), an ask is answered at once.
 *
 * Android shows no question before a read (iOS asks Allow Paste every time). Android 12 and later show their own
 * "Foxy pasted from your clipboard" note when a read takes what another app copied.
 */
object ClipboardAsk {
    /** How long, after an empty read, the page is answered "" without reading. */
    const val QUIET_MS = 2_000L

    /** How long an ask made while Foxy is not yet focused waits for the focus (iOS `frontWait`, three seconds). */
    const val FRONT_WAIT_MS = 3_000L

    const val NOT_IN_FRONT = "Foxy is not in front"

    /** What becomes of an ask. */
    sealed interface Step {
        /** Read now. */
        data object Read : Step

        /** Held until Foxy's window has the focus ([onFront]), [FRONT_WAIT_MS] at most. */
        data object Wait : Step

        /** Answered as an empty clipboard, and why (for the log). */
        data class Empty(val why: String) : Step
    }

    /** Why this read is not made, or null to make it (iOS `refusal`). */
    fun refusal(active: Boolean, nativeScreenUp: Boolean, reading: Boolean, quietUntil: Long, now: Long): String? {
        if (!active) return NOT_IN_FRONT
        if (nativeScreenUp) return "a screen of Foxy's own is over the page"
        if (reading) return "a read is already out"
        if (now < quietUntil) return "the last read came back empty a moment ago"
        return null
    }

    /**
     * An ask as it comes (iOS `onAsk`). `others` is [refusal] with `active` true: every reason but being in front.
     * `waiting`: an ask is already held (at most one; a second is answered at once and changes nothing of the first).
     * `background`: Foxy is not started now; `awaySinceFront`: it has been in the background since its window last had the
     * focus. `faceAsking`: a biometric prompt of Foxy's is out, or the last one was answered other than yes.
     */
    fun onAsk(active: Boolean, others: String?, waiting: Boolean, background: Boolean, awaySinceFront: Boolean, faceAsking: Boolean): Step {
        if (waiting) return Step.Empty("a read is already waiting for Foxy to be in front")
        if (others != null) return Step.Empty(others)
        if (active) return Step.Read
        if (background || awaySinceFront || faceAsking) return Step.Empty(NOT_IN_FRONT)
        return Step.Wait
    }

    /**
     * A held ask, as Foxy's window takes the focus (or its time runs out) (iOS `onFront`): the whole guard again. In front,
     * no screen of Foxy's over the page, not in the quiet time (`others`), still in time, and not under Foxy's lock as far
     * as the phone can tell: no trip to the background since it was held, no biometric prompt of Foxy's out, and none
     * answered other than yes since the ask was held (`faceRefusedSince`). The lock itself is the page's: the phone sees
     * only its own prompts, and against a paste under the PIN pad the page drops the answer (iOS REVIEW-paste-active L1).
     */
    fun onFront(
        active: Boolean,
        others: String?,
        heldAt: Long,
        now: Long,
        awaySinceFront: Boolean,
        faceAsking: Boolean,
        faceRefusedSince: Boolean,
    ): Step {
        val waited = now - heldAt
        if (waited < 0 || waited > FRONT_WAIT_MS) return Step.Empty("Foxy did not come to the front in time")
        if (!active) return Step.Empty(NOT_IN_FRONT)
        if (awaySinceFront) return Step.Empty("Foxy went to the background")
        if (faceAsking || faceRefusedSince) return Step.Empty("Foxy's lock is still up")
        if (others != null) return Step.Empty(others)
        return Step.Read
    }
}
