package io.islandbitcoin.foxy.debug

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Outside audit #3, Part B: M1 (FoxySeal.i2osp) and M11's secret checks: the report and answer check reads text as a person
 * sees it (iOS ad68611d) and knows a WIF key; the field log takes out an encrypted Nostr key, an extended private key and a
 * WIF key; a report waits when the clock went back past a batch. Each fails at 4fd3538.
 */
class OutsideAudit3ScrubTest {
    // ---- MEDIUM 1: i2osp past 4 bytes wraps (Int.ushr masks the shift to 5 bits)
    @Test
    fun m1_i2ospOfOneInTwelveBytes() {
        assertArrayEquals(ByteArray(11) + byteArrayOf(1), FoxySeal.i2osp(1, 12))
    }

    // ---- MEDIUM 11: the never-check reads text as a person sees it (iOS ad68611d: NFKC + invisible characters out)
    private val token = "cashuB" + "o2FteCJodHRwczovL21pbnQuZXhhbXBsZS5jb20"
    @Test
    fun m11_fullwidthTokenIsRefused() {
        val fw = token.map { if (it in '!'..'~') (it.code + 0xFEE0).toChar() else it }.joinToString("")
        assertTrue(ProblemReports.holdsNever(fw))
    }

    @Test
    fun m11_zeroWidthInsideTokenIsRefused() {
        assertTrue(ProblemReports.holdsNever("cash​uB" + token.drop(6)))
    }

    @Test
    fun m11_wifIsRefusedByTheReportCheck() {
        assertTrue(ProblemReports.holdsNever("5HueCGU8rMjxEXxiPuD5BDku4MkFqeZyd4dZ1jvhTVqvbTLvyTJ"))
    }

    // ---- MEDIUM 11: FieldLog redaction of an encrypted nsec, an xprv, a WIF
    @Test
    fun m11_fieldLogRedactsNcryptsec() {
        val s = "ncryptsec1qgg9947rlpvqu76pj5ecreduf9jxhselq2nae2kghhvd5g7dgjtcxfqtd67p9m0w57lspw8gsq6yphnm8623nsl8xn9j4jdzz84zm3frztj3z7s35vpzmqf6ksu8r89qk5z2zxfmu5gv8th8wclt0h4p"
        assertTrue(FieldLog.redact("x $s y").contains("not logged"))
    }

    @Test
    fun m11_fieldLogRedactsXprv() {
        val s = "xprv9s21ZrQH143K3QTDL4LXw2F7HEK3wJUD2nW2nRk4stbPy6cq3jPPqjiChkVvvNKmPGJxWUtg6LnF5kejMRNNU3TGtRBeJgk33yuGBxrMPHi"
        assertTrue(FieldLog.redact("x $s y").contains("not logged"))
    }

    @Test
    fun m11_fieldLogRedactsWif() {
        assertTrue(FieldLog.redact("x 5HueCGU8rMjxEXxiPuD5BDku4MkFqeZyd4dZ1jvhTVqvbTLvyTJ y").contains("not logged"))
    }

    // ---- MEDIUM 11: reportClaim with the clock gone back (a batch noted 30 s in the future)
    @Test
    fun m11_reportClaimHoldsWhenTheClockWentBack() {
        val s = OnionSpacing()
        val now = 10_000_000L
        s.betaTried(now + 30_000)
        assertTrue("a report goes 30 s 'before' a batch the clock says is still to come", s.reportClaim(now) > 0)
    }

    @Test
    fun m11_aCompressedAndATestnetWifAreRefused() {
        assertTrue(ProblemReports.holdsNever("x KwDiBf89QgGbjEhKnhXJuH7LrciVrZi3qYjgd9M7rFU73sVHnoWn y"))
        assertTrue(ProblemReports.holdsNever("cMahea7zqjxrtgAbB7LSGbcQUr1uX1ojuat9jZodMN87JcbXMTcA"))
    }

    @Test
    fun m11_whatIsNotASecretStillGoes() {
        // 64 hex is a report's own `rk`; a shorter or longer base58 run is no WIF; fullwidth words are just words
        assertFalse(ProblemReports.holdsNever("ab".repeat(32)))
        assertFalse(ProblemReports.holdsNever("5HueCGU8rMjxEXxiPuD5BDku4MkFqeZyd4dZ1jvhTVqvbTLvyT"))
        assertFalse(ProblemReports.holdsNever("ｈｅｌｌｏ　ｗｏｒｌｄ"))
        assertFalse(FieldLog.redact("mint.example.com paid 21 sats").contains("not logged"))
    }

    @Test
    fun m1_sealAndOpenStillAgreeAtSequenceZero() {
        assertArrayEquals(ByteArray(12), FoxySeal.i2osp(0, 12))
        assertArrayEquals(byteArrayOf(0, 0x20), FoxySeal.i2osp(0x20, 2))
    }
}
