package io.islandbitcoin.foxy.network

/**
 * Whether an address the phone's own DNS answered (the open connection, with no Tor) is one on the internet: not
 * this phone, not its network, not a link-local, unspecified, multicast or carrier-grade NAT address (audit
 * 2026-11-23). A host approved by name could otherwise answer with 127.0.0.1 or 192.168.1.1 and have Foxy dial it.
 * The address's bytes only: 4 for IPv4, 16 for IPv6 (an IPv4-mapped one read as its IPv4).
 */
object ClearAddress {
    fun isPublic(address: ByteArray): Boolean {
        if (address.size == 16) {
            val b = address.map { it.toInt() and 0xff }
            if ((0 until 10).all { b[it] == 0 } && b[10] == 0xff && b[11] == 0xff) return isPublic(address.copyOfRange(12, 16))
            // IPv4-compatible (::a.b.c.d, not ::1 or ::) and NAT64 (64:ff9b::/96) carry an IPv4 address in their last four
            if ((0 until 12).all { b[it] == 0 } && (b[12] != 0 || b[13] != 0 || b[14] != 0 || b[15] > 1)) return isPublic(address.copyOfRange(12, 16))
            if (b[0] == 0x00 && b[1] == 0x64 && b[2] == 0xff && b[3] == 0x9b && (4 until 12).all { b[it] == 0 }) return isPublic(address.copyOfRange(12, 16))
            // 6to4 (2002::/16) carries one in bytes 2 to 5
            if (b[0] == 0x20 && b[1] == 0x02) return isPublic(address.copyOfRange(2, 6))
            if (b.all { it == 0 }) return false // ::
            if ((0 until 15).all { b[it] == 0 } && b[15] == 1) return false // ::1
            if (b[0] and 0xfe == 0xfc) return false // fc00::/7, unique local
            if (b[0] == 0xfe && b[1] and 0xc0 == 0x80) return false // fe80::/10, link-local
            if (b[0] == 0xfe && b[1] and 0xc0 == 0xc0) return false // fec0::/10, site-local
            if (b[0] == 0xff) return false // multicast
            return true
        }
        if (address.size != 4) return false
        val a = address[0].toInt() and 0xff
        val c = address[1].toInt() and 0xff
        return when {
            a == 0 || a == 10 || a == 127 -> false
            a == 100 && c in 64..127 -> false // 100.64.0.0/10
            a == 169 && c == 254 -> false
            a == 172 && c in 16..31 -> false
            a == 192 && c == 168 -> false
            a == 192 && c == 0 && (address[2].toInt() and 0xff) == 0 -> false // 192.0.0.0/24
            a == 198 && (c == 18 || c == 19) -> false // 198.18.0.0/15
            a >= 224 -> false // multicast and reserved
            else -> true
        }
    }
}
