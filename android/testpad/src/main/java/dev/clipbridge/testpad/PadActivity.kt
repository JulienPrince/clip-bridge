package dev.clipbridge.testpad

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Bundle
import android.os.PersistableBundle
import android.util.Log
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import java.security.MessageDigest

/** Simule les copies d'une appli ordinaire. Le texte vient de l'extra « t ». */
class PadActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val value = intent.getStringExtra("t") ?: "essai"
        // Extra « n » : copie un long texte de n fois 14 octets à la place.
        val repeat = intent.getIntExtra("n", 0)
        val copied = if (repeat > 0) "abc é 🎁 ".repeat(repeat) else value
        // Empreinte de chaque copie reçue, pour la comparer à celle du Mac.
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard.addPrimaryClipChangedListener {
            val text = runCatching { clipboard.primaryClip?.getItemAt(0)?.text }.getOrNull()?.toString() ?: return@addPrimaryClipChangedListener
            Log.i("testpad", "RECU " + MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) })
        }
        fun copy(sensitive: Boolean) {
            val clip = ClipData.newPlainText("test", copied)
            if (sensitive) clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
            getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 400, 60, 60)
            addView(EditText(context).apply { setText(value) })
            addView(Button(context).apply { text = "NORMAL"; setOnClickListener { copy(false) } })
            addView(Button(context).apply { text = "SENSIBLE"; setOnClickListener { copy(true) } })
        })
    }
}
