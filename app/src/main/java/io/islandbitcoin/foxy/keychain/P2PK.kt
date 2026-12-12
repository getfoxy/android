package io.islandbitcoin.foxy.keychain

/**
 * The keys a payment request locks ecash to, at NUT-13's P2PK path
 * m/129373'/10'/0'/0'/{index} (Foxy/Keychain/P2PK.swift). The last level is a
 * NORMAL child, as the spec and CDK derive it.
 *
 * The chain code never leaves: a non-hardened child private key and its
 * parent's chain code give the parent, and the parent every other index. The
 * bridge answers 32 and 33 bytes and nothing else.
 */
object P2PK {
    sealed class Failure(message: String) : Exception(message) {
        class BadIndex : Failure("bad index")
    }

    const val PURPOSE: Long = 129373
    const val ACCOUNT: Long = 10

    /**
     * What an index's key is for (iOS P2PK.Use, Build 33): a lock key (NUT-13's path, above) or the key a mint quote is
     * signed with (NUT-20), with an index of its own (`"quote"` in the lock keys' file, [CounterStore.p2pkQuoteReserve])
     * and a path of its own, m/129373'/30'/0'/0'/{index}. Account 30' is Foxy's own (20' is the Ecash ID's); the `0'`
     * below it is the derivation's version, 1. The two paths share nothing a mint or a payer could join.
     */
    enum class Use(val account: Long, val word: String?) {
        LOCK(ACCOUNT, null),
        QUOTE(QUOTE_ACCOUNT, "quote"),
    }

    /** The account of a NUT-20 quote key's path ([Use.QUOTE]). */
    const val QUOTE_ACCOUNT: Long = 30

    /**
     * The furthest a quote key found by a walk moves the quote keys' index on ([CounterStore.p2pkQuoteConfirm]) outside a
     * restore the person started: twice the page's default walk of 50,000.
     */
    const val QUOTE_CONFIRM_MOST: Long = 100_000

    const val LAST_INDEX: Long = 0x7FFF_FFFFL
    const val LARGEST_NEXT: Long = 0x8000_0000L
    const val MOST_RESERVED = 64
    const val MOST_SCANNED = 300
    const val LAST_SCANNED: Long = 20_000
    val BEYOND: Long get() = RestoreWindow.BEYOND

    class Pair(val index: Long, val privateKey: ByteArray, val publicKey: ByteArray) {
        fun wipe() = Bytes.wipe(privateKey)
    }

    fun indicesFit(start: Long, count: Int): Boolean {
        if (count < 1 || start < 0) return false
        val end = Bytes.add(start, (count - 1).toLong()) ?: return false
        return end <= LAST_INDEX
    }

    fun scanFits(start: Long, count: Int): Boolean {
        if (!indicesFit(start, count)) return false
        val end = Bytes.add(start, count.toLong()) ?: return false
        return end <= LAST_SCANNED
    }

    /** Whether a quote-key walk may reach these indices: every one a normal BIP-32 child, with no 20,000 ([scanFits] is the lock keys'). */
    fun quoteScanFits(start: Long, count: Int): Boolean = indicesFit(start, count)

    /** Within 1000 of the last index reserved, or inside a range this session's scan served. */
    fun keyAllowed(index: Long, next: Long, served: Long): Boolean {
        if (index < 0 || index > LAST_INDEX) return false
        if (index < served) return true
        val limit = Bytes.add(next, BEYOND) ?: return true
        return index < limit
    }

    fun derive(seed: NUT13.Seed, start: Long, count: Int, use: Use = Use.LOCK): List<Pair> {
        if (!indicesFit(start, count)) throw Failure.BadIndex()
        var parent = NUT13.master(seed)
        try {
            // a lock key's account, 10', or a quote key's, 30' ([Use])
            for (level in longArrayOf(PURPOSE, use.account, 0, 0)) {
                val next = NUT13.child(parent, level or 0x8000_0000L)
                parent.wipe()
                parent = next
            }
            // every index is a normal child of the same parent, whose public key is computed once
            val point = NUT13.publicKey(parent.key)
            return (0 until count).map { offset ->
                val index = start + offset
                val child = NUT13.child(parent, index, point)
                // the chain code goes here and no further
                Bytes.wipe(child.chain)
                Pair(index, child.key, NUT13.publicKey(child.key))
            }
        } finally {
            parent.wipe()
        }
    }

    /** Public keys only: the private halves are wiped here. */
    fun publicKeys(seed: NUT13.Seed, start: Long, count: Int, use: Use = Use.LOCK): List<ByteArray> {
        if (count <= 0) return emptyList()
        val pairs = derive(seed, start, count, use)
        try {
            return pairs.map { it.publicKey }
        } finally {
            pairs.forEach { it.wipe() }
        }
    }

    fun key(seed: NUT13.Seed, index: Long, use: Use = Use.LOCK): Pair =
        derive(seed, index, 1, use).firstOrNull() ?: throw Failure.BadIndex()

    /** A quote key's answer says `"use":"quote"`: the page files a key as a quote key only where the phone says it derived one. */
    fun pubkeysReply(start: Long, next: Long, pubkeys: List<ByteArray>, use: Use = Use.LOCK): String {
        val list = pubkeys.joinToString(",") { "\"" + Bytes.hex(it) + "\"" }
        return "{\"start\":$start,\"next\":$next,\"pubkeys\":[$list]" + useField(use) + "}"
    }

    /** `,"use":"quote"` for a quote key's answer, nothing for a lock key's (byte for byte as before). */
    fun useField(use: Use): String = use.word?.let { ",\"use\":\"$it\"" } ?: ""

    fun keyReply(pair: Pair, use: Use = Use.LOCK): String =
        "{\"index\":${pair.index},\"privkey\":\"${Bytes.hex(pair.privateKey)}\",\"pubkey\":\"${Bytes.hex(pair.publicKey)}\"" +
            useField(use) + "}"
}
