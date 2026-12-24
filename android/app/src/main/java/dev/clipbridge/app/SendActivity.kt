package dev.clipbridge.app

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.service.quicksettings.TileService
import android.widget.Toast

/** Envoi manuel : tuile des réglages rapides ou menu Partager. */
class SendActivity : Activity() {
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == Intent.ACTION_SEND) finishWith(intent.getStringExtra(Intent.EXTRA_TEXT))
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus || done) return
        when (val result = ClipReader.read(this)) {
            is ClipReader.Result.Text -> finishWith(result.text)
            ClipReader.Result.Sensitive -> finishWith(null, "Copie sensible : non envoyée")
            else -> finishWith(null)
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
