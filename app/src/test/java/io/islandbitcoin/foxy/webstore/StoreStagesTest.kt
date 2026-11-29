package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.TestSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.MessageDigest

/**
 * Every launch decision as a pure function of what was found, against
 * fixtures/native-store.json (the iOS app's own vectors, which its Swift and
 * its JavaScript stand-in run too); the report, which names classes and hashes
 * and never a value or a whole key; and `.store.js`. Ported from
 * FoxyTests/StoreStagesTests.swift.
 */
@Suppress("UNCHECKED_CAST")
class StoreStagesTest {
    private val vectors = TestSupport.fixture("native-store.json") as Map<String, Any?>

    @Test
    fun theBuildShipsAtStageOne() {
        assertEquals(1, StoreStages.BUILD)
    }

    @Test
    fun theVectors() {
        val cases = vectors["launch"] as List<Map<String, Any?>>
        assertTrue(cases.size > 30)
        val foundFields = setOf("build", "file", "reached", "old", "newProcess", "unreadableStreak", "oldCleared", "equal",
            "hint", "unlocked", "seedTag", "fileFromSpare", "startedEmpty", "fileTagged", "fileMoney", "erased")
        val oldFields = setOf("tombstone", "follow", "schemaKept", "reserveKept", "legacyWords", "money", "cleared", "holdsMore")
        for (c in cases) {
            val name = c["name"] as String
            val f = c["found"] as Map<String, Any?>
            for (k in f.keys) assertTrue("$name: a found field this test does not know: $k", k in foundFields)
            val o = f["old"] as? Map<String, Any?> ?: emptyMap()
            for (k in o.keys) assertTrue("$name: an old-store field this test does not know: $k", k in oldFields)
            fun n(v: Any?): Int? = (v as? Double)?.toInt()
            val found = StoreStages.Found(
                build = n(f["build"]) ?: 0,
                file = StoreStages.FileState.of(f["file"] as String) ?: error("$name: file"),
                reached = n(f["reached"]),
                old = StoreStages.Old(
                    tombstone = o["tombstone"] as? Boolean ?: false,
                    follow = o["follow"] as? String,
                    schemaKept = o["schemaKept"] as? Boolean ?: false,
                    reserveKept = o["reserveKept"] as? Boolean ?: false,
                    legacyWords = o["legacyWords"] as? Boolean ?: false,
                    money = o["money"] as? Boolean ?: false,
                    cleared = o["cleared"] as? Boolean ?: false,
                    holdsMore = o["holdsMore"] as? Boolean ?: false,
                ),
                newProcess = f["newProcess"] as? Boolean ?: true,
                unreadableStreak = n(f["unreadableStreak"]) ?: 0,
                oldCleared = f["oldCleared"] as? Boolean ?: false,
                equal = f["equal"] as? Boolean,
                hint = n(f["hint"]),
                unlocked = f["unlocked"] as? Boolean ?: true,
                seedTag = f["seedTag"] as? String ?: "none",
                fileFromSpare = f["fileFromSpare"] as? Boolean ?: false,
                startedEmpty = f["startedEmpty"] as? Boolean ?: false,
                fileTagged = f["fileTagged"] as? Boolean ?: false,
                fileMoney = f["fileMoney"] as? Boolean ?: false,
                erased = f["erased"] as? Boolean ?: false,
            )
            var want = StoreStages.Plan()
            for ((k, v) in c["plan"] as Map<String, Any?>) {
                want = when (k) {
                    "open" -> want.copy(open = v as String)
                    "stop" -> want.copy(stop = v as String?)
                    "setAside" -> want.copy(setAside = v as Boolean)
                    "newFile" -> want.copy(newFile = v as Boolean)
                    "newReached" -> want.copy(newReached = (v as Double).toInt())
                    "card" -> want.copy(card = v as String?)
                    "mode" -> want.copy(mode = (v as Double).toInt())
                    "check" -> want.copy(check = v as String)
                    "compare" -> want.copy(compare = v as Boolean)
                    "handover" -> want.copy(handover = v as String)
                    "stage3" -> want.copy(stage3 = v as String)
                    "rewriteTombstone" -> want.copy(rewriteTombstone = v as Boolean)
                    "spareStale" -> want.copy(spareStale = v as Boolean)
                    "noteCleared" -> want.copy(noteCleared = v as Boolean)
                    "noFile" -> want.copy(noFile = v as Boolean)
                    "rollback" -> want.copy(rollback = v as Boolean)
                    "forgetCleared" -> want.copy(forgetCleared = v as Boolean)
                    "keptMoney" -> want.copy(keptMoney = v as Boolean)
                    else -> { fail("$name: a plan field this test does not know: $k"); want }
                }
            }
            assertEquals(name, want, StoreStages.decide(found))
        }
    }

    /**
     * An old store without its tombstone that holds money or history the file lacks is never written over, whatever
     * the seed says: no tombstone written again (which makes it a spare to refollow, or a store to clear), no page.
     * And a stage past 3, of the file or of the hint, is a newer build's: its own stop, nothing set aside or made.
     */
    @Test
    fun anOldStoreHoldingMoreIsNeverWrittenOverAndANewerStageStops() {
        for (build in 1..3) for (reached in 2..3) for (seed in listOf("same", "none", "different", "unknown"))
            for (money in listOf(false, true)) for (tagged in listOf(false, true)) for (cleared in listOf(false, true)) {
                val old = StoreStages.Old(money = money, holdsMore = true)
                val p = StoreStages.decide(StoreStages.Found(build, StoreStages.FileState.GOOD, reached, old, oldCleared = cleared,
                    seedTag = seed, fileTagged = tagged))
                val what = "build $build reached $reached seed $seed money $money tagged $tagged cleared $cleared"
                assertEquals(what, "stop", p.open)
                assertFalse(what, p.rewriteTombstone || p.spareStale || p.stage3 != "none")
            }
        for (stage in 4..6) {
            for (found in listOf(
                StoreStages.Found(1, StoreStages.FileState.BAD, reached = stage),
                StoreStages.Found(3, StoreStages.FileState.MISSING, hint = stage),
                StoreStages.Found(2, StoreStages.FileState.GOOD, reached = 2, hint = stage),
            )) {
                val p = StoreStages.decide(found)
                assertEquals("$found", "newer", p.stop)
                assertFalse("$found", p.setAside || p.newFile)
            }
        }
    }

    /** What the old store holds that the file lacks, and what counts as money in a file, as the launch reads them. */
    @Test
    fun holdingMoreAndHoldingMoney() {
        val pile = "foxy.cashu.proofs.https://m"
        val rows = listOf(pile to "[{\"amount\":8}]", "foxy.intro.seen" to "1")
        val sums = rows.associate { (k, v) -> k to StoreText.sum(StoreText.keyBytes(k)!!, StoreText.encode(v)) }
        assertFalse("the same rows", StoreStages.holdsMore(rows, false, sums))
        assertTrue("words", StoreStages.holdsMore(rows, true, sums))
        assertTrue("a pile the file lacks", StoreStages.holdsMore(rows + ("foxy.cashu.proofs" to "[{\"amount\":1}]"), false, sums))
        assertTrue("a pile whose value differs", StoreStages.holdsMore(listOf(pile to "[{\"amount\":9}]"), false, sums))
        assertTrue("an unclaimed token, not a pile", StoreStages.holdsMore(listOf("foxy.req.unclaimed" to "[{\"t\":1}]"), false, sums))
        assertTrue("an old name the page renames", StoreStages.holdsMore(listOf("flash.cashu.log" to "[1]"), false, sums))
        for (k in listOf("foxy.price.last", "foxy.store.reserve", "foxy.intro.seen", "foxy.schema", "foxy.seed.v1.toPhone", "other.key")) {
            assertFalse(k, StoreStages.holdsMore(listOf(k to "something new"), false, sums))
        }
        for (v in listOf("", "[]", "{}", "null", "\"\"", "0")) assertFalse("empty $v", StoreStages.holdsMore(listOf("foxy.cashu.log" to v), false, sums))
        assertTrue(StoreStages.holdsMoney(listOf(pile to "[{\"amount\":8}]")))
        assertTrue(StoreStages.holdsMoney(listOf("foxy.cashu.log" to "[1]")))
        assertFalse(StoreStages.holdsMoney(listOf(pile to "[]", "foxy.cashu.log" to "[]", "foxy.req.unclaimed" to "[1]")))
    }

    /** Whatever was found, a launch never moves a phone back, never runs below what it reached, never decides on a file it could not read. */
    @Test
    fun noLaunchMovesBack() {
        val follows = listOf(null, StoreStages.LIVE, StoreStages.STALE, StoreStages.GONE)
        for (build in 0..3) for (reached in 0..3) for (file in StoreStages.FileState.values()) for (tomb in listOf(false, true))
            for (follow in follows) for (money in listOf(false, true)) for (equal in listOf(null, false, true)) {
                val old = StoreStages.Old(tombstone = tomb, follow = follow, money = money, schemaKept = tomb)
                val f = StoreStages.Found(build, file, if (file == StoreStages.FileState.GOOD) reached else null, old, unreadableStreak = 1, equal = equal)
                val p = StoreStages.decide(f)
                if (file == StoreStages.FileState.UNREADABLE) {
                    assertEquals("$f", "wait", p.open)
                    assertFalse("$f", p.setAside || p.newFile)
                    continue
                }
                assertFalse("went on without a file that was read: $f", p.noFile)
                if (file == StoreStages.FileState.GOOD && p.open == "go") {
                    assertTrue("$f", p.mode >= StoreStages.mode(reached))
                    assertFalse("a good file was replaced: $f", p.setAside || p.newFile)
                    if (p.stage3 == "advance") assertTrue("$f", build >= 3)
                    if (p.handover == "offer" || p.handover == "confirm") {
                        assertTrue("$f", build >= 2)
                        assertEquals("$f", true, equal)
                    }
                }
                if (p.stage3 == "clear") assertTrue("$f", tomb)
                if (p.newFile) assertEquals("a new file is filled from the old store in mode 1: $f", 1, p.mode)
                if (file == StoreStages.FileState.BAD) assertTrue("$f", p.setAside)
            }
        for (streak in 1..4) for (unlocked in listOf(false, true)) for (tomb in listOf(false, true)) for (hint in listOf(null, 0, 1, 2, 3)) {
            val p = StoreStages.decide(StoreStages.Found(2, StoreStages.FileState.UNREADABLE, old = StoreStages.Old(tombstone = tomb),
                unreadableStreak = streak, hint = hint, unlocked = unlocked))
            val may = streak >= 2 && unlocked && !tomb && (hint ?: 0) < 2
            assertEquals("streak $streak unlocked $unlocked tomb $tomb hint $hint", may, p.noFile)
            if (p.noFile) { assertEquals("go", p.open); assertEquals(1, p.mode); assertFalse(p.newFile || p.setAside || p.compare) }
            else assertNotEquals("go", p.open)
        }
    }

    /** The page's free actions and the rest of the gate's constants, as the vectors have them, for stage two's gate. */
    @Test
    fun theFixtureIsTheOneTheGateWillBeHeldTo() {
        assertEquals(22, (vectors["free"] as Map<String, Any?>).size) // pasteStart and pasteStop left the free list (iOS 36b8a82b)
        assertEquals(listOf("storePut", "log"), vectors["neverWait"])
        assertEquals("Foxy could not save to this phone, so nothing was sent.", vectors["refusal"])
        assertEquals(500.0, vectors["deadlineMarginMs"])
    }

    // the report

    @Test
    fun aKeysClassNeverNamesAMint() {
        assertEquals("foxy.cashu.proofs.", StoreReport.keyClass("foxy.cashu.proofs.https://mint.example.com/Bitcoin"))
        assertEquals("foxy.cashu.proofs", StoreReport.keyClass("foxy.cashu.proofs"))
        assertEquals("foxy.cashu.mints.chosen", StoreReport.keyClass("foxy.cashu.mints.chosen"))
        assertEquals("foxy.cid.choice.", StoreReport.keyClass("foxy.cid.choice.someone"))
        assertEquals("foxy.", StoreReport.keyClass("foxy.unheard.of.name"))
        assertEquals("other", StoreReport.keyClass("foxy-store-mark"))
        assertEquals("other", StoreReport.keyClass("https://mint.example.com"))
    }

    @Test
    fun theComparisonAndItsReportCarryNoValueAndNoName() {
        val host = "mint.example.com"
        val pile = "foxy.cashu.proofs.https://$host"
        val token = "cashuBo2FteBtodHRwczovL21pbnQuZXhhbXBsZS5jb20"
        val old = listOf(pile to "[{\"secret\":\"s1\"}]", "foxy.cashu.outtoken" to token, "foxy.intro.seen" to "1", "foxy.seed.v1" to "abandon abandon")
        val file = HashMap<String, ByteArray>()
        fun put(k: String, v: String) { file[k] = StoreText.sum(k.toByteArray(), StoreText.encode(v)) }
        put(pile, "[{\"secret\":\"s2\"}]")
        put("foxy.intro.seen", "1")
        put("foxy.till.sales", "[]")
        val salt = NativeStore.newSalt()
        val c = StoreReport.compare(old, file, salt)
        assertEquals(1, c.differ)
        assertEquals(1, c.onlyOld)
        assertEquals(1, c.onlyFile)
        assertFalse(c.equal)
        val line = StoreReport.line(1_700_000_000, "27", c, mapOf("stop" to "quiet"))
        for (secret in listOf(host, "mint", token, "s1", "s2", pile, "abandon", "cashuB")) {
            assertFalse("the report line holds $secret: $line", line.contains(secret))
        }
        val unkeyed = StoreText.hex(MessageDigest.getInstance("SHA-256").digest(pile.toByteArray()).copyOf(4))
        assertFalse("the report carries the unkeyed hash of a pile's key", line.contains(unkeyed))
        assertTrue(line.contains(StoreReport.nameHash(pile.toByteArray(), salt)))
        assertNotEquals(StoreReport.nameHash(pile.toByteArray(), salt), StoreReport.nameHash(pile.toByteArray(), NativeStore.newSalt()))
        assertTrue(line.contains("foxy.cashu.proofs."))
        // and the corrections make the file equal
        val fixed = HashMap(file)
        for (ch in StoreReport.corrections(old, file)) {
            val v = ch.value
            if (v != null) fixed[ch.key] = StoreText.sum(ch.key.toByteArray(), StoreText.encode(v)) else fixed.remove(ch.key)
        }
        assertTrue(StoreReport.compare(old, fixed, salt).equal)
    }

    @Test
    fun theDifferencesKeptAreCapped() {
        val old = (0 until 200).map { "foxy.k$it" to "v" }
        val c = StoreReport.compare(old, emptyMap(), NativeStore.newSalt())
        assertEquals(200, c.onlyOld)
        assertEquals(StoreReport.DIFFERENCES_KEPT, c.differences.size)
    }

    // .store.js

    @Test
    fun theStoreScriptIsAsciiAndExact() {
        val lone = "a\uD800b"
        val data = listOf("foxy.a" to "plain", "foxy.b" to lone, "foxy.c" to "line sep </script> & \"q\" \\ é 🦊\u0000")
        val out = StoreScript.make(2, 7, false, listOf("{\"at\":1}"), data)
        assertTrue("not pure ASCII", out.all { it >= 0 })
        val text = String(out, Charsets.US_ASCII)
        assertFalse(text.contains("</script>"))
        assertFalse(text.contains("<"))
        assertTrue(text, text.startsWith("window.__foxyStore={\"mode\":2,\"gen\":7,\"cap\":4718592,"))
        assertTrue("a lone surrogate is carried as its code unit", text.contains("\\ud800"))
        assertTrue(text, text.contains("\\u00e9 \\ud83e\\udd8a\\u0000"))
        assertTrue(text.endsWith("};\n"))
        assertEquals(32L * 1024 * 1024, StoreScript.cap(3))
        assertEquals(4_718_592L, StoreScript.cap(1))
        assertFalse("mode 1 is given no data", String(StoreScript.make(1, 1, true, emptyList(), null)).contains("data"))
        assertTrue(String(StoreScript.make(2, 1, false, emptyList(), emptyList(), stalled = true)).contains("\"stalled\":true"))
        assertTrue("never stalled in mode 1", String(StoreScript.make(1, 1, false, emptyList(), null, stalled = true)).contains("\"stalled\":false"))
        assertEquals("window.__foxyStoreMode={\"mode\":2,\"gen\":7};", StoreScript.modeScript(2, 7))
        assertEquals("\"a\\\"<\"".replace("<", "\\u003c"), StoreScript.jsonString("a\"<"))
    }

    @Test
    fun theStoreScriptIsServedOnceForEachArming() {
        val door = StoreScriptDoor()
        assertTrue("refused before it is armed", door.take() == null)
        door.arm { it(ByteArray(1)) }
        assertTrue(door.armed)
        assertTrue(door.take() != null)
        assertTrue("a second request in one load is refused", door.take() == null)
        door.arm { it(ByteArray(1)) }
        door.disarm()
        assertTrue(door.take() == null)
    }

    /** The time to make `.store.js` for a 32 MiB store, printed. */
    @Test
    fun makingTheStoreScriptOf32MiBIsTimed() {
        val piece = "{\"amount\":1,\"id\":\"00ad268c4d1f5826\",\"secret\":\"0123456789abcdef\"},".repeat(15_000)
        val data = (0 until 35).map { "foxy.cashu.proofs.https://m$it" to piece }
        val t0 = System.nanoTime()
        val out = StoreScript.make(3, 1, false, emptyList(), data)
        println("[store timing] .store.js of ${out.size / 1024 / 1024} MiB made in ${(System.nanoTime() - t0) / 1_000_000} ms")
        assertTrue(out.size > 32 * 1024 * 1024)
    }

    /** The encoder as it was before PERF-APP-03, kept here as the reference the new one must match byte for byte. */
    private fun referenceLiteral(s: String): String {
        val sb = StringBuilder("\"")
        for (ch in s) {
            val c = ch.code
            if (c in 0x20..0x7E && c != 0x22 && c != 0x5C && c != 0x3C && c != 0x3E && c != 0x26) { sb.append(ch); continue }
            when (c) {
                0x22 -> sb.append("\\\"")
                0x5C -> sb.append("\\\\")
                0x0A -> sb.append("\\n")
                0x0D -> sb.append("\\r")
                0x09 -> sb.append("\\t")
                else -> sb.append("\\u").append(String.format("%04x", c))
            }
        }
        return sb.append('"').toString()
    }

    @Test
    fun theStoreScriptIsWrittenOnceIntoOneArrayOfItsSizeAndMatchesTheOldEncoderByteForByte() {
        val odd = listOf("</script><!--", "\u2028\u2029", "\u0000\u0001\u001f\u007f", "emoji \uD83E\uDD8A", "lone \uD800 and \uDC00",
            "\"quoted\" \\ back", "tab\tnew\nret\r", "<>&", "ascii only", "", "é ü ß ñ")
        val reserve = "r".repeat(786432)
        val data = odd.mapIndexed { i, v -> "k$i<$v" to v } + listOf("foxy.store.reserve" to reserve, "big" to odd.joinToString("|").repeat(2000))
        StoreScript.grown = 0
        val out = StoreScript.make(3, 9, false, listOf("{\"at\":1}", "line \u2028"), data, stalled = false)
        assertEquals("the script was copied into a larger array on the way (six bytes a character reserved)", 0, StoreScript.grown)
        val want = StringBuilder("window.__foxyStore={\"mode\":3,\"gen\":9,\"cap\":${StoreScript.cap(3)},\"offered\":false,\"stalled\":false,\"report\":[")
        want.append(referenceLiteral("{\"at\":1}")).append(',').append(referenceLiteral("line \u2028")).append("],\"data\":[")
        data.forEachIndexed { i, (k, v) -> if (i > 0) want.append(','); want.append('[').append(referenceLiteral(k)).append(',').append(referenceLiteral(v)).append(']') }
        want.append("]};\n")
        assertEquals(want.length, out.size)
        assertTrue("not the old encoder's bytes", want.toString().toByteArray(Charsets.US_ASCII).contentEquals(out))
        odd.forEach { assertEquals(referenceLiteral(it), StoreScript.jsonString(it)) }
    }
}
