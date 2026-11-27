package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.TestSupport.body
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.CashuID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Ecash ID actions' input checks, before anything is read (the ID parts of
 * FoxyTests/NativeSeedTests.swift, case for case): "bad request" for anything
 * but the shapes the page sends.
 */
class CashuIdChecksTest {
    private val e = "02f9308a019258c31049344f85f89d5229b531c845836f99b08601f113bce036f9"
    private val lock = "037e2e84f10e29248ca8693174a04280d0756d26aba59f8b4c1c06a17c5b40be36"
    private val p = "023b2460793848e414cf2b22a46c09860c42bc58cf3a03ad21d41ba2d0f22d131b"
    private fun secret(key: String, flag: String? = null) =
        "[\"P2PK\",{\"nonce\":\"00\",\"data\":\"$key\",\"tags\":[${if (flag == null) "" else "[\"sigflag\",\"$flag\"]"}]}]"

    @Suppress("UNCHECKED_CAST")
    private fun <T> ok(c: SeedBridge.Check<T>): T = (c as SeedBridge.Check.Ok<T>).value

    private fun refused(check: SeedBridge.Check<*>) = assertEquals(SeedBridge.Check.Refuse("bad request"), check)

    @Test
    fun signTakesPiecesWithTheirE() {
        val piece = mapOf("secret" to secret(lock), "e" to e.uppercase())
        val got = ok(SeedBridge.cashuIdSignCheck(body("pieces" to listOf(piece, piece))))
        assertEquals(2, got.pieces.size)
        assertEquals(secret(lock), got.pieces[0].secret)
        assertArrayEquals(Bytes.fromHex(e), got.pieces[1].e)
        assertEquals(0L, got.index)
        for (b in listOf(
            body(), body("pieces" to emptyList<Any>()), body("pieces" to List(101) { piece }),
            body("pieces" to listOf(mapOf("secret" to secret(lock)))),
            body("pieces" to listOf(mapOf("secret" to secret(lock), "e" to "04" + e.drop(2)))),
            body("pieces" to listOf(mapOf("secret" to secret(lock), "e" to e.take(64)))),
            body("pieces" to listOf(mapOf("secret" to secret(lock, "SIG_ALL"), "e" to e))),
            body("pieces" to listOf(mapOf("secret" to "[\"HTLC\",{\"nonce\":\"00\",\"data\":\"$lock\"}]", "e" to e))),
            body("pieces" to listOf(mapOf("secret" to "x".repeat(1025), "e" to e))),
            // the shape of the earlier draft, one E for all
            body("e" to e, "secrets" to listOf(secret(lock))),
        )) refused(SeedBridge.cashuIdSignCheck(b))
    }

    @Test
    fun signUnblindedTakesSecretsOnly() {
        val id = "0365233b8ef683341a31e9cd29dcbc2612c5f4e07bb5dbad2d2e7d64fefc0bd896"
        val got = ok(SeedBridge.cashuIdSignUnblindedCheck(body("secrets" to listOf(secret(id), secret(id)))))
        assertEquals(listOf(secret(id), secret(id)), got.secrets)
        for (b in listOf(body(), body("secrets" to emptyList<Any>()), body("secrets" to List(101) { secret(id) }),
            body("secrets" to listOf(secret(id, "SIG_ALL"))), body("secrets" to listOf(1)), body("secrets" to secret(id)),
            body("pieces" to listOf(mapOf("secret" to secret(id), "e" to id))))) refused(SeedBridge.cashuIdSignUnblindedCheck(b))
    }

    /** Which ID an action is about: a whole number below 2^31, 0 when absent; anything else refuses the request. */
    @Test
    fun actionsTakeAnIndex() {
        assertEquals(0L, SeedBridge.cashuIdIndex(null))
        assertEquals(7L, SeedBridge.cashuIdIndex(7.0))
        assertEquals(2_147_483_647L, SeedBridge.cashuIdIndex(2_147_483_647.0))
        for (bad in listOf<Any>(-1.0, 2_147_483_648.0, 1.5, true, "7")) assertNull("$bad", SeedBridge.cashuIdIndex(bad))
        val tag = ok(SeedBridge.cashuIdTagCheck(body("peer" to p, "e" to e, "index" to 7)))
        assertEquals(7L, tag.index)
        assertArrayEquals(Bytes.fromHex(p), tag.peer)
        refused(SeedBridge.cashuIdTagCheck(body("peer" to p, "e" to e, "index" to -1)))
        val signed = ok(SeedBridge.cashuIdSignCheck(body("pieces" to listOf(mapOf("secret" to secret(p), "e" to e)), "index" to 1000)))
        assertEquals(1000L, signed.index)
        refused(SeedBridge.cashuIdSignCheck(body("pieces" to listOf(mapOf("secret" to secret(p), "e" to e)), "index" to "1")))
        val bare = ok(SeedBridge.cashuIdSignUnblindedCheck(body("secrets" to listOf(secret(p)), "index" to 3)))
        assertEquals(3L, bare.index)
        refused(SeedBridge.cashuIdSignUnblindedCheck(body("secrets" to listOf(secret(p)), "index" to 2_147_483_648L)))
        // the public half: an index, or none
        refused(SeedBridge.cashuIdPublicCheck(body("index" to 2_147_483_648L)))
        assertEquals(SeedBridge.Check.Ok(5L), SeedBridge.cashuIdPublicCheck(body("index" to 5)))
        assertEquals(SeedBridge.Check.Ok(0L), SeedBridge.cashuIdPublicCheck(body()))
    }

    /** cashuIdTag and cashuIdEphemeral: points, a 32-bit index and a whole locktime; the ID under `to`, never `id`. */
    @Test
    fun tagAndEphemeralTakeOnlyTheirShapes() {
        val tag = ok(SeedBridge.cashuIdTagCheck(body("peer" to p, "e" to e)))
        assertArrayEquals(Bytes.fromHex(e), tag.e)
        refused(SeedBridge.cashuIdTagCheck(body("peer" to p)))
        refused(SeedBridge.cashuIdTagCheck(body("peer" to "05" + p.drop(2), "e" to e)))
        val eph = ok(SeedBridge.cashuIdEphemeralCheck(body("to" to p, "index" to 7, "locktime" to 1_900_000_000)))
        assertArrayEquals(Bytes.fromHex(p), eph.id)
        assertEquals(7L, eph.index)
        assertEquals(1_900_000_000L, eph.locktime)
        assertTrue(SeedBridge.cashuIdEphemeralCheck(body("to" to p, "index" to 4_294_967_295L, "locktime" to 0)) is SeedBridge.Check.Ok<*>)
        for (b in listOf(body("id" to p, "index" to 7, "locktime" to 1), body("to" to p, "index" to -1, "locktime" to 1),
            body("to" to p, "index" to 4_294_967_296L, "locktime" to 1), body("to" to p, "index" to 1.5, "locktime" to 1),
            body("to" to p, "index" to true, "locktime" to 1), body("to" to p, "index" to 1, "locktime" to "1"),
            body("to" to p, "index" to 1, "locktime" to -5))) refused(SeedBridge.cashuIdEphemeralCheck(b))
    }

    /**
     * REL-CONN-33: the listen is for the page's day where it is within one of the phone's own; an ID whose oldest day is one
     * past today is asked from today, not dropped; and one left out is said, so the listen is never "1".
     */
    @Test
    fun aListenAcrossMidnightDropsNoIdAndSaysWhenItAsksLess() {
        val day = 20_412
        val now = (day - 1) * 86_400L + 86_399
        assertEquals(day to true, CashuIdBridge.listenToday(day.toDouble(), now))
        assertEquals(day - 1 to false, CashuIdBridge.listenToday((day + 5).toDouble(), now))
        assertEquals(day - 1 to true, CashuIdBridge.listenToday(null, now))
        val (ids, dropped) = CashuIdBridge.listenPick(body("ids" to listOf(listOf(0, day), listOf(1, day), listOf(2, day)))["ids"], null, day - 1)
        assertEquals(listOf(0L, 1L, 2L), ids.map { it.index })
        assertEquals(listOf(day - 1, day - 1, day - 1), ids.map { it.oldest })
        assertEquals(false, dropped)
        val (far, short) = CashuIdBridge.listenPick(body("ids" to listOf(listOf(0, day), listOf(1, day + 2)))["ids"], null, day)
        assertEquals(listOf(0L), far.map { it.index })
        assertEquals(true, short)
    }

    /** cashuIdInboxOpen's `ids`: [index, oldest day] pairs, each index once, below 2^31, no day after today, none older than the window. */
    @Test
    fun listenIdsAreRead() {
        val today = 20_770
        // (a day two past today is no day this phone asks; one past is asked from today since REL-CONN-33, below)
        val given = listOf(listOf(5, today - 3), listOf(5, today), listOf(2_147_483_648L, today), listOf(7, today + 2), listOf(9, today - 400), "x",
            listOf(1.5, today), listOf(0, today))
        val got = CashuIdBridge.listenIds(body("ids" to given)["ids"], null, today)
        assertEquals(listOf(CashuID.ListenID(5, today - 3), CashuID.ListenID(9, today - 32), CashuID.ListenID(0, today)), got)
        assertEquals(listOf(CashuID.ListenID(0, today - 2)), CashuIdBridge.listenIds(null, body("d" to listOf(today, today - 1, today - 2))["d"], today))
        assertEquals(listOf(CashuID.ListenID(0, today)), CashuIdBridge.listenIds(emptyList<Any>(), null, today))
        val plan = CashuID.listenAsks(got, today)
        val whose = CashuIdBridge.whose(plan)
        assertEquals(1, whose.second[0L])
        assertEquals("today's group and the one before", 2, whose.second[5L])
        // every group, and twice in the group before today's, where ID 5's oldest day and ID 9's three fill two REQs
        assertEquals("a whole window: every group", 12, whose.second[9L])
    }

    /** cashuIdCopiesOpen's since: inside the last thirty-two days, else thirty-two days back; a boolean is not a number. */
    @Test
    fun sinceIsThirtyTwoDays() {
        val now = 1_800_000_000L
        assertEquals(now - 31 * 86_400, CashuIdBridge.since((now - 31 * 86_400).toDouble(), now))
        assertEquals(now - 32 * 86_400, CashuIdBridge.since((now - 32 * 86_400).toDouble(), now))
        assertEquals(now - 32 * 86_400, CashuIdBridge.since((now - 33 * 86_400).toDouble(), now))
        assertEquals(now - 32 * 86_400, CashuIdBridge.since((now + 60).toDouble(), now))
        assertEquals(now - 32 * 86_400, CashuIdBridge.since(true, now))
        assertEquals(now - 32 * 86_400, CashuIdBridge.since("1799999999", now))
        assertEquals(now - 32 * 86_400, CashuIdBridge.since(null, now))
        assertEquals(8, CashuIdBridge.PAGES)
    }

    /** `days`: whole numbers from 32 days back to today, each once, newest first; and `any`: 4-byte ids in hex, each once, at most 960. */
    @Test
    fun daysAndAnyIds() {
        val today = 20_400
        assertEquals(listOf(today), CashuIdBridge.days(null, today))
        val given = body("d" to listOf(today - 1, today, today, true, "20399", 20_398.5, today - 33, today + 1, today - 32))["d"]
        assertEquals(listOf(today, today - 1, today - 32), CashuIdBridge.days(given, today))
        assertEquals(33, CashuIdBridge.days(body("d" to ((today - 40)..(today + 3)).toList())["d"], today).size)
        assertEquals(listOf("8c0e1f22"), CashuIdBridge.anyIds(body("a" to listOf("8c0e1f22", "8C0E1F22", "8c0e1f", 5, "zzzzzzzz"))["a"]).map { Bytes.hex(it) })
        assertEquals(CashuIdBridge.MOST_ANY, CashuIdBridge.anyIds((0 until 1200).map { "%08x".format(it) }).size)
        assertEquals(960, CashuIdBridge.MOST_ANY)
        assertEquals(0, CashuIdBridge.anyIds(null).size)
    }
}
