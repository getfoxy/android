package io.islandbitcoin.foxy.web

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.provider.Settings
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.format.DateFormat
import android.view.OrientationEventListener
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.islandbitcoin.foxy.BuildConfig
import io.islandbitcoin.foxy.FoxyServices
import io.islandbitcoin.foxy.bridge.FoxyBridge
import io.islandbitcoin.foxy.bridge.PageHost
import io.islandbitcoin.foxy.bridge.PlatformRules
import io.islandbitcoin.foxy.bridge.Prompt
import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.flashcard.CardLink
import io.islandbitcoin.foxy.flashcard.CardMain
import io.islandbitcoin.foxy.flashcard.CardSheetView
import io.islandbitcoin.foxy.flashcard.CardSim
import io.islandbitcoin.foxy.flashcard.NfcCardLink
import io.islandbitcoin.foxy.flashcard.ReaderModeRadio
import io.islandbitcoin.foxy.notify.Notifier
import io.islandbitcoin.foxy.scanner.LivePreview
import io.islandbitcoin.foxy.scanner.ScannerActivity
import io.islandbitcoin.foxy.seed.SeedScreenHost
import io.islandbitcoin.foxy.tap.AndroidTapBluetooth
import io.islandbitcoin.foxy.tap.ShakeDetector
import io.islandbitcoin.foxy.tap.TapBluetooth
import io.islandbitcoin.foxy.tap.TurnDetector
import io.islandbitcoin.foxy.tor.Tor
import io.islandbitcoin.foxy.webstore.NativeStore
import io.islandbitcoin.foxy.webstore.PageLoads
import io.islandbitcoin.foxy.webstore.SqliteDisk
import io.islandbitcoin.foxy.webstore.StoreHost
import io.islandbitcoin.foxy.webstore.StoreLaunch
import io.islandbitcoin.foxy.webstore.StoreLink
import io.islandbitcoin.foxy.webstore.StoreStages
import io.islandbitcoin.foxy.webstore.StoreStop
import java.io.ByteArrayInputStream

/**
 * The WebView around core/web (Foxy/FoxyWebView.swift), with four walls between
 * the page and the network (docs/ROUTE.md §4, S8):
 *
 * 1. only the asset loader answers: `shouldInterceptRequest` serves
 *    `https://appassets.androidplatform.net/assets/web/…` from the APK and a
 *    403 with an empty body for every other URL, never null;
 * 2. `setBlockNetworkLoads(true)`;
 * 3. a dead-end proxy, 127.0.0.1:9 with no direct fallback and no implicit
 *    loopback bypass, for whatever the engine starts that is never intercepted;
 * 4. no navigation, no new windows, no WebRTC, no file or content access, no
 *    geolocation, no permissions, Safe Browsing and metrics off.
 *
 * In P1 the app had no INTERNET permission at all; P2 adds it for Tor and
 * Route, and the four walls are what keeps the page off it (NetBlockTest runs
 * with INTERNET granted).
 *
 * The native store (webstore/StoreHost) wakes only for a page that asks for
 * it (BuildConfig.PAGE_ASKS_STORE, decided at build time from the page's own
 * index.html), and only in a build that wakes it (StoreHost.WAKES). The pinned
 * page asks; this build does not wake it, so nothing here differs from a page
 * that does not ask: no check page, no `.store.js` (the loader answers it 404),
 * no thread, no file.
 */
@SuppressLint("SetJavaScriptEnabled")
class WebHost(
    private val activity: ComponentActivity,
    private val services: FoxyServices,
    private val container: ViewGroup,
    private val onCovered: () -> Unit,
    private val permissions: Permissions = Permissions.NONE,
) : PageHost, PutAway.Page {
    /**
     * The runtime permissions the doors ask, through MainActivity's launchers
     * (registered in onCreate: a launcher cannot be registered after STARTED).
     */
    interface Permissions {
        /** CAMERA, asked if not granted; `done(true)` granted, `done(false)` refused, `done(null)` unanswered (QuestionLeft). */
        fun camera(done: (Boolean?) -> Unit)

        /** POST_NOTIFICATIONS (API 33+), asked if not granted; `done(granted)`. */
        fun notifications(done: (Boolean) -> Unit)

        /**
         * Tap to pay's permissions ([io.islandbitcoin.foxy.tap.BluetoothAnswer]: the receiver's
         * BLUETOOTH_ADVERTISE and BLUETOOTH_CONNECT and the payer's BLUETOOTH_SCAN, API 31+; nothing
         * for the payer on API 28-30, where it does not run), asked together; `done(true)` granted,
         * `done(false)` refused, `done(null)` when nobody answered (the request was cancelled or interrupted).
         */
        fun bluetooth(permissions: List<String>, done: (Boolean?) -> Unit)

        /**
         * The system's "save as" screen (ACTION_CREATE_DOCUMENT, text/plain) offering `name`:
         * `done(uri)` with the document the person made, or `done(null)` when they made none.
         * False, with `done` never called, when there is nothing to show it from.
         */
        fun createDocument(name: String, done: (Uri?) -> Unit): Boolean = false

        companion object {
            val NONE = object : Permissions {
                override fun camera(done: (Boolean?) -> Unit) = done(false)
                override fun notifications(done: (Boolean) -> Unit) = done(false)
                override fun bluetooth(permissions: List<String>, done: (Boolean?) -> Unit) = done(null)
            }
        }
    }

    companion object {
        const val DOMAIN = "appassets.androidplatform.net"
        const val PAGE_URL = "https://$DOMAIN/assets/web/index.html"
        private const val SERVED_PREFIX = "/assets/web/"
        val ALLOWED_ORIGINS = setOf(FoxyBridge.ORIGIN)

        /** Debug builds only: card sessions go to the card simulator (SimCardLink) even on a phone with NFC. */
        const val CARD_SIM = "FoxyCardSim"

        /** The native store's launch notes (StoreLaunch.Notes): only ever made for a page that asks for the store. */
        const val STORE_NOTES = "foxy.store"

        /** What a reply or push for a page that is gone leaves in the field log, instead of reaching a WebView. */
        const val DROPPED_LINE = "[foxy] webview: a script for a page that is gone was dropped"

        /** The WebView features P1 cannot run without. */
        val REQUIRED_FEATURES = listOf(
            WebViewFeature.WEB_MESSAGE_LISTENER,
            WebViewFeature.DOCUMENT_START_SCRIPT,
            // the dead-end proxy is a required wall (ROUTE.md §4), not one to do without
            WebViewFeature.PROXY_OVERRIDE,
        )

        /** Whether a URL is one the loader may answer: the asset origin, the page's folder, nothing else. */
        fun serves(url: Uri): Boolean =
            url.scheme == "https" && url.host == DOMAIN && url.port == -1 &&
                (url.path ?: "").startsWith(SERVED_PREFIX) && !(url.path ?: "").contains("..")

        /**
         * The page's text zoom, whatever the phone's font size (ENG-661).
         * Android's WebView scales page text by the system font scale
         * (`textZoom` starts at fontScale × 100, 130 at 1.3); WKWebView does
         * not apply Dynamic Type to the page, so the pinned page's fixed-size
         * buttons were only ever laid out at 100 % and overflow at 130 %.
         * The accessibility cost is the same as on iOS (docs/ANDROID-MAPPING.md).
         */
        const val PAGE_TEXT_ZOOM = 100

        /**
         * Whether a request is a frame's document, which Foxy's page never asks for (Scripts.noFrames): a request that is
         * not the main frame's, for a page (a path ending in .html, .htm, .xhtml or /), or asked for as a document is asked
         * for (an Accept that starts text/html, which an image, a script, a style or a fetch never sends). Refused before
         * the loader is asked, the native stand-in for iOS's decidePolicyFor cancelling every frame's navigation: a frame
         * that loads Foxy's own page would run its scripts in a window the page can read. `about:blank`, `srcdoc`, `data:`
         * and `blob:` frames ask nothing here; the page policy (frame-src 'none') and noFrames are what stop those.
         */
        fun framesDocument(isForMainFrame: Boolean, path: String?, accept: String?): Boolean {
            if (isForMainFrame) return false
            val p = (path ?: "").lowercase()
            if (p.endsWith("/") || p.endsWith(".html") || p.endsWith(".htm") || p.endsWith(".xhtml")) return true
            return (accept ?: "").trimStart().lowercase().startsWith("text/html")
        }

        fun refusal(): WebResourceResponse =
            WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))

        /** What the store's own two paths are answered with: from memory, never cached, never sniffed. */
        fun storeAnswer(type: String, body: ByteArray): WebResourceResponse =
            WebResourceResponse(type, "utf-8", 200, "OK", mapOf("X-Content-Type-Options" to "nosniff", "Cache-Control" to "no-store"), ByteArrayInputStream(body))

        /** Parses a single HTTP byte range (`bytes=start-end` or `bytes=start-`) against `totalLength`. */
        fun parseByteRange(header: String, totalLength: Long): Pair<Long, Long>? {
            if (totalLength <= 0 || !header.startsWith("bytes=")) return null
            val spec = header.removePrefix("bytes=").substringBefore(',').trim()
            val dash = spec.indexOf('-')
            if (dash < 0) return null
            val startStr = spec.substring(0, dash).trim()
            val endStr = spec.substring(dash + 1).trim()
            return if (startStr.isEmpty()) {
                val suffix = endStr.toLongOrNull() ?: return null
                if (suffix <= 0) return null
                maxOf(0L, totalLength - suffix) to (totalLength - 1)
            } else {
                val start = startStr.toLongOrNull() ?: return null
                val end = if (endStr.isEmpty()) totalLength - 1 else (endStr.toLongOrNull() ?: return null)
                if (start < 0 || start >= totalLength || end < start) return null
                start to minOf(end, totalLength - 1)
            }
        }

        /** Skips exactly [count] bytes from [stream], returning true if all bytes were skipped. */
        internal fun skipFully(stream: java.io.InputStream, count: Long): Boolean {
            var left = count
            val scratch = ByteArray(8192)
            while (left > 0) {
                val skipped = stream.skip(left)
                if (skipped > 0) {
                    left -= skipped
                    continue
                }
                val read = stream.read(scratch, 0, minOf(scratch.size.toLong(), left).toInt())
                if (read < 0) return false
                left -= read
            }
            return true
        }
    }

    /** Wraps [source] so at most [remaining] bytes can be read from it. */
    internal class BoundedInputStream(
        private val source: java.io.InputStream,
        private var remaining: Long,
    ) : java.io.InputStream() {
        override fun read(): Int {
            if (remaining <= 0) return -1
            val b = source.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val want = minOf(len.toLong(), remaining).toInt()
            val n = source.read(b, off, want)
            if (n > 0) remaining -= n
            return n
        }

        override fun close() = source.close()
    }

    /** Serves an APK asset with HTTP 206 Partial Content for `<video>` Range requests (e.g. `img/foxy-tap-demo.mp4`). */
    private fun serveAssetRange(path: String, rangeHeader: String): WebResourceResponse? {
        val assetPath = path.removePrefix("/assets/")
        if (assetPath.isEmpty() || assetPath.contains("..")) return null
        return try {
            val total = try {
                activity.assets.openFd(assetPath).use { it.length }
            } catch (_: Exception) {
                activity.assets.open(assetPath).use { s ->
                    val buf = ByteArray(8192)
                    var sum = 0L
                    while (true) {
                        val n = s.read(buf)
                        if (n < 0) break
                        sum += n
                    }
                    sum
                }
            }
            val (start, end) = parseByteRange(rangeHeader, total) ?: return null
            val sliceLen = end - start + 1
            val stream = activity.assets.open(assetPath)
            if (!skipFully(stream, start)) {
                stream.close()
                return null
            }
            val bounded = BoundedInputStream(stream, sliceLen)
            val headers = mapOf(
                "Accept-Ranges" to "bytes",
                "Content-Range" to "bytes $start-$end/$total",
                "Content-Length" to sliceLen.toString(),
            )
            WebResourceResponse("video/mp4", null, 206, "Partial Content", headers, bounded)
        } catch (_: Exception) {
            null
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val loader = WebViewAssetLoader.Builder()
        .setDomain(DOMAIN)
        .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(activity))
        .build()

    var webView: WebView? = null
        private set
    var bridge: FoxyBridge? = null
        private set
    @Volatile private var destroyed = false

    /** Whether the proxy wall is up: the page is not loaded until it is. */
    private var proxyReady = false
    private var pageLoaded = false
    private var pageFinished = false

    /** The camera pane over the page (P3); made with the WebView. */
    var live: LivePreview? = null
        private set

    /** The share sheet is up: a second share is refused until Foxy is in front again. */
    private var sharing = false

    /** A text export's "save as" screen is up (exportText): one at a time. */
    private var exporting = false

    /**
     * ENG-668: the page finished loading, its process ended, and reader mode went off
     * at a card session's end (PageHooks). MainActivity passes them to its
     * CardTapDelivery and CardTapIntake.
     */
    val hooks = PageHooks()

    /** Whether the page has a card session open (CardTapIntake: a card being read is not a tap). */
    val cardSessionOpen: Boolean get() = bridge?.cardSessionOpen == true

    /** DEBUG builds only: a deep link's hash, waiting for a loaded page. */
    private var pendingDeepLink: String? = null

    /** Tap to pay's Bluetooth (ENG-670), made when the page first asks. */
    private var tapBluetooth: TapBluetooth? = null

    /** Shake to TAP: the accelerometer, listened to only while the page has it armed and Foxy is in front. */
    private var shakeOn: (() -> Unit)? = null
    private var shaking: SensorEventListener? = null
    private var inFront = true

    /** Whether the activity's window has the input focus (MainActivity.onWindowFocusChanged): the clipboard's own rule. */
    private var focused = false

    /**
     * The native store, made with the first page that asks for it and kept
     * across a page made again after its process ended; null while the store
     * sleeps (this build: StoreHost.WAKES). Main thread; read by the request thread.
     */
    @Volatile private var store: StoreHost? = null
    private var storeLink: StoreLink? = null
    /** The store's session was stopped with its page still up (FoxyBridge.storeShut), kept across a page made again. */
    private var storeShut = false
    /** The loads of the main frame the app started, for a page that asks for the store (PageLoads). */
    private val pageLoads = PageLoads()
    private var modeScript: androidx.webkit.ScriptHandler? = null
    private var stopView: StoreStopView? = null
    /** The page's process ended and a new WebView follows ([recreate]): the store's session goes on. */
    private var recreating = false

    /** Which way up the phone is, for `_turned`, while Foxy is in front. */
    private var turning: OrientationEventListener? = null
    private val turn = TurnDetector { upsideDown -> bridge?.turned(upsideDown) }

    // MARK: PageHost

    override fun post(action: Runnable) {
        main.post(action)
    }

    /**
     * Told each script the guard below drops, for an instrumented test to
     * count only the drops it caused (ENG-652: a late reply to the page's own
     * request can land in the same moment). Null in the app.
     */
    @Volatile internal var droppedScript: ((String) -> Unit)? = null

    override fun evaluate(js: String) {
        if (destroyed) {
            Log.line(DROPPED_LINE)
            droppedScript?.invoke(js)
            return
        }
        webView?.evaluateJavascript(js, null)
    }

    /** evaluateJavascript with its result, as JSON text; null once the WebView is gone. */
    override fun read(js: String, answer: (String?) -> Unit) {
        val view = webView
        if (destroyed || view == null) return answer(null)
        view.evaluateJavascript(js) { answer(it) }
    }

    override fun covered() = onCovered()

    override fun keepAwake(on: Boolean) {
        if (destroyed) return
        if (on) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Log.line("[foxy] screen kept awake: ${if (on) "yes" else "no"}")
    }

    override fun haptic(kind: String) {
        val view = webView ?: return
        when (val effect = Haptics.effect(kind, android.os.Build.VERSION.SDK_INT)) {
            is Haptics.Effect.Once -> view.performHapticFeedback(effect.constant)
            is Haptics.Effect.Thrice -> for (knock in 0 until 3) {
                main.postDelayed({ webView?.performHapticFeedback(effect.constant) }, Haptics.TRIPLE_GAP_MS * knock)
            }
        }
    }

    // MARK: PageHost, the platform's doors (P3)

    override fun later(ms: Long, action: Runnable) {
        main.postDelayed(action, ms)
    }

    private val density: Float get() = activity.resources.displayMetrics.density

    override fun pageSize(): Pair<Double, Double>? {
        val view = webView ?: return null
        if (destroyed || view.width == 0 || view.height == 0) return null
        return view.width / density.toDouble() to view.height / density.toDouble()
    }

    /** A page rectangle (CSS px) in the container's pixels: left, top, width, height. */
    private fun pixels(rect: PlatformRules.Rect): IntArray {
        val view = webView
        val left = (view?.left ?: 0) + Math.round(rect.x * density).toInt()
        val top = (view?.top ?: 0) + Math.round(rect.y * density).toInt()
        return intArrayOf(left, top, Math.round(rect.w * density).toInt(), Math.round(rect.h * density).toInt())
    }

    private fun usable(): Boolean = !destroyed && !activity.isFinishing && !activity.isDestroyed

    override fun scan(prompt: String, done: (String?, String?) -> Unit) {
        if (!usable()) return done(null, PlatformRules.NO_SCANNER_VIEW)
        // OPEN SETTINGS after this is the camera's (the app's page in Settings), not SOMETHING NEW's
        io.islandbitcoin.foxy.notify.SomethingNew.otherPermissionAsked()
        permissions.camera { granted ->
            val refused = io.islandbitcoin.foxy.notify.QuestionLeft.cameraRefusal(granted)
            when {
                // refused, or unanswered (cancelled): the scanner is not opened, so the camera is not either
                refused != null -> done(null, refused)
                !usable() -> done(null, PlatformRules.NO_SCANNER_VIEW)
                // answered after Foxy went away (outside audit #3, M8): not opened over FOXY IS LOCKED
                !inFront -> done(null, PlatformRules.SCAN_CANCELLED)
                !ScannerActivity.start(activity, prompt, done) -> done(null, PlatformRules.NO_SCANNER_VIEW)
            }
        }
    }

    override fun previewShow(rect: PlatformRules.Rect, onCode: (String) -> Unit): Boolean {
        val pane = live ?: return false
        if (!usable() || !inFront) return false
        val px = pixels(rect)
        pane.show(px[0], px[1], px[2], px[3], onCode)
        if (activity.checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            // a yes that comes back with Foxy away binds nothing: the page asks for the pane again once its lock is down (M8)
            // OPEN SETTINGS after this is the camera's (the app's page in Settings), not SOMETHING NEW's (outside audit #3 LOW)
            io.islandbitcoin.foxy.notify.SomethingNew.otherPermissionAsked()
            permissions.camera { granted -> if (granted == true && inFront && usable()) live?.permissionGranted() }
        }
        return true
    }

    override fun previewStop() {
        live?.stop()
    }

    override fun clipboardText(): String = services.clipboard.read()

    override fun hasFocus(): Boolean = focused

    override fun nativeScreenUp(): Boolean =
        sharing || exporting || SeedScreenHost.shown != null || ScannerActivity.waiting

    /** The window took or lost the input focus (MainActivity): a clipboard ask held for it is read once it has it. */
    fun focusChanged(has: Boolean) {
        focused = has
        if (has) bridge?.windowFocused()
    }

    override fun copy(text: String, sensitive: Boolean) = services.clipboard.copy(text, sensitive)

    /**
     * The share sheet, plain text only (FoxyBridge.swift `presentShare`): no
     * URL item and no preview for the chooser to fetch. Its own Copy has no
     * callback on Android, so a token copied there is not marked or cleared
     * (S23, ENG-649 decision 3).
     */
    override fun share(text: String): String? {
        if (!usable()) return PlatformRules.NOTHING_TO_SHARE
        if (sharing || SeedScreenHost.shown != null || ScannerActivity.waiting) return PlatformRules.ALREADY_OPEN
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        sharing = true
        return try {
            activity.startActivity(Intent.createChooser(send, null))
            Log.line("[foxy] presenting share sheet, ${text.length} characters")
            null
        } catch (e: RuntimeException) {
            sharing = false
            PlatformRules.ALREADY_OPEN
        }
    }

    override fun exportReady(): Boolean = usable()

    override fun inFront(): Boolean = inFront

    /** NAME CARD (NameField): the keyboard for the field the page focused, which a WebView raises only inside a touch. */
    override fun raiseKeyboard() {
        val view = webView ?: return
        if (destroyed) return
        view.requestFocus()
        val keys = activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        keys?.showSoftInput(view, 0)
    }

    /**
     * A text kept outside Foxy (TextExport, iOS `presentTextExport`): the system's
     * "save as" screen, where the person picks the folder and may rename the file;
     * the text is written, UTF-8, into the one document they made and nowhere else,
     * off the main thread. No temporary file and no permission: Foxy can write
     * only that document. A write that fails leaves no half file where it can be
     * removed; one that runs out of memory is a failed write, not a crash. No second
     * save screen opens until the write has ended. Logged by its length alone.
     */
    override fun exportText(name: String, text: String, done: (text: String?, error: String?) -> Unit) {
        if (!usable()) return done(null, io.islandbitcoin.foxy.bridge.TextExport.NO_SHEET)
        // as iOS refuses with anything presented: a native question up counts too
        if (exporting || sharing || SeedScreenHost.shown != null || ScannerActivity.waiting || services.prompts.isShowing) {
            return done(null, io.islandbitcoin.foxy.bridge.TextExport.BUSY)
        }
        exporting = true
        val shown = permissions.createDocument(name) { uri ->
            if (uri == null) {
                exporting = false
                return@createDocument done(io.islandbitcoin.foxy.bridge.TextExport.CANCELLED, null)
            }
            val resolver = activity.contentResolver
            Thread({
                val written = try {
                    // encoded as it is written, so no second copy of the whole text is made in memory
                    resolver.openOutputStream(uri, "wt")?.use { out ->
                        java.io.OutputStreamWriter(out, Charsets.UTF_8).let { w ->
                            w.write(text)
                            w.flush()
                        }
                    } != null
                } catch (e: Exception) {
                    Log.line("[foxy] export: the file could not be written (${e.javaClass.simpleName})")
                    false
                } catch (e: OutOfMemoryError) {
                    Log.line("[foxy] export: the file could not be written (out of memory)")
                    false
                }
                if (!written) {
                    try {
                        android.provider.DocumentsContract.deleteDocument(resolver, uri)
                    } catch (e: Exception) {
                        // not every provider deletes; the person's file app shows an empty file then
                    }
                }
                main.post {
                    // the write has ended: another save screen may open now
                    exporting = false
                    if (written) done(io.islandbitcoin.foxy.bridge.TextExport.SAVED, null)
                    else done(null, io.islandbitcoin.foxy.bridge.TextExport.NOT_WRITTEN)
                }
            }, "foxy-export").start()
        }
        if (!shown) {
            exporting = false
            done(null, io.islandbitcoin.foxy.bridge.TextExport.NO_SHEET)
        }
    }

    /** Foxy is in front again: whatever the share sheet did, it is gone. */
    fun resumed() {
        sharing = false
        cardResumed()
        io.islandbitcoin.foxy.notify.SomethingNew.clearDelivered()
        io.islandbitcoin.foxy.notify.SomethingNew.syncPermission()
    }

    override fun notify(title: String, text: String) {
        if (Notifier.allowed(activity)) return Notifier.post(activity, title, text)
        // asked on the first notification; refused, nothing is shown and the page was already told ok
        permissions.notifications { granted -> if (granted) Notifier.post(activity, title, text) }
    }

    override fun biometric(reason: String, passcode: Boolean, done: (String) -> Unit) = services.auth.biometric(reason, passcode, done)

    /** This app's own page in Settings, and nothing else (a camera or notification permission refused once). */
    override fun openSettings(): String? {
        if (!usable()) return PlatformRules.NO_SETTINGS
        /* (Build 34) Under SOMETHING NEW's NOTIFICATIONS ARE OFF (refused in the last ten minutes): the app's notification
         * settings, where they are allowed (the keeper's D3); any other OPEN SETTINGS, the app's own page, as before */
        if (io.islandbitcoin.foxy.notify.SomethingNew.notificationSettingsWanted()) {
            try {
                activity.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))
                return null
            } catch (e: ActivityNotFoundException) {
                Log.line("[foxy] the notification settings would not open; the app's page instead")
            }
        }
        return try {
            activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null)))
            null
        } catch (e: ActivityNotFoundException) {
            PlatformRules.SETTINGS_WOULD_NOT_OPEN
        }
    }

    /** One of the four company sites, in the phone's browser, outside Foxy and outside Tor; never a URL from the page. */
    override fun openUrl(url: String): String? {
        if (url !in PlatformRules.COMPANY_SITES.values) return PlatformRules.NOT_A_COMPANY
        if (!usable()) return PlatformRules.BROWSER_WOULD_NOT_OPEN
        return try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
            null
        } catch (e: ActivityNotFoundException) {
            PlatformRules.BROWSER_WOULD_NOT_OPEN
        }
    }

    override fun ask(prompt: Prompt, done: (Boolean) -> Unit): () -> Unit {
        val ticket = services.prompts.ask(prompt, done)
        return { ticket.cancel() }
    }

    override fun alertShowing(): Boolean = services.prompts.isShowing

    override fun deviceOwnerApproves(reason: String): Boolean = services.auth.ownerApproves(reason)

    override fun showWords(words: List<String>, verify: Boolean, done: (Boolean, Boolean) -> Unit): Boolean {
        if (!usable()) return false
        return SeedScreenHost.showWords(activity, SeedScreenHost.Show(words, verify, services.auth.passcodeSet, done))
    }

    override fun enterWords(wordlist: List<String>, done: (String?) -> Unit): Boolean {
        if (!usable()) return false
        return SeedScreenHost.enterWords(activity, SeedScreenHost.Enter(wordlist, done))
    }

    override fun closeSeedScreen() = SeedScreenHost.closeAll()

    override fun bluetooth(): TapBluetooth? {
        if (destroyed) return null
        return tapBluetooth ?: AndroidTapBluetooth(activity) { needed, done ->
            // OPEN SETTINGS after this is Bluetooth's (the app's page in Settings), not SOMETHING NEW's (outside audit #3 LOW)
            io.islandbitcoin.foxy.notify.SomethingNew.otherPermissionAsked()
            permissions.bluetooth(needed, done)
        }
            .also { tapBluetooth = it }
    }

    override fun deviceModel(): String = android.os.Build.MODEL ?: ""

    override fun shakeSense(on: Boolean, onShake: () -> Unit) {
        shakeOn = if (on) onShake else null
        listenForShakes()
    }

    private fun listenForShakes() {
        val sensors = activity.getSystemService(SensorManager::class.java) ?: return
        val want = shakeOn != null && inFront && !destroyed
        if (!want) {
            shaking?.let { sensors.unregisterListener(it) }
            shaking = null
            return
        }
        if (shaking != null) return
        val accelerometer = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        val detector = ShakeDetector { shakeOn?.invoke() }
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                detector.reading(event.values[0], event.values[1], event.values[2], event.timestamp / 1_000_000)
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        // delivered on the main looper, where shakeOn is read
        if (sensors.registerListener(listener, accelerometer, SensorManager.SENSOR_DELAY_UI)) shaking = listener
    }

    /**
     * MainActivity started (true) or stopped: the radio comes off the air and the
     * sensors are let go while Foxy is not in front (ENG-670), and come back with it.
     */
    fun foreground(on: Boolean) {
        if (inFront == on) return
        inFront = on
        listenForShakes()
        if (on) {
            turn.forget()
            turning?.enable()
            bridge?.tapBack()
        } else {
            turning?.disable()
            bridge?.tapAway()
            bridge?.clipboardAway()
        }
    }

    // MARK: The card (ENG-667)

    private val cardMain = object : CardMain {
        override fun post(action: Runnable) {
            main.post(action)
        }

        override fun later(ms: Long, action: Runnable): () -> Unit {
            main.postDelayed(action, ms)
            return { main.removeCallbacks(action) }
        }
    }

    /** The radio's blocking work (connect, each command), one at a time; made with the first card session. */
    private var cardIo: java.util.concurrent.ExecutorService? = null
    private var radio: ReaderModeRadio? = null
    private var cardSheet: CardSheetView? = null

    override fun cardTapReady() = hooks.cardTapReady()

    /**
     * A link for one card session: the radio in reader mode and Foxy's card
     * sheet over the page; in a debug build, the card simulator instead on a
     * device with no NFC (the emulator), or when started with [CARD_SIM].
     */
    override fun cardLink(): CardLink? {
        if (!usable()) return null
        val hasNfc = android.nfc.NfcAdapter.getDefaultAdapter(activity) != null
        val simulated = CardSim.ENABLED && (!hasNfc || activity.intent?.getBooleanExtra(CARD_SIM, false) == true)
        if (simulated) {
            Log.line("[card] this session goes to the card simulator on loopback")
            return CardSim.link(cardMain)
        }
        val r = ReaderModeRadio(activity) { hooks.readerOff() }
        radio = r
        val sheet = cardSheet ?: CardSheetView(activity, container, activity.onBackPressedDispatcher).also { cardSheet = it }
        val io = cardIo ?: java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "foxy-card") }.also { cardIo = it }
        // a debug build writes each sheet's one line of how long it was held (SheetClock); a release measures nothing
        return NfcCardLink(r, sheet, cardMain, io, clocked = BuildConfig.DEBUG)
    }

    /** Foxy is in front again: a sheet still looking for a card looks again (Android turned reader mode off on the pause). */
    private fun cardResumed() {
        radio?.resumed()
    }

    /** The activity stopped: a card session ends now, as iOS's ends when Foxy goes to the background. */
    fun cardPutAway() {
        bridge?.cardPutAway()
    }

    /** PutAway: no camera or seed screen is left for a page put away (FoxyWebView.swift:999-1132). */
    override fun letGo() {
        bridge?.letGo()
        // write any Ecash ID wraps read in the last half-second before Foxy is suspended or killed
        io.islandbitcoin.foxy.notify.SomethingNew.flushWraps()
        // nor a native question: every one answered no and taken down, so none is found over FOXY IS LOCKED (iOS a7cf8426, LOCK-H2)
        services.prompts.closeForAway()
        // the store's log folded, and this session's door kept for the next launch's report
        store?.putAway()
    }

    /** PutAway: Foxy is back, so an onion address may be made again (FoxyBridge.swift `torResumed` → `warmSpare`). */
    override fun cameBack() {
        services.prompts.reopen()
        bridge?.cameBack()
    }

    /** The activity stopped: the camera is let go now, whatever PutAway does later. */
    fun stopCamera() {
        live?.stop()
    }

    // MARK: Deep links (debug builds only)

    /** A debug deep link's hash ([DeepLink.hash]), handed to the page once it has loaded. */
    fun deepLink(hash: String) {
        if (!BuildConfig.DEBUG) return
        pendingDeepLink = hash
        flushDeepLink()
    }

    private fun flushDeepLink() {
        val hash = pendingDeepLink ?: return
        if (!pageFinished || destroyed) return
        pendingDeepLink = null
        Log.line("[deeplink] #$hash")
        evaluate(DeepLink.script(hash))
    }

    // MARK: Building it

    /** Every WebView feature P1 needs is there. Without them the page is not loaded at all. */
    fun supported(): Boolean = REQUIRED_FEATURES.all { WebViewFeature.isFeatureSupported(it) }

    /** SOMETHING NEW's question, on this page's activity (handed to SomethingNewAndroid while the page is up). */
    private val newAsker: ((Boolean) -> Unit) -> Unit = { done -> permissions.notifications(done) }

    /**
     * (Build 34) SOMETHING NEW's run in this page (SomethingNewWake), while it is loaded: never a page made for the run (D2).
     * The page's `newBackground` is called as iOS's callAsyncJavaScript calls it, and its answer read back under a ticket of
     * its own. Null with no page loaded. Main thread.
     */
    fun newPage(): io.islandbitcoin.foxy.notify.SomethingNewWake.Page? {
        if (destroyed || webView == null || bridge == null || !pageFinished) return null
        return object : io.islandbitcoin.foxy.notify.SomethingNewWake.Page {
            override fun ready(done: (Boolean) -> Unit) {
                var answered = false
                val once = { ok: Boolean -> if (!answered) { answered = true; done(ok) } }
                read("!!(window.FoxyWallet && window.FoxyWallet.newBackground)") { once(it == "true") }
                main.postDelayed({ once(false) }, 2_000)
            }

            /** (outside audit #3 AND-H6) The run under way in this page, let go of when Foxy comes to the front. */
            private var letGo: (() -> Unit)? = null

            override fun run(ms: Long, done: (List<String>, Int, Boolean, Int, Int) -> Unit) {
                val ticket = io.islandbitcoin.foxy.keychain.Bytes.hex(ByteArray(8).also { java.security.SecureRandom().nextBytes(it) })
                var answered = false
                val began = SystemClock.elapsedRealtime()
                fun once(found: List<String>, checks: Int, cut: Boolean, collected: Int, quotes: Int) {
                    if (answered) return
                    answered = true
                    letGo = null
                    // (outside audit #3 M10) the answer, which can hold quote ids, is let go of in the page once read
                    evaluate(io.islandbitcoin.foxy.notify.NewRun.clear(ticket))
                    done(found, checks, cut, collected, quotes)
                }
                letGo = { once(emptyList(), 0, true, 0, 0) }
                evaluate(io.islandbitcoin.foxy.notify.NewRun.start(ticket, ms))
                fun look() {
                    if (answered) return
                    // (outside audit #3 M10) a page destroyed meanwhile is not asked again: its run ends, cut short
                    if (destroyed || webView == null) return once(emptyList(), 0, true, 0, 0)
                    if (SystemClock.elapsedRealtime() - began > ms + 500) return once(emptyList(), 0, true, 0, 0)
                    read(io.islandbitcoin.foxy.notify.NewRun.result(ticket)) { raw ->
                        val r = io.islandbitcoin.foxy.notify.NewRun.read(raw)
                        if (r != null) once(r.found, r.checks, r.cut, r.collected, r.quotes) else main.postDelayed({ look() }, 250)
                    }
                }
                main.postDelayed({ look() }, 250)
            }

            override fun routeAfterRun() {
                bridge?.routeToPageAfterRun()
            }

            override fun cameToFront() {
                // (outside audit #3 AND-H6; iOS 33c8587e) the page takes in the route again at once; its run is let go of
                if (!destroyed) evaluate("window.FoxyWallet && window.FoxyWallet._newLookEnd && window.FoxyWallet._newLookEnd()")
                letGo?.invoke()
            }
        }
    }

    /**
     * The order is the contract's: the bridge (and the seed executor behind it,
     * made by FoxyServices) before the listener, the listener and every
     * document-start script before the one loadUrl. The features they need are
     * checked first ([supported]); without them nothing is loaded.
     */
    @SuppressLint("RequiresFeature")
    fun create() {
        destroyed = false
        // SOMETHING NEW's question is asked on this activity (MainActivity's POST_NOTIFICATIONS launcher)
        io.islandbitcoin.foxy.notify.SomethingNewAndroid.asker = newAsker
        if (!supported()) {
            Log.line("[foxy] this phone's WebView lacks a feature Foxy needs; the page is not loaded")
            return
        }
        services.vault.pageWillLoad()
        val view = QuietKeyboardWebView(activity)
        // what the keyboard commits, composes or pastes into the page holds no recovery phrase (review of ab4/host, M4)
        view.refuses = { PhraseInput.refuses(it, services.wordlist) }
        view.clipboardText = { services.clipboard.read() }
        webView = view
        view.setBackgroundColor(activity.getColor(io.islandbitcoin.foxy.R.color.page))
        view.isHapticFeedbackEnabled = true
        container.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        configure(view)
        live = LivePreview(activity, container, view)

        val b = FoxyBridge(this, services::environment, services.seedExecutor, BuildConfig.DEBUG,
            services.net { ms, r -> main.postDelayed(r, ms) },
            deliveryEnvironment = services.delivery({ r -> main.post(r) }) { ms, r -> main.postDelayed(r, ms) },
            cardKept = services.cardKept,
            // a card yes's 90 seconds count on while the phone sleeps (CardOwnerGate)
            cardClock = { SystemClock.elapsedRealtime() },
            // a card's secrets c, sealed beside nothing else (CardSecrets)
            cardSecretStore = services::cardSecretStore,
            // a 3.3 card's viewing key, sealed beside nothing else, wiped with the seed (CardViewKeys)
            cardViewStore = services::cardViewStore to services::cardViewErase,
            // REPORT A PROBLEM: over Tor alone, only as the page asks (FoxyBridge+Problem.swift)
            problemEnvironment = services.problem())
        bridge = b
        // a page made again while Foxy has the focus: in front since it was last away
        if (focused) b.windowFocused()
        // a page made again keeps the store's gate (the store outlives the WebView), and a stopped session's refusal
        b.store = storeLink
        b.storeShut = storeShut
        // the receive screen turns itself round for a payer across the table (`_turned`); the activity stays portrait
        turning = object : OrientationEventListener(activity) {
            override fun onOrientationChanged(degrees: Int) = turn.reading(degrees)
        }.also { if (inFront) it.enable() }
        // every change of Tor's or of the network is pushed to the page (_privacy), and Tor up warms an onion address
        Tor.onChange = {
            bridge?.torChanged()
            if (Tor.isRunning) io.islandbitcoin.foxy.debug.DiagnosticsApp.onRouteOpened()
        }
        // Tor's new circuits (NEWNYM): the page lets its spare go (`_newCircuits`, iOS Build 34)
        Tor.newCircuits = { bridge?.pushNewCircuits() }
        Tor.moneyOut = { (bridge?.moneyInFlight ?: 0) > 0 }
        // a seed written or deleted closes every seed screen, so none shows words from before (L4)
        services.vault.onChanged = { main.post { bridge?.seedChanged() } }
        WebViewCompat.addWebMessageListener(view, Scripts.NATIVE_OBJECT, ALLOWED_ORIGINS) { _, message, sourceOrigin, isMainFrame, _ ->
            b.onMessage(message.data, isMainFrame, sourceOrigin.toString().trimEnd('/'))
        }
        // no frames, first of all and in every frame of every origin, as iOS adds noFrames before any other user script
        // (the keeper's decision of 2026-12-04, d6 A): its null contentWindow is the one that stays (Scripts.noFrames)
        WebViewCompat.addDocumentStartJavaScript(view, Scripts.noFrames, setOf("*"))
        // the shim, then the rest, as iOS orders its user scripts
        WebViewCompat.addDocumentStartJavaScript(view, Scripts.shim, ALLOWED_ORIGINS)
        // every frame, whatever its origin: a blank iframe must not get WebRTC back (Scripts.noWebRTC), and no clipboard read
        // of the WebView's own, and no phrase pasted or dropped into the page's fields, before any of the page's own script
        // runs: every PASTE reads through `clipboard` and the seed filter (iOS 36b8a82b). One script, so the frame guards
        // carry the paste guard into the child frames Android's injection misses (review of ab4/host, M2).
        WebViewCompat.addDocumentStartJavaScript(view, PagePasteGuard.script(services.wordlist), setOf("*"))
        WebViewCompat.addDocumentStartJavaScript(view, Scripts.noCallout, ALLOWED_ORIGINS)
        WebViewCompat.addDocumentStartJavaScript(view, Scripts.clock24(DateFormat.is24HourFormat(activity)), ALLOWED_ORIGINS)
        if (BuildConfig.DEBUG) {
            WebViewCompat.addDocumentStartJavaScript(view, Scripts.foxyDebug, ALLOWED_ORIGINS)
            if (activity.intent?.getBooleanExtra("FOXY_SHOW_WARNING", false) == true) {
                WebViewCompat.addDocumentStartJavaScript(view, Scripts.showWarning, ALLOWED_ORIGINS)
            }
        } else {
            WebViewCompat.addDocumentStartJavaScript(view, Scripts.consoleSilence, ALLOWED_ORIGINS)
        }
        WebViewCompat.addDocumentStartJavaScript(view, Scripts.pageHash(BuildConfig.PAGE_HASH), ALLOWED_ORIGINS)
        // the opening screen's facts, read once at launch: diagnostics (keeper D5 override, on after notice), and Bluetooth
        val diagNotice = io.islandbitcoin.foxy.debug.DiagnosticsApp.shared?.notice
        WebViewCompat.addDocumentStartJavaScript(view,
            LaunchFacts.script(diagNotice?.first ?: io.islandbitcoin.foxy.debug.DiagnosticsApp.KEEPS_REPORTS,
                diagNotice?.second == true, LaunchFacts.bluetooth(bluetooth())), ALLOWED_ORIGINS)

        setDeadEndProxy()
    }

    @SuppressLint("RequiresFeature")
    private fun configure(view: WebView) {
        val s = view.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.blockNetworkLoads = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.setGeolocationEnabled(false)
        s.setSupportMultipleWindows(false)
        s.javaScriptCanOpenWindowsAutomatically = false
        s.mediaPlaybackRequiresUserGesture = false
        // the page lays out as on iOS, not at the phone's font scale (ENG-661)
        s.textZoom = PAGE_TEXT_ZOOM
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)) {
            WebSettingsCompat.setSafeBrowsingEnabled(s, false)
        }
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        view.webViewClient = Client()
        view.webChromeClient = Chrome()
    }

    /** 127.0.0.1:9, nothing listening, no direct fallback and no loopback bypass; the page loads once it is set. */
    @SuppressLint("RequiresFeature") // PROXY_OVERRIDE is in REQUIRED_FEATURES, checked by create()
    private fun setDeadEndProxy() {
        val config = ProxyConfig.Builder()
            .addProxyRule("127.0.0.1:9")
            .removeImplicitRules()
            .build()
        ProxyController.getInstance().setProxyOverride(config, { it.run() }) {
            main.post {
                proxyReady = true
                loadOnce()
            }
        }
    }

    private fun loadOnce() {
        if (pageLoaded || !proxyReady || destroyed) return
        pageLoaded = true
        // noted already at the process start (FoxyApplication), before any WebView; a no-op here, kept as a backstop
        services.migrationWindow.noteLaunch(java.io.File(activity.dataDir, io.islandbitcoin.foxy.FoxyApplication.WEBVIEW_DIR))
        // the store asleep (this build: StoreHost.WAKES), or a page that does not ask: the page alone, on the WebView's store
        if (!StoreHost.wakes(BuildConfig.PAGE_ASKS_STORE)) {
            webView?.loadUrl(PAGE_URL)
            return
        }
        // a page that asks for the store: the launch first (the check page), or, for a page made again, the page again
        store?.let { return it.pageMadeAgain() }
        StoreHost(storePage, ::storeLaunch).also { store = it }.start()
    }

    // MARK: The native store (only for a page that asks for it)

    private fun storeLaunch(newProcess: Boolean): StoreLaunch = StoreLaunch(
        NativeStore.liveFolder(services.directory),
        SqliteDisk.OPENER,
        StoreLaunch.Notes.of(activity.getSharedPreferences(STORE_NOTES, android.content.Context.MODE_PRIVATE)),
        services.wakeStoreSeed(),
        newProcess,
        StoreStages.BUILD,
        BuildConfig.VERSION_NAME,
        // the file alone from the first launch, the old store brought in once (iOS Build 27)
        nativeOnly = StoreStages.NATIVE_ONLY,
    )

    /** What StoreHost is given of the WebView. */
    private val storePage = object : StoreHost.Page {
        override fun onMain(): Boolean = Looper.myLooper() == Looper.getMainLooper()
        override fun main(work: () -> Unit) { main.post { work() } }
        override fun after(ms: Long, work: () -> Unit) { main.postDelayed({ work() }, ms) }
        override fun loadCheckPage() {
            if (destroyed) return
            // the wallet's own address, answered with the blank check page while StoreHost.servingCheck
            webView?.loadUrl(pageLoads.address(PAGE_URL))
        }
        override fun evaluate(js: String, answer: (String?) -> Unit) {
            val view = webView
            if (destroyed || view == null) return answer(null)
            view.evaluateJavascript(js) { answer(it) }
        }
        @SuppressLint("RequiresFeature") // DOCUMENT_START_SCRIPT is in REQUIRED_FEATURES, checked by create()
        override fun loadPage(modeScript: String?) {
            val view = webView ?: return
            if (destroyed) return
            // the store's own document-start script, and only it, is replaced: an earlier load's (or none) goes first
            this@WebHost.modeScript?.remove()
            this@WebHost.modeScript = modeScript?.let { WebViewCompat.addDocumentStartJavaScript(view, StoreHost.inPage(it), ALLOWED_ORIGINS) }
            services.vault.pageWillLoad()
            pageFinished = false
            // a new page: the gate it meets is the one set up for it
            storeShut = false
            bridge?.storeShut = false
            view.loadUrl(pageLoads.address(PAGE_URL))
        }
        override fun attach(link: StoreLink?) {
            storeLink = link
            bridge?.store = link
        }
        override fun shut() {
            storeShut = true
            bridge?.storeShut = true
        }
        override fun pageGone() { bridge?.pageGone() }
        override fun showStop(words: String, button: String?, tapped: () -> Unit) {
            if (!usable()) return
            onCovered()
            (stopView ?: StoreStopView(activity, container).also { stopView = it }).show(words, button, tapped)
        }
        override fun stopLine(text: String) { stopView?.line(text) }
        override fun hideStop() { stopView?.hide() }
        override fun readSeed(answer: (StoreStop.Read) -> Unit) {
            services.seedExecutor.execute {
                val read = when (val s = services.vault.seedForSecrets()) {
                    is io.islandbitcoin.foxy.keychain.SeedVault.SecretsSeed.Found -> {
                        services.storeSeedTag?.seenSeed(s.seed)
                        StoreStop.Read.FOUND
                    }
                    io.islandbitcoin.foxy.keychain.SeedVault.SecretsSeed.Absent -> StoreStop.Read.ABSENT
                    io.islandbitcoin.foxy.keychain.SeedVault.SecretsSeed.Failed -> StoreStop.Read.FAILED
                }
                main.post { answer(read) }
            }
        }
        override fun noSeed() { services.storeSeedTag?.seenNone() }
        override fun log(line: String) = Log.line(line)
    }

    /** Seconds since the phone started, which moving the clock does not change (the PIN back-off clock). */
    override val moneyInFlight: Int get() = bridge?.moneyInFlight ?: 0

    override fun pushUptime() {
        val s = SystemClock.elapsedRealtime() / 1000.0
        evaluate("window.__foxyUptime = { s: $s, p: performance.now() }")
    }

    /**
     * The page goes: the seed kept for it goes with it (S20), whether or not
     * ProcessLifecycleOwner ever says stop (a Back that finishes the activity
     * inside its 700 ms hold never does).
     */
    fun destroy() {
        // a page made again after its process ended keeps the store's session; any other destroy ends it
        val keepStore = recreating
        // no camera pane, seed screen, tap receiver or card session of the page's is left over what comes next (I7)
        bridge?.pageGone()
        // nor a question of the page's: Android takes its dialog's window with the activity and never says dismissed, which left
        // the queue's `current` set and every later question waiting behind it (audit 2026-11-23, AND-H3)
        services.prompts.cancelAll()
        turning?.disable()
        turning = null
        shakeOn = null
        listenForShakes()
        cardSheet?.dismiss()
        cardSheet = null
        radio?.stop()
        radio = null
        cardIo?.shutdown()
        cardIo = null
        live?.destroy()
        live = null
        destroyed = true
        if (io.islandbitcoin.foxy.notify.SomethingNewAndroid.asker === newAsker) io.islandbitcoin.foxy.notify.SomethingNewAndroid.asker = null
        Tor.onChange = null
        Tor.newCircuits = null
        Tor.moneyOut = { false }
        services.vault.onChanged = {}
        services.vault.forgetNativeSeed()
        webView?.let {
            container.removeView(it)
            it.destroy()
        }
        webView = null
        bridge = null
        modeScript = null
        pageLoaded = false
        pageFinished = false
        if (!keepStore) {
            stopView?.hide()
            stopView = null
            store?.close()
            store = null
            storeLink = null
            storeShut = false
        }
    }

    /** The page's process ended: drop what native held for it, and load it again in a new WebView. */
    private fun recreate() {
        Log.line("[foxy] webview: the page's process ended; loading it again")
        // the store's session goes on across a page made again
        recreating = true
        try {
            hooks.processEnded(usable(), ::destroy, ::create)
        } finally {
            recreating = false
        }
    }

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
            val url = request.url
            // no frame's document, from anywhere (Scripts.noFrames' native backstop)
            if (framesDocument(request.isForMainFrame, url.path, request.requestHeaders?.entries?.firstOrNull { it.key.equals("Accept", true) }?.value)) {
                Log.line("[foxy] webview: a frame's document refused")
                return refusal()
            }
            // the store's two answers, from memory only while the store is awake (never for the pinned page)
            store?.let { s ->
                if (s.servingCheck && PageLoads.page(url.toString()) == PAGE_URL) return storeAnswer("text/html", StoreHost.CHECK_PAGE)
                if (serves(url) && url.path == StoreHost.STORE_SCRIPT_PATH) {
                    return s.storeScript()?.let { storeAnswer("text/javascript", it) } ?: refusal()
                }
            }
            if (serves(url)) {
                val rangeHeader = request.requestHeaders?.entries?.firstOrNull { it.key.equals("Range", true) }?.value
                if (rangeHeader != null && (url.path ?: "").endsWith(".mp4", ignoreCase = true)) {
                    serveAssetRange(url.path ?: "", rangeHeader)?.let { return it }
                }
                loader.shouldInterceptRequest(url)?.let { resp ->
                    val path = (url.path ?: "").lowercase(java.util.Locale.ROOT)
                    if (path.endsWith(".mp4")) {
                        val headers = HashMap(resp.responseHeaders ?: emptyMap())
                        headers["Accept-Ranges"] = "bytes"
                        val status = if (resp.statusCode >= 100) resp.statusCode else 200
                        val reason = if (!resp.reasonPhrase.isNullOrEmpty()) resp.reasonPhrase else "OK"
                        return WebResourceResponse("video/mp4", null, status, reason, headers, resp.data)
                    }
                    if (path.endsWith(".jpg") || path.endsWith(".jpeg")) {
                        val status = if (resp.statusCode >= 100) resp.statusCode else 200
                        val reason = if (!resp.reasonPhrase.isNullOrEmpty()) resp.reasonPhrase else "OK"
                        return WebResourceResponse("image/jpeg", null, status, reason, resp.responseHeaders ?: emptyMap(), resp.data)
                    }
                    return resp
                }
                return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }
            Log.line("[foxy] webview: a request outside the page refused (${url.scheme}://${url.host})")
            return refusal()
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

        // called for the main frame only: a reload keeps the bridge, and drops the card yeses given before it
        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
            bridge?.pageStarted()
            // a page that asks for the store starts only from a load the app started (PageLoads): a reload or a
            // refresh the page started itself is stopped before it can take the store's script, and the page loaded
            // again the app's own way. Before the wallet's page is loaded every load is answered with the blank
            // check page, which runs nothing, so nothing is stopped then.
            val s = store ?: return
            if (!pageLoads.started(url) && s.loaded) {
                Log.line("[foxy] webview: a load the page started itself was stopped")
                view.stopLoading()
                s.pageStartedByItself()
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            // the store's check page is not the wallet's: only the launch hears it
            store?.let { if (it.servingCheck && PageLoads.page(url) == PAGE_URL) return it.checkLoaded() }
            pushUptime()
            pageFinished = true
            flushDeepLink()
            // a card's address that launched Foxy has been waiting for this, and for the page to boot after it
            hooks.loaded()
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            main.post { recreate() }
            return true
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) = request.deny()

        override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback) =
            callback.invoke(origin, false, false)

        override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean = false
    }
}
