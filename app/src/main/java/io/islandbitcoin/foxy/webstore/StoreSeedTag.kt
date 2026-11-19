package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.keychain.AtomicWrite
import io.islandbitcoin.foxy.keychain.NUT13
import io.islandbitcoin.foxy.keychain.P2PK
import java.io.File
import java.security.MessageDigest

/**
 * The seed's fingerprint for the native store (`meta.seedTag` in the file,
 * StoreStages' `seedTag`), as Foxy/Keychain/StoreSeedTag.swift makes it: the
 * first 8 bytes of SHA-256 over one public key the seed derives at a fixed
 * P2PK index, as hex. Never the words, never a private key, never a prompt.
 *
 * A launch must know the tag of the seed on the phone before any page has read
 * the seed, without asking the person to unlock anything. So the tag is kept
 * beside the seed in a note of its own, written in the same step as every write
 * or delete of a seed item by this build, with when the seed items were last
 * written ([Keychain.stamp]). A seed written by anything else changes that
 * stamp and not the note: the launch then knows the seed is no longer the
 * note's, and so not the file's.
 *
 * Four answers to [against]: "same" and "different" when the note vouches for
 * the seed on the phone, "different" too when the phone has no seed at all,
 * "none" when nothing can be said (no note on a phone with a seed, an older
 * build's phone), and "unknown" when a seed item was written that the note did
 * not see (one approved read decides).
 *
 * Plain Kotlin over [Keychain]; on a phone [StoreSeedNotes] stands behind it,
 * a note file beside the vault's seed files, dated by those files' own stat.
 */
class StoreSeedTag(private val keychain: Keychain) {

    companion object {
        /** Far past any index a lock key is reserved at, and a normal child. */
        const val INDEX: Long = 0x7FFF_FF00L

        /** The tag of a seed: SHA-256 of its public key at [INDEX], first 8 bytes, hex. */
        fun tag(seed: NUT13.Seed): String? {
            val pub = try { P2PK.publicKeys(seed, INDEX, 1).firstOrNull() } catch (_: Exception) { null } ?: return null
            return tagOf(pub)
        }

        fun tagOf(publicKey: ByteArray): String = StoreText.hex(MessageDigest.getInstance("SHA-256").digest(publicKey).copyOf(8))
    }

    /** When the seed items were last written, as the seed's storage says without reading them. */
    sealed class Stamp {
        object NoSeed : Stamp()
        /** The storage would not say: nothing is decided on it. */
        object Unreadable : Stamp()
        data class At(val value: String) : Stamp()
    }

    data class Note(val tag: String?, val stamp: String)

    interface Keychain {
        fun stamp(): Stamp
        fun read(): Note?
        /** false: refused (the note is then behind, and the next seed read mends it). */
        fun write(note: Note): Boolean
    }

    private val lock = Any()
    /** The tag of the seed on the phone as this process last knew it; set with a null tag inside: no seed. */
    private var known: Known? = null
    private class Known(val tag: String?)

    /** Told when a note could not be written. */
    var log: (String) -> Unit = {}

    /** The launch's side ([StoreSeedLink]): the file follows a seed changed, and takes the tag of a seed read. */
    @Volatile var link: StoreSeedLink? = null

    /**
     * Whether a seed read must not be used: the file is the truth and was made under another seed. Asked in the
     * same step as the read, before anything is derived from it; the launch's `fill` then stops the session.
     */
    fun refuses(t: String): Boolean {
        val f = link?.truthTag
        return !f.isNullOrEmpty() && t != f
    }

    /** The seed was read for something else (or at the launch's CHECK stop): its tag kept, and the note mended if behind. */
    fun seen(t: String) {
        synchronized(lock) { known = Known(t) }
        val n = keychain.read()
        if (n?.tag != t) note(t)
        else (keychain.stamp() as? Stamp.At)?.let { if (n.stamp != it.value) note(t) }
        link?.fill?.invoke(t)
    }

    /** One approved read found no seed on the phone at all: a file's tag is then "different" until a seed is made. */
    fun seenNone() {
        synchronized(lock) { known = Known(null) }
    }

    /** The seed changed (made, replaced, or deleted: null): the note follows at once. */
    fun changed(t: String?) {
        synchronized(lock) { known = Known(t) }
        if (t == null) deleted() else note(t)
        link?.sink?.invoke(t)
    }

    /** A seed item was written by this build (the note follows). */
    fun written(t: String) = note(t)

    /** A seed item went: with none left the note says so; with one left the tag stays and the stamp is the one left's. */
    fun deleted() {
        when (val s = keychain.stamp()) {
            Stamp.NoSeed -> {
                synchronized(lock) { known = Known(null) }
                write(Note(null, "-"))
            }
            is Stamp.At -> keychain.read()?.let { write(Note(it.tag, s.value)) }
            Stamp.Unreadable -> {}
        }
    }

    /** The tag of the seed on this phone, when it is known without asking the person anything. */
    fun current(): String? {
        synchronized(lock) { known }?.let { return it.tag }
        val n = keychain.read() ?: return null
        val s = keychain.stamp() as? Stamp.At ?: return null
        return if (s.value == n.stamp) n.tag else null
    }

    /** The seed on this phone against a file's tag: "same", "different" (also: no seed on the phone at all), "unknown", or "none". */
    fun against(fileTag: String?): String {
        if (fileTag.isNullOrEmpty()) return "none"
        synchronized(lock) { known }?.let { return if (it.tag == fileTag) "same" else "different" }
        val n = keychain.read() ?: run {
            // never noted: an older build's phone, which has its seed. With no seed either, the file's seed is not on
            // this phone (its seed wiped, or the store carried to another phone without it): never "none", which
            // would load the file and let a seed made now take its place
            return if (keychain.stamp() == Stamp.NoSeed) "different" else "none"
        }
        return when (val s = keychain.stamp()) {
            Stamp.Unreadable -> "none"
            Stamp.NoSeed -> "different"                              // the file's seed is gone from the phone
            is Stamp.At -> if (s.value != n.stamp) "unknown" else if (n.tag == fileTag) "same" else "different"
        }
    }

    // the seed's own calls (SeedVault's writes and deletes, SeedActions' reads and changes), each with the seed in hand

    /** A seed file was written by this build with these words: the note follows. */
    fun writtenWords(words: String) {
        val seed = try { NUT13.seed(words) } catch (_: NUT13.Failure) { return }
        try { tag(seed)?.let { written(it) } } finally { seed.wipe() }
    }

    /** A seed was read for something else: its tag kept, and the file told. */
    fun seenSeed(seed: NUT13.Seed) { tag(seed)?.let { seen(it) } }

    /** Whether this read must not be used (the file is the truth and is another seed's). */
    fun refusesSeed(seed: NUT13.Seed): Boolean = tag(seed)?.let { refuses(it) } ?: false

    /** A seed made or replaced (or deleted: null). */
    fun changedSeed(seed: NUT13.Seed?) = changed(seed?.let { tag(it) })

    /** What this process knew of the seed, forgotten: a new process, for the tests. */
    fun forget() {
        synchronized(lock) { known = null }
    }

    private fun note(t: String?) {
        when (val s = keychain.stamp()) {
            is Stamp.At -> write(Note(t, s.value))
            Stamp.NoSeed -> write(Note(null, "-"))
            Stamp.Unreadable -> {}
        }
    }

    private fun write(n: Note) {
        if (!keychain.write(n)) log("the seed's note could not be written; the next read of the seed mends it")
    }
}

/**
 * The launch's view of the seed (Foxy/WebStore/StoreLaunch.swift, StoreSeedLink): what the seed's side can say
 * without a prompt, and the two calls the launch sets so the file follows the seed.
 */
class StoreSeedLink(
    /** The seed on this phone against a file's tag: "same", "different", "unknown" or "none". */
    val against: (String?) -> String = { "none" },
    /** The tag of the seed on this phone, when known without asking the person anything. */
    val known: () -> String? = { null },
) {
    companion object {
        /** The truth tag after a session was stopped by a seed read that was not the file's: every read is refused until the next launch. */
        const val REFUSE_EVERY = "stopped"

        fun of(tag: StoreSeedTag): StoreSeedLink = StoreSeedLink({ tag.against(it) }, { tag.current() }).also { tag.link = it }
    }

    /** Set by the launch: the file follows a seed made, replaced or deleted (null). */
    @Volatile var sink: ((String?) -> Unit)? = null
    /** Set by the launch: a seed was read (a file with no tag takes it; a truth file that is not its own stops the session). */
    @Volatile var fill: ((String) -> Unit)? = null

    private val lock = Any()
    private var truth: String? = null
    /** Tests: told of every value the truth tag is given, in order, under its lock. */
    var truthWatch: ((String?) -> Unit)? = null

    /** The file's tag while the file is the wallet's truth in this session (mode 2 or 3), else null. */
    var truthTag: String?
        get() = synchronized(lock) { truth }
        set(value) = synchronized(lock) { truth = value; truthWatch?.invoke(value) }
}

/**
 * The note beside the seed on a phone ([StoreSeedTag.Keychain]): a small file
 * in the vault's folder (noBackupFilesDir, never backed up), and as the stamp
 * each seed file's inode and modification time to the nanosecond, which
 * Android gives without reading the file. Every write of a seed file is a new
 * file put in place by a rename, so its inode changes with each write; a seed
 * written by anything that does not write the note (an older build) is seen.
 * The note holds a tag and a stamp, never the words.
 */
class StoreSeedNotes(
    /** The seed's files (SeedVault.seedFiles). */
    private val seedFiles: List<File>,
    private val noteFile: File,
    /** A file's stat as text, null when it cannot be read; [liveStat] on a phone. */
    private val stat: (File) -> String?,
) : StoreSeedTag.Keychain {

    companion object {
        const val NOTE_NAME = "foxy.store.seedtag"

        /** The inode and the modification time (seconds and nanoseconds) of a file, from the platform's stat. */
        fun liveStat(f: File): String? = try {
            val st = android.system.Os.stat(f.path)
            "${st.st_ino}:${st.st_mtim.tv_sec}.${st.st_mtim.tv_nsec}"
        } catch (_: Exception) {
            null
        }
    }

    override fun stamp(): StoreSeedTag.Stamp {
        val parts = ArrayList<String>()
        for (f in seedFiles) {
            if (!f.exists()) continue
            parts.add(f.name + "@" + (stat(f) ?: return StoreSeedTag.Stamp.Unreadable))
        }
        return if (parts.isEmpty()) StoreSeedTag.Stamp.NoSeed else StoreSeedTag.Stamp.At(parts.joinToString(" "))
    }

    override fun read(): StoreSeedTag.Note? {
        val o = try { Json.parse(noteFile.readText()) as? Map<*, *> } catch (_: Exception) { null } ?: return null
        val stamp = o["stamp"] as? String ?: return null
        return StoreSeedTag.Note(o["tag"] as? String, stamp)
    }

    override fun write(note: StoreSeedTag.Note): Boolean = try {
        AtomicWrite.write(noteFile, Json.write(linkedMapOf("stamp" to note.stamp, "tag" to note.tag)).toByteArray(Charsets.UTF_8))
        true
    } catch (_: Exception) {
        false
    }
}
