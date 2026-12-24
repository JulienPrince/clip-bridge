package dev.clipbridge.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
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
import android.os.SystemClock
import android.util.Log
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** État partagé avec l'écran principal. */
object BridgeState {
    const val STOPPED = "Arrêté"
    @Volatile var status = STOPPED
        private set
    @Volatile var connected = false
        private set
    @Volatile var overBluetooth = false
        private set
    /** Une image attend le Wi-Fi jusqu'à cette date (SystemClock.elapsedRealtime). */
    @Volatile private var imageUntil = 0L
    val imageWaits get() = SystemClock.elapsedRealtime() < imageUntil
    fun setImageWaits(until: Long) {
        if (imageUntil == until) return
        imageUntil = until
        main.post { listener?.invoke() }
    }
    @Volatile var listener: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    fun set(value: String, connected: Boolean = false, overBluetooth: Boolean = false) {
        status = value
        this.connected = connected
        this.overBluetooth = overBluetooth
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
    private var nap: ScheduledFuture<*>? = null
    @Volatile private var pending: PairingCode? = null
    @Volatile private var connection: BridgeConnection? = null
    @Volatile private var overBluetooth = false
    private val checkingWifi = AtomicBoolean()
    private lateinit var bluetooth: BluetoothFinder
    private var lastClip = ByteArray(0) // Utilisé seulement sur le fil « clip-bridge ».
    private var waiting: Pair<Message.Copy, Long>? = null // Utilisé seulement sur « probes ».

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { synchronized(lock) { wifi = network }; signal(); preferWifi() }
        override fun onLost(network: Network) {
            val current = synchronized(lock) { (wifi == network).also { if (it) wifi = null } }
            if (current && !overBluetooth) probes.execute { connection?.close() }
        }
    }

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_ON) {
                asleep = false
                nap?.cancel(false)
                probe()
                preferWifi()
            } else {
                nap?.cancel(false)
                nap = probes.schedule({ asleep = true; connection?.close(); signal() }, NAP_SECONDS, TimeUnit.SECONDS)
            }
        }
    }

    private val bluetoothState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = signal()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        store = PairingStore(this)
        bluetooth = BluetoothFinder(this)
        instance = this
        connectivity = getSystemService(ConnectivityManager::class.java)
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Connexion au Mac", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, notification("Démarrage…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        connectivity.registerNetworkCallback(request, networkCallback)
        registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) }, RECEIVER_NOT_EXPORTED)
        registerReceiver(bluetoothState, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), RECEIVER_NOT_EXPORTED)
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
        unregisterReceiver(bluetoothState)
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

    /** Connecté en Bluetooth : revient en Wi-Fi si le Mac y répond. La liaison Bluetooth n'est coupée qu'après vérification. */
    private fun preferWifi() {
        if (!overBluetooth || !checkingWifi.compareAndSet(false, true)) return
        thread(name = "clip-bridge-wifi") {
            try {
                val network = synchronized(lock) { wifi } ?: return@thread
                val mac = store.mac ?: return@thread
                val known = LocalAddress.parse(mac.host)?.let { InetSocketAddress(it, mac.port) }
                val address = known?.takeIf { answers(network, it) }
                    ?: MacFinder(this).find(mac.key, network)?.takeIf { LocalAddress.isPrivate(it.address) && answers(network, it) }
                if (address != null && overBluetooth) {
                    store.saveAddress(address.address.hostAddress.orEmpty(), address.port)
                    signal()
                    connection?.close()
                }
            } finally {
                checkingWifi.set(false)
            }
        }
    }

    private fun answers(network: Network, address: InetSocketAddress) =
        runCatching { network.socketFactory.createSocket().use { it.connect(address, 3_000) } }.isSuccess

    private fun canUseBluetooth() = store.bluetooth && bluetooth.usable

    private fun loop() {
        var delay = 1_000L
        while (!stopped) {
            try {
                val network = synchronized(lock) {
                    wake = false
                    wifi
                }
                // Écran éteint : aucune connexion, donc aucun réveil du téléphone. Le Mac renvoie sa dernière copie au retour.
                if (asleep || (network == null && (pending != null || !canUseBluetooth()))) {
                    show(if (asleep) "En veille, reprise à l'allumage de l'écran" else "En attente du Wi-Fi")
                    pause(0)
                    delay = 1_000
                    continue
                }
                val connected = (network != null && attempt(network)) ||
                    (!stopped && !asleep && pending == null && canUseBluetooth() && attemptBluetooth())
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
        val socket = network.socketFactory.createSocket()
        try {
            socket.tcpNoDelay = true
            socket.connect(address, 3_000)
        } catch (e: IOException) {
            Log.i(TAG, "Wi-Fi : ${e.javaClass.simpleName}")
            runCatching { socket.close() }
            return false
        }
        return talk(BridgeConnection(socket), macKey, code?.secret) { name ->
            val host = address.address.hostAddress.orEmpty()
            if (code != null) {
                store.save(PairedMac(macKey, name, host, address.port))
                pending = null
            } else {
                store.saveAddress(host, address.port)
            }
        }
    }

    @SuppressLint("MissingPermission") // Vérifiée par canUseBluetooth.
    private fun attemptBluetooth(): Boolean {
        val mac = store.mac ?: return false
        show("Recherche du Mac en Bluetooth…")
        try {
            val found = bluetooth.find(mac.key) { stopped || asleep || pending != null || !store.bluetooth } ?: return false
            val socket = found.device.createInsecureL2capChannel(found.channel) // Le chiffrement vient de Noise.
            val limit = probes.schedule({ runCatching { socket.close() } }, 10, TimeUnit.SECONDS)
            try {
                socket.connect()
            } catch (e: IOException) {
                Log.i(TAG, "Bluetooth : ${e.javaClass.simpleName}")
                runCatching { socket.close() }
                return false
            } finally {
                limit.cancel(false)
                found.release()
            }
            overBluetooth = true
            return talk(BridgeConnection(socket.inputStream, socket.outputStream, {}, socket::close), mac.key, null) {}
        } catch (e: SecurityException) { // Autorisation retirée entre-temps.
            return false
        } finally {
            overBluetooth = false
        }
    }

    /** Négocie puis échange jusqu'à la coupure. Vrai si la connexion a été établie. */
    private fun talk(link: BridgeConnection, macKey: ByteArray, secret: ByteArray?, onReady: (String) -> Unit): Boolean {
        val bluetooth = overBluetooth
        val ready = AtomicBoolean()
        var beat: ScheduledFuture<*>? = null
        try {
            // Une socket Bluetooth n'a pas de délai de lecture : le silence est surveillé ici.
            if (bluetooth) probes.schedule({ if (!ready.get()) link.close() }, 8, TimeUnit.SECONDS)
            val name = link.handshake(store.staticKey(), macKey, secret, Build.MODEL)
            onReady(name)
            ready.set(true)
            connection = link
            if (asleep) return true
            show("Connecté à $name", true)
            Log.i(TAG, if (bluetooth) "Connecté en Bluetooth" else "Connecté en Wi-Fi")
            if (bluetooth) {
                beat = probes.scheduleWithFixedDelay({
                    val silence = System.nanoTime() - link.lastReceived
                    if (silence > 100_000_000_000) link.close()
                    else if (silence > 40_000_000_000) runCatching { link.send(Message.Ping) }.onFailure { link.close() }
                }, 50, 50, TimeUnit.SECONDS)
                preferWifi() // Le Wi-Fi a pu revenir pendant la connexion.
            }
            probes.execute(::flush)
            link.run(
                onAck = { id -> probes.execute { if (waiting?.first?.id.contentEquals(id)) forgetWaiting() } },
                // Même copie renvoyée après une bascule : déjà reçue.
                isNew = { id -> !id.contentEquals(lastClip).also { lastClip = id } },
                onImage = { image ->
                    probes.execute(::forgetWaiting)
                    if (store.images) receive(image)
                },
            ) { text ->
                probes.execute(::forgetWaiting) // La copie du Mac est plus récente.
                main.post { paste(text) }
            }
        } catch (e: IOException) {
            Log.i(TAG, "Connexion terminée : ${e.javaClass.simpleName}")
        } catch (e: java.security.GeneralSecurityException) {
            Log.w(TAG, "Connexion refusée : ${e.javaClass.simpleName}")
        } catch (e: RejectedExecutionException) {
            Log.i(TAG, "Service arrêté")
        } finally {
            connection = null
            beat?.cancel(false)
            link.close()
        }
        return ready.get()
    }

    private fun queue(copy: Message.Copy): Boolean {
        probes.execute {
            forgetWaiting()
            waiting = copy to System.nanoTime()
            flush()
        }
        if (connection == null) signal()
        return connection != null
    }

    private fun forgetWaiting() { waiting = null; BridgeState.setImageWaits(0) }

    /** Envoie la copie en attente. Gardée jusqu'à la réponse du Mac, une minute au plus, pour survivre à une coupure. */
    private fun flush() {
        val (copy, since) = waiting ?: return
        val left = 60_000 - (System.nanoTime() - since) / 1_000_000
        if (left <= 0) return forgetWaiting()
        val current = connection ?: return
        if (copy is Message.Image) {
            if (overBluetooth) { // Trop lent : l'image part si le Wi-Fi revient à temps.
                Log.i(TAG, "Image en attente du Wi-Fi")
                return BridgeState.setImageWaits(SystemClock.elapsedRealtime() + left)
            }
            if (!current.acceptsImages) { Log.i(TAG, "Le Mac ne sait pas recevoir d'image"); return forgetWaiting() }
        }
        runCatching { current.send(copy) }.onFailure { current.close() }
    }

    private fun receive(image: Message.Image) {
        val clip = runCatching { Images.receive(this, image) }.getOrNull() ?: return Unit.also { Log.w(TAG, "Image reçue invalide") }
        main.post {
            paste(clip)
            probes.execute { Images.clean(this, clip.getItemAt(0).uri) }
        }
    }

    private fun paste(text: String) = paste(ClipData.newPlainText(ClipReader.LABEL, text))

    private fun paste(clip: ClipData) {
        lastPaste = System.nanoTime()
        runCatching { getSystemService(ClipboardManager::class.java).setPrimaryClip(clip) }
            .onFailure { Log.w(TAG, "Écriture du presse-papiers refusée : ${it.javaClass.simpleName}") }
    }

    private fun show(status: String, connected: Boolean = false) {
        if (stopped) return
        BridgeState.set(status, connected, overBluetooth)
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
        fun offer(text: String): Boolean = instance?.queue(Message.Clip(newId(), text)) ?: false
        fun offer(image: ByteArray, format: ImageFormat): Boolean = instance?.queue(Message.Image(newId(), format, image)) ?: false
        private fun newId() = ByteArray(16).also(java.security.SecureRandom()::nextBytes)

        fun start(context: Context, pairing: String? = null) {
            context.startForegroundService(Intent(context, BridgeService::class.java).putExtra(EXTRA_PAIR, pairing))
        }

        /** Après un changement du réglage ou de l'autorisation Bluetooth. */
        fun bluetoothChanged() {
            val service = instance ?: return
            if (service.overBluetooth && !service.canUseBluetooth()) service.probes.execute { service.connection?.close() }
            service.signal()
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
