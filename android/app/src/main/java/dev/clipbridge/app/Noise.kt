package dev.clipbridge.app

// Côté initiateur de Noise IK et IKpsk2 (25519, AESGCM, SHA256). Vérifié avec les vecteurs publics.

import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object X25519 {
    private val PRIVATE_PREFIX = "302e020100300506032b656e04220420".hexToByteArray()
    private val PUBLIC_PREFIX = "302a300506032b656e032100".hexToByteArray()
    private val BASE_POINT = ByteArray(32).also { it[0] = 9 }

    fun newPrivateKey(): ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }
    fun publicKey(privateKey: ByteArray): ByteArray = agree(privateKey, BASE_POINT)

    fun agree(privateKey: ByteArray, publicKey: ByteArray): ByteArray {
        require(privateKey.size == 32 && publicKey.size == 32)
        val factory = KeyFactory.getInstance("XDH")
        val secret = KeyAgreement.getInstance("XDH").run {
            init(factory.generatePrivate(PKCS8EncodedKeySpec(PRIVATE_PREFIX + privateKey)))
            doPhase(factory.generatePublic(X509EncodedKeySpec(PUBLIC_PREFIX + publicKey)), true)
            generateSecret()
        }
        if (secret.all { it == 0.toByte() }) throw GeneralSecurityException("clé publique invalide")
        return secret
    }
}

class CipherState(key: ByteArray) {
    private val key = SecretKeySpec(key, "AES")
    private var counter = 0L

    private fun run(mode: Int, data: ByteArray, ad: ByteArray): ByteArray {
        check(counter != Long.MAX_VALUE)
        val nonce = ByteBuffer.allocate(12).putInt(0).putLong(counter++).array()
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(mode, key, GCMParameterSpec(128, nonce))
            updateAAD(ad)
            doFinal(data)
        }
    }

    fun encrypt(plaintext: ByteArray, ad: ByteArray = ByteArray(0)) = run(Cipher.ENCRYPT_MODE, plaintext, ad)
    fun decrypt(message: ByteArray, ad: ByteArray = ByteArray(0)) = run(Cipher.DECRYPT_MODE, message, ad)
}

class NoiseTransport(val send: CipherState, val receive: CipherState, val handshakeHash: ByteArray)

class NoiseInitiator(
    private val staticKey: ByteArray,
    private val remoteStatic: ByteArray,
    prologue: ByteArray,
    private val psk: ByteArray? = null,
    private val ephemeral: ByteArray = X25519.newPrivateKey(),
) {
    private var hash = (if (psk == null) "Noise_IK_25519_AESGCM_SHA256" else "Noise_IKpsk2_25519_AESGCM_SHA256").toByteArray().copyOf(32)
    private var chainingKey = hash
    private lateinit var cipher: CipherState

    init {
        mixHash(prologue)
        mixHash(remoteStatic)
    }

    private fun mixHash(data: ByteArray) {
        hash = MessageDigest.getInstance("SHA-256").digest(hash + data)
    }

    private fun hkdf(input: ByteArray, count: Int): List<ByteArray> {
        fun mac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
        val temp = mac(chainingKey, input)
        val out = mutableListOf<ByteArray>()
        for (i in 1..count) out += mac(temp, (out.lastOrNull() ?: ByteArray(0)) + i.toByte())
        return out
    }

    private fun mixKey(input: ByteArray) {
        val (ck, k) = hkdf(input, 2)
        chainingKey = ck
        cipher = CipherState(k)
    }

    private fun encryptAndHash(data: ByteArray) = cipher.encrypt(data, hash).also(::mixHash)
    private fun decryptAndHash(data: ByteArray) = cipher.decrypt(data, hash).also { mixHash(data) }

    /** Message 1 : e, es, s, ss */
    fun writeMessage1(payload: ByteArray = ByteArray(0)): ByteArray {
        val e = X25519.publicKey(ephemeral)
        mixHash(e)
        if (psk != null) mixKey(e)
        mixKey(X25519.agree(ephemeral, remoteStatic))
        val s = encryptAndHash(X25519.publicKey(staticKey))
        mixKey(X25519.agree(staticKey, remoteStatic))
        return e + s + encryptAndHash(payload)
    }

    /** Message 2 : e, ee, se, (psk) */
    fun readMessage2(message: ByteArray): Pair<ByteArray, NoiseTransport> {
        if (message.size < 48) throw GeneralSecurityException("réponse trop courte")
        val re = message.copyOf(32)
        mixHash(re)
        if (psk != null) mixKey(re)
        mixKey(X25519.agree(ephemeral, re))
        mixKey(X25519.agree(staticKey, re))
        if (psk != null) {
            val (ck, h, k) = hkdf(psk, 3)
            chainingKey = ck
            mixHash(h)
            cipher = CipherState(k)
        }
        val payload = decryptAndHash(message.copyOfRange(32, message.size))
        val (send, receive) = hkdf(ByteArray(0), 2)
        return payload to NoiseTransport(CipherState(send), CipherState(receive), hash)
    }
}
