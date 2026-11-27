package io.islandbitcoin.foxy.network

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * A RouteCall cancelled while it starts sends nothing once the cancel is done (neon audit REL-CONN-54): `hop` checked
 * `cancelled`, then built its call and handed it to `current`, and a cancel that came between the two found no call,
 * returned, and the new call went out anyway. A start and a cancel at once, many times: no request reaches the network
 * uncancelled after its cancel has returned.
 */
class RouteCallCancelRaceTest {
    @Volatile private var cancelReturned = false

    @Test
    fun aCancelDuringTheStartReachesTheCallItStarts() {
        val late = AtomicInteger(0)
        // answered here, never on a network
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                if (cancelReturned && !chain.call().isCanceled()) late.incrementAndGet()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("".toResponseBody(null)).build()
            })
            .build()
        repeat(2_000) {
            cancelReturned = false
            val call = RouteCall(client, RouteRequest("http://127.0.0.1:9/x".toHttpUrl()), 1024)
            val answered = CountDownLatch(1)
            val barrier = CyclicBarrier(2)
            val canceller = thread {
                barrier.await()
                call.cancel()
                cancelReturned = true
            }
            barrier.await()
            call.start { answered.countDown() }
            canceller.join()
            answered.await(5, TimeUnit.SECONDS)
        }
        assertEquals("requests went out uncancelled after their cancel returned", 0, late.get())
    }
}
