package io.islandbitcoin.foxy.debug

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import io.islandbitcoin.foxy.BuildConfig
import io.islandbitcoin.foxy.FoxyApplication
import io.islandbitcoin.foxy.network.NetworkKind
import io.islandbitcoin.foxy.network.OnionPost
import io.islandbitcoin.foxy.tor.Tor
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService

/**
 * Android's app-side wiring for [Diagnostics] (port of iOS Foxy/Debug/DiagnosticsApp.swift at a7753ee3):
 * platform `"android"`, persisted under `noBackupFilesDir/foxy-beta`, Tor-only transport via [OnionPost],
 * scheduled foreground/route-open tries, and background flush.
 */
object DiagnosticsApp {
    /** Every build keeps and sends diagnostics after the one-time notice (keeper D5 override). */
    const val KEEPS_REPORTS = true

    const val AFTER_WAKE_MS = 20_000L
    const val PREPARE_AHEAD_MS = 12_000L
    const val AFTER_BUSY_MS = 20_000L
    const val MOST_POSTPONED = 6

    val flushQueue: ScheduledExecutorService by lazy {
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "foxy-diagnostics").apply { isDaemon = true } }
    }

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val sessionLock = Any()
    private var sessionStartMs: Long = System.currentTimeMillis()

    @Volatile private var instance: Diagnostics? = null
    private var wakeTry: Runnable? = null
    private var prepareTry: Runnable? = null

    /** Optional hook telling whether Foxy is busy (money out over Tor or card sheet up). */
    @Volatile var busy: () -> Boolean = { Tor.moneyOut() }

    val shared: Diagnostics? get() = instance

    fun newSession() = synchronized(sessionLock) {
        sessionStartMs = System.currentTimeMillis()
    }

    fun sessionBeganMs(): Long = synchronized(sessionLock) { sessionStartMs }

    /** Major Android OS version (1..2 digits) carried in the wire key `"ios"` per collector schema. */
    fun androidMajorVersion(): String {
        val raw = (Build.VERSION.RELEASE ?: "").substringBefore('.').trim()
        return DiagnosticsSchema.iosField(raw)
    }

    /** `"simulator"` on Android emulator, else `"other"` (strictly matches collector schema). */
    fun modelIdentifier(): String {
        val fp = Build.FINGERPRINT ?: ""
        val model = Build.MODEL ?: ""
        val product = Build.PRODUCT ?: ""
        val isEmu = fp.startsWith("generic") || fp.startsWith("unknown") ||
            model.contains("Emulator", ignoreCase = true) ||
            model.contains("Android SDK built for", ignoreCase = true) ||
            product.contains("sdk_gphone", ignoreCase = true) ||
            product.contains("emulator", ignoreCase = true)
        return if (isEmu) "simulator" else "other"
    }

    fun outcomeFor(result: OnionPost.Result): Diagnostics.Outcome = when (result) {
        is OnionPost.Result.Done -> when {
            result.status in 200..204 -> Diagnostics.Outcome.TOOK
            result.status == 400 -> Diagnostics.Outcome.REFUSED
            else -> Diagnostics.Outcome.REFUSED_OTHER
        }
        is OnionPost.Result.Failed -> when (result.failure) {
            OnionPost.Failure.Broken, OnionPost.Failure.AnswerLost -> Diagnostics.Outcome.ANSWER_LOST
            else -> Diagnostics.Outcome.UNREACHABLE
        }
    }

    fun install(context: Context) {
        if (instance != null) return
        val app = context.applicationContext
        newSession()
        val env = Diagnostics.Env(
            enabled = KEEPS_REPORTS,
            build = BuildConfig.VERSION_CODE.toString(),
            ios = androidMajorVersion(),
            phone = modelIdentifier(),
            network = { NetworkKind.network },
            torUp = { Tor.isRunning },
            heat = {
                val power = app.getSystemService(PowerManager::class.java)
                ProblemFacts.heatWord(if (power != null && Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else 0)
            },
            gen = { if (NetworkKind.network == "cellular") "unknown" else null },
            lowData = {
                val cm = app.getSystemService(ConnectivityManager::class.java)
                cm?.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
            },
            sessionBeganMs = ::sessionBeganMs,
            platform = "android",
        )
        val diag = Diagnostics(
            dir = File(app.noBackupFilesDir, "foxy-beta"),
            env = env,
            transport = Diagnostics.Transport { url, body, circuit, timeoutMs, done ->
                main.post {
                    val answerMs = maxOf(4_000L, timeoutMs / 4)
                    val connectMs = maxOf(4_000L, timeoutMs - answerMs)
                    OnionPost.send(url, body, circuit, connectMs, answerMs = answerMs) { result ->
                        flushQueue.execute { done(outcomeFor(result)) }
                    }
                }
            },
        )
        instance = diag
        flushQueue.execute { diag.warm() }
    }

    fun onForeground() {
        newSession()
        val diag = instance ?: return
        flushQueue.execute { diag.newStretch() }
        schedule(AFTER_WAKE_MS, 0)
    }

    fun onRouteOpened() {
        if (FoxyApplication.foreground.started > 0) {
            schedule(AFTER_WAKE_MS, 0)
        }
    }

    fun onBackground() {
        cancelScheduled()
        OnionSpacing.shared.betaPlanned(null)
        val diag = instance ?: return
        if (OnionSpacing.shared.betaWait() > 0.0) return
        flushQueue.execute {
            diag.newStretch()
            if (diag.wantsBackgroundSend()) {
                diag.flushInBackground(Diagnostics.BACKGROUND_GIVE_UP_MS) {}
            }
        }
    }

    private fun cancelScheduled() {
        wakeTry?.let { main.removeCallbacks(it) }
        prepareTry?.let { main.removeCallbacks(it) }
        wakeTry = null
        prepareTry = null
    }

    private fun schedule(afterMs: Long, postponed: Int) {
        val diag = instance ?: return
        cancelScheduled()
        val plannedAt = System.currentTimeMillis() + afterMs
        val ready = Runnable {
            prepareTry = null
            if (FoxyApplication.foreground.started == 0 || busy()) return@Runnable
            flushQueue.execute { diag.prepare() }
        }
        lateinit var work: Runnable
        work = Runnable {
            wakeTry = null
            val apart = OnionSpacing.shared.betaWait()
            if (apart > 0.0) {
                schedule((apart * 1000).toLong(), postponed)
                return@Runnable
            }
            if (FoxyApplication.foreground.started == 0) {
                OnionSpacing.shared.betaPlanned(null)
                return@Runnable
            }
            if (busy()) {
                if (postponed < MOST_POSTPONED) schedule(AFTER_BUSY_MS, postponed + 1)
                else OnionSpacing.shared.betaPlanned(null)
                return@Runnable
            }
            flushQueue.execute {
                diag.flushIfDue {
                    main.post { OnionSpacing.shared.betaPlanned(null) }
                }
            }
        }
        prepareTry = ready
        wakeTry = work
        OnionSpacing.shared.betaPlanned(null)
        flushQueue.execute {
            val wanted = diag.frontTryWanted()
            if (wanted) main.post { if (wakeTry === work) OnionSpacing.shared.betaPlanned(plannedAt) }
        }
        main.postDelayed(ready, maxOf(0L, afterMs - PREPARE_AHEAD_MS))
        main.postDelayed(work, afterMs)
    }

    fun note(
        step: String,
        ms: Int,
        outcome: String,
        code: String? = null,
        mint: String? = null,
        counts: Map<String, Int>? = null,
    ) {
        val diag = instance ?: return
        val given = LinkedHashMap<String, Any?>()
        given["step"] = step
        given["ms"] = ms
        given["outcome"] = outcome
        code?.let { given["code"] = it }
        mint?.let { given["mint"] = it }
        counts?.let { given["counts"] = it }
        flushQueue.execute { diag.record(given) }
    }
}
