package io.islandbitcoin.foxy.network

import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * A mock relay's or mint's side of a WebSocket that answers a close frame with
 * its own, as RFC 6455 §5.5.1 has every endpoint do and real relays do.
 *
 * OkHttp's WebSocketListener answers nothing by itself. MockWebServer stops
 * reading once a close frame arrives and then waits for its own side to close
 * before the connection's task ends; with no answer that wait never ends, and
 * the test's MockWebServer.shutdown() gave up after 5 s ("Gave up waiting for
 * queue to shut down"). RelaySocket.close sends a close frame and then cancels:
 * when the frame won the race to the wire (most often on CI's slower runner),
 * the test failed in its teardown.
 */
open class AnsweringListener : WebSocketListener() {
    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(code, null)
    }
}
