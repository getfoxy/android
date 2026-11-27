package io.islandbitcoin.foxy.tap

import io.islandbitcoin.foxy.debug.Log
import java.util.UUID

/**
 * The service a receiver handed the radio, and whether an `onServiceAdded` is the answer to it (outside audit M02, iOS
 * 69d90b6f `TapAddAnswer`).
 *
 * A Bluetooth reset drops every service, and the receiver puts the same service UUID up again on the new GATT server
 * when the radio is back. An answer for the service handed over before the reset could still arrive after it: it set
 * `added`, the receiver went on the air advertising a service that was not up, and it was dead until TAP was pressed
 * again. Only the answer for what was handed over since the last reset counts now, and it counts once.
 *
 * [TapGattServer] keys it by the [TapPeripheral] it handed the service to. Each GATT server has its own callback, so the
 * one that answers is known for certain. That the service object Android hands back is the very one added is what AOSP's
 * code does, but no document promises it (the same doubt the iOS review had about CoreBluetooth's), so it is not used.
 */
class TapAddAnswer<S : Any> {
    private var asked: S? = null

    /** [service] was handed to the radio. */
    fun ask(service: S) {
        asked = service
    }

    /** The radio went down (or will answer nothing): whatever was handed over before is gone with it. */
    fun forget() {
        asked = null
    }

    /** Whether an answer for [service] answers what was handed over; it is answered once. */
    fun answers(service: S): Boolean {
        val wanted = asked ?: return false
        if (wanted !== service) return false
        asked = null
        return true
    }
}

/**
 * The receiver's radio on Android: [TapReceiverLink]'s [TapReceiverLink.Radio]
 * over a GATT server and an advertiser ([TapPeripheral]), and the GATT server's
 * callbacks turned into what CoreBluetooth hands iOS's `TapReceiver`
 * (Foxy/Bluetooth/TapLink.swift at 8df0bb1):
 *
 * - **Subscribing is a CCCD write.** CoreBluetooth keeps each central's
 *   Client Characteristic Configuration itself and says `didSubscribeTo` /
 *   `didUnsubscribeFrom`; here a write of 0x0001 to a notify door's CCCD is the
 *   subscribe, 0x0000 the unsubscribe, and a central that disconnects has
 *   unsubscribed from every door it held (as iOS says on a disconnect). Nothing
 *   is notified to a central that has not turned notifications on.
 * - **Long writes.** iOS writes up to 512 bytes at a time with response
 *   (`maximumWriteValueLength(.withResponse)`, TapLink.swift:1776-1794), which
 *   over an MTU smaller than that is a long write: prepared writes, each answered
 *   with its own bytes, and then an execute. The pieces are queued per central
 *   (at most [TapGatt.MOST_PREPARED] bytes) and handed to the link together on
 *   the execute, as CoreBluetooth hands `didReceiveWrite` its requests; the
 *   execute is answered with the link's verdict, success or insufficient
 *   authorization (TapLink.swift:669-685).
 * - **Notifications, one at a time.** Android takes one notification and
 *   refuses the next until `onNotificationSent`; that is
 *   `peripheralManagerIsReady(toUpdateSubscribers:)`. A notification is at most
 *   the central's MTU − 3 bytes ([TapGatt.notifyLength]).
 * - **The near doors.** A subscribe on `near left` or `near right` is the payer's
 *   word that it is close, and which edge of this screen the mark goes on
 *   (`nearby` with the edge, `far` when the last one leaves), and it is told one
 *   byte down that door: bit 0 this phone is top-down, bit 1 it is on the amount
 *   screen (`early`). A payer that refuses the byte 40 times running is dropped
 *   as not there (TapLink.swift:97-209, 527-545, 610-621).
 * - **Reads are refused** (`didReceiveRead` → `.readNotPermitted`); a CCCD read
 *   answers what that central set.
 * - **Nothing advertises in the background**: [foreground] false takes this
 *   phone off the air and keeps it off, whatever the link asks.
 *
 * Every method runs on the link's thread (the main looper on a phone). After
 * [close] the server calls nothing more on the link.
 */
class TapGattServer(
    private val layout: TapGatt.Layout,
    private val clock: TapClock,
    private val onEvent: (TapStage, String?) -> Unit,
    private val diary: (String) -> Unit = Log::line,
    /** Told once, when the link has let go of the radio for good. */
    private val onClosed: () -> Unit = {},
) : TapReceiverLink.Radio {
    companion object {
        /** A payer that refuses the door byte this many times running is not there (TapLink.swift:166). */
        const val MOST_DOOR_REFUSALS = 40

        /** How many phones may hold a long write's pieces at once, each up to [TapGatt.MOST_PREPARED] bytes (FOXY-MED-92). */
        const val MOST_PREPARING = 4

        /** A notification Android said nothing more about in this long is taken as gone, and the next one goes. */
        const val NOTIFY_STALL = 1.0

        /** How long a stale credit lasts ([staleSent]): a success later than this was most likely the piece in the air's. */
        const val STALE_FOR = 2 * NOTIFY_STALL

        /**
         * How long a spent-out credit is still remembered (L2, REVIEW-rt2): a callback this late may be the abandoned piece's
         * or the piece in the air's, so it frees nothing and, as a failure, resends nothing (that piece may have gone).
         */
        const val STALE_KEPT = 10 * NOTIFY_STALL

        /** After the stack refused a notification, it is offered again this soon. */
        const val NOTIFY_RETRY = 0.05

        /** A piece the radio would not take again at once is offered again this soon, still in the air meanwhile. */
        const val RESEND_WAIT = 0.04

        /** A notification Android says it did not send is sent again, this many times at most (audit 2026-11-23, TAP-H3 c). */
        const val MOST_RESENDS = 3

        /** The service or the advertisement that would not go up is tried once more after this long, then the page is told. */
        const val OFF_AIR_RETRY = 1.0
    }

    private lateinit var link: TapReceiverLink

    /** The link this radio serves. Set once, before anything else. */
    fun attach(link: TapReceiverLink) {
        this.link = link
    }

    private var peripheral: TapPeripheral? = null
    private var closed = false
    private var added = false
    private var adding = false
    /** Which server's answer `adding` waits on: an answer from any other is a stale one from before a reset (M02). */
    private val addAnswer = TapAddAnswer<TapPeripheral>()
    private var startPending = false
    private var advertisingNow = false

    /** Whether the link has asked to be on the air and not since come off. */
    private var wantOnAir = false

    /** Foxy is in front. False keeps this phone off the air (S33, docs/SECURITY-INVARIANTS.md). */
    var foreground = true
        set(value) {
            if (field == value) return
            field = value
            if (!value) {
                if (advertisingNow || startPending) say("Foxy was put away; off the air")
                offAir()
            } else if (wantOnAir) {
                advertise()
            }
        }

    private val mtu = HashMap<String, Int>()
    private val subscriptions = HashMap<String, MutableSet<UUID>>()
    private val prepared = HashMap<String, MutableList<Pair<UUID, ByteArray>>>()
    private val preparedBytes = HashMap<String, Int>()

    // one notification in the air at a time, and to whom: what it was, so one Android did not send goes again
    private var inFlightTo: String? = null
    private var inFlightDoor: UUID? = null
    private var inFlightBytes: ByteArray? = null
    private var inFlightTries = 0
    // whether the last notification out was a door byte: the next turn is the link's (TAP-H3 b)
    private var lastWasDoor = false
    // the service or the advertisement failed once: tried again, and the next failure is told the page
    private var offAirTried = false
    private var offAirTimer: TapClock.Timer? = null
    /**
     * Per phone, callbacks still owed for pieces the stall clock gave up on: Android's onNotificationSent names no piece,
     * so the next one from that phone is the old piece's, never the new one's (review of 2026-11-23, T3).
     */
    private val staleSent = HashMap<String, Double>()

    /** Per phone, whether the piece the stall clock gave up on was one of the link's (not a door byte). */
    private val staleWasLinks = HashMap<String, Boolean>()

    /** Per phone: a stale credit was used up since the piece in the air went, so that callback was likely this piece's. */
    private val staleUsed = HashSet<String>()
    private var stallTimer: TapClock.Timer? = null
    private var retryTimer: TapClock.Timer? = null
    private var resendTimer: TapClock.Timer? = null

    // the near doors (TapLink.swift:97-209)
    private val nearCentrals = LinkedHashMap<String, String>()
    private val doorOwedTo = LinkedHashSet<String>()
    private val doorRefusals = HashMap<String, Int>()
    private var doorSaid = ""

    /** This phone is top-down: bit 0 of the door byte. iOS at 8df0bb1 never sets it (FoxyBridge+Tap.swift `turned`: the flip is off). */
    var turned = false
        set(value) {
            if (field == value) return
            field = value
            tellTurned()
        }

    /** On the air from the amount screen, nothing to pay yet: bit 1 of the door byte. */
    var early = false
        set(value) {
            if (field == value) return
            field = value
            tellTurned()
        }

    private val doorByte: ByteArray get() = byteArrayOf(((if (turned) 1 else 0) or (if (early) 2 else 0)).toByte())

    private fun say(what: String) = diary("[tap] receive: $what")

    // MARK: the radio coming and going

    /** The radio is on and this is its GATT server and advertiser. Nothing is put up until the link asks. */
    fun radioUp(p: TapPeripheral) {
        if (closed) {
            p.close()
            return
        }
        peripheral?.close()
        peripheral = p
        offAirTried = false
        added = false
        adding = false
        addAnswer.forget()
        startPending = false
        advertisingNow = false
    }

    /**
     * The radio went (Bluetooth turned off): every connection is gone with it, so
     * every central has unsubscribed, and the service has to go up again.
     */
    fun radioDown() {
        // nothing of the old radio is tried again on the new one (review T7)
        offAirTimer?.cancel()
        offAirTimer = null
        staleSent.clear()
        staleWasLinks.clear()
        staleUsed.clear()
        addAnswer.forget()
        val p = peripheral ?: return
        peripheral = null
        p.close()
        added = false
        adding = false
        startPending = false
        advertisingNow = false
        for (device in subscriptions.keys.toList()) disconnected(device)
        mtu.clear()
        prepared.clear()
        preparedBytes.clear()
        clearInFlight()
    }

    // MARK: TapReceiverLink.Radio

    override fun advertise() {
        wantOnAir = true
        if (closed || !foreground) return
        val p = peripheral ?: return
        if (!added) {
            if (adding) return
            adding = true
            addAnswer.ask(p)
            if (!p.addService(layout)) {
                adding = false
                addAnswer.forget()
                say("the service would not go up")
                // refused at once: tried again, then the page is told, as a refusal by callback (review T5)
                offAirFailed()
            }
            return
        }
        if (advertisingNow || startPending) return
        startPending = true
        p.startAdvertising(layout.service)
    }

    override fun stopAdvertising() {
        wantOnAir = false
        offAir()
    }

    private fun offAir() {
        if (!advertisingNow && !startPending) return
        advertisingNow = false
        startPending = false
        peripheral?.stopAdvertising()
    }

    override fun notify(central: String, piece: ByteArray): Boolean {
        val p = peripheral ?: return false
        if (layout.out.uuid !in subscriptions[central].orEmpty()) {
            // what CoreBluetooth does with an update for a central that is not subscribed: it goes nowhere
            say("a notification for a phone not listening on the out door was dropped")
            return true
        }
        if (inFlightTo != null) return false
        if (!p.notify(central, layout.out.uuid, piece)) {
            retrySoon()
            return false
        }
        sent(central, layout.out.uuid, piece)
        return true
    }

    override fun notifyLength(central: String): Int = TapGatt.notifyLength(mtu[central] ?: TapGatt.DEFAULT_MTU)

    override fun letGo(central: String) {
        if (closed) return
        peripheral?.disconnect(central)
    }

    override fun close() {
        if (closed) return
        closed = true
        offAirTimer?.cancel()
        offAirTimer = null
        wantOnAir = false
        clearInFlight()
        retryTimer?.cancel()
        retryTimer = null
        peripheral?.close()
        peripheral = null
        added = false
        adding = false
        addAnswer.forget()
        startPending = false
        advertisingNow = false
        mtu.clear()
        subscriptions.clear()
        prepared.clear()
        preparedBytes.clear()
        nearCentrals.clear()
        doorOwedTo.clear()
        doorRefusals.clear()
        doorSaid = ""
        onClosed()
    }

    // MARK: the GATT server's and the advertiser's callbacks, on the link's thread

    /** BluetoothGattServerCallback.onServiceAdded, from the GATT server [from] it was asked of. */
    fun serviceAdded(from: TapPeripheral, ok: Boolean) {
        if (closed || peripheral == null) return
        // a service handed to a server from before a Bluetooth reset answers nothing: the radio dropped it (M02)
        if (!addAnswer.answers(from)) return say("an answer for a service from before the radio went; ignored")
        adding = false
        if (!ok) {
            say("the service would not go up")
            return offAirFailed()
        }
        added = true
        offAirTried = false
        link.serviceAdded()
    }

    /** AdvertiseCallback.onStartSuccess. */
    fun advertiseStarted() {
        if (closed || !startPending) return
        startPending = false
        if (!foreground || !wantOnAir) {
            // came up after it was taken down again
            peripheral?.stopAdvertising()
            return
        }
        advertisingNow = true
        offAirTried = false
        link.advertising()
    }

    /** AdvertiseCallback.onStartFailure, with its code (AdvertiseCallback.ADVERTISE_FAILED_*). */
    fun advertiseFailed(code: Int) {
        if (closed) return
        startPending = false
        say("not advertising — error $code")
        // ADVERTISE_FAILED_FEATURE_UNSUPPORTED: this phone cannot be a peripheral after all
        if (code == 5) return link.radioState(TapStage.UNSUPPORTED)
        offAirFailed()
    }

    /**
     * The service or the advertisement would not go up (audit 2026-11-23): before, TAP sat dead on the screen with the
     * page told nothing. Tried once more after [OFF_AIR_RETRY]; a second failure tells the page this phone cannot take
     * a tap now (the QR code still can), until the radio comes up again.
     */
    private fun offAirFailed() {
        if (!offAirTried) {
            offAirTried = true
            offAirTimer?.cancel()
            offAirTimer = clock.after(OFF_AIR_RETRY) {
                offAirTimer = null
                if (!closed && wantOnAir) advertise()
            }
            return
        }
        offAirTried = false
        say("still not on the air; the page is told")
        link.radioState(TapStage.UNSUPPORTED)
    }

    /** onConnectionStateChange, connected. */
    fun connected(device: String) {
        if (closed) return
        // an MTU the stack said before the connect was posted here stays: it is the one the link has (REL-CONN-57)
        mtu.putIfAbsent(device, TapGatt.DEFAULT_MTU)
    }

    /** onConnectionStateChange, disconnected: every door that central held is let go of, as iOS says. */
    fun disconnected(device: String) {
        if (closed) return
        prepared.remove(device)
        preparedBytes.remove(device)
        staleSent.remove(device)
        staleWasLinks.remove(device)
        staleUsed.remove(device)
        val held = subscriptions.remove(device).orEmpty()
        mtu.remove(device)
        if (inFlightTo == device) {
            // its onNotificationSent may never come
            clearInFlight()
            ready()
        }
        // the near doors first: a payer that leaves is not near any more
        for (door in held.filter { layout.edge(it) != null }) nearLetGo(device, door)
        if (layout.out.uuid in held) link.unsubscribed(device)
    }

    /** onMtuChanged. */
    fun mtuChanged(device: String, value: Int) {
        if (closed) return
        mtu[device] = value
    }

    /** onCharacteristicWriteRequest. */
    fun characteristicWrite(device: String, requestId: Int, door: UUID, prepare: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?) {
        val bytes = value ?: ByteArray(0)
        if (closed) {
            if (responseNeeded) peripheral?.respond(device, requestId, TapGatt.INSUFFICIENT_AUTHORIZATION, offset, null)
            return
        }
        val p = peripheral ?: return
        if (prepare) {
            /* Once a payer is linked, nobody else's write can be taken (TapReceiverLink.write), so another phone's pieces are
             * refused at the first, not held; and only a few phones hold pieces at once (FOXY-MED-92). */
            val linkedTo = link.linkedTo
            if (linkedTo != null && linkedTo != device) {
                p.respond(device, requestId, TapGatt.INSUFFICIENT_AUTHORIZATION, offset, null)
                return
            }
            if (device !in prepared && prepared.size >= MOST_PREPARING) {
                say("a long write from one phone more than $MOST_PREPARING; refused")
                p.respond(device, requestId, TapGatt.PREPARE_QUEUE_FULL, offset, null)
                return
            }
            // a piece of a long write: queued, and answered with its own bytes (ATT Prepare Write Response)
            val total = (preparedBytes[device] ?: 0) + bytes.size
            if (total > TapGatt.MOST_PREPARED) {
                say("a long write longer than ${TapGatt.MOST_PREPARED} bytes; refused")
                prepared.remove(device)
                preparedBytes.remove(device)
                p.respond(device, requestId, TapGatt.PREPARE_QUEUE_FULL, offset, null)
                return
            }
            prepared.getOrPut(device) { ArrayList() }.add(door to bytes)
            preparedBytes[device] = total
            p.respond(device, requestId, TapGatt.SUCCESS, offset, bytes)
            return
        }
        if (offset != 0) {
            if (responseNeeded) p.respond(device, requestId, TapGatt.INVALID_OFFSET, offset, null)
            return
        }
        val ok = link.write(device, listOf(bytes), inDoor = door == layout.into.uuid)
        if (responseNeeded) peripheral?.respond(device, requestId, if (ok) TapGatt.SUCCESS else TapGatt.INSUFFICIENT_AUTHORIZATION, 0, null)
    }

    /** onExecuteWrite: the long write's pieces, together, or thrown away. */
    fun executeWrite(device: String, requestId: Int, execute: Boolean) {
        val queue = prepared.remove(device).orEmpty()
        preparedBytes.remove(device)
        if (closed) {
            peripheral?.respond(device, requestId, if (execute && queue.isNotEmpty()) TapGatt.INSUFFICIENT_AUTHORIZATION else TapGatt.SUCCESS, 0, null)
            return
        }
        if (!execute || queue.isEmpty()) {
            peripheral?.respond(device, requestId, TapGatt.SUCCESS, 0, null)
            return
        }
        // one answer covers the batch, so every piece must be on the in door; each is read in the order it came
        val ok = link.write(device, queue.map { it.second }, inDoor = TapPlace.allOnInput(queue.map { it.first }, layout.into.uuid))
        peripheral?.respond(device, requestId, if (ok) TapGatt.SUCCESS else TapGatt.INSUFFICIENT_AUTHORIZATION, 0, null)
    }

    /** onCharacteristicReadRequest: nothing here is read (TapLink.swift:874-876). */
    fun characteristicRead(device: String, requestId: Int, offset: Int) {
        peripheral?.respond(device, requestId, TapGatt.READ_NOT_PERMITTED, offset, null)
    }

    /** onDescriptorReadRequest: a CCCD says what that central set. */
    fun descriptorRead(device: String, requestId: Int, door: UUID, descriptor: UUID, offset: Int) {
        val p = peripheral ?: return
        if (descriptor != TapGatt.CCCD || layout.door(door)?.cccd != true) {
            p.respond(device, requestId, TapGatt.READ_NOT_PERMITTED, offset, null)
            return
        }
        val value = if (door in subscriptions[device].orEmpty()) TapGatt.NOTIFY_ON else TapGatt.NOTIFY_OFF
        if (offset > value.size) {
            p.respond(device, requestId, TapGatt.INVALID_OFFSET, offset, null)
            return
        }
        p.respond(device, requestId, TapGatt.SUCCESS, offset, value.copyOfRange(offset, value.size))
    }

    /**
     * onDescriptorWriteRequest: a CCCD written is a subscribe or an unsubscribe,
     * answered before it is acted on, as the subscribe lands before
     * `didSubscribeTo` runs on iOS. Indications are not offered; a value of
     * another length, a long write or any other descriptor is refused.
     */
    fun descriptorWrite(device: String, requestId: Int, door: UUID, descriptor: UUID, prepare: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?) {
        val p = peripheral ?: return
        fun answer(status: Int) {
            if (responseNeeded || prepare) p.respond(device, requestId, status, offset, if (status == TapGatt.SUCCESS) value else null)
        }
        if (closed || descriptor != TapGatt.CCCD || layout.door(door)?.cccd != true) return answer(TapGatt.WRITE_NOT_PERMITTED)
        if (prepare) return answer(TapGatt.REQUEST_NOT_SUPPORTED)
        if (offset != 0) return answer(TapGatt.INVALID_OFFSET)
        val v = value ?: ByteArray(0)
        if (v.size != 2) return answer(TapGatt.INVALID_ATTRIBUTE_LENGTH)
        val bits = (v[0].toInt() and 0xff) or ((v[1].toInt() and 0xff) shl 8)
        if (bits and 0x0002 != 0 || bits and 0x0001.inv() and 0xffff != 0) return answer(TapGatt.CCCD_IMPROPERLY_CONFIGURED)
        // a payer linked: nobody else listens at the out door (it waits out its own connect clock, as now) (FOXY-MED-92)
        val linkedTo = link.linkedTo
        if (bits and 0x0001 != 0 && door == layout.out.uuid && linkedTo != null && linkedTo != device) return answer(TapGatt.WRITE_NOT_PERMITTED)
        answer(TapGatt.SUCCESS)
        val held = subscriptions.getOrPut(device) { LinkedHashSet() }
        if (bits and 0x0001 != 0) {
            if (!held.add(door)) return
            if (layout.edge(door) != null) nearSubscribed(device, door) else link.subscribed(device)
        } else {
            if (!held.remove(door)) return
            if (layout.edge(door) != null) nearLetGo(device, door) else link.unsubscribed(device)
        }
    }

    /** onNotificationSent: the radio can take the next notification. */
    fun notificationSent(device: String, status: Int) {
        if (closed) return
        // a callback for a piece the stall clock already gave up on: not the piece in the air now
        /* At most one credit, for [STALE_FOR]; and a failure is never swallowed as the abandoned piece's: that piece (or this
         * one) did not go, and the message has a hole either way. Before, one lost callback used up every later piece's in
         * turn, a piece a second from then on, and a failure among them was taken as sent (outside red team 2, RT-TAP-H4). */
        /* Past [STALE_FOR] the credit is spent, but remembered up to [STALE_KEPT]: such a callback may be either piece's, so
         * it is handled the safe way for both, freeing nothing and resending nothing (L2, REVIEW-rt2). */
        val staleAt = staleSent.remove(device)
        val wasLinks = staleWasLinks.remove(device) ?: false
        val age = staleAt?.let { clock.now() - it }
        if (age != null && age <= STALE_KEPT) {
            val late = age > STALE_FOR
            if (status == TapGatt.SUCCESS) {
                if (late) say("a notification callback came ${"%.1f".format(age)}s after its piece was given up on; it frees nothing")
                staleUsed.add(device)
                return
            }
            val inAir = inFlightTo == device && inFlightDoor == layout.out.uuid
            if (inAir) clearInFlight()
            // with nothing of the link's in the air, the abandoned piece was the last that went: its message has the hole
            if (inAir || wasLinks) {
                say("a notification given up on was not sent (status $status); the message has a hole")
                link.pieceLost(device)
            } else {
                say("a door byte given up on was not sent (status $status)")
            }
            if (inAir) ready()
            return
        }
        // only the one in the air: another phone's late word frees nothing (TAP-H3 c)
        if (inFlightTo == null || device != inFlightTo) return
        if (status != TapGatt.SUCCESS) {
            say("a notification was not sent (status $status)")
            // not counted as sent: the same piece goes again, or the link's next message would be read short
            if (!resend(device)) lostInFlight(device)
            return
        }
        clearInFlight()
        ready()
    }

    /**
     * The piece in the air did not go, and goes again: now, or [RESEND_WAIT] on when the radio will not take it yet,
     * still in the air meanwhile so nothing goes before it. A refusal used to drop the piece on the spot, though the
     * radio takes it a moment later (REL-CONN-57). False when no try is left: it is lost.
     */
    private fun resend(device: String): Boolean {
        val door = inFlightDoor
        val bytes = inFlightBytes
        val p = peripheral
        if (door == null || bytes == null || p == null || inFlightTries >= MOST_RESENDS || door !in subscriptions[device].orEmpty()) return false
        val tries = inFlightTries + 1
        if (p.notify(device, door, bytes)) {
            sent(device, door, bytes)
            inFlightTries = tries
            return true
        }
        inFlightTries = tries
        // nothing went to the stack: no callback is owed for it, so no stall clock
        stallTimer?.cancel()
        stallTimer = null
        resendTimer?.cancel()
        resendTimer = clock.after(RESEND_WAIT) {
            resendTimer = null
            if (closed || inFlightTo != device || inFlightBytes !== bytes) return@after
            if (!resend(device)) lostInFlight(device)
        }
        return true
    }

    /**
     * The piece in the air is lost for good: a piece of the link's message fails the message, never sent with a hole
     * (review T4); a door byte is owed again, as one the radio refused is, within [MOST_DOOR_REFUSALS].
     */
    private fun lostInFlight(device: String) {
        val door = inFlightDoor
        clearInFlight()
        if (door == layout.out.uuid) {
            link.pieceLost(device)
        } else if (door != null && device in nearCentrals) {
            val n = (doorRefusals[device] ?: 0) + 1
            doorRefusals[device] = n
            if (n < MOST_DOOR_REFUSALS) doorOwedTo.add(device)
        }
        ready()
    }

    // MARK: one notification at a time

    private fun sent(device: String, door: UUID, bytes: ByteArray) {
        staleUsed.remove(device)
        inFlightTo = device
        inFlightDoor = door
        inFlightBytes = bytes
        inFlightTries = 0
        lastWasDoor = door != layout.out.uuid
        stallTimer?.cancel()
        stallTimer = clock.after(NOTIFY_STALL) {
            stallTimer = null
            if (inFlightTo == null || closed) return@after
            say("Android said nothing of the last notification in ${NOTIFY_STALL}s; going on")
            /* one credit at most, and none where a callback was already taken as a stale one since this piece went: that
             * callback was this piece's, and a credit now would swallow the next piece's in turn (RT-TAP-H4) */
            inFlightTo?.let {
                if (it !in staleUsed && it !in staleSent) {
                    staleSent[it] = clock.now()
                    staleWasLinks[it] = inFlightDoor == layout.out.uuid
                }
            }
            clearInFlight()
            ready()
        }
    }

    private fun clearInFlight() {
        inFlightTo = null
        inFlightDoor = null
        inFlightBytes = null
        inFlightTries = 0
        stallTimer?.cancel()
        stallTimer = null
        resendTimer?.cancel()
        resendTimer = null
    }

    private fun retrySoon() {
        if (retryTimer != null) return
        retryTimer = clock.after(NOTIFY_RETRY) {
            retryTimer = null
            if (!closed && inFlightTo == null) ready()
        }
    }

    /**
     * `peripheralManagerIsReady(toUpdateSubscribers:)`. The door bytes owed go
     * first: each is one byte and says what a payer's screen should show now,
     * and with one notification in the air at a time a payment's pieces would
     * otherwise hold them back for as long as it takes to cross.
     */
    private fun ready() {
        if (closed) return
        // door bytes and the link's pieces take turns: re-subscribers owed a byte never hold a payment back (TAP-H3 b)
        if (doorOwedTo.isNotEmpty() && !lastWasDoor) tellTurned(only = doorOwedTo.toSet())
        if (inFlightTo == null) link.readyToUpdate()
        if (inFlightTo == null && doorOwedTo.isNotEmpty()) tellTurned(only = doorOwedTo.toSet())
    }

    // MARK: the near doors

    private fun nearSubscribed(device: String, door: UUID) {
        val edge = layout.edge(door) ?: return
        // which door says which edge of THIS screen the payer wants the mark on
        nearCentrals[device] = edge
        tellTurned(only = setOf(device))
        if (link.idle) onEvent(TapStage.NEARBY, edge)
    }

    private fun nearLetGo(device: String, door: UUID) {
        val edge = layout.edge(door) ?: return
        // a payer changing doors (it has just learnt this phone's model) is not one leaving
        if (nearCentrals[device] == edge) {
            nearCentrals.remove(device)
            doorOwedTo.remove(device)
            doorRefusals.remove(device)
        }
        if (nearCentrals.isEmpty()) onEvent(TapStage.FAR, null)
    }

    /** The door byte to each payer nearby, on the door it chose; the ones the radio would not take are owed it. */
    private fun tellTurned(only: Set<String>? = null) {
        val p = peripheral ?: return
        for ((id, edge) in nearCentrals.entries.toList()) {
            if (only != null && id !in only) continue
            val door = layout.nearDoor(edge)
            if (door !in subscriptions[id].orEmpty()) continue
            if (inFlightTo != null) {
                // our own one-at-a-time, not a refusal: said when the radio is ready
                doorOwedTo.add(id)
                continue
            }
            val byte = doorByte
            if (p.notify(id, door, byte)) {
                sent(id, door, byte)
                doorOwedTo.remove(id)
                doorRefusals.remove(id)
                continue
            }
            val n = (doorRefusals[id] ?: 0) + 1
            doorRefusals[id] = n
            if (n >= MOST_DOOR_REFUSALS) {
                say("a payer nearby took no door byte in $n tries; it is not told again")
                doorOwedTo.remove(id)
                doorRefusals.remove(id)
                nearCentrals.remove(id)
                if (nearCentrals.isEmpty()) onEvent(TapStage.FAR, null)
            } else {
                doorOwedTo.add(id)
                retrySoon()
            }
        }
        val line = "told ${nearCentrals.size} payer(s) nearby: " +
            "${if (early) "amount screen" else "invoice screen"}, ${if (turned) "top-down" else "upright"}" +
            (if (doorOwedTo.isEmpty()) "" else " — the radio was busy for ${doorOwedTo.size}, to be said again")
        if (line != doorSaid) {
            doorSaid = line
            say(line)
        }
    }

    /** What the tests read: whether the phone is on the air now. */
    val onAir: Boolean get() = advertisingNow
}
