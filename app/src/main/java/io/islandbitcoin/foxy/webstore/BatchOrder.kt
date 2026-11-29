package io.islandbitcoin.foxy.webstore

/**
 * Which batches of the page are taken (Foxy/WebStore/StoreGate.swift, `newPage` and `put`).
 *
 * Every load of the page has its own `gen`, and its batches are numbered
 * 1, 2, 3, … in the order it made them. A batch is taken only as the next of the
 * current page: one of an older page is ignored, and one out of order, or of a
 * page this store never started, breaks the store for that page (modes 2 and 3)
 * or stops the copying for the session (mode 1). The gate of stage two keeps
 * one of these.
 */
class BatchOrder {
    sealed class Put {
        object Accept : Put()
        /** From an older page: ignored. */
        object Stale : Put()
        /** Not taken: the copying has stopped (mode 1) or the store is broken. */
        object Ignored : Put()
        /** Out of order: the store is now broken (modes 2 and 3) or the copying stopped (mode 1). */
        class Broken(val why: String) : Put()
    }

    var gen = 0; private set
    /** The last batch of this page taken. */
    var received = 0; private set
    /** Why no batch of this page is taken again, if none is. */
    var broken: String? = null; private set

    /** A new page: a new `gen`, numbered from 1 again, and taken again after a broken page. */
    fun newPage(): Int {
        gen += 1
        received = 0
        broken = null
        return gen
    }

    fun put(gen: Int, seq: Int): Put {
        if (gen < this.gen) return Put.Stale
        if (broken != null) return Put.Ignored
        if (gen != this.gen) return breakDown("a batch of a page this store never started ($gen, now ${this.gen})")
        if (seq != received + 1) return breakDown("batch $seq arrived after $received")
        received = seq
        return Put.Accept
    }

    /** Broken from outside (a commit refused for good): no batch of this page is taken again. */
    fun breakDown(why: String): Put {
        broken = why
        return Put.Broken(why)
    }
}
