package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.keychain.AtomicWrite
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.util.TreeMap

/**
 * A stand-in for the SQLite file on the JVM, behind the same [StoreDisk]: the
 * whole database is one file at the store's path, rewritten whole at each
 * commit (AtomicWrite), so a commit is all or nothing, a rename moves the data
 * with the file, and a test damages the file the way a disk or a bug would by
 * changing its bytes ([edit]). A file whose bytes are not this format is "not
 * a database" (SQLite 26), as SQLite says of one.
 *
 * Faults, per path: [refuseWrites] (every transaction refused as a full disk
 * refuses it), [openFails] (the open itself refused, as a file that cannot be
 * read), [afterCommit] (a copy of the file taken after each commit, as a kill
 * at that moment would leave it).
 */
class FakeDisk private constructor(private val file: File, private var state: State) : StoreDisk {

    class State(
        val tables: MutableSet<String> = linkedSetOf(),
        /** key hex → row (hex order is the unsigned byte order). */
        val kv: TreeMap<String, StoreDisk.Row> = TreeMap(),
        val meta: TreeMap<String, Any> = TreeMap(),
    ) {
        fun copy(): State = State(tables.toMutableSet(), TreeMap(kv), TreeMap(meta))
    }

    companion object {
        private const val MAGIC = "FOXYFAKE1"

        val refuseWrites: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
        val openFails: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
        @Volatile var afterCommit: ((File) -> Unit)? = null
        @Volatile var closes = 0
        /** What the disks did, in order: "commit" for each transaction written, "fold" and "fold whole" for checkpoints. */
        val events: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())

        val OPENER = StoreDisk.Opener { open(it) }

        fun reset() {
            refuseWrites.clear()
            openFails.clear()
            afterCommit = null
            events.clear()
        }

        fun open(file: File): FakeDisk {
            if (file.path in openFails) throw StoreFailure(StoreFailure.IOERR, "disk I/O error")
            if (!file.exists()) {
                file.parentFile?.mkdirs()
                if (!file.createNewFile() && !file.exists()) throw StoreFailure(StoreFailure.CANTOPEN, "unable to open database file")
                return FakeDisk(file, State())
            }
            return FakeDisk(file, read(file.readBytes()) ?: throw StoreFailure(StoreFailure.NOTADB, "file is not a database"))
        }

        fun read(bytes: ByteArray): State? {
            if (bytes.isEmpty()) return State()
            return try {
                val i = DataInputStream(ByteArrayInputStream(bytes))
                if (i.readUTF() != MAGIC) return null
                val s = State()
                repeat(i.readInt()) { s.tables.add(i.readUTF()) }
                fun blob(): ByteArray = ByteArray(i.readInt()).also { i.readFully(it) }
                repeat(i.readInt()) {
                    val r = StoreDisk.Row(blob(), i.readInt(), blob(), blob())
                    s.kv[StoreText.hex(r.key)] = r
                }
                repeat(i.readInt()) {
                    val name = i.readUTF()
                    s.meta[name] = if (i.readBoolean()) blob() else String(blob(), Charsets.UTF_8)
                }
                if (i.read() != -1) return null
                s
            } catch (_: EOFException) {
                null
            } catch (_: IOException) {
                null
            }
        }

        fun write(s: State): ByteArray {
            val b = ByteArrayOutputStream()
            val o = DataOutputStream(b)
            o.writeUTF(MAGIC)
            o.writeInt(s.tables.size); s.tables.forEach { o.writeUTF(it) }
            fun blob(x: ByteArray) { o.writeInt(x.size); o.write(x) }
            o.writeInt(s.kv.size)
            for (r in s.kv.values) { blob(r.key); o.writeInt(r.form); blob(r.value); blob(r.sum) }
            o.writeInt(s.meta.size)
            for ((name, v) in s.meta) {
                o.writeUTF(name)
                if (v is ByteArray) { o.writeBoolean(true); blob(v) } else { o.writeBoolean(false); blob((v as String).toByteArray(Charsets.UTF_8)) }
            }
            o.flush()
            return b.toByteArray()
        }

        /** Changes the file's contents directly, as damage would (the store must be closed). */
        fun edit(file: File, change: (State) -> Unit) {
            val s = read(file.readBytes()) ?: error("not a fake database")
            change(s)
            file.writeBytes(write(s))
        }

        fun state(file: File): State = read(file.readBytes()) ?: error("not a fake database")
    }

    private var closed = false
    val pragmas = LinkedHashMap<String, String>()

    private fun open(): State {
        if (closed) throw StoreFailure(StoreFailure.MISUSE, "closed")
        return state
    }

    override fun setPragmas(pragmas: List<Pair<String, String>>) { open(); pragmas.forEach { this.pragmas[it.first] = it.second } }
    override fun pragma(name: String): String? = pragmas[name]
    override fun tables(): Set<String> = open().tables.toSet()
    override fun kvCount(): Long = open().kv.size.toLong()
    override fun quickCheck(): List<String> { open(); return listOf("ok") }
    override fun rows(): List<StoreDisk.Row> = open().kv.values.toList()
    override fun metaText(name: String): String? = when (val v = open().meta[name]) { is String -> v; is ByteArray -> String(v, Charsets.UTF_8); else -> null }
    override fun metaBlob(name: String): ByteArray? = when (val v = open().meta[name]) { is ByteArray -> v; is String -> v.toByteArray(Charsets.UTF_8); else -> null }
    override fun metaNames(prefix: String): List<String> = open().meta.keys.filter { it.startsWith(prefix) }

    override fun <T> transaction(work: (StoreDisk.Tx) -> T): T {
        open()
        if (file.path in refuseWrites) throw StoreFailure(StoreFailure.FULL, "database or disk is full")
        val next = state.copy()
        val tx = object : StoreDisk.Tx {
            override fun createTables() { next.tables.add("kv"); next.tables.add("meta") }
            override fun putRow(key: ByteArray, form: Int, value: ByteArray, sum: ByteArray) { next.kv[StoreText.hex(key)] = StoreDisk.Row(key, form, value, sum) }
            override fun deleteRow(key: ByteArray) { next.kv.remove(StoreText.hex(key)) }
            override fun setMeta(name: String, value: String?) { if (value == null) next.meta.remove(name) else next.meta[name] = value }
            override fun setMetaBlob(name: String, value: ByteArray) { next.meta[name] = value }
        }
        val out = work(tx)
        try {
            AtomicWrite.write(file, write(next))
        } catch (e: IOException) {
            throw StoreFailure(StoreFailure.IOERR, "disk I/O error: ${e.message}")
        }
        state = next
        events.add("commit")
        afterCommit?.invoke(file)
        return out
    }

    override fun checkpoint(truncate: Boolean) { open(); events.add(if (truncate) "fold whole" else "fold") }

    override fun close() {
        if (!closed) closes++
        closed = true
    }
}
