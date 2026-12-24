package dev.clipbridge.app

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri

object ClipReader {
    const val LABEL = "clip-bridge"

    sealed interface Result {
        class Text(val text: String, val timestamp: Long) : Result
        class Image(val uri: Uri, val timestamp: Long) : Result
        data object Sensitive : Result
        data object FromMac : Result
        data object Stale : Result
        data object Nothing : Result
    }

    /** À appeler quand une fenêtre de l'appli a le focus. Le contenu n'est lu qu'après les contrôles. */
    fun read(context: Context, maxAgeMs: Long? = null, images: Boolean = true): Result {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val info = clipboard.primaryClipDescription ?: return Result.Nothing
        if (info.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true) return Result.Sensitive
        if (maxAgeMs != null && System.currentTimeMillis() - info.timestamp > maxAgeMs) return Result.Stale
        if (info.label == LABEL) return Result.FromMac
        val item = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
        val text = item?.text?.toString()
        val uri = item?.uri
        // Un navigateur joint souvent l'adresse de l'image comme texte : l'image gagne dans ce cas seulement.
        if (images && uri != null && info.hasMimeType("image/*") && (text.isNullOrEmpty() || isLink(text))) return Result.Image(uri, info.timestamp)
        if (text.isNullOrEmpty() || text.toByteArray().size > Wire.MAX_TEXT) return Result.Nothing
        return Result.Text(text, info.timestamp)
    }

    private fun isLink(text: String) = Regex("(https?|data|content):\\S+", RegexOption.IGNORE_CASE).matches(text)
}
