package io.islandbitcoin.foxy.tor

import io.islandbitcoin.foxy.network.OnionAddress

/**
 * The onion addresses this app made with Tor and has not ended, and the ends Tor did not take (Foxy/Tor/OnionLedger.swift,
 * neon audit REL-CONN-31).
 *
 * Every address is made detached (`Flags=DiscardPK,Detach`), so it outlives the control link that made it, and only a
 * DEL_ONION ends it. One sent while the control link was down, or that Tor did not answer, was dropped, and the address
 * stayed published for as long as that Tor ran. Here the ends not taken wait ([pending]) and go again, and Tor's own list
 * of detached addresses (`GETINFO onions/detached`) is held up against the ones this app holds: any other is one whose
 * end, or whose late answer, was lost, and is ended. Not asked while an address is being made ([adding]). Kept per Tor daemon:
 * a new one ([TorMachine.daemonGeneration]) starts it again ([forget]). Synchronized: any thread.
 */
class OnionLedger {
    private val active = HashSet<String>()
    private val waiting = HashSet<String>()
    private var asked = 0

    val pending: Set<String> @Synchronized get() = waiting.toSet()
    val adding: Int @Synchronized get() = asked
    val held: Set<String> @Synchronized get() = active.toSet()

    @Synchronized fun addAsked() {
        asked += 1
    }

    /** An ADD_ONION answered: `id` is held, or null (no address, or one come too late to keep). */
    @Synchronized fun addAnswered(id: String?) {
        asked = maxOf(0, asked - 1)
        if (id != null) active.add(id)
    }

    /** An address is being ended: no longer held, whatever Tor answers. */
    @Synchronized fun ending(id: String) {
        active.remove(id)
    }

    /** Tor took its end (or has no such address): nothing to send again. */
    @Synchronized fun ended(id: String) {
        waiting.remove(id)
    }

    /** Its end did not reach Tor (no link, or no answer): sent again on the next chance. */
    @Synchronized fun endNotTaken(id: String) {
        if (id !in active) waiting.add(id)
    }

    /**
     * The ends to send now, on a link that is up: every one waiting, and each detached address Tor lists (`detached`, null
     * where it was not asked or did not answer) that this app does not hold. Tor's list is asked for only while no address
     * is being made ([adding] 0 when it is sent): commands on one link are answered in turn, so an address asked for after
     * it is not in it.
     */
    @Synchronized fun toEnd(detached: List<String>?): List<String> {
        val out = HashSet(waiting)
        detached?.filterTo(out) { it !in active }
        return out.sorted()
    }

    /** Tor itself started again: its addresses went with it, and so does everything here. */
    @Synchronized fun forget() {
        active.clear()
        waiting.clear()
        asked = 0
    }

    companion object {
        /** The service ids in Tor's answer to `GETINFO onions/detached`, one per line; anything else is left out. */
        fun detachedIds(answer: String?): List<String> =
            (answer ?: "").removePrefix("onions/detached=").split('\n', '\r', ' ').filter { OnionAddress.isServiceId(it) }
    }
}
