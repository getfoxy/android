package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.network.MintCircuit
import io.islandbitcoin.foxy.network.Route
import io.islandbitcoin.foxy.nostr.NostrDelivery
import io.islandbitcoin.foxy.nostr.QrBox
import io.islandbitcoin.foxy.nostr.QrNote
import io.islandbitcoin.foxy.nostr.RelayConnect
import java.util.concurrent.Executor

/**
 * A Cashu Card 3.3's printed code at the bridge (FoxyBridge+QrBox.swift, getfoxy/iOS ab276d8b, Build 31): `qrBoxAsk`, one
 * day's mailbox on one fresh circuit at the four relays ([QrBox]), and `qrNotePost`, a note about money sent to a card's
 * printed code, stamped on [worker] and posted over Tor ([QrNote]). `cardViewKey` is [CardViewKeys]'s. Over Tor alone: the
 * sockets are [connect]'s (RouteSocket on a phone), which open nothing without Tor.
 */
class QrBoxBridge(
    private val host: PageHost,
    private val resolve: (id: String, text: String?, error: String?) -> Unit,
    private val connect: RelayConnect,
    private val after: (Long, () -> Unit) -> Unit,
    /** Where a note's work is ground (about a million hashes): never the main thread. */
    private val worker: Executor,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
    /** What counts the relays still being asked as out ([Route.hold]). */
    private val hold: () -> () -> Unit = Route::hold,
) {
    companion object {
        val ACTIONS = setOf("qrBoxAsk", "qrNotePost")
        const val NOT_A_BOX = "That is not a card's mailbox."
        const val NOT_A_NOTE = "That is not a note Foxy will post."
        const val NOTE_NOT_MADE = "The note could not be made."
    }

    fun handle(action: String, id: String, body: Map<String, Any?>) {
        when (action) {
            "qrBoxAsk" -> ask(id, body)
            "qrNotePost" -> post(id, body)
            else -> resolve(id, null, "Unknown action: $action")
        }
    }

    private fun ask(id: String, body: Map<String, Any?>) {
        val ask = QrBox.check(body, now()) ?: return resolve(id, null, NOT_A_BOX)
        // one circuit for this box at every relay, all at once, and for nothing else
        QrBox.run(ask, QrBox.RELAYS, MintCircuit.label(null), connect, { r -> host.post { r.run() } }, after, clockMs) { results ->
            resolve(id, QrBox.answer(results), null)
        }
    }

    private fun post(id: String, body: Map<String, Any?>) {
        val (box, inner) = QrNote.check(body) ?: return resolve(id, null, NOT_A_NOTE)
        worker.execute {
            val event = try {
                QrNote.stamp(box, inner)
            } catch (e: Exception) {
                Log.line("[foxy] qr note: it could not be made (${e.javaClass.simpleName})")
                return@execute resolve(id, null, NOTE_NOT_MADE)
            }
            host.post {
                val main: (Runnable) -> Unit = { r -> host.post { r.run() } }
                val delivery = NostrDelivery(connect, main, after)
                QrNote.post(event, QrBox.RELAYS, main, delivery::publish, hold) { took ->
                    resolve(id, "{\"took\":$took,\"relays\":${QrBox.RELAYS.size}}", null)
                }
            }
        }
    }
}
