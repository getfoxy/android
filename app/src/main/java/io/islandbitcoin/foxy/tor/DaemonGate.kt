package io.islandbitcoin.foxy.tor

/**
 * Which of tor-android's status broadcasts belongs to the Tor this launch bound, and when the new one may be bound
 * (REL-CONN-06, FOXY-MED-90). Plain Kotlin on the machine's scheduler, so TorDaemonGateTest can hold it; Tor.kt's
 * ServiceDaemon asks it.
 *
 * tor-android's TorService is one service class, and it says it stopped only through a LocalBroadcast with no
 * instance in it. A relaunch unbound the old service and bound the new one milliseconds later, so the old one's
 * STOPPING and OFF, posted as it was destroyed, arrived after the new one was bound and were taken for the new Tor
 * stopping: the fresh launch was declared finished, and the next RETRY's relaunch could meet the same fate.
 *
 * Now a relaunch with a service still bound waits for the old one's OFF (or [STOP_WAIT_MS], whichever is first)
 * before it binds again, and once bound, a STOPPING or OFF counts only after this launch's own Tor has handed over
 * its control link: one before that may be the old service's, late. Not on STARTING or ON, which carry no instance
 * either (review L4).
 */
class DaemonGate(private val sched: TorScheduler) {
    companion object {
        /** The longest a relaunch waits for the old service's OFF before binding the new one. */
        const val STOP_WAIT_MS: Long = 2_500

        const val STARTING = "STARTING"
        const val ON = "ON"
        const val STOPPING = "STOPPING"
        const val OFF = "OFF"
    }

    /** The launch now; a bind or a callback for an older one is ignored. */
    var generation = 0
        private set

    private var awaitingStop = false
    private var torrcReady = false
    private var bound = false
    private var seenOwn = false
    private var fallback: Cancel? = null

    /** Called to bind the service for this generation, once the torrc is written and the old service has stopped. */
    var bind: (gen: Int) -> Unit = {}

    /** A launch: `hadBound` when a service from the launch before was still bound (and has just been unbound). */
    fun launch(hadBound: Boolean): Int {
        generation += 1
        val gen = generation
        fallback?.cancel()
        fallback = null
        torrcReady = false
        bound = false
        seenOwn = false
        awaitingStop = hadBound
        if (hadBound) {
            fallback = sched.after(STOP_WAIT_MS) {
                if (gen != generation || !awaitingStop) return@after
                awaitingStop = false
                bindWhenReady()
            }
        }
        return gen
    }

    /** The torrc for `gen` is written: bound now, or once the old service has said OFF. */
    fun torrcWritten(gen: Int) {
        if (gen != generation) return
        torrcReady = true
        bindWhenReady()
    }

    /** This launch's Tor handed over its control link: whatever it says from now is its own. */
    fun ownLink(gen: Int) {
        if (gen == generation && bound) seenOwn = true
    }

    /** Whether the service for this launch is bound (asked for), for the tests. */
    val isBound: Boolean get() = bound

    /** Whether a relaunch is still waiting for the old service to stop, for the tests. */
    val waitingForOld: Boolean get() = awaitingStop

    /**
     * A status broadcast. True when it says this launch's Tor ended (the caller then says so); false when it is
     * another's, or says nothing about an end.
     */
    fun status(status: String?): Boolean {
        when (status) {
            /* Not taken as this launch's own: an old service whose OFF comes after the 2.5 s fallback would then end the
             * fresh launch (review L4). Only its control link (`ownLink`), which is per instance, says so. */
            STARTING, ON -> return false
            STOPPING, OFF -> {
                if (awaitingStop) {
                    // the old service going: its OFF is what the relaunch waited for
                    if (status == OFF) {
                        awaitingStop = false
                        fallback?.cancel()
                        fallback = null
                        bindWhenReady()
                    }
                    return false
                }
                // before this launch's Tor has said anything, it is the old one's, late
                return bound && seenOwn
            }
        }
        return false
    }

    private fun bindWhenReady() {
        if (!torrcReady || awaitingStop || bound) return
        bound = true
        bind(generation)
    }
}
