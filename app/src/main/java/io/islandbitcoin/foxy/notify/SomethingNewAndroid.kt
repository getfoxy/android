package io.islandbitcoin.foxy.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.islandbitcoin.foxy.BuildConfig
import io.islandbitcoin.foxy.FoxyApplication
import io.islandbitcoin.foxy.FoxyLang
import io.islandbitcoin.foxy.MainActivity
import io.islandbitcoin.foxy.R
import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.network.Route
import io.islandbitcoin.foxy.network.RouteSocket
import io.islandbitcoin.foxy.nostr.NostrInbox
import io.islandbitcoin.foxy.tor.Tor
import java.io.File

/**
 * SOMETHING NEW's Android half (the keeper's D1 to D4, 2026-12-11): the switch in SharedPreferences, the kept file in
 * noBackupFilesDir, the system's notifications (its own channel, "You have something new in Foxy", no amount, tapping
 * opens Foxy), and JobScheduler's periodic job, about every six hours, only with a network, kept across a reboot only
 * while the switch is on (it is cancelled when the switch goes off). Battery optimisation is never asked about (D4): the
 * job runs when Android lets it.
 */
object SomethingNewAndroid {
    /** The job's id: one job, Foxy's only. */
    const val JOB_ID = 3401

    /** About every six hours; JobScheduler picks the moment in the last hour of each period (and later still under Doze). */
    const val PERIOD_MS = 6 * 60 * 60 * 1000L
    const val FLEX_MS = 60 * 60 * 1000L

    const val CHANNEL = "something_new"
    const val NOTIFICATION_ID = 3402
    const val PREFS = "foxy-new"
    const val ON_KEY = "foxy.new.on"

    /** The page's activity asks the system's question (MainActivity's POST_NOTIFICATIONS launcher), set by its WebHost. Main thread. */
    @Volatile var asker: (((Boolean) -> Unit) -> Unit)? = null

    @Volatile private var app: Context? = null

    /** Once per process (FoxyApplication), before any page asks. Cheap: nothing is read here. */
    fun install(context: Context) {
        val a = context.applicationContext
        app = a
        val prefs by lazy { a.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
        SomethingNew.store = object : SomethingNew.Store {
            override var on: Boolean
                get() = prefs.getBoolean(ON_KEY, false)
                set(v) {
                    prefs.edit().putBoolean(ON_KEY, v).apply()
                }
        }
        SomethingNew.kept = SomethingNewRules.KeptFile(File(File(a.noBackupFilesDir, "SomethingNew"), "kept.json"))
        SomethingNew.center = Center(a)
        SomethingNew.jobs = Jobs(a)
        SomethingNew.inFront = { !backgroundNow(a) }
    }

    /**
     * Off the main thread, at launch: the job is there while the switch is on (a data clear or a restore removes it), and
     * gone while it is off. Reads the switch (its file's first read) and asks JobScheduler: kept off the launch's path.
     */
    fun settleJob() {
        val a = app ?: return
        Thread({
            try {
                val scheduler = a.getSystemService(JobScheduler::class.java) ?: return@Thread
                val pending = scheduler.getPendingJob(JOB_ID) != null
                when {
                    SomethingNew.enabled && !pending -> Jobs(a).schedule()
                    !SomethingNew.enabled && pending -> Jobs(a).cancel()
                }
            } catch (e: RuntimeException) {
                Log.line("[foxy] something new: the job could not be looked at (${e.javaClass.simpleName})")
            }
        }, "foxy-new-job").apply { isDaemon = true }.start()
    }

    private class Center(private val context: Context) : SomethingNew.Center {
        private val main = Handler(Looper.getMainLooper())

        override fun status(): SomethingNew.Center.Status {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return SomethingNew.Center.Status.DENIED
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                // Android asks, or (refused twice, or in Settings) answers no at once without asking: as iOS's .notDetermined and .denied
                return SomethingNew.Center.Status.NOT_DETERMINED
            }
            if (!manager.areNotificationsEnabled()) return SomethingNew.Center.Status.DENIED
            val channel = manager.getNotificationChannel(CHANNEL)
            if (channel != null && channel.importance == NotificationManager.IMPORTANCE_NONE) return SomethingNew.Center.Status.DENIED
            return SomethingNew.Center.Status.AUTHORIZED
        }

        override fun request(done: (Boolean) -> Unit) {
            val ask = asker
            if (ask == null) {
                main.post { done(false) }
                return
            }
            ask { granted -> main.post { done(granted && status() == SomethingNew.Center.Status.AUTHORIZED) } }
        }

        override fun post() {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (!manager.areNotificationsEnabled()) {
                Log.line("[foxy] something new: not shown; Android has not allowed Foxy's notifications")
                return
            }
            val localized = FoxyLang.localizedContext(context)
            val channel = NotificationChannel(CHANNEL, localized.getString(R.string.notify_channel_new), NotificationManager.IMPORTANCE_DEFAULT)
            channel.lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            channel.setShowBadge(false)
            manager.createNotificationChannel(channel)
            val title = FoxyLang.string(context, R.string.app_name)
            val text = FoxyLang.localizeNotification(context, SomethingNew.BODY)
            // tapping opens Foxy as its icon does: the page that is up, or a new one
            val open = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val tap = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val colour = context.getColor(R.color.accent)
            val public = Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notify).setColor(colour).setContentTitle(title).build()
            val n = Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setColor(colour)
                .setContentTitle(title)
                .setContentText(text)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(public)
                .setContentIntent(tap)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_STATUS)
                .build()
            try {
                // one at a time: a new one replaces the last
                manager.notify(NOTIFICATION_ID, n)
            } catch (e: SecurityException) {
                Log.line("[foxy] something new: not shown (${e.javaClass.simpleName})")
            }
        }

        override fun removeDelivered() {
            context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }
    }

    private class Jobs(private val context: Context) : SomethingNew.Jobs {
        override fun schedule() {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, SomethingNewJob::class.java))
                .setPeriodic(PERIOD_MS, FLEX_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                // across a reboot, only while the switch is on: turning it off cancels the job
                .setPersisted(true)
                .build()
            val r = try { scheduler.schedule(job) } catch (e: RuntimeException) { JobScheduler.RESULT_FAILURE }
            Log.line("[foxy] something new: the job " + if (r == JobScheduler.RESULT_SUCCESS) "is scheduled" else "could not be scheduled")
        }

        override fun cancel() {
            context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
        }
    }

    /** Foxy is in the background for SOMETHING NEW's run (audit L4): no activity started (Foreground), no screen-lock confirmation of its own up. */
    fun backgroundNow(context: Context): Boolean =
        FoxyApplication.foreground.background((context.applicationContext as? FoxyApplication)?.services?.auth?.confirming == true)

    /** What the run needs of this phone (SomethingNewWake.Env). Main thread. */
    internal class PhoneEnv(private val context: Context) : SomethingNewWake.Env {
        private val main = Handler(Looper.getMainLooper())

        override fun now(): Long = SystemClock.elapsedRealtime()

        override fun after(ms: Long, r: () -> Unit) {
            main.postDelayed({ r() }, ms)
        }

        /* no activity started (a paused one under a dialog is still on screen, review M1), and not Foxy's own screen-lock
         * confirmation over it (API 28-29: Settings' activity stops Foxy's and nothing is put away, PutAway `ownPrompt`) */
        override val background: Boolean get() = backgroundNow(context)

        override val moneyOut: Boolean get() = (MainActivity.live?.host?.moneyInFlight ?: 0) > 0

        override fun bringUpTor(withinMs: Long, done: (Boolean) -> Unit) {
            // a process started cold for the job: Tor installed here, as the activity would (the activity's install is then a no-op)
            Tor.install(context, release = !BuildConfig.DEBUG, forced = null)
            if (Tor.parked) Tor.resumed(3600) else if (!Tor.isRunning) Tor.start()
            /* after the start, which Tor.start posts to the main looper: asked before it, a Tor not yet on its way answered at
             * once, and the start that came after was never parked (seen on the emulator, a process started cold for the job) */
            main.post { Tor.whenUp(withinMs) { done(Tor.isRunning) } }
        }

        override fun openDoor() = Route.openDoor()

        override fun park(done: () -> Unit) {
            Route.shutDoor()
            Tor.park(done)
        }

        /* Only a page that is there already, its activity alive (stopped, in the background); never a WebView made for the
         * run (D2) */
        override fun page(): SomethingNewWake.Page? = MainActivity.live?.host?.newPage()

        override fun peekRelay(): String? = NostrInbox.LISTEN_RELAYS.randomOrNull()

        override fun peek(): NewPeek = NewPeek({ url, circuit, listener -> RouteSocket.start(url, circuit, listener) },
            { r -> main.post(r) }, { ms, r -> main.postDelayed({ r() }, ms) })

        override fun day(): Int = (System.currentTimeMillis() / 86_400_000L).toInt()

        override fun log(line: String) = Log.line(line)
    }
}

/**
 * JobScheduler's periodic job (D1): SOMETHING NEW's run, on the main thread, only while no activity of Foxy's is started
 * (audit L4); in front, Foxy is doing all of it already. onStopJob (Android took the time back) ends the run at once, Tor
 * parked as at its deadline (iOS's expiration handler, audit review R4); the job is told it is over (jobFinished) only once
 * Tor has parked, at most 1.5 s on (outside audit #3 AND-H6).
 */
class SomethingNewJob : JobService() {
    private val main = Handler(Looper.getMainLooper())

    override fun onStartJob(params: JobParameters): Boolean {
        main.post {
            if (!SomethingNewAndroid.backgroundNow(applicationContext)) {
                Log.line("[foxy] something new: the job came with Foxy in front; nothing to do")
                return@post jobFinished(params, false)
            }
            SomethingNewWake.wake("job", SomethingNewAndroid.PhoneEnv(applicationContext)) { jobFinished(params, false) }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        /* (outside audit #3 AND-H6) at once, here (onStopJob is called on the main thread): Tor's park starts before this
         * answers, not after Android has taken the time back */
        SomethingNewWake.endRun?.invoke()
        return false
    }
}
