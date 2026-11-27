package io.islandbitcoin.foxy.web

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Review of ab4/mediums, L1 (FOXY-HIGH-27): a screen going off with another of Foxy's activities in front (the scanner,
 * a seed screen) was decided by nobody. MainActivity had stopped earlier with the screen on, and a SCREEN_OFF heard
 * after a quick off and on is rightly ignored, so that trip came back unlocked. Every activity of Foxy's that can be in
 * front tells PutAway of its stop, the same decision as MainActivity's: read from the manifest and the sources, so a new
 * activity cannot be added without it. A Theme.NoDisplay activity (CardTapActivity) finishes before it is ever shown.
 */
class EveryActivityStopTest {
    private val src = File(System.getProperty("foxy.mainSrc") ?: "src/main/java")
    private val pkg = File(src, "io/islandbitcoin/foxy")

    /** The class's file, from its manifest name (".scanner.ScannerActivity"). */
    private fun fileOf(name: String) = File(pkg, name.removePrefix(".").replace('.', '/') + ".kt")

    /** The body of `override fun onStop()` in `text`, or null. */
    private fun onStop(text: String): String? {
        val at = text.indexOf("override fun onStop()")
        if (at < 0) return null
        var depth = 0
        var i = text.indexOf('{', at)
        val start = i
        while (i < text.length) {
            when (text[i]) { '{' -> depth++; '}' -> { depth--; if (depth == 0) return text.substring(start, i + 1) } }
            i++
        }
        return null
    }

    @Test
    fun everyActivityThatCanBeInFrontTellsPutAwayOfItsStop() {
        val manifest = File(src.parentFile, "AndroidManifest.xml").readText()
        val activities = Regex("<activity\\b(.*?)>", RegexOption.DOT_MATCHES_ALL).findAll(manifest).map { it.groupValues[1] }.toList()
        assertTrue("the manifest's activities were read", activities.size >= 4)
        val shown = activities.filter { !it.contains("Theme.NoDisplay") }.map { Regex("android:name=\"([^\"]+)\"").find(it)!!.groupValues[1] }
        assertTrue(shown.toString(), shown.contains(".scanner.ScannerActivity") && shown.contains(".MainActivity"))
        val missing = shown.filter { name ->
            var file = fileOf(name)
            var body: String? = null
            // the class's own onStop, or the one it inherits from a class of Foxy's in the same folder
            for (hop in 0 until 3) {
                val text = file.readText()
                body = onStop(text)
                if (body != null) break
                val base = Regex("class [A-Za-z]+\\s*(?:\\([^)]*\\))?\\s*:\\s*([A-Za-z]+)\\(").find(text)?.groupValues?.get(1) ?: break
                file = File(file.parentFile, "$base.kt")
                if (!file.exists()) break
            }
            body == null || !body.contains("ctivityStopped(")
        }
        assertTrue("these activities' stops are decided by nobody: $missing", missing.isEmpty())
    }
}
