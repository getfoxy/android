package io.islandbitcoin.foxy.debug

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Review M2 (p3): what Android puts in the report's app line. The page and the collector name iOS's fields (`build` is
 * 1 to 6 digits or "other", `ios` 1 or 2 digits or "other", `phone` an iPhone's model, "simulator" or "other"); none has a
 * value that says Android, and Android's own build number, version and model would be read as an iPhone's. So all three
 * are "other" until a platform field exists. Fails at c581a61 (versionCode, Android's major version and "simulator").
 */
class ProblemFactsTest {
    @Test
    fun theAppLineSaysNothingThatReadsAsAnIPhones() {
        assertEquals(mapOf("build" to "other", "ios" to "other", "phone" to "other"), ProblemFacts.info())
    }
}
