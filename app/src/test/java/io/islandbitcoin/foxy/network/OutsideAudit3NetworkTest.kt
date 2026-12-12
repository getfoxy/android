package io.islandbitcoin.foxy.network

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Outside audit #3, Part B: M11 (Route.redirectProblem keeps the scheme and the port and takes no userinfo) and the LOW on
 * ClearAddress.isPublic (global unicast 2000::/3 only). Each fails at 4fd3538 but the last test's still-public addresses.
 */
class OutsideAudit3NetworkTest {
    private val onion = "x27dyh5ij5keg2vyp4nom7e3k4rxn62ne7tscxvw2qbsb7rikxbcjiid.onion"

    // ---- MEDIUM 11: Route.redirectProblem
    @Test
    fun m11_redirectToAnotherPortIsRefused() {
        assertNotNull(Route.redirectProblem("https://mint.example.com/v1/info".toHttpUrl(), "https://mint.example.com:8443/v1/info".toHttpUrl(), torRunning = true))
    }

    @Test
    fun m11_redirectFromHttpsToHttpOnAnOnionIsRefused() {
        assertNotNull(Route.redirectProblem("https://$onion/v1/info".toHttpUrl(), "http://$onion/v1/info".toHttpUrl(), torRunning = true))
    }

    @Test
    fun m11_redirectWithUserinfoIsRefused() {
        assertNotNull(Route.redirectProblem("https://mint.example.com/v1/info".toHttpUrl(), "https://u:p@mint.example.com/v1/info".toHttpUrl(), torRunning = true))
    }

    // ---- LOW: ClearAddress.isPublic IPv6 ranges
    private fun v6(vararg b: Int) = ByteArray(16) { b[it].toByte() }

    @Test
    fun low_localUseNat64IsNotPublic() { // 64:ff9b:1::c0a8:101 (192.168.1.1)
        assertFalse(ClearAddress.isPublic(v6(0, 0x64, 0xff, 0x9b, 0, 1, 0, 0, 0, 0, 0, 0, 192, 168, 1, 1)))
    }

    @Test
    fun low_ipv4TranslatedIsNotPublic() { // ::ffff:0:7f00:1 (127.0.0.1)
        assertFalse(ClearAddress.isPublic(v6(0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 0, 0, 127, 0, 0, 1)))
    }

    @Test
    fun low_teredoIsNotPublic() { // 2001:0::/32
        assertFalse(ClearAddress.isPublic(v6(0x20, 0x01, 0, 0, 1, 2, 3, 4, 0, 0, 0xf2, 0x27, 0x3f, 0x57, 0xfe, 0xfe)))
    }

    @Test
    fun low_outside2000Slash3IsNotPublic() { // 100::/64 discard, 3fff:: etc: anything outside global unicast 2000::/3
        assertFalse(ClearAddress.isPublic(v6(1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1)))
    }

    @Test
    fun aRedirectOnTheSameHostPortAndSchemeStillGoes() {
        assertNull(Route.redirectProblem("https://mint.example.com/v1/info".toHttpUrl(), "https://mint.example.com:443/v1/keys".toHttpUrl(), torRunning = true))
        assertNull(Route.redirectProblem("http://$onion/v1/info".toHttpUrl(), "http://$onion/v1/keys".toHttpUrl(), torRunning = true))
    }

    @Test
    fun globalUnicastIsStillPublic() {
        assertTrue(ClearAddress.isPublic(v6(0x2a, 0x00, 0x14, 0x50, 0x40, 0x01, 0x08, 0x10, 0, 0, 0, 0, 0, 0, 0x20, 0x0e)))
        assertTrue(ClearAddress.isPublic(v6(0x26, 0x06, 0x47, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1)))
        assertFalse("documentation", ClearAddress.isPublic(v6(0x20, 0x01, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1)))
    }
}
