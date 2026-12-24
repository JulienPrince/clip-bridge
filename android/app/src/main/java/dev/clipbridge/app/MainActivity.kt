package dev.clipbridge.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.Switch
import android.widget.TextView
import com.google.zxing.integration.android.IntentIntegrator

class MainActivity : Activity() {
    private lateinit var store: PairingStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = PairingStore(this)
        setContentView(R.layout.main)
        findViewById<View>(R.id.root).padForSystemBars()
        findViewById<TextView>(R.id.version).text = "Version ${packageManager.getPackageInfo(packageName, 0).versionName}"
        onClick(R.id.row_receive) {
            store.enabled = !store.enabled
            if (store.enabled) BridgeService.start(this) else BridgeService.stop(this)
        }
        onClick(R.id.row_send) { if (store.sendEnabled) store.sendEnabled = false else askCapture() }
        onClick(R.id.row_bluetooth) {
            store.bluetooth = !store.bluetooth
            BridgeService.bluetoothChanged()
            if (store.bluetooth && !BluetoothFinder.isAllowed(this)) askBluetooth()
        }
        onClick(R.id.row_images) { store.images = !store.images }
        onClick(R.id.row_exclusions) { startActivity(Intent(this, ExclusionsActivity::class.java)) }
        onClick(R.id.row_other) { scan() }
        onClick(R.id.row_unpair) { askUnpair() }
        if (savedInstanceState == null) askPermissions()
    }

    private fun onClick(id: Int, action: () -> Unit) = findViewById<View>(id).setOnClickListener { action(); refresh() }

    override fun onStart() {
        super.onStart()
        BridgeState.listener = ::refresh
        if (store.enabled && store.mac != null) BridgeService.start(this)
        refresh()
    }

    override fun onStop() {
        BridgeState.listener = null
        super.onStop()
    }

    /** Une seule action proposée à la fois : la prochaine chose utile à faire. */
    private fun refresh() {
        val mac = store.mac
        val asleepBattery = !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        val (label, action) = when {
            !hasLocalNetwork() -> "Autoriser le réseau local" to ::askPermissions
            mac == null -> "Associer mon Mac" to ::scan
            store.sendEnabled && !hasCapture() -> "Activer dans Accessibilité" to ::openAccessibility
            asleepBattery -> "Autoriser en arrière-plan" to ::askBattery
            store.bluetooth && !BluetoothFinder.isAllowed(this) -> "Autoriser le Bluetooth" to ::askBluetooth
            else -> null to {}
        }
        findViewById<Button>(R.id.action).apply {
            text = label
            visibility = if (label == null) View.GONE else View.VISIBLE
            setOnClickListener { action() }
        }
        val idle = BridgeState.status == BridgeState.STOPPED
        findViewById<TextView>(R.id.status).text = when {
            mac == null && idle -> "Reliez votre Mac"
            BridgeState.connected -> "Connecté"
            mac != null && !store.enabled -> "En pause"
            else -> BridgeState.status
        }
        findViewById<TextView>(R.id.detail).text = when {
            !hasLocalNetwork() -> "clip-bridge en a besoin pour joindre le Mac sur le Wi-Fi."
            mac == null -> "Sur le Mac, cliquez sur l'icône clip-bridge, puis « Associer un téléphone »."
            store.sendEnabled && !hasCapture() -> "Pour envoyer vos copies, activez clip-bridge dans la page Accessibilité."
            BridgeState.connected && BridgeState.imageWaits -> "Image en attente du Wi-Fi"
            BridgeState.connected -> mac.name + if (BridgeState.overBluetooth) " · en Bluetooth" else " · en Wi-Fi"
            else -> mac.name
        }
        findViewById<View>(R.id.dot).backgroundTintList = ColorStateList.valueOf(getColor(if (BridgeState.connected) R.color.accent else R.color.line))
        findViewById<View>(R.id.settings).visibility = if (mac == null) View.GONE else View.VISIBLE
        findViewById<View>(R.id.row_exclusions).visibility = if (store.sendEnabled) View.VISIBLE else View.GONE
        findViewById<Switch>(R.id.receive).isChecked = store.enabled
        findViewById<Switch>(R.id.send).isChecked = store.sendEnabled
        findViewById<Switch>(R.id.images).isChecked = store.images
        findViewById<View>(R.id.row_images).stateDescription = if (store.images) "Activé" else "Désactivé"
        findViewById<Switch>(R.id.bluetooth).isChecked = store.bluetooth
        findViewById<View>(R.id.row_bluetooth).stateDescription = if (store.bluetooth) "Activé" else "Désactivé"
        findViewById<View>(R.id.row_receive).stateDescription = if (store.enabled) "Activé" else "Désactivé"
        findViewById<View>(R.id.row_send).stateDescription = if (store.sendEnabled) "Activé" else "Désactivé"
    }

    private fun hasLocalNetwork() = Build.VERSION.SDK_INT < 37 ||
        checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    private fun hasCapture() = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        .orEmpty().split(":").any { ComponentName.unflattenFromString(it)?.packageName == packageName }

    private fun openAccessibility() = startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))

    private fun askPermissions() {
        val wanted = buildList {
            add(Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT >= 37) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) requestPermissions(wanted.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == BLUETOOTH) {
            if (BluetoothFinder.isAllowed(this)) BridgeService.bluetoothChanged()
            // Refus définitif : Android n'affiche plus la demande, il reste la page de l'appli.
            else if (results.isNotEmpty() && !shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT))
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        refresh()
    }

    private fun askBluetooth() = requestPermissions(BluetoothFinder.PERMISSIONS, BLUETOOTH)

    private fun askCapture() {
        AlertDialog.Builder(this).setTitle("Envoyer mes copies au Mac")
            .setMessage("Android demande le service d'accessibilité pour repérer vos copies. clip-bridge lit alors le texte copié et l'envoie chiffré à votre Mac, sur le Wi-Fi.\n\n" +
                "Il ne lit pas le contenu de l'écran. Les copies marquées sensibles et celles des applis exclues ne partent pas.")
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Continuer") { _, _ ->
                store.sendEnabled = true
                refresh()
                if (!hasCapture()) openAccessibility()
            }.show()
    }

    private fun askUnpair() {
        AlertDialog.Builder(this).setTitle("Dissocier ce Mac ?")
            .setMessage("Il faudra scanner un nouveau code pour le relier. Pensez aussi à dissocier le téléphone sur le Mac.")
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Dissocier") { _, _ -> BridgeService.stop(this); store.forget(); refresh() }.show()
    }

    @SuppressLint("BatteryLife")
    private fun askBattery() = startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))

    @Suppress("DEPRECATION")
    private fun scan() {
        IntentIntegrator(this).setDesiredBarcodeFormats(IntentIntegrator.QR_CODE).setOrientationLocked(false)
            .setBeepEnabled(false).setPrompt("Visez le code affiché sur le Mac").initiateScan()
    }

    @Deprecated("API utilisée par le lecteur de QR code")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val content = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)?.contents ?: return
        if (PairingCode.parse(content) == null) {
            AlertDialog.Builder(this).setMessage("Ce n'est pas un code clip-bridge valide.").setPositiveButton("OK", null).show()
            return
        }
        store.enabled = true
        BridgeService.start(this, content)
    }
}

private const val BLUETOOTH = 2

/** Ajoute la place des barres système à la marge déjà prévue. */
fun View.padForSystemBars() {
    val (left, top, right, bottom) = listOf(paddingLeft, paddingTop, paddingRight, paddingBottom)
    setOnApplyWindowInsetsListener { v, insets ->
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        v.setPadding(left + bars.left, top + bars.top, right + bars.right, bottom + bars.bottom)
        insets
    }
}
