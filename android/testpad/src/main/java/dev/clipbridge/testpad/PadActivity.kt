package dev.clipbridge.testpad

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Bundle
import android.os.PersistableBundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout

/** Simule les copies d'une appli ordinaire. Le texte vient de l'extra « t ». */
class PadActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val value = intent.getStringExtra("t") ?: "essai"
        fun copy(sensitive: Boolean) {
            val clip = ClipData.newPlainText("test", value)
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
