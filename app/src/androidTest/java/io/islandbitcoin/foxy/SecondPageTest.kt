package io.islandbitcoin.foxy

import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.islandbitcoin.foxy.network.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Red team A1: another app starts the page's activity with NEW_TASK|MULTIPLE_TASK
 * while the page is up. There is still one page (singleTask brings it forward),
 * and nothing shuts Route under it, however the start is let go.
 */
@RunWith(AndroidJUnit4::class)
class SecondPageTest {
    private fun pages(): List<MainActivity> {
        val out = mutableListOf<MainActivity>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            for (stage in listOf(Stage.CREATED, Stage.STARTED, Stage.RESUMED, Stage.PAUSED, Stage.STOPPED)) {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(stage).filterIsInstance<MainActivity>().forEach { out.add(it) }
            }
        }
        return out
    }

    @Test
    fun anotherAppsStartIsTheSamePage() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            assertTrue(Page.until(s, Page.STARTED, 90_000))
            Route.openDoor()
            val first = pages().single()
            instrumentation.targetContext.startActivity(
                Intent(instrumentation.targetContext, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                    .putExtra("io.islandbitcoin.foxy.CARD_TAPPED", true),
            )
            SystemClock.sleep(3_000)
            val now = pages()
            assertEquals("one page: $now", 1, now.size)
            assertTrue("the same page", now.single() === first)
            assertFalse("Route is not shut under it", Route.shut())
        }
    }
}
