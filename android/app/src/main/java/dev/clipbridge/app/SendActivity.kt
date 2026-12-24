package dev.clipbridge.app

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.service.quicksettings.TileService
import android.widget.Toast
import kotlin.concurrent.thread

/** Envoi manuel : tuile des réglages rapides ou menu Partager. */
class SendActivity : Activity() {
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action != Intent.ACTION_SEND) return
        val image = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        if (image != null) sendImage(image) else finishWith(intent.getStringExtra(Intent.EXTRA_TEXT))
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus || done) return
        when (val result = ClipReader.read(this)) {
            is ClipReader.Result.Text -> finishWith(result.text)
            is ClipReader.Result.Image -> sendImage(result.uri)
            ClipReader.Result.Sensitive -> finishWith(null, "Copie sensible : non envoyée")
            else -> finishWith(null)
        }
    }

    /** L'activité reste ouverte pendant la lecture : l'accès à l'image s'arrête avec elle. */
    private fun sendImage(uri: Uri) {
        done = true
        if (!PairingStore(this).images) return finishWith(null, "Images désactivées dans clip-bridge")
        thread(name = "clip-bridge-partage") {
            val loaded = runCatching { Images.load(this, uri) }
            runOnUiThread {
                loaded.onSuccess { (data, format) -> finishWith(null, if (BridgeService.offer(data, format)) (if (BridgeState.overBluetooth) "Image en attente du Wi-Fi" else "Image envoyée au Mac") else "Mac non connecté") }
                    .onFailure { finishWith(null, if (it is Images.TooLarge) "Image trop lourde (10 Mo au plus)" else "Image illisible") }
            }
        }
    }

    private fun finishWith(text: String?, message: String? = null) {
        done = true
        val sent = !text.isNullOrEmpty() && text.toByteArray().size <= Wire.MAX_TEXT && BridgeService.offer(text)
        Toast.makeText(this, message ?: if (sent) "Envoyé au Mac" else if (text.isNullOrEmpty()) "Rien à envoyer" else "Mac non connecté", Toast.LENGTH_SHORT).show()
        finish()
    }
}

class SendTile : TileService() {
    override fun onClick() {
        val intent = Intent(this, SendActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivityAndCollapse(PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_IMMUTABLE))
    }
}
