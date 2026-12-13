// tor-android says when Tor stops only through LocalBroadcastManager, deprecated but its API
@file:Suppress("DEPRECATION")

package io.islandbitcoin.foxy.tor

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import io.islandbitcoin.foxy.BuildConfig
import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.network.CaptiveHint
import io.islandbitcoin.foxy.network.NetworkKind
import io.islandbitcoin.foxy.network.OnionInbox
import io.islandbitcoin.foxy.network.OnionPost
import io.islandbitcoin.foxy.network.OnionServices
import io.islandbitcoin.foxy.network.Route
import io.islandbitcoin.foxy.network.RouteHttp
import io.islandbitcoin.foxy.network.TorRoute
import net.freehaven.tor.control.RawEventListener
import net.freehaven.tor.control.TorControlConnection
import org.torproject.jni.TorService
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tor in this process, as the rest of the app sees it: Route's [TorRoute], the
 * snapshot the page is told, and the calls the bridge and putting Foxy away
 * make. The logic is [TorMachine]'s; this file is Android's part of it:
 * tor-android's `TorService`, bound (never started, so never in the
 * foreground: audit finding 4), its jtorctl control link, and the main looper.
 *
 * Our wrapper is named Tor, not TorService, so it does not clash with
 * tor-android's.
 */
object Tor : TorRoute, OnionServices {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var machine: TorMachine? = null

    /** The page is told on every change (the bridge's _privacy push). Main thread. */
    @Volatile var onChange: (() -> Unit)? = null

    /** Tor took NEWNYM: the page lets its spare go (`_newCircuits`, iOS Build 34). Set by the page's host. Main thread. */
    @Volatile var newCircuits: (() -> Unit)? = null

    /** Whether the page's bridge has money out (its moneyInFlight), set by the page's host: a relaunch waits for it. */
    @Volatile var moneyOut: () -> Boolean = { false }

    override val isRunning: Boolean get() = machine?.isRunning == true
    override val socksPort: Int get() = machine?.socksPort ?: 0

    val transport: TorTransport get() = machine?.transport ?: TorTransport.DIRECT

    /** [TorMachine.daemonGeneration]: an onion address made under an older one is gone. */
    val daemonGeneration: Int get() = machine?.daemonGeneration ?: 0

    /** Off the network because Foxy was put away or its activity finished ([park]); [resumed] brings it back. */
    val parked: Boolean get() = machine?.parked == true

    /** Once per process, before the first start. `forced`: a debug build's transport for the exit test. */
    @Synchronized
    fun install(context: Context, release: Boolean, forced: TorTransport?) {
        if (machine != null) return
        val app = context.applicationContext
        NetworkKind.start(app)
        val dir = app.noBackupFilesDir
        val m = TorMachine(
            sched = MainScheduler(main),
            daemon = ServiceDaemon(app, main) { machine },
            transports = IPtProxyTransports(File(dir, "tor-pt"), logging = !release),
            memory = TransportMemory(File(dir, "foxy-tor-transport")),
            release = release,
            hasNetwork = { NetworkKind.hasNetwork },
            onEstablished = { Route.unprotected = false },
            onPortForgotten = { RouteHttp.forgetTorConnections() },
            // NEWNYM, and a move between networks: idle pooled connections go (evictAll closes idle ones only) (REL-CONN-23);
            // and the mints' quote sockets, which would stay on the retired circuits while the polls move: ended, each told
            // CLOSED, so the page's next pass opens it on a new circuit by its rule (iOS TorService, the instant-pay review, note 7)
            onNewCircuits = {
                RouteHttp.forgetTorConnections()
                io.islandbitcoin.foxy.network.MintPushes.shared.endAll()
            },
            onNewnym = { main.post { newCircuits?.invoke() } },
        )
        m.forced = forced
        if (forced != null) Log.line("[foxy] tor: the transport is forced to ${forced.wire} (debug)")
        m.onChange = { onChange?.invoke() }
        m.moneyOut = { moneyOut() }
        machine = m
        Route.tor = this
        // any host answering through the route: Tor carries, so the second stage of torRebuild is off for this return
        Route.onHostAnswered = { main.post { machine?.hostAnswered() } }
        // the Wi-Fi's sign-in flag changed without the kind of network changing: tell the page (the price pill's words)
        CaptiveHint.onChange = { on ->
            main.post {
                // signed in (validated): Tor may have given up behind the portal, and this is no network change
                if (CaptiveHint.retryAfter(on, NetworkKind.hasNetwork)) machine?.restart("the Wi-Fi was signed in")
                onChange?.invoke()
            }
        }
        NetworkKind.onChange = { kind ->
            main.post {
                machine?.networkWent(kind != "none")
                onChange?.invoke()
            }
        }
        // a move between networks with one on both sides: Wi-Fi to cellular, another network, a VPN on or off (REL-CONN-08)
        NetworkKind.onHandoff = { main.post { machine?.networkWent(true, handoff = true) } }
    }

    fun start() = main.post { machine?.start() }

    fun restart(reason: String) = main.post { machine?.restart(reason) }

    /** Foxy is put away: Tor off the network. `done` once it is, or 4 s passed. Main thread. */
    fun park(done: () -> Unit = {}) {
        val m = machine ?: return done()
        m.backgrounded(done)
    }

    /** Foxy is back after `awayS` seconds. Main thread. */
    fun resumed(awayS: Long) {
        machine?.resumed(awayS)
    }

    /**
     * `torRebuild` (FoxyBridge.swift `handleTorRebuild`): [TorMachine.silentAskings]
     * on the main looper, `done` there with its words; "no control link" with no Tor.
     */
    fun silentAskings(count: Int, moneyOut: Boolean, done: (String) -> Unit) {
        main.post { done(machine?.silentAskings(count, moneyOut) ?: TorReturn.Rebuild.Answer.NO_LINK.words) }
    }

    /** Tor is on its way up ([TorMachine.onItsWay]). Main thread. */
    val onItsWay: Boolean get() = machine?.onItsWay == true

    /** `then` on the main looper once Tor is up, or after `withinMs` ([TorMachine.whenUp]). Main thread. */
    fun whenUp(withinMs: Long, then: () -> Unit) {
        val m = machine ?: return then()
        m.whenUp(withinMs, then)
    }

    /** Close every circuit made for the SOCKS login `login` ([TorMachine.closeCircuits], iOS Build 34). Any thread. */
    fun closeCircuits(login: String) {
        main.post { machine?.closeCircuits(login) }
    }

    /** An onion address for the inbox ([TorMachine.addOnion]); `done` on the main looper. Any thread. */
    override fun add(target: String, done: (String?) -> Unit) {
        main.post {
            val m = machine ?: return@post done(null)
            m.addOnion(target, done)
        }
    }

    /** `DEL_ONION` ([TorMachine.removeOnion]). Any thread. */
    override fun remove(serviceId: String) {
        main.post { machine?.removeOnion(serviceId) }
    }

    /**
     * An onion descriptor's event (HS_DESC; TorService.swift `onionEvent`). This phone's own address uploaded tells its
     * inbox ([OnionInbox.published]); a payer's asking for one is said, in a Debug build only, while an onion payment is
     * being reached ([OnionPost.reachingSince]), with the milliseconds since that began: where an onion delivery's seconds
     * go (2026-11-26). Never the address, the directory or the relays, and in calm words. Main thread.
     */
    internal fun onionEvent(line: String) {
        TorReturn.onionUploaded(line)?.let { address ->
            OnionInbox.published(address)
            return
        }
        if (!BuildConfig.DEBUG) return
        val since = OnionPost.reachingSince ?: return
        val words = TorReturn.onionDescriptorWords(line, OnionPost.now() - since) ?: return
        Log.line("[foxy] tor onion: $words")
    }

    /**
     * An onion circuit's step ([TorReturn.onionCircuitWords]): a payer's while an onion payment is being reached, this
     * phone's own rendezvous for a payer whenever it comes. Debug builds only, as [onionEvent] (TorService.swift `onionCircuit`).
     */
    internal fun onionCircuit(e: TorReturn.Event) {
        if (!BuildConfig.DEBUG || !TorReturn.isOnionCircuit(e)) return
        val own = e.purpose == "HS_SERVICE_REND"
        val since = OnionPost.reachingSince
        if (!own && since == null) return
        val ms = if (own) null else since?.let { OnionPost.now() - it }
        TorReturn.onionCircuitWords(e, ms)?.let { Log.line("[foxy] tor onion: $it") }
    }

    /** What the page is told ([Snapshot]), as Tor and the network are now. */
    fun snapshot(): String {
        val m = machine
        return Snapshot.json(
            tor = m?.state ?: "none",
            progress = m?.progress ?: 0,
            everUp = m?.everUp ?: false,
            unprotected = Route.unprotected,
            transport = m?.transport ?: TorTransport.DIRECT,
            firstSetup = m?.firstSetup ?: false,
            vpn = NetworkKind.vpn,
            network = NetworkKind.network,
            captive = CaptiveHint.captive,
        )
    }

    private class MainScheduler(private val handler: Handler) : TorScheduler {
        override fun now(): Long = SystemClock.elapsedRealtime()
        override fun post(r: () -> Unit) {
            handler.post(r)
        }
        override fun after(ms: Long, r: () -> Unit): Cancel {
            val token = Any()
            handler.postAtTime({ r() }, token, SystemClock.uptimeMillis() + ms)
            return Cancel { handler.removeCallbacksAndMessages(token) }
        }
    }

    /**
     * tor-android's TorService, bound from the application context with
     * BIND_AUTO_CREATE and never started: it runs while Foxy's process does,
     * and never in the foreground. Its torrc is written before it is bound; the
     * directory seed is laid down then too.
     */
    private class ServiceDaemon(
        private val context: Context,
        private val main: Handler,
        private val machine: () -> TorMachine?,
    ) : TorDaemon {
        private val io: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "foxy-tor-setup") }
        @Volatile private var service: TorService? = null
        @Volatile private var ended = false
        private var connection: ServiceConnection? = null
        /** Which launch a broadcast or a callback belongs to, and when the new service may be bound (REL-CONN-06). */
        private val gate = DaemonGate(MainScheduler(main)).also { g -> g.bind = { gen -> bind(gen) } }
        private val generation: Int get() = gate.generation

        override val finished: Boolean get() = ended

        override fun hasRelayList(): Boolean {
            val dir = seedDir() ?: return false
            return listOf("cached-microdesc-consensus", "cached-consensus", "unverified-microdesc-consensus").any { File(dir, it).exists() }
        }

        /** tor-android's `--CacheDirectory`: `cacheDir/TorService`. */
        override fun seedDir(): File? = File(context.cacheDir, "TorService")

        init {
            val filter = IntentFilter().apply {
                addAction(TorService.ACTION_STATUS)
                addAction(TorService.ACTION_ERROR)
            }
            LocalBroadcastManager.getInstance(context).registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    if (intent.action == TorService.ACTION_ERROR) {
                        Log.line("[foxy] tor: tor-android reported an error (${intent.getStringExtra(Intent.EXTRA_TEXT)?.take(120)})")
                        return
                    }
                    val status = intent.getStringExtra(TorService.EXTRA_STATUS)
                    /* only the service this launch bound: an earlier one, unbound by a relaunch, says STOPPING and OFF as it
                     * goes, after the new one is bound, and those killed the fresh launch (REL-CONN-06, FOXY-MED-90) */
                    if (gate.status(status) && !ended) {
                        ended = true
                        machine()?.daemonFinished("tor-android said $status")
                    }
                }
            }, filter)
        }

        override fun launch(torrc: String) {
            val hadBound = connection != null
            connection?.let {
                try {
                    context.unbindService(it)
                } catch (_: IllegalArgumentException) {
                }
            }
            // a service still bound: the new one is bound once it has said OFF, or 2.5 s on (DaemonGate, REL-CONN-06)
            val gen = gate.launch(hadBound)
            connection = null
            service = null
            ended = false
            io.execute {
                val ok = try {
                    val file = TorService.getTorrc(context)
                    file.parentFile?.mkdirs()
                    file.writeText(torrc)
                    true
                } catch (e: Exception) {
                    Log.line("[foxy] tor: the torrc could not be written (${e.javaClass.simpleName})")
                    false
                }
                seedDir()?.let { dir ->
                    TorSeed.plant(dir, ::seedStream, BuildConfig.TOR_SEED_PLAIN_SHA256)
                }
                main.post {
                    if (gen != generation) return@post
                    if (!ok) {
                        ended = true
                        machine()?.daemonFinished("no torrc")
                        return@post
                    }
                    gate.torrcWritten(gen)
                }
            }
        }

        private fun seedStream(): java.io.InputStream? = try {
            context.assets.open(TorSeed.ASSET)
        } catch (e: java.io.IOException) {
            null
        }

        private fun bind(gen: Int) {
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    if (gen != generation) return
                    service = (binder as TorService.LocalBinder).service
                    waitForControl(gen, SystemClock.elapsedRealtime())
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    if (gen != generation) return
                    ended = true
                    machine()?.daemonFinished("the Tor service went away")
                }
            }
            connection = conn
            val bound = context.bindService(Intent(context, TorService::class.java), conn, Context.BIND_AUTO_CREATE)
            if (!bound) {
                ended = true
                machine()?.daemonFinished("the Tor service would not bind")
            }
        }

        /**
         * tor-android opens its control link once Tor has made the socket: looked for at once, then after 25, 50, 100 ms
         * and up to 250 ms apart (PERF-APP-07; it was every 250 ms), for 30 s.
         */
        private fun waitForControl(gen: Int, since: Long, attempt: Int = 0) {
            if (gen != generation || ended) return
            val link = service?.torControlConnection
            if (link != null) {
                gate.ownLink(gen)
                link.addRawEventListener(RawEventListener { keyword, data ->
                    if (data == null) return@RawEventListener
                    when (keyword) {
                        "STATUS_CLIENT" -> main.post { if (gen == generation) machine()?.statusEvent(data) }
                        // relay connections and circuits, for direct's patience and the stuck clock (REL-CONN-21)
                        "CIRC", "ORCONN" -> main.post {
                            if (gen != generation) return@post
                            machine()?.circuitEvent("$keyword $data")
                            // an onion circuit's step, for the onion delivery's diary (TorService.swift `onionCircuit`)
                            if (keyword == "CIRC") TorReturn.parse("$keyword $data")?.let { onionCircuit(it) }
                        }
                        // an onion's descriptor, made, asked for or found: its own few lines, never the circuit diary's
                        "HS_DESC" -> main.post { if (gen == generation) onionEvent("$keyword $data") }
                    }
                })
                machine()?.controlReady(JtorctlControl(link, MainScheduler(main), wedged = { c -> if (gen == generation) machine()?.controlWedged(c) }))
                return
            }
            if (SystemClock.elapsedRealtime() - since > 30_000) {
                machine()?.noControl("no control link 30s after Tor started")
                return
            }
            main.postDelayed({ waitForControl(gen, since, attempt + 1) }, TorReturn.pollDelayMs(attempt + 1, 250))
        }
    }
}

/**
 * jtorctl's blocking calls, made on one thread of their own and answered on
 * the scheduler (the main looper), with a deadline after which the answer is
 * empty (TorService.swift `control`). A reply that comes after the deadline is
 * not handed to `done`; [addOnion]'s is not dropped either, because with
 * Flags=Detach the service it made would stay published for the rest of the
 * daemon's life with nobody holding its id: it is ended with DEL_ONION.
 */
internal class JtorctlControl(
    private val link: TorControlConnection,
    private val sched: TorScheduler,
    private val worker: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "foxy-tor-control").apply { isDaemon = true } },
    /** A call still not back [WEDGED_AFTER_MS] past its deadline (audit 2026-11-23): the machine gives the link up. */
    private val wedged: (TorControl) -> Unit = {},
) : TorControl {
    @Volatile private var closed = false

    private fun <T> call(timeoutMs: Long, empty: T, done: (T) -> Unit, onLate: (T) -> Unit = {}, work: () -> T) {
        if (closed) return sched.post { done(empty) }
        val once = AtomicBoolean(false)
        val started = AtomicBoolean(false)
        val back = AtomicBoolean(false)
        val deadline = sched.after(timeoutMs) {
            if (once.compareAndSet(false, true)) done(empty)
            // jtorctl's reads have no timeout of their own: a call that never returns holds the one worker
            // (one still queued behind it is not the stuck one)
            sched.after(WEDGED_AFTER_MS) { if (started.get() && !back.get() && !closed) wedged(this) }
        }
        try {
            worker.execute {
                started.set(true)
                val result = try {
                    work()
                } catch (e: Exception) {
                    empty
                }
                back.set(true)
                sched.post {
                    if (once.compareAndSet(false, true)) {
                        deadline.cancel()
                        done(result)
                    } else {
                        onLate(result)
                    }
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            // closed between the check and the call
            deadline.cancel()
            if (once.compareAndSet(false, true)) sched.post { done(empty) }
        }
    }

    /** A relaunch or a finished daemon: the worker (and a call stuck in it) is let go. */
    override fun close() {
        closed = true
        (worker as? ExecutorService)?.shutdownNow()
    }

    companion object {
        const val WEDGED_AFTER_MS = 5_000L
    }

    override fun setConf(settings: List<Pair<String, String>>, timeoutMs: Long, done: (Boolean, String) -> Unit) {
        call(timeoutMs, false to "no answer", { (ok, m) -> done(ok, m) }) {
            try {
                link.setConf(settings.map { (k, v) -> "$k $v" })
                true to "OK"
            } catch (e: java.io.IOException) {
                false to (e.message ?: e.javaClass.simpleName)
            }
        }
    }

    override fun getInfo(key: String, timeoutMs: Long, done: (String?) -> Unit) {
        call<String?>(timeoutMs, null, done) { link.getInfo(key) }
    }

    override fun extendCircuit(timeoutMs: Long, done: (Boolean) -> Unit) {
        call(timeoutMs, false, done) {
            link.extendCircuit("0", "")
            true
        }
    }

    /* jtorctl writes `ADD_ONION NEW:ED25519-V3 Flags=DiscardPK,Detach Port=80,<target>`
     * and reads ServiceID into "onionAddress"; an error reply throws, which answers null.
     * A service made after the deadline was already answered as none: it is removed at once. */
    override fun addOnion(target: String, timeoutMs: Long, done: (String?) -> Unit) {
        call<String?>(timeoutMs, null, done, onLate = { id ->
            if (id != null) {
                Log.line("[foxy] tor: an onion address came after its deadline; removed")
                delOnion(id)
            }
        }) {
            link.addOnion(TorOnion.KEY, mapOf(80 to target), TorOnion.FLAGS)["onionAddress"]
        }
    }

    override fun delOnion(serviceId: String) {
        call(10_000, Unit, {}) { link.delOnion(serviceId) }
    }

    /* jtorctl writes `SETEVENTS STATUS_CLIENT CIRC ORCONN HS_DESC` and throws on anything but 250, which answers false.
     * STATUS_CLIENT is kept: tor-android's own listener and the machine read it (REL-CONN-21). HS_DESC: an onion's
     * descriptor uploaded, asked for or found (TorService.swift `watchCircuits`, build 4), which tells an inbox its address
     * is published. Android asks these on every control link (TorMachine `controlReady`), so no link goes without them,
     * which is what iOS's `watchOnions` adds for a first launch's link. */
    override fun watchCircuits(timeoutMs: Long, done: (Boolean) -> Unit) {
        call(timeoutMs, false, done) {
            link.setEvents(listOf("STATUS_CLIENT", "CIRC", "ORCONN", "HS_DESC"))
            true
        }
    }

    /* jtorctl throws on an error reply: Tor answered (no such address), which ends it too; only no answer, or a link that
     * failed, is false (REL-CONN-31). */
    override fun delOnionAnswered(serviceId: String, timeoutMs: Long, done: (Boolean) -> Unit) {
        call(timeoutMs, false, done) {
            try {
                link.delOnion(serviceId)
                true
            } catch (e: net.freehaven.tor.control.TorControlError) {
                true
            }
        }
    }

    /* jtorctl writes `CLOSECIRCUIT <id>` and throws on anything but 250, which answers false. */
    override fun closeCircuit(id: String, timeoutMs: Long, done: (Boolean) -> Unit) {
        call(timeoutMs, false, done) {
            link.closeCircuit(id, false)
            true
        }
    }

    /* jtorctl writes `SIGNAL <name>` and throws on anything but 250, which answers false. */
    override fun signal(name: String, timeoutMs: Long, done: (Boolean) -> Unit) {
        call(timeoutMs, false, done) {
            link.signal(name)
            true
        }
    }
}
