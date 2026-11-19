package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.NUT13
import io.islandbitcoin.foxy.keychain.P2PK
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/**
 * The seed's tag as a cold launch knows it (StoreSeedTag): from the note written with every seed item this build
 * writes or deletes, checked against when the seed items were last written. A phone of the test's own stands in
 * for the seed's storage. Ported from FoxyTests/StoreSeedTagTests.swift; the hooks into the seed's storage are
 * stage two's.
 */
class StoreSeedTagTest {
    private val wordsA = TestSupport.ABANDON_ABOUT
    private val wordsB = TestSupport.SAVED

    /** The phone's seed storage as the note sees it. */
    private class Phone : StoreSeedTag.Keychain {
        var stamp: StoreSeedTag.Stamp = StoreSeedTag.Stamp.NoSeed
        var note: StoreSeedTag.Note? = null
        var clock = 1_000
        var refuseNote = false
        /** A seed item written (by this build or another): a new date. */
        fun written() { clock += 1; stamp = StoreSeedTag.Stamp.At("foxy.seed@$clock") }
        fun deleted() { stamp = StoreSeedTag.Stamp.NoSeed }
        override fun stamp() = stamp
        override fun read() = note
        override fun write(note: StoreSeedTag.Note): Boolean { if (refuseNote) return false; this.note = note; return true }
    }

    private var phone = Phone()
    /** One process's view; a cold launch is a new one over the same phone. */
    private var tags = StoreSeedTag(phone)

    private fun coldLaunch() { tags = StoreSeedTag(phone) }
    private fun tag(words: String): String = StoreSeedTag.tag(NUT13.seed(words))!!

    /** This build writes a seed item: the storage's date moves, and the note follows in the same step. */
    private fun thisBuildWrites(words: String) {
        phone.written()
        tags.written(tag(words))
    }

    @Test
    fun theTagIsEightBytesOfSHA256OfOnePublicKeyNeverAPrivateOne() {
        val seed = NUT13.seed(wordsA)
        val pub = P2PK.publicKeys(seed, StoreSeedTag.INDEX, 1).single()
        assertEquals(33, pub.size)
        val want = Bytes.hex(MessageDigest.getInstance("SHA-256").digest(pub).copyOf(8))
        assertEquals(want, StoreSeedTag.tag(seed))
        assertEquals(16, want.length)
        assertNotEquals(tag(wordsA), tag(wordsB))
        assertEquals(0x7FFF_FF00L, StoreSeedTag.INDEX)
        assertTrue("a normal child within P2PK's range", StoreSeedTag.INDEX <= P2PK.LAST_INDEX)
    }

    @Test
    fun aColdLaunchKnowsTheSeedIsTheFiles() {
        thisBuildWrites(wordsA)
        coldLaunch()
        assertEquals("same", tags.against(tag(wordsA)))
        assertEquals(tag(wordsA), tags.current())
    }

    @Test
    fun aSeedThisBuildReplacedIsDifferentAtTheNextColdLaunch() {
        thisBuildWrites(wordsA)
        val fileTag = tag(wordsA)
        thisBuildWrites(wordsB)
        coldLaunch()
        assertEquals("different", tags.against(fileTag))
    }

    @Test
    fun aSeedAnOlderBuildWroteIsNeverTheSame() {
        thisBuildWrites(wordsA)
        val fileTag = tag(wordsA)
        phone.deleted()
        coldLaunch()
        assertEquals("erased under the file", "different", tags.against(fileTag))
        phone.written()
        coldLaunch()
        assertEquals("a new seed under the file: never same", "unknown", tags.against(fileTag))
        assertNull("a tag the note cannot vouch for is never handed to a new file", tags.current())
        tags.seen(tag(wordsB))
        assertEquals("different", tags.against(fileTag))
        coldLaunch()
        assertEquals("and the mended note says so at every launch after", "different", tags.against(fileTag))
    }

    @Test
    fun theSameWordsWithANoteThatMissedAWriteAreUnknownAndOneReadMendsThem() {
        for (how in listOf("killed before the note", "the note's write refused")) {
            phone = Phone()
            coldLaunch()
            thisBuildWrites(wordsA)
            val fileTag = tag(wordsA)
            if (how == "killed before the note") {
                phone.written()
            } else {
                phone.refuseNote = true
                phone.written(); tags.written(tag(wordsA))
                phone.refuseNote = false
            }
            repeat(3) { coldLaunch(); assertEquals(how, "unknown", tags.against(fileTag)) }
            tags.seen(tag(wordsA))
            assertEquals(how, "same", tags.against(fileTag))
            repeat(2) { coldLaunch(); assertEquals("$how: mended for the launches after", "same", tags.against(fileTag)) }
        }
    }

    @Test
    fun whatCannotBeSaidIsNone() {
        val fileTag = tag(wordsA)
        phone.written()
        assertEquals("never noted", "none", tags.against(fileTag))
        thisBuildWrites(wordsA)
        coldLaunch()
        phone.stamp = StoreSeedTag.Stamp.Unreadable
        assertEquals("the dates kept back", "none", tags.against(fileTag))
        assertEquals("none", tags.against(""))
        assertEquals("none", tags.against(null))
    }

    /**
     * A store that reaches a phone with no seed and no note (the seed's storage stays behind): the file's seed is not
     * on this phone, so "different", never "none", which would load the file and let a seed made now take its place.
     * A phone with a seed and no note (an older build's) still says nothing: the first read decides.
     */
    @Test
    fun noNoteAndNoSeedIsDifferent() {
        val fileTag = tag(wordsA)
        phone.stamp = StoreSeedTag.Stamp.NoSeed
        phone.note = null
        coldLaunch()
        assertEquals("different", tags.against(fileTag))
        assertEquals("none", tags.against(null))
        phone.written()
        assertEquals("an older build's phone, with its seed", "none", tags.against(fileTag))
        phone.stamp = StoreSeedTag.Stamp.Unreadable
        assertEquals("the storage will not say", "none", tags.against(fileTag))
    }

    @Test
    fun aSeedReadMendsTheNoteAndFillsTheFile() {
        phone.written()
        val link = StoreSeedLink.of(tags)
        val filled = ArrayList<String>()
        link.fill = { filled.add(it) }
        tags.seen(tag(wordsA))
        coldLaunch()
        assertEquals("same", tags.against(tag(wordsA)))
        assertEquals(listOf(tag(wordsA)), filled)
    }

    @Test
    fun eraseIsNotedAndTheFileFollows() {
        thisBuildWrites(wordsA)
        val link = StoreSeedLink.of(tags)
        val sunk = ArrayList<String?>()
        link.sink = { sunk.add(it) }
        phone.deleted()
        tags.changed(null)
        assertNull(phone.note?.tag)
        assertEquals("-", phone.note?.stamp)
        assertEquals(listOf<String?>(null), sunk)
        coldLaunch()
        assertEquals("different", tags.against(tag(wordsA)))
    }

    @Test
    fun aMoveBetweenTheSeedItemsKeepsTheTag() {
        thisBuildWrites(wordsA)
        phone.written()
        tags.written(tag(wordsA))
        phone.written()
        tags.deleted()
        coldLaunch()
        assertEquals("same", tags.against(tag(wordsA)))
    }

    @Test
    fun noSeedSeenMakesTheFilesTagDifferent() {
        thisBuildWrites(wordsA)
        tags.seenNone()
        assertEquals("different", tags.against(tag(wordsA)))
        assertNull(tags.current())
    }

    @Test
    fun aReadThatIsNotTheTruthFilesIsRefused() {
        val link = StoreSeedLink.of(tags)
        assertFalse("no truth file: nothing refused", tags.refuses(tag(wordsA)))
        link.truthTag = tag(wordsA)
        assertFalse(tags.refuses(tag(wordsA)))
        assertTrue(tags.refuses(tag(wordsB)))
        link.truthTag = StoreSeedLink.REFUSE_EVERY
        assertTrue("after the session stop every read is refused", tags.refuses(tag(wordsA)))
    }
}
