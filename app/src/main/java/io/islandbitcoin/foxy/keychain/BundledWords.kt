package io.islandbitcoin.foxy.keychain

import android.content.res.AssetManager
import java.util.concurrent.FutureTask

/**
 * The bundled BIP-39 wordlist, read and held to its pin once for the process (PERF-APP-15).
 *
 * It was read and hashed on the main thread as the app started (for the field log's phrase check), and read and
 * hashed again for the seed's actions. Now [start] reads it on a thread of its own as the app starts, and [get]
 * answers from that one read: at once once it is done, after it otherwise, or by reading it there and then when
 * nothing started it (a test). Null when the asset is missing or is not the pinned list ([BIP39.wordlist]), as before:
 * nothing is made or checked with a list that is not the pinned one.
 */
class BundledWords(private val assets: AssetManager) {
    private val read = FutureTask {
        try { assets.open(BIP39.ASSET).use { BIP39.wordlist(it.readBytes()) } } catch (_: Exception) { null }
    }

    /** The read begun, off the calling thread. */
    fun start() { Thread(read, "foxy-words").apply { isDaemon = true }.start() }

    /** The pinned list, or null. Waits for the read; makes it here if it was never begun. */
    fun get(): List<String>? {
        read.run()                  // nothing when it has run or is running elsewhere
        // a read that threw (an Error past the asset's own catch) is no list, never a thrown get
        return try { read.get() } catch (_: Throwable) { null }
    }
}
