package io.islandbitcoin.foxy.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit 2026-11-23: the open connection's DNS answers for this phone, its network or a link-local address are refused. */
class ClearAddressTest {
    private fun v4(vararg b: Int) = ByteArray(4) { b[it].toByte() }
    private fun v6(vararg b: Int) = ByteArray(16).also { out -> b.forEachIndexed { i, x -> out[i] = x.toByte() } }

    @Test
    fun onlyAnAddressOnTheInternetIsTaken() {
        for (a in listOf(v4(127, 0, 0, 1), v4(10, 1, 2, 3), v4(192, 168, 1, 1), v4(172, 16, 0, 1), v4(172, 31, 9, 9),
            v4(169, 254, 1, 1), v4(0, 0, 0, 0), v4(100, 64, 0, 1), v4(224, 0, 0, 1), v4(255, 255, 255, 255))) {
            assertFalse(a.joinToString("."), ClearAddress.isPublic(a))
        }
        for (a in listOf(v4(1, 1, 1, 1), v4(172, 32, 0, 1), v4(100, 128, 0, 1), v4(8, 8, 8, 8))) assertTrue(a.joinToString("."), ClearAddress.isPublic(a))
        val loop6 = v6(); loop6[15] = 1
        assertFalse(ClearAddress.isPublic(loop6))
        assertFalse(ClearAddress.isPublic(v6()))
        assertFalse("unique local", ClearAddress.isPublic(v6(0xfd, 0x12)))
        assertFalse("link-local", ClearAddress.isPublic(v6(0xfe, 0x80)))
        assertFalse("multicast", ClearAddress.isPublic(v6(0xff, 0x02)))
        assertTrue(ClearAddress.isPublic(v6(0x26, 0x06, 0x47, 0x00)))
        val mapped = v6(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 192, 168, 0, 1)
        assertFalse("an IPv4-mapped private one", ClearAddress.isPublic(mapped))
        assertFalse(ClearAddress.isPublic(ByteArray(5)))
        // review of 2026-11-23: IPv6 forms that carry a private IPv4, and two more reserved IPv4 ranges
        assertFalse("::192.168.0.1", ClearAddress.isPublic(v6(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 192, 168, 0, 1)))
        assertFalse("::127.0.0.1", ClearAddress.isPublic(v6(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 127, 0, 0, 1)))
        assertFalse("64:ff9b::10.0.0.1", ClearAddress.isPublic(v6(0, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0, 10, 0, 0, 1)))
        assertTrue("64:ff9b::1.1.1.1", ClearAddress.isPublic(v6(0, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1)))
        assertFalse("2002:c0a8:0101::", ClearAddress.isPublic(v6(0x20, 0x02, 192, 168, 1, 1)))
        assertTrue("2002:0101:0101::", ClearAddress.isPublic(v6(0x20, 0x02, 1, 1, 1, 1)))
        assertFalse(ClearAddress.isPublic(v4(192, 0, 0, 8)))
        assertFalse(ClearAddress.isPublic(v4(198, 18, 0, 1)))
        assertFalse(ClearAddress.isPublic(v4(198, 19, 255, 1)))
        assertTrue(ClearAddress.isPublic(v4(198, 20, 0, 1)))
        val src = java.io.File("src/main/java/io/islandbitcoin/foxy/network/RouteHttp.kt").readText()
        assertTrue("the open connection's DNS keeps only these", "Dns.SYSTEM.lookup(hostname).filter { ClearAddress.isPublic(it.address) }" in src)
    }
}
