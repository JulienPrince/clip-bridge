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
import kotlin.concurrent.thread

private fun sha(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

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
            val item = runCatching { clipboard.primaryClip?.getItemAt(0) }.getOrNull() ?: return@addPrimaryClipChangedListener
            val uri = item.uri
            if (uri != null && uri.authority != PadImages.AUTHORITY) thread {
                runCatching { contentResolver.openInputStream(uri)!!.use { it.readBytes() } }
                    .onSuccess { Log.i("testpad", "RECU ${sha(it)} ${contentResolver.getType(uri)}") }
                    .onFailure { Log.i("testpad", "ILLISIBLE ${it.javaClass.simpleName}") }
            }
            item.text?.let { Log.i("testpad", "RECU ${sha(it.toString().toByteArray())}") }
        }
        // Extra « img » : copie une image de ce format (png, jpg, webp), de « px » pixels de côté.
        val image = intent.getStringExtra("img")?.let { format ->
            val bytes = PadImages.create(this, format, intent.getIntExtra("px", 300))
            Log.i("testpad", "PRET ${sha(bytes)} ${bytes.size}")
            PadImages.uri(format)
        }
        fun copy(sensitive: Boolean) {
            val clip = if (image != null) ClipData.newUri(contentResolver, "test", image) else ClipData.newPlainText("test", copied)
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
