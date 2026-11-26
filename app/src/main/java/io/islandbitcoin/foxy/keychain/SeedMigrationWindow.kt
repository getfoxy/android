package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.debug.Log
import java.io.File
import java.io.IOException

/**
 * When `seedMigrate` may still write words the page hands over
 * (Foxy/Keychain/SeedMigrationWindow.swift).
 *
 * Only for an install whose page already held storage before this launch, and
 * only until it is used or a seed is there. Writing anywhere else would let a
 * script in the page, on a phone with no seed yet, write words it knows. A
 * fresh install has no page storage, so the window closes for good at its
 * first launch. Closed, a saved seed is still compared (review M4); it never
 * writes.
 *
 * On Android the page's storage is the WebView's, under the app's
 * `app_webview` folder; "closed" is a [Flags] flag in `noBackupFilesDir`.
 */
class SeedMigrationWindow(private val flags: Flags) {
    companion object {
        const val CLOSED_FLAG = "foxy.seedMigrate.closed"
        const val NO_MIGRATION = "no migration here"

        fun open(closed: Boolean, hadPageStorage: Boolean): Boolean = !closed && hadPageStorage

        /**
         * The page's localStorage held Foxy's own keys before this launch: a file under Chromium's "Local Storage"
         * folder holding a `foxy.` or `flash.` key name (Chromium keeps a key as Latin-1 or UTF-16LE bytes, uncompressed
         * in the log, and at least once whole in a table). An empty LevelDB is not enough (FOXY-HIGH-24): Chromium may
         * make CURRENT, LOG and a MANIFEST for a WebView that never ran Foxy's page.
         */
        fun pageStorageExists(webviewDir: File): Boolean {
            if (!webviewDir.isDirectory) return false
            return webviewDir.walkTopDown().any { f ->
                f.isFile && f.length() > 0 && f.path.contains("Local Storage") && holdsFoxyKey(f)
            }
        }

        /** The key prefixes of Foxy's page (OldStore.walletName reads `flash.` as `foxy.`), in both of Chromium's encodings. */
        private val KEY_MARKS: List<ByteArray> = listOf("foxy.", "flash.").flatMap { k ->
            listOf(k.toByteArray(Charsets.ISO_8859_1), k.toByteArray(Charsets.UTF_16LE))
        }

        /** The most of one file read: a page's localStorage is capped far below this. */
        private const val MOST_READ = 64L * 1024 * 1024

        fun holdsFoxyKey(file: File): Boolean {
            val bytes = try {
                ByteArray(minOf(file.length(), MOST_READ).toInt()).also { b ->
                    java.io.DataInputStream(file.inputStream()).use { it.readFully(b) }
                }
            } catch (e: IOException) {
                return false
            }
            return KEY_MARKS.any { indexOf(bytes, it) >= 0 }
        }

        private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
            outer@ for (i in 0..hay.size - needle.size) {
                for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
                return i
            }
            return -1
        }

        fun step(open: Boolean, saved: Saved): Step = when (saved) {
            Saved.Failed -> Step.Answer(Outcome.Refused("the seed could not be read"))
            is Saved.Found -> Step.Answer(if (saved.same) Outcome.Same else Outcome.Different)
            Saved.Absent -> if (open) Step.Write else Step.Answer(Outcome.Refused(NO_MIGRATION))
        }

        /** Closed only by an answer about the words themselves; an error leaves it for the page to send them again. */
        fun closes(after: Outcome): Boolean = after !is Outcome.Refused
    }

    sealed class Outcome {
        object Migrated : Outcome()
        object Same : Outcome()
        object Different : Outcome()
        data class Refused(val why: String) : Outcome()
    }

    sealed class Saved {
        data class Found(val same: Boolean) : Saved()
        object Absent : Saved()
        object Failed : Saved()
    }

    sealed class Step {
        data class Answer(val outcome: Outcome) : Step()
        object Write : Step()
    }

    private val lock = Any()
    private var noted = false
    private var hadPageStorage = false

    /**
     * Once per process, before any WebView is made (FoxyApplication.onCreate): a WebView may write its own storage
     * files as it starts, which would then read as an old install's (FOXY-HIGH-24).
     */
    fun noteLaunch(webviewDir: File) = synchronized(lock) {
        if (noted) return@synchronized
        noted = true
        hadPageStorage = pageStorageExists(webviewDir)
        if (flags.isSet(CLOSED_FLAG)) return@synchronized
        if (hadPageStorage) {
            Log.line("[foxy] seed migrate: open, page storage from before this launch")
        } else {
            setClosed()
            Log.line("[foxy] seed migrate: closed, no page storage from before (a fresh install)")
        }
    }

    val isOpen: Boolean get() = synchronized(lock) { open(flags.isSet(CLOSED_FLAG), hadPageStorage) }

    /** For good: nothing opens it again on this install. */
    fun close(why: String) {
        if (flags.isSet(CLOSED_FLAG)) return
        setClosed()
        Log.line("[foxy] seed migrate: closed, $why")
    }

    private fun setClosed() {
        try {
            flags.set(CLOSED_FLAG)
        } catch (e: IOException) {
            // not closed on disk: it stays open only where it was open, and is asked again at the next answer
            Log.line("[foxy] seed migrate: the closed flag could not be saved")
        }
    }
}
