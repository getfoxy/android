package io.islandbitcoin.foxy.keychain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestKeysTest {
    private val pub1 = "a".repeat(64)
    private val pub2 = "b".repeat(64)
    private val sec1 = "1".repeat(64)
    private val sec2 = "2".repeat(64)
    private val id1 = "deadbeef01"
    private val id2 = "deadbeef02"

    @Test
    fun keepsAndExpiresAfter24Hours() {
        val rk = RequestKeys.memory()
        val t0 = 1_700_000_000.0
        assertTrue(rk.keep(id1, pub1, sec1, now = t0))
        assertEquals(1, rk.live(now = t0 + 100.0).size)
        assertEquals(1, rk.live(now = t0 + RequestKeys.TTL_S - 1.0).size)
        // Strictly expired at 24 h
        assertEquals(0, rk.live(now = t0 + RequestKeys.TTL_S).size)
    }

    @Test
    fun refusesInvalidIdInvalidPubOrMismatchedPub() {
        val rk = RequestKeys.memory()
        val open = RequestKeys.InboxCandidate(pub = pub1, secret = { sec1 })
        val retiring = RequestKeys.InboxCandidate(pub = pub2, secret = { sec2 })

        // Invalid reqId
        assertEquals(RequestKeys.BAD_ID, rk.keep("short", pub1, listOf(open)).second)
        assertEquals(RequestKeys.BAD_ID, rk.keep("UPPERCASE1", pub1, listOf(open)).second)

        // Invalid pub
        assertEquals(RequestKeys.BAD_PUB, rk.keep(id1, "not-hex", listOf(open)).second)
        assertEquals(RequestKeys.BAD_PUB, rk.keep(id1, null, listOf(open)).second)

        // Mismatched pub
        val wrongPub = "c".repeat(64)
        assertEquals(RequestKeys.MISMATCH, rk.keep(id1, wrongPub, listOf(open, retiring)).second)
        assertTrue(rk.live().isEmpty())

        // Matches open inbox
        val (t1, e1) = rk.keep(id1, pub1, listOf(open, retiring))
        assertEquals("ok", t1)
        assertNull(e1)

        // Matches retiring inbox
        val (t2, e2) = rk.keep(id2, pub2, listOf(open, retiring))
        assertEquals("ok", t2)
        assertNull(e2)

        assertEquals(setOf(id1, id2), rk.live().map { it.id }.toSet())
    }

    @Test
    fun enforcesMaxKeysCapAndDropsOldest() {
        val rk = RequestKeys.memory()
        val base = 1_700_000_000.0
        for (i in 0 until RequestKeys.MAX_KEYS + 5) {
            val id = "%016x".format(i)
            val pub = "%064x".format(i + 1)
            val sec = "%064x".format(i + 1000)
            assertTrue(rk.keep(id, pub, sec, now = base + i))
        }
        val live = rk.live(now = base + 100)
        assertEquals(RequestKeys.MAX_KEYS, live.size)
        // Oldest 5 (0..4) dropped
        assertFalse(live.any { it.id == "%016x".format(0) })
        assertTrue(live.any { it.id == "%016x".format(RequestKeys.MAX_KEYS + 4) })
    }

    @Test
    fun dropAndForgetAllWipeKeys() {
        val rk = RequestKeys.memory()
        val t0 = 1_700_000_000.0
        assertTrue(rk.keep(id1, pub1, sec1, now = t0))
        assertTrue(rk.keep(id2, pub2, sec2, now = t0))
        assertTrue(rk.drop(id1, now = t0))
        assertEquals(listOf(id2), rk.live(now = t0).map { it.id })
        assertTrue(rk.forgetAll())
        assertTrue(rk.live(now = t0).isEmpty())
    }

    @Test
    fun listenSinceClampsToThreeDayWindow() {
        val now = 1_700_000_000L
        assertEquals(now - RequestKeys.LISTEN_WINDOW_S, RequestKeys.listenSince(null, now))
        assertEquals(now - RequestKeys.LISTEN_WINDOW_S, RequestKeys.listenSince(now - RequestKeys.LISTEN_WINDOW_S - 10, now))
        assertEquals(now - RequestKeys.LISTEN_WINDOW_S, RequestKeys.listenSince(now + 10, now))
        assertEquals(now - 3600L, RequestKeys.listenSince((now - 3600L).toDouble(), now))
    }
}
