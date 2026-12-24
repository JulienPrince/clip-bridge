package dev.clipbridge.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** État partagé avec l'écran principal. */
object BridgeState {
    const val STOPPED = "Arrêté"
    @Volatile var status = STOPPED
        private set
    @Volatile var connected = false
        private set
    @Volatile var listener: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    fun set(value: String, connected: Boolean = false) {
        status = value
        this.connected = connected
        main.post { listener?.invoke() }
    }
}

class BridgeService : Service() {
    private lateinit var store: PairingStore
    private lateinit var connectivity: ConnectivityManager
    private val main = Handler(Looper.getMainLooper())
    private val probes = Executors.newSingleThreadScheduledExecutor()
    private val lock = Object()
    private var worker: Thread? = null
    private var wifi: Network? = null
    private var wake = false
    @Volatile private var stopped = false
    @Volatile private var asleep = false
    private var nap: java.util.concurrent.ScheduledFuture<*>? = null
    @Volatile private var pending: PairingCode? = null
    @Volatile private var connection: BridgeConnection? = null
    private var waiting: Pair<Message.Clip, Long>? = null // Utilisé seulement sur « probes ».

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { synchronized(lock) { wifi = network }; signal() }
        override fun onLost(network: Network) {
            val current = synchronized(lock) { (wifi == network).also { if (it) wifi = null } }
            if (current) probes.execute { connection?.close() }
        }
    }

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_ON) {
                asleep = false
                nap?.cancel(false)
                probe()
            } else {
                nap?.cancel(false)
                nap = probes.schedule({ asleep = true; connection?.close(); signal() }, NAP_SECONDS, TimeUnit.SECONDS)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        store = PairingStore(this)
        instance = this
        connectivity = getSystemService(ConnectivityManager::class.java)
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Connexion au Mac", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, notification("Démarrage…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        connectivity.registerNetworkCallback(request, networkCallback)
        registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) }, RECEIVER_NOT_EXPORTED)
        asleep = !getSystemService(android.os.PowerManager::class.java).isInteractive
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra(EXTRA_PAIR)?.let(PairingCode::parse)?.let {
            pending = it
            probes.execute { connection?.close() }
            signal()
        }
        // Démarré ici et pas dans onCreate : sinon la boucle peut s'arrêter avant d'avoir reçu le code scanné.
        if (worker == null) worker = Thread(::loop, "clip-bridge").apply { start() }
        return START_STICKY
    }

    override fun onDestroy() {
        stopped = true
        instance = null
        connectivity.unregisterNetworkCallback(networkCallback)
        unregisterReceiver(screen)
        probes.execute { connection?.close() }
        probes.shutdown()
        worker?.interrupt()
        BridgeState.set(BridgeState.STOPPED)
        super.onDestroy()
    }

    private fun signal() = synchronized(lock) { wake = true; lock.notifyAll() }

    /** Au réveil de l'écran : vérifie la connexion ou réessaie tout de suite. */
    private fun probe() {
        val current = connection ?: return signal()
        probes.execute {
            val sent = System.nanoTime()
            runCatching { current.send(Message.Ping) }.onFailure { current.close() }
            probes.schedule({ if (current.lastReceived < sent) current.close() }, 4, TimeUnit.SECONDS)
        }
    }

    private fun loop() {
        var delay = 1_000L
        while (!stopped) {
            try {
                val network = synchronized(lock) {
                    wake = false
                    wifi
                }
                // Écran éteint : aucune connexion, donc aucun réveil du téléphone. Le Mac renvoie sa dernière copie au retour.
                if (network == null || asleep) {
                    show(if (asleep) "En veille, reprise à l'allumage de l'écran" else "En attente du Wi-Fi")
                    pause(0)
                    delay = 1_000
                    continue
                }
                val connected = attempt(network)
                if (stopped) return
                if (asleep) continue
                if (connected) delay = 1_000
                if (pending == null) {
                    if (store.mac == null) { stopSelf(); return }
                    show("Mac introuvable, nouvel essai automatique")
                }
                if (pause(delay)) delay = 1_000 else delay = minOf(delay * 2, 120_000)
            } catch (e: InterruptedException) {
                return
            }
        }
    }

    /** Attend un signal ou la fin du délai (0 = sans limite). Vrai si un signal est arrivé. */
    private fun pause(ms: Long): Boolean = synchronized(lock) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!wake) {
            val left = (end - System.nanoTime()) / 1_000_000
            if (ms != 0L && left <= 0) break
            lock.wait(if (ms == 0L) 0 else left)
        }
        wake
    }

    private fun attempt(network: Network): Boolean {
        pending?.let { code ->
            show("Association en cours…")
            val ok = code.hosts.any { open(network, InetSocketAddress(it, code.port), code.macKey, code) }
            if (pending === code) pending = null
            if (!ok) show("Association impossible. Affichez un nouveau code sur le Mac.").also { Thread.sleep(4_000) }
            return ok
        }
        val mac = store.mac ?: return false
        show("Recherche du Mac…")
        val known = LocalAddress.parse(mac.host)?.let { InetSocketAddress(it, mac.port) }
        if (known != null && open(network, known, mac.key, null)) return true
        if (stopped || pending != null) return false
        val found = MacFinder(this).find(mac.key, network) ?: return false
        return found != known && open(network, found, mac.key, null)
    }

    /** Vrai si la connexion a été établie, même si elle s'est terminée ensuite. */
    private fun open(network: Network, address: InetSocketAddress, macKey: ByteArray, code: PairingCode?): Boolean {
        if (!LocalAddress.isPrivate(address.address)) return false
        var ready = false
        val socket = network.socketFactory.createSocket()
        try {
            socket.tcpNoDelay = true
            socket.connect(address, 3_000)
            val link = BridgeConnection(socket)
            val name = link.handshake(store.staticKey(), macKey, code?.secret, Build.MODEL)
            if (code != null) {
                store.save(PairedMac(macKey, name, address.address.hostAddress.orEmpty(), address.port))
                pending = null
            } else {
                store.saveAddress(address.address.hostAddress.orEmpty(), address.port)
            }
            ready = true
            connection = link
            show("Connecté à $name", true)
            probes.execute(::flush)
            link.run { text ->
                probes.execute { waiting = null } // La copie du Mac est plus récente.
                main.post { paste(text) }
            }
        } catch (e: IOException) {
            Log.i(TAG, "Connexion terminée : ${e.javaClass.simpleName}")
        } catch (e: java.security.GeneralSecurityException) {
            Log.w(TAG, "Connexion refusée : ${e.javaClass.simpleName}")
        } finally {
            connection = null
            runCatching { socket.close() }
        }
        return ready
    }

    private fun queue(text: String): Boolean {
        val id = ByteArray(16).also(java.security.SecureRandom()::nextBytes)
        probes.execute {
            waiting = Message.Clip(id, text) to System.nanoTime()
            flush()
        }
        if (connection == null) signal()
        return connection != null
    }

    /** Envoie la copie en attente ; elle est oubliée après une minute sans Mac. */
    private fun flush() {
        val (clip, since) = waiting ?: return
        if (System.nanoTime() - since > 60_000_000_000) { waiting = null; return }
        val current = connection ?: return
        runCatching { current.send(clip) }.onSuccess { waiting = null }.onFailure { current.close() }
    }

    private fun paste(text: String) {
        lastPaste = System.nanoTime()
        runCatching { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(ClipReader.LABEL, text)) }
            .onFailure { Log.w(TAG, "Écriture du presse-papiers refusée : ${it.javaClass.simpleName}") }
    }

    private fun show(status: String, connected: Boolean = false) {
        if (stopped) return
        BridgeState.set(status, connected)
        getSystemService(NotificationManager::class.java).notify(1, notification(status))
    }

    private fun notification(text: String): Notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_status).setContentTitle("clip-bridge").setContentText(text).setOngoing(true)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .build()

    companion object {
        private const val TAG = "clip-bridge"
        private const val CHANNEL = "bridge"
        private const val NAP_SECONDS = 20L
        private const val EXTRA_PAIR = "pair"
        @Volatile private var instance: BridgeService? = null
        @Volatile private var lastPaste = System.nanoTime() - 60_000_000_000

        val isRunning get() = instance != null
        fun justPasted() = System.nanoTime() - lastPaste < 2_000_000_000

        /** Envoie une copie au Mac. Vrai si le Mac est connecté. */
        fun offer(text: String): Boolean = instance?.queue(text) ?: false

        fun start(context: Context, pairing: String? = null) {
            context.startForegroundService(Intent(context, BridgeService::class.java).putExtra(EXTRA_PAIR, pairing))
        }

        fun stop(context: Context) = context.stopService(Intent(context, BridgeService::class.java))
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val store = PairingStore(context)
        if (store.enabled && store.mac != null) BridgeService.start(context)
    }
}
