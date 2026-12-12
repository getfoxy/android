package io.islandbitcoin.foxy.tap

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.ParcelUuid
import io.islandbitcoin.foxy.debug.Log
import java.util.UUID

/**
 * [TapCentral] on a phone: `BluetoothLeScanner` and `BluetoothGatt`, every
 * callback posted to the main looper and handed to [TapPayer] (TapLink.swift
 * `TapPayer`'s `CBCentralManager` and `CBPeripheral` at 8df0bb1).
 *
 * - **The scan.** No hardware filter ([TapScanRules.hardwareFilters] is empty):
 *   the receiver's service is new for every invoice, so it cannot be named
 *   before it is heard, and the "any service UUID" filter used until ENG-679 (a
 *   service filter with an all-zero mask) matched nothing on the Pixel 8 Pro's
 *   controller. An unfiltered scan is allowed in the foreground, and Foxy scans
 *   only in front ([TapPayer] stops it when Foxy is put away); Android gives an
 *   unfiltered scan nothing with the screen off, which never happens while Foxy
 *   is in front. Low latency, every advertisement reported (iOS's
 *   `AllowDuplicates`). What counts as a Foxy is decided from the
 *   advertisement's own bytes ([TapAdBytes], [TapScanRules]). Android's
 *   five-starts-in-thirty-seconds limit is kept ([TapScanBudget]): a start that
 *   would be one too many is made when it no longer would be. An unfiltered
 *   scan is not exempt from Android's 30-minute scan timeout, so it is stopped
 *   and started again every 25 minutes ([TapScanCycle]).
 * - **The link.** `connectGatt(…, autoConnect = false, TRANSPORT_LE)`, the high
 *   connection priority while it is busy ([TapLinkPace]), the services found,
 *   and then, where Android has not already given it a big enough MTU, an MTU of
 *   [MTU] asked for (CoreBluetooth negotiates its own). Every operation goes
 *   through one [TapGattQueue] per link but the signal reading ([TapRssiRead]).
 *   A link let go is disconnected at once and closed once it is down
 *   ([TapGattCloser]). After a connect failed with GATT 133 the scan rests while
 *   each link is made ([TapScanCycle.pause]).
 * - **Subscribing** turns notifications on locally and writes the door's CCCD
 *   (0x2902), as `setNotifyValue` does; the answer is the descriptor write's.
 * - **Writes** are with response, each at most MTU − 3 bytes ([mtu],
 *   [TapPayer.writeLength]), so the stack never has to make a long write of
 *   prepared writes and an execute. Write without response would be faster
 *   still, but nothing in the tap protocol lets two Foxys agree on it (an older
 *   one only takes writes with response), so it is not used.
 *
 * Made only once the payer's permissions are granted
 * ([AndroidTapBluetooth.central]); each call checks again, so a permission taken
 * away in Settings is a failure here and never a crash.
 */
@SuppressLint("MissingPermission") // AndroidTapBluetooth.central checks BLUETOOTH_SCAN and BLUETOOTH_CONNECT; every call is guarded by [allowed]
class AndroidTapCentral(
    private val context: Context,
    @Suppress("unused") private val manager: BluetoothManager,
    private val adapter: BluetoothAdapter,
    private val scanner: BluetoothLeScanner,
    private val payer: TapPayer,
    private val main: Handler,
) : TapCentral {
    companion object {
        /** The ATT MTU asked for: Android's most (517 = 512 bytes of value + 5). */
        const val MTU = 517

        /** A phone that never answers the MTU question is not waited on longer than this before what is queued behind it. */
        const val MTU_WAIT = 2.0

        /** An MTU this big is enough: Android 14 and later often have one already (an iPhone asks for 185 or more), and are not asked again. */
        const val MTU_ENOUGH = 185

        /** The ATT default, until the stack says otherwise. */
        const val MTU_DEFAULT = 23

        /** `GATT_ERROR`: the status of most connects the controller could not make (Android has no public name for it). */
        const val GATT_ERROR = 133

        /**
         * The scan's hardware filters, as Android's objects: [TapScanRules.hardwareFilters], which is
         * empty (an unfiltered foreground scan; iOS's rules then decide in software, ENG-679).
         */
        fun scanFilters(): List<ScanFilter> = TapScanRules.hardwareFilters.map {
            ScanFilter.Builder().setServiceUuid(ParcelUuid(it.service), ParcelUuid(it.mask)).build()
        }

        /** Low latency, every advertisement, as soon as it is heard. */
        fun scanSettings(): ScanSettings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .setReportDelay(0)
            .build()

        /**
         * Android counts scan starts per app, not per scanner: one budget for the process, so a
         * listen stopped and started again by the page (a new [TapPayer], a new central) is
         * counted with the one before. Main thread only.
         */
        private val budget = TapScanBudget()
    }

    private val clock = AndroidTapBluetooth.HandlerClock(main)
    private var closed = false

    /** The scan's starts, stops, budget and 25-minute renewal ([TapScanCycle]). */
    private val scan: TapScanCycle = TapScanCycle(
        clock,
        budget,
        start = {
            allowed() && try {
                scanner.startScan(scanFilters(), scanSettings(), scanned)
                true
            } catch (e: SecurityException) {
                false
            } catch (e: IllegalStateException) {
                // the adapter went off between the state and this
                false
            }
        },
        stop = {
            try {
                scanner.stopScan(scanned)
            } catch (e: SecurityException) {
                say("could not stop the scan (${e.javaClass.simpleName})")
            } catch (e: IllegalStateException) {
                // the adapter is off: nothing is listening
            }
        },
        // a start the payer asked for that Android would not make: the payer tries again, as after onScanFailed
        lost = { if (!closed) payer.scanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR) },
        say = ::say,
    )
    // only Foxys' (TapScanRules), and at most Recent.MOST_PHONES of them (outside audit #3, M10)
    private val devices = Recent<String, BluetoothDevice>()
    private val links = HashMap<String, Link>()

    /** A connect has failed with GATT 133 in this listen: from now the scan rests while each link is made. */
    private var saw133 = false

    private fun allowed(): Boolean = !closed && BluetoothAnswer.scanPermissions(Build.VERSION.SDK_INT).all {
        context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    private fun say(what: String) = Log.line("[tap] pay: $what")

    // MARK: the scan

    private val scanned: ScanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val bytes = result.scanRecord?.bytes
            val read = TapAdBytes.read(bytes)
            val connectable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) result.isConnectable else true
            val ad = TapAdvert(device.address, connectable, read.manufacturerData, read.services, read.full, result.rssi)
            main.post {
                if (closed || !scan.scanning) return@post
                if (TapScanRules.service(ad) != null) devices[device.address] = device
                payer.discovered(ad)
            }
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            for (r in results) onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, r)
        }

        override fun onScanFailed(errorCode: Int) {
            main.post {
                if (closed) return@post
                // the same callback is already scanning: nothing failed
                if (errorCode == ScanCallback.SCAN_FAILED_ALREADY_STARTED) return@post say("the scan was already running")
                scan.failed()
                say("the scan failed (error $errorCode)")
                // a scan stopped since is not the payer's news; one it still wants is started again by it
                if (scan.wanted) payer.scanFailed(errorCode)
            }
        }
    }

    override fun startScan(): Boolean {
        if (!allowed()) return false
        return scan.startScan()
    }

    override fun stopScan() = scan.stopScan()

    // MARK: the links

    /** One connection: its GATT, its queue, and whether it ever came up. */
    private inner class Link(val address: String) {
        var gatt: BluetoothGatt? = null
        var up = false
        var open = true
        val queue = TapGattQueue(clock, say = ::say)
        val rssi = TapRssiRead(clock)
        val closer = TapGattCloser(clock)
        val pace = TapLinkPace(clock, { high -> priority(high) })

        /** The ATT MTU as the stack last said it. */
        var mtu = MTU_DEFAULT

        private fun priority(high: Boolean) {
            val g = gatt ?: return
            try {
                g.requestConnectionPriority(if (high) BluetoothGatt.CONNECTION_PRIORITY_HIGH else BluetoothGatt.CONNECTION_PRIORITY_BALANCED)
            } catch (e: SecurityException) {
                say("the link's priority could not be set (${e.javaClass.simpleName})")
            }
        }

        fun live(): Boolean = open && !closed && links[address] === this

        fun characteristic(service: UUID, door: UUID): BluetoothGattCharacteristic? =
            gatt?.getService(service)?.getCharacteristic(door)

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                main.post {
                    val down = newState == BluetoothProfile.STATE_DISCONNECTED
                    // a link let go is closed once it is down, not before (TapGattCloser)
                    if (down) closer.disconnected()
                    if (!live()) return@post
                    if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                        up = true
                        scan.resume()
                        pace.busy()
                        payer.connected(address)
                        return@post
                    }
                    if (down || status != BluetoothGatt.GATT_SUCCESS) {
                        val was = up
                        if (!was && status == GATT_ERROR && !saw133) {
                            saw133 = true
                            say("a connect failed with GATT 133; the scan rests while each link is made from now")
                        }
                        drop()
                        if (down) closer.disconnected()
                        if (was) {
                            payer.disconnected(address, if (status == BluetoothGatt.GATT_SUCCESS) null else "status $status")
                        } else {
                            payer.connectFailed(address)
                        }
                    }
                }
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                main.post {
                    if (!live()) return@post
                    // the stack's own exchange says it too, unasked: kept either way, for the size of each write
                    if (status == BluetoothGatt.GATT_SUCCESS) this@Link.mtu = mtu
                    queue.done(GattAnswer.MTU)
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                // read here, on the binder thread, the moment Android has them
                // null: discovery failed (often 129 or 133, and passing), not a phone without the service
                val found = if (status == BluetoothGatt.GATT_SUCCESS) {
                    g.services.associate { s -> s.uuid to s.characteristics.map { it.uuid }.toSet() }
                } else {
                    null
                }
                main.post {
                    if (!live()) return@post
                    if (!queue.done(GattAnswer.DISCOVERY)) return@post
                    // the MTU after the services, never before: the Pixel 8 Pro held it 2.4 s behind its own discovery (PERF-APP-10).
                    // Queued before the payer hears of the services, so it goes before anything the payer then asks.
                    if (found != null && (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || mtu < MTU_ENOUGH)) askMtu(this@Link)
                    payer.servicesFound(address, found)
                }
            }

            // API 31+, and so is the payer (BluetoothAnswer.pays): no API on which this never comes
            override fun onServiceChanged(g: BluetoothGatt) {
                main.post { if (live()) payer.servicesChanged(address) }
            }

            override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
                val door = d.characteristic.uuid
                main.post {
                    if (!live()) return@post
                    if (!queue.done(GattAnswer.CCCD_WRITE)) return@post
                    payer.notifyState(address, door, if (status == BluetoothGatt.GATT_SUCCESS) null else "the CCCD write failed (status $status)")
                }
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
                val door = ch.uuid
                main.post {
                    if (!live()) return@post
                    if (!queue.done(GattAnswer.WRITE)) return@post
                    payer.wrote(address, door, if (status == BluetoothGatt.GATT_SUCCESS) null else "ATT error $status")
                }
            }

            override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
                read(ch.uuid, value.copyOf(), status)
            }

            @Deprecated("Android 13 hands the value with the callback")
            override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
                @Suppress("DEPRECATION")
                read(ch.uuid, ch.value?.copyOf(), status)
            }

            private fun read(door: UUID, value: ByteArray?, status: Int) {
                main.post {
                    if (!live()) return@post
                    if (!queue.done(GattAnswer.READ)) return@post
                    payer.valueRead(address, door, if (status == BluetoothGatt.GATT_SUCCESS) value else null)
                }
            }

            override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
                changed(ch.uuid, value.copyOf())
            }

            @Deprecated("Android 13 hands the value with the callback")
            override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
                @Suppress("DEPRECATION")
                changed(ch.uuid, ch.value?.copyOf() ?: ByteArray(0))
            }

            private fun changed(door: UUID, value: ByteArray) {
                main.post {
                    if (!live()) return@post
                    pace.busy()
                    payer.valueChanged(address, door, value)
                }
            }

            override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
                main.post {
                    if (!live()) return@post
                    if (!this@Link.rssi.answered()) return@post
                    payer.rssi(address, rssi, status == BluetoothGatt.GATT_SUCCESS)
                }
            }
        }

        /**
         * The link is gone or let go: its queue and its signal reading answer nothing more, and its GATT is disconnected
         * now and closed once it is down ([TapGattCloser]). A scan resting for it starts again.
         */
        fun drop() {
            if (!open) return
            open = false
            val wasUp = up
            up = false
            if (links[address] === this) links.remove(address)
            queue.close("the link is closed")
            rssi.close()
            pace.close()
            if (!wasUp) scan.resume()
            val g = gatt ?: return
            closer.drop(
                disconnect = {
                    try {
                        g.disconnect()
                    } catch (e: SecurityException) {
                        say("the link closed without its permission (${e.javaClass.simpleName})")
                    }
                },
                close = {
                    if (gatt === g) gatt = null
                    try {
                        g.close()
                    } catch (e: SecurityException) {
                        say("the link closed without its permission (${e.javaClass.simpleName})")
                    }
                },
            )
        }
    }

    override fun connect(device: String) {
        links[device]?.drop()
        val d = devices[device] ?: try {
            adapter.getRemoteDevice(device)
        } catch (e: IllegalArgumentException) {
            null
        }
        if (d == null || !allowed()) {
            clock.after(0.0) { payer.connectFailed(device) }
            return
        }
        val link = Link(device)
        links[device] = link
        // after a GATT 133, the controller is not asked to scan and connect at once (REL-CONN-40)
        if (saw133 && scan.pause()) say("the scan rests while this link is made")
        val g = try {
            d.connectGatt(context, false, link.callback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            null
        }
        if (g == null) {
            link.drop()
            clock.after(0.0) { payer.connectFailed(device) }
            return
        }
        link.gatt = g
    }

    private fun took(yes: Boolean) = if (yes) TapGattQueue.TOOK else TapGattQueue.REFUSED

    /**
     * Android 13's status for a write: taken, busy ([TapGattQueue.BUSY], tried again), or refused. Before 13 a write says
     * only whether it was taken.
     */
    private fun wrote(code: Int) = when (code) {
        BluetoothStatusCodes.SUCCESS -> TapGattQueue.TOOK
        TapGattQueue.BUSY -> TapGattQueue.BUSY
        else -> TapGattQueue.REFUSED
    }

    private fun queued(
        device: String,
        name: String,
        answer: GattAnswer,
        start: (Link, BluetoothGatt) -> Int,
        failed: (String) -> Unit,
        stall: Double = TapGattQueue.STALL,
        again: DoubleArray = TapGattQueue.BUSY_AGAIN,
        againOn: Int = TapGattQueue.BUSY,
    ) {
        val link = links[device]
        if (link == null) {
            clock.after(0.0) { failed("no link to that phone") }
            return
        }
        queued(link, name, answer, start, failed, stall, again, againOn)
    }

    private fun queued(
        link: Link,
        name: String,
        answer: GattAnswer,
        start: (Link, BluetoothGatt) -> Int,
        failed: (String) -> Unit,
        stall: Double = TapGattQueue.STALL,
        again: DoubleArray = TapGattQueue.BUSY_AGAIN,
        againOn: Int = TapGattQueue.BUSY,
    ) {
        link.queue.addCoded(
            name,
            answer,
            start = {
                val g = link.gatt
                if (g == null || !allowed()) {
                    TapGattQueue.REFUSED
                } else {
                    link.pace.busy()
                    start(link, g)
                }
            },
            // a link let go says nothing more ([TapCentral.disconnect])
            failed = { why -> if (link.live()) failed(why) },
            stall = stall,
            again = again,
            againOn = againOn,
        )
    }

    override fun discover(device: String) {
        // the services first (PERF-APP-10), tried once more when Android would not start it (REL-CONN-40); the MTU after them
        queued(
            device, "service discovery", GattAnswer.DISCOVERY,
            start = { _, g -> took(g.discoverServices()) },
            failed = { payer.servicesFound(device, null) },
            again = TapGattQueue.DISCOVERY_AGAIN,
            againOn = TapGattQueue.REFUSED,
        )
    }

    /** An MTU of [MTU] asked for; a phone that will not take the question is not waited for, and nothing is said of it. */
    private fun askMtu(link: Link) {
        queued(link, "an MTU of $MTU", GattAnswer.MTU, start = { _, g -> took(g.requestMtu(MTU)) }, failed = {}, stall = MTU_WAIT, again = DoubleArray(0))
    }

    override fun mtu(device: String): Int = links[device]?.mtu ?: MTU_DEFAULT

    override fun setNotify(device: String, service: UUID, door: UUID, on: Boolean) {
        queued(device, "notifications ${if (on) "on" else "off"}", GattAnswer.CCCD_WRITE, start = { link, g ->
            val ch = link.characteristic(service, door) ?: return@queued TapGattQueue.REFUSED
            val cccd = ch.getDescriptor(TapGatt.CCCD) ?: return@queued TapGattQueue.REFUSED
            if (!g.setCharacteristicNotification(ch, on)) return@queued TapGattQueue.REFUSED
            val value = if (on) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                wrote(g.writeDescriptor(cccd, value))
            } else {
                @Suppress("DEPRECATION")
                cccd.value = value
                @Suppress("DEPRECATION")
                took(g.writeDescriptor(cccd))
            }
        }, failed = { why -> payer.notifyState(device, door, why) })
    }

    override fun write(device: String, service: UUID, door: UUID, value: ByteArray) {
        val bytes = value.copyOf()
        queued(device, "a write of ${bytes.size} bytes", GattAnswer.WRITE, start = { link, g ->
            val ch = link.characteristic(service, door) ?: return@queued TapGattQueue.REFUSED
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // busy (201) is tried again, 50, 100 and 200 ms on, before the payment is failed (REL-CONN-40)
                wrote(g.writeCharacteristic(ch, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT))
            } else {
                ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION")
                ch.value = bytes
                @Suppress("DEPRECATION")
                took(g.writeCharacteristic(ch))
            }
        }, failed = { why -> payer.wrote(device, door, why) })
    }

    override fun read(device: String, service: UUID, door: UUID) {
        queued(device, "a read", GattAnswer.READ, start = { link, g ->
            val ch = link.characteristic(service, door) ?: return@queued TapGattQueue.REFUSED
            took(g.readCharacteristic(ch))
        }, failed = { payer.valueRead(device, door, null) })
    }

    override fun readRssi(device: String) {
        val link = links[device]
        if (link == null) {
            clock.after(0.0) { payer.rssi(device, 0, false) }
            return
        }
        // beside the queue: a reading slow to come back holds up no write (TapRssiRead)
        link.rssi.ask(
            start = {
                val g = link.gatt
                g != null && allowed() && g.readRemoteRssi()
            },
            failed = { if (link.live()) payer.rssi(device, 0, false) },
        )
    }

    override fun isConnected(device: String): Boolean = links[device]?.let { it.up && it.live() } == true

    override fun disconnect(device: String) {
        links[device]?.drop()
    }

    override fun close() {
        if (closed) return
        stopScan()
        for (l in links.values.toList()) l.drop()
        links.clear()
        devices.clear()
        closed = true
    }
}
