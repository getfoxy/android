package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.TestSupport
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * The store's file and its rules (NativeStore), on the JVM through the stand-in
 * database ([FakeDisk]); the same rules on the platform's SQLite are
 * androidTest's SqliteDiskTest. Ported from FoxyTests/NativeStoreTests.swift.
 */
class NativeStoreTest {
    private lateinit var folder: File

    @Before
    fun setUp() {
        FakeDisk.reset()
        folder = File(TestSupport.tempDir("store"), NativeStore.FOLDER_NAME)
    }

    @After
    fun tearDown() {
        FakeDisk.reset()
        folder.parentFile?.deleteRecursively()
    }

    private fun open(unlocked: () -> Boolean = { true }): NativeStore.Opened = NativeStore.open(folder, FakeDisk.OPENER, unlocked)

    private fun good(): NativeStore = when (val o = open()) {
        is NativeStore.Opened.Good -> o.store
        is NativeStore.Opened.Bad -> error("bad: ${o.why}")
        is NativeStore.Opened.Unreadable -> error("unreadable: ${o.why}")
    }

    private fun bad(): NativeStore.Opened.Bad = open() as? NativeStore.Opened.Bad ?: error("not bad")

    private fun put(s: NativeStore, vararg kv: Pair<String, String?>) = s.put(kv.map { NativeStore.Change(it.first, it.second) })

    private val file get() = NativeStore.file(folder)

    // strings, exactly

    @Test
    fun everyKindOfStringComesBackAsItsCodeUnits() {
        val strings = listOf("", "plain", "é ü ÿ", "€ ☃", "🦊 fox", "a\u0000b", "\uD800", "a\uDC00b", "\uD83E", "x😀\uD800",
            "line sep </script> & \"q\" \\")
        for (s in strings) {
            val v = StoreText.encode(s)
            assertEquals(s, StoreText.decode(v))
            assertEquals("form of ${s.map { it.code }}", if (StoreText.wellFormed(s)) 0 else 1, v.form)
            if (v.form == 0) assertArrayEquals(s.toByteArray(Charsets.UTF_8), v.bytes)
        }
        val st = good()
        put(st, *strings.mapIndexed { i, s -> "foxy.k$i" to s }.toTypedArray())
        st.close()
        val back = good().readAll().toMap()
        strings.forEachIndexed { i, s -> assertEquals(s, back["foxy.k$i"]) }
    }

    @Test
    fun bytesThatAreNotTheirFormAreRefusedNeverRepaired() {
        assertNull(StoreText.decode(StoreText.Stored(0, byteArrayOf(0xC3.toByte()))))
        assertNull(StoreText.decode(StoreText.Stored(0, byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()))))
        assertNull(StoreText.decode(StoreText.Stored(1, byteArrayOf(1, 2, 3))))
        assertNull(StoreText.decode(StoreText.Stored(2, byteArrayOf())))
    }

    @Test
    fun thePageCountsOneByteACharacterAtOrBelowFFElseTwo() {
        assertEquals(5L, StoreText.counted("hello"))
        assertEquals(3L, StoreText.counted("éÿa"))
        assertEquals(4L, StoreText.counted("a€"))
        assertEquals(4L, StoreText.counted("🦊"))
    }

    // the file

    @Test
    fun aNewFileIsMadeAtReachedZeroWithItsPragmas() {
        val s = good()
        assertTrue(s.madeNow)
        assertEquals(0, s.reached)
        assertEquals(0, s.rows)
        assertEquals(16, s.salt.size)
        assertEquals(setOf("kv", "meta"), FakeDisk.state(file).tables)
        assertEquals("EXCLUSIVE", s.pragma("locking_mode"))
        assertEquals("WAL", s.pragma("journal_mode"))
        assertEquals("FULL", s.pragma("synchronous"))
        assertEquals("0", s.pragma("wal_autocheckpoint"))
        // the exclusive lock before the log, so no shared-memory file is made
        val names = NativeStore.PRAGMAS.map { it.first }
        assertTrue(names.indexOf("locking_mode") < names.indexOf("journal_mode"))
        s.close()
        val again = good()
        assertFalse(again.madeNow)
        assertArrayEquals("the salt is made once", s.salt, again.salt)
    }

    /** PERF-APP-03: the open's check reads and verifies every row once, and readAll answers those rows until the page has them or a write. */
    @Test
    fun readAllIsTheOpensOwnCheckedRowsUntilThePageHasThem() {
        val s = good()
        put(s, "foxy.b" to "2", "foxy.a" to "1\u2028🦊", "foxy.c" to "3")
        s.close()
        val t = good()
        assertTrue("the open's check did not keep the rows it read", t.holdsOpeningRows)
        assertEquals(listOf("foxy.a" to "1\u2028🦊", "foxy.b" to "2", "foxy.c" to "3"), t.readAll())
        assertTrue("the launch reads them too, before the page", t.holdsOpeningRows)
        t.dropOpeningRows()
        assertEquals(listOf("foxy.a" to "1\u2028🦊", "foxy.b" to "2", "foxy.c" to "3"), t.readAll())
        t.close()
        val u = good()
        put(u, "foxy.d" to "4")
        assertFalse("a write left the open's rows standing for the file", u.holdsOpeningRows)
        assertEquals(listOf("foxy.a", "foxy.b", "foxy.c", "foxy.d"), u.readAll().map { it.first })
    }

    @Test
    fun rowsSurviveAReopen() {
        val s = good()
        put(s, "foxy.a" to "1", "foxy.b" to "2")
        put(s, "foxy.a" to null, "foxy.c" to "3")
        s.close()
        val again = good()
        assertEquals(listOf("foxy.b" to "2", "foxy.c" to "3"), again.readAll())
        assertEquals(2, again.rows)
    }

    @Test
    fun aKeyWithNoUTF8FormIsRefusedWhole() {
        val s = good()
        try {
            put(s, "foxy.a" to "1", "foxy.\uD800" to "2")
            fail("taken")
        } catch (e: NativeStore.PutError.Shape) {
            assertTrue(e.isBroken)
        }
        assertEquals(0, s.rows)
        assertTrue(s.readAll().isEmpty())
    }

    @Test
    fun theLegacyWordsAreNeverWritten() {
        val s = good()
        put(s, "foxy.seed.v1" to "abandon abandon", "foxy.seed.v1.toPhone" to "1", "foxy.a" to "1")
        assertEquals(listOf("foxy.a" to "1"), s.readAll())
    }

    @Test
    fun aValueAtTheCeilingIsTakenAndOneByteMoreIsNot() {
        val s = good()
        put(s, "foxy.big" to "a".repeat(NativeStore.VALUE_CEILING))
        try {
            put(s, "foxy.big" to "a".repeat(NativeStore.VALUE_CEILING + 1))
            fail("taken")
        } catch (e: NativeStore.PutError.Ceiling) {
            assertTrue(e.isBroken)
        }
        assertEquals(NativeStore.VALUE_CEILING, s.readAll().single().second.length)
    }

    /** RT-AND2: a key past 64 KiB is refused, so no row is too large for Android's 2 MiB cursor window at the next launch. */
    @Test
    fun aKeyAtTheKeyCeilingIsTakenAndOneByteMoreIsNot() {
        val s = good()
        val at = "foxy." + "k".repeat(64 * 1024 - 5)
        put(s, at to "1")
        try {
            put(s, (at + "k") to "1")
            fail("taken")
        } catch (e: NativeStore.PutError.Ceiling) {
            assertTrue(e.isBroken)
        }
        assertEquals(listOf(at to "1"), s.readAll())
    }

    @Test
    fun theStoreCeilingRefusesTheWholeBatch() {
        val s = good()
        val piece = "b".repeat(NativeStore.STORE_CEILING / 4)
        try {
            put(s, "foxy.1" to piece, "foxy.2" to piece, "foxy.3" to piece, "foxy.4" to piece)
            fail("taken")
        } catch (_: NativeStore.PutError.Ceiling) {
        }
        assertEquals(0, s.rows)
        assertEquals(0L, s.bytes)
    }

    /** The page counts U+0080 to U+00FF at one byte each and UTF-8 takes two: the page's walls, so made, are taken by native. */
    @Test
    fun accentedLatinAtThePagesWallsIsTakenByNative() {
        val s = good()
        val tenMiB = "é".repeat(10 * 1024 * 1024)
        put(s, "foxy.wall" to tenMiB)
        assertEquals(1, s.rows)
        assertTrue(s.bytes > 20L * 1024 * 1024)
        assertTrue(s.bytes <= NativeStore.STORE_CEILING)
    }

    // damage

    private fun filled(): File {
        val s = good()
        put(s, "foxy.a" to "1", "foxy.b" to "two", "foxy.c" to "three")
        s.setMeta(mapOf("reached" to "1"))
        s.close()
        return file
    }

    @Test
    fun aFlippedByteInAValueIsBad() {
        FakeDisk.edit(filled()) { st ->
            val r = st.kv.values.first()
            val v = r.value.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
            st.kv[StoreText.hex(r.key)] = StoreDisk.Row(r.key, r.form, v, r.sum)
        }
        val b = bad()
        assertEquals(1, b.reached)
        assertTrue(b.why, b.why.contains("sum"))
    }

    @Test
    fun aRemovedRowIsBad() {
        FakeDisk.edit(filled()) { st -> st.kv.remove(st.kv.firstKey()) }
        assertTrue(bad().why.contains("rows"))
    }

    @Test
    fun anExtraRowIsBad() {
        FakeDisk.edit(filled()) { st ->
            val k = "foxy.z".toByteArray()
            val v = StoreText.encode("extra")
            st.kv[StoreText.hex(k)] = StoreDisk.Row(k, 0, v.bytes, StoreText.sum(k, v))
        }
        assertTrue(bad().why.contains("rows"))
    }

    @Test
    fun twoRowsSwappedAreBad() {
        FakeDisk.edit(filled()) { st ->
            val (a, b) = st.kv.values.take(2)
            st.kv[StoreText.hex(a.key)] = StoreDisk.Row(a.key, b.form, b.value, b.sum)
            st.kv[StoreText.hex(b.key)] = StoreDisk.Row(b.key, a.form, a.value, a.sum)
        }
        assertTrue(bad().why.contains("sum"))
    }

    @Test
    fun aFoldThatDiffersIsBad() {
        FakeDisk.edit(filled()) { st -> st.meta["fold"] = ByteArray(8) }
        assertEquals("the fold differs", bad().why)
    }

    @Test
    fun aFileThatIsNotADatabaseIsBad() {
        folder.mkdirs()
        file.writeText("this is not a database at all")
        val o = open()
        assertTrue(o is NativeStore.Opened.Bad)
        assertNull((o as NativeStore.Opened.Bad).reached)
    }

    @Test
    fun aFileWithNoTablesIsNewAndOneWithAnyoneElsesIsBad() {
        folder.mkdirs()
        file.writeBytes(ByteArray(0))
        assertTrue((open() as NativeStore.Opened.Good).store.also { it.close() }.madeNow)

        file.writeBytes(FakeDisk.write(FakeDisk.State(tables = mutableSetOf("notes"))))
        assertTrue(bad().why.contains("not the store's"))

        val k = "foxy.a".toByteArray()
        val v = StoreText.encode("1")
        file.writeBytes(FakeDisk.write(FakeDisk.State(tables = mutableSetOf("kv")).also { it.kv["x"] = StoreDisk.Row(k, 0, v.bytes, StoreText.sum(k, v)) }))
        assertTrue(bad().why.contains("no meta"))

        file.writeBytes(FakeDisk.write(FakeDisk.State(tables = mutableSetOf("meta"))))
        assertEquals("meta without kv", bad().why)
    }

    @Test
    fun aReachedOutOfRangeIsBad() {
        FakeDisk.edit(filled()) { st -> st.meta["reached"] = "7" }
        assertTrue(bad().why.contains("reached"))
    }

    @Test
    fun aPhoneLockedDuringTheReadIsUnreadableNeverBad() {
        filled()
        val o = open { false }
        assertTrue(o is NativeStore.Opened.Unreadable)
        FakeDisk.edit(file) { st -> st.meta["fold"] = ByteArray(8) }
        assertTrue("a damaged file read while locked decides nothing", open { false } is NativeStore.Opened.Unreadable)
    }

    @Test
    fun aFileThatCannotBeOpenedIsUnreadable() {
        filled()
        FakeDisk.openFails.add(file.path)
        assertTrue(open() is NativeStore.Opened.Unreadable)
    }

    @Test
    fun aFolderThatCannotBeMadeIsUnreadable() {
        val blocker = File(folder.parentFile, "blocked")
        blocker.writeText("a file where the folder would be")
        val o = NativeStore.open(File(blocker, "FoxyStore"), FakeDisk.OPENER)
        assertTrue(o is NativeStore.Opened.Unreadable)
    }

    @Test
    fun aRefusedCommitChangesNothingAndIsNotBroken() {
        val s = good()
        put(s, "foxy.a" to "1")
        FakeDisk.refuseWrites.add(file.path)
        try {
            put(s, "foxy.a" to "2")
            fail("taken")
        } catch (e: NativeStore.PutError.Sqlite) {
            assertEquals(StoreFailure.FULL, e.code)
            assertFalse(e.isBroken)
        }
        FakeDisk.refuseWrites.clear()
        assertEquals(listOf("foxy.a" to "1"), s.readAll())
        put(s, "foxy.b" to "3")
        s.close()
        assertEquals(2, good().rows)
    }

    // set aside, never deleted

    @Test
    fun aBadFileIsSetAsideNeverDeleted() {
        filled()
        File(folder, "wallet.sqlite-wal").writeText("log")
        val to = NativeStore.setAside(folder, 1_700_000_000)
        assertEquals("wallet.bad-1700000000.sqlite", to.name)
        assertFalse(file.exists())
        assertTrue(to.exists())
        assertTrue(File(folder, "wallet.bad-1700000000.sqlite-wal").exists())
        assertFalse(File(folder, NativeStore.SETTING_ASIDE_NAME).exists())
        // a second at the same second takes a name of its own
        filled()
        assertEquals("wallet.bad-1700000000-2.sqlite", NativeStore.setAside(folder, 1_700_000_000).name)
        assertEquals(3, NativeStore.setAsideFiles(folder).size)
    }

    /** A kill between any two steps of a set-aside: the next open finishes it, and never runs the file without its log. */
    @Test
    fun aSetAsideKilledBetweenAnyTwoRenamesLosesNothingAndBelievesNothingWrong() {
        for (stop in 0..2) {
            folder.parentFile?.listFiles()?.forEach { it.deleteRecursively() }
            filled()
            File(folder, "wallet.sqlite-wal").writeText("log")
            val target = NativeStore.setAside(folder, 1_700_000_000, stopAfter = stop)
            val o = open()
            assertTrue("stop $stop", o is NativeStore.Opened.Good)
            val s = (o as NativeStore.Opened.Good).store
            assertTrue("stop $stop: a new file, never the half-moved one", s.madeNow)
            s.close()
            assertTrue("stop $stop", target.exists())
            assertTrue("stop $stop", File(folder, target.name + "-wal").exists())
            assertEquals("stop $stop", 3, FakeDisk.state(target).kv.size)
            assertFalse(File(folder, NativeStore.SETTING_ASIDE_NAME).exists())
        }
    }

    @Test
    fun aLogWithNoFileIsMovedAsideNeverReplayed() {
        folder.mkdirs()
        File(folder, "wallet.sqlite-wal").writeText("a log of something else")
        val s = good()
        assertTrue(s.madeNow)
        assertFalse(File(folder, "wallet.sqlite-wal").exists())
        assertTrue(NativeStore.setAsideFiles(folder).any { it.first.startsWith("wallet.orphan-") && it.first.endsWith("-wal") })
    }

    @Test
    fun eraseRemovesEveryFileSetAsideAndNothingElse() {
        filled()
        NativeStore.setAside(folder, 1)
        val s = good()
        s.close()
        File(folder, "wallet.orphan-2.sqlite-wal").writeText("x")
        NativeStore.writeHint(folder, 2)
        val gone = NativeStore.removeSetAside(folder)
        assertEquals(listOf("wallet.bad-1.sqlite", "wallet.orphan-2.sqlite-wal"), gone)
        assertTrue(file.exists())
        assertEquals(2, NativeStore.readHint(folder))
    }

    @Test
    fun theHintIsReadAndWrittenAlone() {
        folder.mkdirs()
        assertNull(NativeStore.readHint(folder))
        val s = good()
        s.setMeta(mapOf("reached" to "1"))
        assertNull("only stage 2 or more leaves a hint", NativeStore.readHint(folder))
        s.setMeta(mapOf("reached" to "2"))
        assertEquals(2, NativeStore.readHint(folder))
        put(s, "foxy.a" to "1")
        s.put(emptyList(), mapOf("reached" to "3"))
        assertEquals(3, NativeStore.readHint(folder))
        File(folder, NativeStore.HINT_NAME).writeText("123456789")
        assertNull("a hint longer than a few digits is not read", NativeStore.readHint(folder))
    }

    @Test
    fun reportRowsKeepTheLastTwenty() {
        val s = good()
        for (i in 1..25) s.addReport("{\"n\":$i}")
        val rows = s.reports()
        assertEquals(NativeStore.REPORTS_KEPT, rows.size)
        assertEquals("{\"n\":6}", rows.first())
        assertEquals("{\"n\":25}", rows.last())
    }

    @Test
    fun theSeedTagLivesInMeta() {
        val s = good()
        assertNull(s.seedTag)
        s.setSeedTag("0011223344556677")
        s.close()
        assertEquals("0011223344556677", good().seedTag)
    }

    @Test
    fun theStoreIsInTheNoBackupFolderAndEveryBackupExcludesIt() {
        assertEquals(File("/data/x/no_backup/FoxyStore"), NativeStore.liveFolder(File("/data/x/no_backup")))
        assertEquals("wallet.sqlite", NativeStore.file(File("f")).name)
        val rules = File("src/main/res/xml/data_extraction_rules.xml").readText()
        for (part in listOf("cloud-backup", "device-transfer")) {
            val body = rules.substringAfter("<$part>").substringBefore("</$part>")
            for (domain in listOf("root", "file", "database", "sharedpref", "device_root", "device_file")) {
                assertTrue("$part excludes $domain", body.contains("<exclude domain=\"$domain\" path=\".\" />"))
            }
        }
    }

    @Test
    fun aClosedStoreRefusesAndClosingTwiceIsNothing() {
        val s = good()
        s.close()
        s.close()
        assertTrue(s.isClosed)
        try {
            put(s, "foxy.a" to "1")
            fail("taken")
        } catch (e: NativeStore.PutError.Sqlite) {
            assertEquals(StoreFailure.MISUSE, e.code)
        }
    }
}
