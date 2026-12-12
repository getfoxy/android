package io.islandbitcoin.foxy

import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.islandbitcoin.foxy.notify.SomethingNew
import io.islandbitcoin.foxy.notify.SomethingNewRules
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Review of P4, L4: what SOMETHING NEW's kept file costs an Ecash ID inbox's open with the file at its largest (about 450
 * KB: 512 told, 2,048 wraps read, 32 kept wraps near 256 KB, a look of eight REQs), the switch on. Each of the open's calls
 * (planSeen, heldNow, dropHeld, keepLook) is timed on this phone, ten times each, median and worst printed as MEASURE lines
 * (`adb logcat -s foxy-measure`). CashuIdBridge makes these calls on SomethingNew's own thread, never the main one.
 */
@RunWith(AndroidJUnit4::class)
class SomethingNewKeptSpeedTest {
    private fun hex(n: Int) = String.format("%064x", n)

    @Test
    fun aFullKeptFileOnThisPhone() {
        val context = ApplicationProvider.getApplicationContext<FoxyApplication>()
        val dir = File(context.cacheDir, "kept-speed").apply { deleteRecursively(); mkdirs() }
        val keptBefore = SomethingNew.kept
        val storeBefore = SomethingNew.store
        try {
            SomethingNew.store = object : SomethingNew.Store { override var on = true }
            val file = SomethingNewRules.KeptFile(File(dir, "kept.json"))
            SomethingNew.kept = file
            val salt = SomethingNewRules.KeptFile.newSalt()
            val req = { since: Long -> SomethingNewRules.Req(since, (0 until 48).map { hex(it + since.toInt()) }) }
            val look = SomethingNewRules.Look(20_000, (0 until 4).map { req(it.toLong()) }, (0 until 4).map { req(100L + it) }, "p", "n")
            val held = (0 until 32).map { i ->
                SomethingNewRules.heldEvent(mapOf("id" to hex(900_000 + i), "pubkey" to "b".repeat(64), "sig" to "c".repeat(128),
                    "created_at" to 1.8e9, "kind" to 1059.0, "content" to "q".repeat(7_600), "tags" to listOf(listOf("p", hex(i)))))!!
            }
            var k = SomethingNewRules.Kept(salt, (0 until 512).map { SomethingNewRules.toldHash("q:$it", salt) }, (0 until 2048).map { hex(it) }, look)
            k = SomethingNewRules.hold(k, held)
            file.save(k)
            val bytes = file.file.length()
            Log.i("foxy-measure", "MEASURE  kept.json $bytes bytes, ${k.held?.size} wraps kept")
            assertTrue(bytes > 400_000)
            fun time(name: String, work: () -> Unit) {
                val ms = (0 until 10).map {
                    file.save(k)
                    val t = System.nanoTime(); work(); (System.nanoTime() - t) / 1e6
                }.sorted()
                Log.i("foxy-measure", "MEASURE  $name: median ${"%.2f".format(ms[5])} ms, worst ${"%.2f".format(ms.last())} ms")
            }
            time("planSeen (the same plan)") { SomethingNew.planSeen(20_000, "p") }
            time("heldNow") { SomethingNew.heldNow() }
            time("dropHeld (one taken, the rest tried: the file written)") { SomethingNew.dropHeld(setOf(held[0].id), held.map { it.id }.toSet()) }
            time("keepLook (a new look: the file written)") { SomethingNew.keepLook(look.copy(day = look.day + 1)) }
        } finally {
            SomethingNew.kept = keptBefore
            SomethingNew.store = storeBefore
            dir.deleteRecursively()
        }
    }
}
