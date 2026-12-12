package io.islandbitcoin.foxy.tor

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * (iOS Build 34 review of reply-fast, M2; TorReturn.swift `circuitIDs`) The circuits Tor lists for one SOCKS login, read
 * from GETINFO circuit-status as jtorctl hands it over (the value alone, lines joined with line breaks) or as Tor writes it
 * on one line ("circuit-status=7 BUILT …"), and nothing for a login that is not plain. Fails at 31e766e (no circuitIDs).
 */
class TorCircuitIdsTest {
    private val login = "reply-w-0123456789abcdef"

    private val listing = listOf(
        "7 BUILT \$A~a,\$B~b,\$C~c BUILD_FLAGS=IS_INTERNAL PURPOSE=HS_CLIENT_REND SOCKS_USERNAME=\"$login\" TIME_CREATED=2026-12-11T10:00:00",
        "8 BUILT \$D~d PURPOSE=GENERAL SOCKS_USERNAME=\"0123456789abcdef0123456789abcdef\"",
        "12 LAUNCHED BUILD_FLAGS=NEED_CAPACITY PURPOSE=HS_CLIENT_INTRO SOCKS_USERNAME=\"$login\" SOCKS_PASSWORD=\"\"",
        "13 BUILT \$E~e PURPOSE=GENERAL SOCKS_USERNAME=\"${login}x\"",
        "14 BUILT \$F~f PURPOSE=GENERAL SOCKS_USERNAME=\"reply-w-0123456789abcde\"",
    ).joinToString("\n")

    @Test
    fun onlyTheLoginsOwnCircuitsAreFound() {
        assertEquals(listOf("7", "12"), TorReturn.circuitIDs(login, listOf(listing)))
        assertEquals("CR LF as Tor writes lines", listOf("7", "12"), TorReturn.circuitIDs(login, listOf(listing.replace("\n", "\r\n"))))
        assertEquals("one line per block", listOf("7", "12"), TorReturn.circuitIDs(login, listing.split("\n")))
    }

    @Test
    fun torsOneLineAnswerIsRead() {
        assertEquals(listOf("7"), TorReturn.circuitIDs(login, listOf("circuit-status=7 BUILT \$A~a PURPOSE=GENERAL SOCKS_USERNAME=\"$login\"")))
        assertEquals(emptyList<String>(), TorReturn.circuitIDs(login, listOf("circuit-status=")))
        assertEquals(emptyList<String>(), TorReturn.circuitIDs(login, emptyList()))
    }

    @Test
    fun aLoginThatIsNotPlainFindsNothing() {
        for (bad in listOf("", "reply w", "reply\"", "reply-w-ü", "a".repeat(256), "x\" SOCKS_USERNAME=\"$login")) {
            assertEquals(bad, emptyList<String>(), TorReturn.circuitIDs(bad, listOf(listing)))
        }
        // the id is a number, and the login is a word of its own on the line, never inside another
        assertEquals(emptyList<String>(), TorReturn.circuitIDs(login, listOf("x7 BUILT SOCKS_USERNAME=\"$login\"")))
        assertEquals(emptyList<String>(), TorReturn.circuitIDs(login, listOf("7 SOCKS_USERNAME=\"$login\"")))
    }

    /** Review L4: a line with a leading space, or words with several spaces between them, is read as Tor means it. */
    @Test
    fun leadingSpacesAndEmptyWordsAreRead() {
        assertEquals(listOf("7"), TorReturn.circuitIDs(login, listOf(" 7 BUILT  \$A~a   PURPOSE=GENERAL  SOCKS_USERNAME=\"$login\" ")))
        assertEquals(listOf("7", "9"), TorReturn.circuitIDs(login, listOf("\n\n7  BUILT x SOCKS_USERNAME=\"$login\"\n   \n  9 BUILT y SOCKS_USERNAME=\"$login\"\n")))
        assertEquals(emptyList<String>(), TorReturn.circuitIDs(login, listOf("   ", "", " \n ")))
    }
}
