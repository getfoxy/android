package io.islandbitcoin.foxy.notify

/**
 * Whether Foxy is in the background for SOMETHING NEW's run (iOS audit L4: only in the background), counted from the
 * activity lifecycle (FoxyApplication). Background is no activity of Foxy's STARTED: a permission dialog, the share sheet
 * or a translucent activity over Foxy pauses it without stopping it, and Foxy is then still on screen (review of P4, M1).
 * Nor while Foxy's own screen-lock confirmation is up (API 28-29: Settings' activity stops Foxy's, nothing is put away).
 * Main thread.
 */
class Foreground {
    var started = 0
        private set

    fun activityStarted() {
        started++
    }

    fun activityStopped() {
        started = maxOf(0, started - 1)
    }

    fun background(confirming: Boolean): Boolean = started == 0 && !confirming
}
