package dev.clipbridge.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import com.google.zxing.integration.android.IntentIntegrator

class MainActivity : Activity() {
    private lateinit var store: PairingStore
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var enabled: Switch
    private lateinit var send: Switch
    private lateinit var exclusions: Button
    private lateinit var pair: Button
    private lateinit var battery: Button
    private lateinit var unpair: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = PairingStore(this)
        val pad = (24 * resources.displayMetrics.density).toInt()
        title = TextView(this).apply { textSize = 24f }
        status = TextView(this).apply { textSize = 16f; setPadding(0, pad / 3, 0, pad) }
        enabled = Switch(this).apply {
            text = "Recevoir les copies du Mac"
            textSize = 16f
            setOnClickListener {
                store.enabled = isChecked
                if (isChecked) BridgeService.start(this@MainActivity) else BridgeService.stop(this@MainActivity)
            }
        }
        send = Switch(this).apply {
            text = "Envoyer mes copies au Mac"
            textSize = 16f
            setOnClickListener { if (isChecked) askCapture() else { store.sendEnabled = false; refresh() } }
        }
        exclusions = button("Applis exclues") { startActivity(Intent(this, ExclusionsActivity::class.java)) }
        pair = button("Associer mon Mac") { if (hasLocalNetwork()) scan() else askPermissions() }
        battery = button("Autoriser en arrière-plan") { askBattery() }
        unpair = button("Dissocier ce Mac") {
            AlertDialog.Builder(this).setMessage("Dissocier ce Mac ? Il faudra scanner un nouveau code. Pensez aussi à dissocier le téléphone sur le Mac.")
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Dissocier") { _, _ -> BridgeService.stop(this); store.forget(); refresh() }.show()
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                v.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
                insets
            }
            listOf(title, status, enabled, send, exclusions, pair, battery, unpair).forEach {
                addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = pad / 3 })
            }
        })
        if (savedInstanceState == null) askPermissions()
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply { text = label; isAllCaps = false; setOnClickListener { action() } }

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

    private fun refresh() {
        val mac = store.mac
        title.text = mac?.name ?: "clip-bridge"
        status.text = when {
            !hasLocalNetwork() -> "Autorisez l'accès aux appareils à proximité pour joindre le Mac."
            mac == null && BridgeState.status == "Arrêté" -> "Sur le Mac, ouvrez clip-bridge puis « Associer un téléphone… »."
            store.sendEnabled && !hasCapture() -> BridgeState.status + "\nActivez clip-bridge dans Accessibilité pour envoyer vos copies."
            else -> BridgeState.status
        }
        enabled.isChecked = store.enabled
        enabled.visibility = if (mac != null) View.VISIBLE else View.GONE
        unpair.visibility = enabled.visibility
        send.visibility = enabled.visibility
        send.isChecked = store.sendEnabled
        exclusions.visibility = if (mac != null && store.sendEnabled) View.VISIBLE else View.GONE
        pair.text = if (mac == null) "Associer mon Mac" else "Associer un autre Mac"
        val ignored = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        battery.visibility = if (mac != null && !ignored) View.VISIBLE else View.GONE
    }

    private fun hasLocalNetwork() = checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED ||
        android.os.Build.VERSION.SDK_INT < 37

    private fun askPermissions() {
        val wanted = buildList {
            add(Manifest.permission.POST_NOTIFICATIONS)
            if (android.os.Build.VERSION.SDK_INT >= 37) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) requestPermissions(wanted.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        refresh()
    }

    private fun hasCapture() = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        .orEmpty().split(":").any { android.content.ComponentName.unflattenFromString(it)?.packageName == packageName }

    private fun askCapture() {
        AlertDialog.Builder(this).setTitle("Envoyer mes copies au Mac")
            .setMessage("Android demande le service d'accessibilité pour repérer vos copies. clip-bridge lit alors le texte copié et l'envoie chiffré à votre Mac, sur le Wi-Fi.\n\n" +
                "Il ne lit pas le contenu de l'écran. Les copies marquées sensibles et celles des applis exclues ne partent pas.")
            .setNegativeButton("Annuler") { _, _ -> refresh() }
            .setOnCancelListener { refresh() }
            .setPositiveButton("Continuer") { _, _ ->
                store.sendEnabled = true
                refresh()
                if (!hasCapture()) startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }.show()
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
