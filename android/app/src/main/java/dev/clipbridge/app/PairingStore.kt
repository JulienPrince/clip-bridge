package dev.clipbridge.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class PairedMac(val key: ByteArray, val name: String, val host: String, val port: Int)

/** Clés chiffrées par l'Android Keystore ; rien n'est sauvegardé hors du téléphone. */
class PairingStore(context: Context) {
    private val prefs = context.getSharedPreferences("bridge", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", true)
        set(value) = prefs.edit().putBoolean("enabled", value).apply()

    /** Envoi du téléphone vers le Mac : désactivé tant que l'utilisateur ne l'a pas demandé. */
    var sendEnabled: Boolean
        get() = prefs.getBoolean("send", false)
        set(value) = prefs.edit().putBoolean("send", value).apply()

    /** Bluetooth en secours quand le Wi-Fi ne marche pas. */
    var bluetooth: Boolean
        get() = prefs.getBoolean("bluetooth", true)
        set(value) = prefs.edit().putBoolean("bluetooth", value).apply()

    /** Images, en Wi-Fi seulement. */
    var images: Boolean
        get() = prefs.getBoolean("images", true)
        set(value) = prefs.edit().putBoolean("images", value).apply()

    private fun set(name: String): Set<String> = prefs.getStringSet(name, null).orEmpty()

    fun isExcluded(packageName: String) = Exclusions.isExcluded(packageName, set("excluded"), set("allowed"))

    fun setExcluded(packageName: String, excluded: Boolean) {
        val (into, from) = if (excluded) "excluded" to "allowed" else "allowed" to "excluded"
        prefs.edit().putStringSet(into, set(into) + packageName).putStringSet(from, set(from) - packageName).apply()
    }

    val mac: PairedMac?
        get() {
            val key = open("mac") ?: return null
            open("static") ?: return null
            return PairedMac(key, prefs.getString("name", null) ?: "Mac", prefs.getString("host", null).orEmpty(), prefs.getInt("port", 0))
        }

    fun staticKey(): ByteArray = open("static") ?: X25519.newPrivateKey().also { prefs.edit().putString("static", seal(it)).commit() }

    fun save(mac: PairedMac) {
        prefs.edit().putString("mac", seal(mac.key)).putString("name", mac.name).putString("host", mac.host).putInt("port", mac.port).commit()
    }

    fun saveAddress(host: String, port: Int) = prefs.edit().putString("host", host).putInt("port", port).apply()

    fun forget() { prefs.edit().remove("mac").remove("static").remove("name").remove("host").remove("port").commit() }

    private fun wrappingKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build()
            )
            generateKey()
        }
    }

    private fun seal(data: ByteArray): String = Cipher.getInstance(AES).run {
        init(Cipher.ENCRYPT_MODE, wrappingKey())
        Base64.getEncoder().encodeToString(iv + doFinal(data))
    }

    private fun open(name: String): ByteArray? {
        val raw = Base64.getDecoder().decode(prefs.getString(name, null) ?: return null)
        return runCatching {
            Cipher.getInstance(AES).run {
                init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(128, raw, 0, 12))
                doFinal(raw, 12, raw.size - 12)
            }
        }.getOrNull()
    }

    private companion object {
        const val ALIAS = "clip-bridge"
        const val AES = "AES/GCM/NoPadding"
    }
}
