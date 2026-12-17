package io.islandbitcoin.foxy

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import io.islandbitcoin.foxy.bridge.DeliveryEnvironment
import io.islandbitcoin.foxy.bridge.NetEnvironment
import io.islandbitcoin.foxy.bridge.PromptQueue
import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.keychain.BIP39
import io.islandbitcoin.foxy.keychain.BIP39.generate
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.DeviceAuth
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.KeystoreSeedKeys
import io.islandbitcoin.foxy.keychain.SealedFile
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedMigrationWindow
import io.islandbitcoin.foxy.keychain.SeedVault
import io.islandbitcoin.foxy.network.HostApprovals
import io.islandbitcoin.foxy.network.OnionInbox
import io.islandbitcoin.foxy.network.OnionPost
import io.islandbitcoin.foxy.network.Route
import io.islandbitcoin.foxy.network.RouteSocket
import io.islandbitcoin.foxy.nostr.NostrDelivery
import io.islandbitcoin.foxy.nostr.NostrInbox
import io.islandbitcoin.foxy.tor.Tor
import io.islandbitcoin.foxy.tor.TorTransport
import io.islandbitcoin.foxy.web.Clipboard
import java.lang.ref.WeakReference
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * What lives as long as the process: the seed vault, the counter file, the
 * migration window, the one seed executor, the one queue of native questions
 * and the host approvals. Everything that is the wallet's is in
 * `noBackupFilesDir` (S1).
 */
class FoxyServices(context: Context) {
    private val app = context.applicationContext

    init {
        /* A relay's wraps opened on a thread of their own, one after another, not on the main thread (PERF-APP-05). */
        val opening = Executors.newSingleThreadExecutor { r -> Thread(r, "foxy-nostr-opening").apply { isDaemon = true } }
        io.islandbitcoin.foxy.nostr.IdInbox.opening = { opening.execute(it) }
    }
    val directory = app.noBackupFilesDir
    val flags = Flags(directory)

    /** A card's moves and lifts the keeper said yes to, kept between taps (the bridge's CardOwnerGate). */
    val cardKept: io.islandbitcoin.foxy.bridge.CardKept = io.islandbitcoin.foxy.bridge.CardKept.Cached(io.islandbitcoin.foxy.bridge.CardKept.Files(directory))

    /** The Keystore key a card's secrets c are sealed with: their own alias, as the host approvals have theirs. */
    private val cardSecretKeys by lazy { KeystoreSeedKeys(app, CARD_SECRETS_KEY) }

    /**
     * A card's secrets c (bridge/CardSecrets), one sealed file per card in `noBackupFilesDir`, named by the card's
     * key: never backed up, gone with the app, as iOS keeps them in the keychain on this device only.
     */
    fun cardSecretStore(card: String): io.islandbitcoin.foxy.keychain.TextStore {
        require(card.length == 66 && card.all { it in '0'..'9' || it in 'a'..'f' }) { "not a card's key" }
        return SealedFile(directory.resolve("foxy-card-secret-$card.bin"), cardSecretKeys, io.islandbitcoin.foxy.bridge.CardSecrets.account(card))
    }

    /** The Keystore key a 3.3 card's viewing keys are sealed with: their own alias, apart from c's. */
    private val cardViewKeys by lazy { KeystoreSeedKeys(app, CARD_VIEW_KEY) }

    private fun cardViewFile(card: String): java.io.File {
        require(card.length == 66 && card.all { it in '0'..'9' || it in 'a'..'f' }) { "not a card's key" }
        return directory.resolve("$CARD_VIEW_FILE_PREFIX$card.bin")
    }

    /**
     * A 3.3 card's viewing key {V, v} (bridge/CardViewKeys), one sealed file per card in `noBackupFilesDir`, named by the
     * card's key: never backed up, gone with the app, and wiped with the seed ([wipeCardViewKeys]).
     */
    fun cardViewStore(card: String): io.islandbitcoin.foxy.keychain.TextStore =
        SealedFile(cardViewFile(card), cardViewKeys, io.islandbitcoin.foxy.bridge.CardViewKeys.account(card))

    /** A card's viewing key gone: true when no file is left for it. */
    fun cardViewErase(card: String): Boolean {
        val file = cardViewFile(card)
        return !file.exists() || file.delete() || !file.exists()
    }

    /**
     * Every card's viewing key gone: the seed was made, replaced or deleted, so the cards this phone read for the wallet
     * before are not the new wallet's to read (the next PIN tap reads a card's key again). How many files went.
     */
    fun wipeCardViewKeys(): Int = wipeCardViewFiles(directory)

    /** The Keystore key 24-hour saved request Nostr inbox keys are sealed with (RequestKeys, Build 35). */
    private val requestKeysKey by lazy { KeystoreSeedKeys(app, io.islandbitcoin.foxy.keychain.RequestKeys.KEY) }

    /** 24-hour saved Cashu-code Nostr inbox keys, sealed in `noBackupFilesDir`. */
    val requestKeys: io.islandbitcoin.foxy.keychain.RequestKeys by lazy {
        val file = directory.resolve(io.islandbitcoin.foxy.keychain.RequestKeys.FILE_NAME)
        io.islandbitcoin.foxy.keychain.RequestKeys(
            store = SealedFile(file, requestKeysKey, io.islandbitcoin.foxy.keychain.RequestKeys.KEY),
            eraseStore = { !file.exists() || file.delete() || !file.exists() },
        )
    }

    private val keyguard = app.getSystemService(KeyguardManager::class.java)

    /** The activity in front, which native dialogs are shown on; none, and every question is a no. */
    @Volatile private var front: WeakReference<Activity>? = null

    /** The person, asked by Android: the seed's `device` key, the device owner, the PIN lock's biometric. */
    val auth = DeviceAuth(app) { front?.get() }

    /** The vault's disk calls may delete a cut-off write's orphan key, so they run on [seedExecutor] only. */
    val vault = SeedVault(
        directory,
        KeystoreSeedKeys(app),
        onSeedThread = {
            if (BuildConfig.DEBUG) {
                check(Thread.currentThread().name == SEED_THREAD) { "the seed vault touched off the $SEED_THREAD executor" }
            }
        },
        deviceKeys = KeystoreSeedKeys(app, KeystoreSeedKeys.DEVICE_ALIAS, authenticated = true),
        gate = auth,
        passcodeSet = { keyguard?.isDeviceSecure ?: true },
    )
    val counters = CounterStore(directory)
    val migrationWindow = SeedMigrationWindow(flags)

    /** Foxy's copies, the page's reads, and the 120 s clear (S23). Main thread. */
    val clipboard = Clipboard(app)

    /** Typed words, in memory only, gone wherever the kept seed goes. */
    val candidates = SeedCandidates().also { c -> vault.onForget = { kept -> c.forgetAll(kept) } }

    /** The seed actions' one thread: a reservation is atomic because nothing else runs beside it. */
    val seedExecutor: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, SEED_THREAD) }

    /** The bundled wordlist, only if it is the pinned one. */
    val wordlist: List<String>? by lazy {
        // the app's one read of it, begun as the app started (FoxyApplication, PERF-APP-15); a read here where there is none
        val list = ((app as? FoxyApplication)?.takeIf { it.wordsBegun }?.words ?: io.islandbitcoin.foxy.keychain.BundledWords(app.assets)).get()
        if (list == null) Log.line("[foxy] bip39: the bundled wordlist is missing or not the pinned list; nothing is made or checked with it")
        list
    }

    /** The activity in front, if any (the seed screens and the scanner open from it). */
    val frontActivity: Activity? get() = front?.get()

    fun inFront(activity: Activity) {
        front = WeakReference(activity)
    }

    fun gone(activity: Activity) {
        if (front?.get() === activity) front = null
    }

    /** Every native yes-or-no, one at a time (NativePrompts.swift). Main thread. */
    val prompts = PromptQueue(PromptQueue.dialogs { front?.get() })

    /** Hosts Foxy may contact; approvals sealed with their own Keystore key (S13). Main thread. */
    val approvals: HostApprovals by lazy {
        val keys = KeystoreSeedKeys(app, HOSTS_KEY)
        HostApprovals(
            SealedFile(directory.resolve("foxy-hosts-allowed.v1.bin"), keys, "foxy.hosts.allowed.v1"),
            SealedFile(directory.resolve("foxy-hosts-carried.v1.bin"), keys, "foxy.hosts.carried.v1"),
            prompts,
        )
    }

    /** What the P2 actions use: Tor, Route, the approvals and the dialogs. */
    fun net(after: (Long, () -> Unit) -> Unit): NetEnvironment = NetEnvironment(
        torRunning = { Tor.isRunning },
        bridged = { Tor.isRunning && Tor.transport != TorTransport.DIRECT },
        snapshot = { Tor.snapshot() },
        restartTor = { Tor.restart(it) },
        unprotected = { Route.unprotected },
        setUnprotected = { Route.unprotected = it },
        available = { Route.available },
        approvals = approvals,
        prompts = prompts,
        send = { request, circuit, done -> Route.start(request, circuit, done)?.let { call -> { call.cancel() } } },
        after = after,
        silentAskings = { count, moneyOut, done -> Tor.silentAskings(count, moneyOut, done) },
        torComing = { Tor.onItsWay },
        whenTorUp = { ms, then -> Tor.whenUp(ms, then) },
    )

    /**
     * Where an onion inbox listens (red team A5): a unix socket in the app's
     * own no-backup folder, which no other app can open, then, should that
     * fail, the loopback port. Sockets a process left behind are swept once.
     */
    private val inboxFolder by lazy {
        java.io.File(app.noBackupFilesDir, "inbox").also { io.islandbitcoin.foxy.network.InboxListener.Unix.sweep(it) }
    }
    private val inboxListeners: List<() -> io.islandbitcoin.foxy.network.InboxListener> = listOf(
        { io.islandbitcoin.foxy.network.InboxListener.Unix.open(inboxFolder) },
        { io.islandbitcoin.foxy.network.InboxListener.Loopback.open() },
    )

    /**
     * What the onion inbox and post use (ENG-672): Tor's onion services, a
     * loopback listener per address, OnionPost; and Nostr's (ENG-677): a key per
     * request listening on relays, and payments wrapped and published, every
     * socket a WebSocket over Tor (RouteSocket).
     */
    fun delivery(main: (Runnable) -> Unit, after: (Long, () -> Unit) -> Unit): DeliveryEnvironment = DeliveryEnvironment(
        torRunning = { Tor.isRunning },
        daemonGeneration = { Tor.daemonGeneration },
        newInbox = { note, onPayment -> OnionInbox(note, Tor, main, listeners = inboxListeners, onPayment = onPayment) },
        // a payment's answer has its own clock once it went (OnionPost.ANSWER_MS, REL-CONN-29)
        post = { url, body, circuit, timeoutMs, done -> OnionPost.send(url, body, circuit, timeoutMs, answerMs = OnionPost.ANSWER_MS, done = done) },
        after = after,
        // it listens for as long as its code is out: a relay that goes is asked again (REL-CONN-03)
        newNostrInbox = { onPayment -> NostrInbox(onPayment, main = main, after = after) },
        nostrSend = { payload, target, relays, ecash, done -> NostrDelivery(main = main, after = after).send(payload, target, relays, ecash, done) },
        nostrSendWrap = { payload, target, relays, ecash, wrapKey, done -> NostrDelivery(main = main, after = after).send(payload, target, relays, ecash, wrapKey, done) },
        relays = RouteSocket::start,
        // the way to a request's onion opened ahead of its payment (onionOpen), and the payment handed to it (onionPost's warm)
        open = { url, circuit, opened -> OnionPost.open(url, circuit) { f -> main(Runnable { opened(f) }) } },
        postOn = { url, body, circuit, timeoutMs, warm, done ->
            OnionPost.send(url, body, circuit, timeoutMs, answerMs = OnionPost.ANSWER_MS, warm = warm as? OnionPost.Warm, done = done)
        },
        requestKeys = requestKeys,
        main = main,
    )

    /** Where REPORT A PROBLEM's check, proofs of work and facts run: one thread of its own, made at the first report. */
    private val problemWorker by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "foxy-problem").apply { isDaemon = true } }
    }

    /**
     * What REPORT A PROBLEM uses (iOS FoxyBridge+Problem.swift): OnionPost over Tor alone to the collector's onion (a Debug
     * build may name a test collector's, D9), Tor's control link to close a watch's circuits, and the phone's facts.
     * Nothing runs until the page asks.
     */
    fun problem(): io.islandbitcoin.foxy.bridge.ProblemEnvironment = io.islandbitcoin.foxy.bridge.ProblemEnvironment(
        isBeta = BuildConfig.BETA,
        destination = { io.islandbitcoin.foxy.debug.ProblemReports.destination },
        post = { url, body, circuit, timeoutMs, answerMs, done -> OnionPost.send(url, body, circuit, timeoutMs, answerMs = answerMs, done = done) },
        closeCircuits = { login -> Tor.closeCircuits(login) },
        info = { io.islandbitcoin.foxy.debug.ProblemFacts.info() },
        facts = { io.islandbitcoin.foxy.debug.ProblemFacts.read(app) },
        worker = java.util.concurrent.Executor { r -> problemWorker.execute(r) },
    )

    /**
     * The seed's tag side (webstore/StoreSeedTag over the note beside the vault, StoreSeedNotes), made with the
     * services whether the native store wakes or sleeps, as iOS installs StoreSeedTag at every launch: every seed file
     * written or deleted by this build, and every seed read, made, replaced or deleted by the seed's actions, is told to
     * it, so [SeedEnvironment.currentTag] knows the seed's tag without a prompt (this process's own knowledge, or the
     * note the seed files' stat vouches for). It reads no seed and asks nothing of its own: it hears only reads made for
     * something else. The store's side (its link: the file following the seed, a read refused while the file is the
     * truth, ERASE) is attached only by [wakeStoreSeed] (review 2026-11-20 android-2, M1).
     */
    val seedTag: io.islandbitcoin.foxy.webstore.StoreSeedTag = io.islandbitcoin.foxy.webstore.StoreSeedTag(
        io.islandbitcoin.foxy.webstore.StoreSeedNotes(
            vault.seedFiles,
            directory.resolve(io.islandbitcoin.foxy.webstore.StoreSeedNotes.NOTE_NAME),
            io.islandbitcoin.foxy.webstore.StoreSeedNotes::liveStat,
        ),
    ).also { tag ->
        tag.log = { line -> Log.line("[foxy] store: $line") }
        vault.seedItemWritten = { words -> tag.writtenWords(words) }
        vault.seedItemDeleted = { tag.deleted() }
        vault.seedTagInForce = { t -> tag.written(t) }
    }

    /**
     * The native store's view of the seed: [seedTag], once a page that asks for the store first loads; from then on the
     * file follows the seed too. Null while the store sleeps (the pinned page).
     */
    @Volatile var storeSeedTag: io.islandbitcoin.foxy.webstore.StoreSeedTag? = null
        private set
    @Volatile private var storeSeedLink: io.islandbitcoin.foxy.webstore.StoreSeedLink? = null

    /** The store's seed side, made once per process. Main thread. */
    fun wakeStoreSeed(): io.islandbitcoin.foxy.webstore.StoreSeedLink {
        storeSeedLink?.let { return it }
        val link = io.islandbitcoin.foxy.webstore.StoreSeedLink.of(seedTag)
        storeSeedTag = seedTag
        storeSeedLink = link
        return link
    }

    fun environment(): SeedEnvironment = SeedEnvironment(
        savedSeed = { vault.seedForSecrets() },
        seedPresent = { vault.isThere() },
        write = { words -> vault.write(words) },
        writeReplacing = { words, keep, confirm -> vault.write(words, replace = true, keepCandidate = keep, confirmReplace = confirm) },
        delete = { vault.delete() },
        protection = { vault.protection() },
        setProtection = { vault.setProtection(it) },
        resetProtection = { vault.resetProtection() },
        wordsForScreen = { vault.wordsForScreen() },
        seedLockRemoved = { vault.lockRemoved() },
        unlock = { reason, credential -> vault.unlock(reason, credential) },
        counters = counters,
        candidates = candidates,
        wordlist = { wordlist },
        generate = { generate(it) },
        migrationWindowOpen = { migrationWindow.isOpen },
        closeMigrationWindow = { migrationWindow.close(it) },
        flags = flags,
        passcodeSet = { keyguard?.isDeviceSecure ?: true },
        // a seed read for something else is heard (never read for this alone); the store, awake, hears it through its link
        seedSeen = { seed -> seedTag.seenSeed(seed) },
        seedRefused = storeSeedTag?.let { tag -> { seed -> tag.refusesSeed(seed) } },
        // the seed's tag when known without a prompt (docs/SEED-ADOPT-ORDER.md, settleCounters and seedWipe's settle)
        currentTag = { seedTag.current() },
        // the two L9 edges seedChanged does not hear: an adoption the vault would not answer for, a create with no seed
        forgetCardViews = {
            val gone = wipeCardViewKeys()
            if (gone > 0) io.islandbitcoin.foxy.debug.Log.line("[foxy] cards: $gone viewing key(s) let go with the old wallet")
        },
        forgetRequestKeys = {
            if (requestKeys.forgetAll()) io.islandbitcoin.foxy.debug.Log.line("[foxy] seed: saved request keys let go with the seed")
        },
        seedChanged = { seed ->
            seedTag.changedSeed(seed)
            /* (outside audit #3 AND-H4; iOS 33c8587e `seedIs`) SOMETHING NEW's kept look, wraps and told hashes, made under the seed
             * before, go: on its own thread, never this one's caller's (the tag is known in memory now, `changedSeed`) */
            if (seed != null && io.islandbitcoin.foxy.notify.SomethingNew.enabled) {
                val tag = seedTag.current()
                io.islandbitcoin.foxy.notify.SomethingNew.worker(Runnable { io.islandbitcoin.foxy.notify.SomethingNew.seedIs(tag) })
            }
            // every 3.3 card's viewing key goes with the wallet it was read for (CardViewKeys)
            val gone = wipeCardViewKeys()
            if (gone > 0) io.islandbitcoin.foxy.debug.Log.line("[foxy] cards: $gone viewing key(s) wiped with the seed")
            requestKeys.forgetAll()
            // the seed deleted is ERASE: the store's files set aside go with the wallet (only a store that woke has any)
            if (seed == null && storeSeedLink != null) io.islandbitcoin.foxy.webstore.StoreHost.current?.erased()
        },
    )

    companion object {
        /** The one seed executor's thread; the vault's disk calls run there and nowhere else. */
        const val SEED_THREAD = "foxy-seed"

        /** The host approvals' Keystore key, apart from the seed's. */
        const val HOSTS_KEY = "foxy.hosts.v1"
        const val CARD_SECRETS_KEY = "foxy.card.secrets.v1"
        /** The Keystore alias a 3.3 card's viewing keys are sealed with, and their files' names (CardViewKeys). */
        const val CARD_VIEW_KEY = "foxy.card.views.v1"
        const val CARD_VIEW_FILE_PREFIX = "foxy-card-view-"

        /** Every viewing key's file in `dir` deleted ([CARD_VIEW_FILE_PREFIX], nothing else); how many went. */
        fun wipeCardViewFiles(dir: java.io.File): Int =
            (dir.listFiles() ?: emptyArray()).count { f -> f.name.startsWith(CARD_VIEW_FILE_PREFIX) && f.name.endsWith(".bin") && f.delete() }
    }
}
