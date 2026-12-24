package dev.clipbridge.app

import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder
import java.net.ProtocolException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Base64

sealed interface Message {
    data class Hello(val name: String) : Message
    /** Une copie, gardée jusqu'à son accusé de réception. */
    sealed interface Copy : Message { val id: ByteArray }
    class Clip(override val id: ByteArray, val text: String) : Copy
    class Image(override val id: ByteArray, val format: ImageFormat, val data: ByteArray) : Copy
    data object Ping : Message
    data object Pong : Message
    class Ack(val id: ByteArray) : Message
}

object Wire {
    val MAGIC = "CLB1".toByteArray()
    const val MAX_TEXT = 1_048_576
    const val MAX_IMAGE = 10_485_760
    /** Annoncé dans la charge utile du handshake : cet appareil sait recevoir des images. */
    val CAPABILITIES = byteArrayOf(1)
    fun acceptsImages(capabilities: ByteArray) = capabilities.isNotEmpty() && capabilities[0].toInt() and 1 == 1

    /** La limite haute ne vaut que pour les images (type 6). */
    private fun maxMessage(type: Byte) = (if (type.toInt() == 6) MAX_IMAGE else MAX_TEXT) + 64
    private const val CHUNK = 65_000

    fun encode(m: Message): ByteArray = when (m) {
        is Message.Hello -> byteArrayOf(1) + m.name.toByteArray()
        is Message.Clip -> byteArrayOf(2) + m.id + m.text.toByteArray()
        is Message.Image -> byteArrayOf(6) + m.id + m.format.code + m.data
        Message.Ping -> byteArrayOf(3)
        Message.Pong -> byteArrayOf(4)
        is Message.Ack -> byteArrayOf(5) + m.id
    }

    fun decode(data: ByteArray): Message {
        if (data.isEmpty()) throw ProtocolException("message vide")
        val body = data.copyOfRange(1, data.size)
        return when (data[0].toInt()) {
            1 -> if (body.size <= 256) Message.Hello(utf8(body)) else throw ProtocolException("nom trop long")
            2 -> if (body.size > 16) Message.Clip(body.copyOf(16), utf8(body.copyOfRange(16, body.size))) else throw ProtocolException("copie vide")
            3 -> Message.Ping
            4 -> Message.Pong
            5 -> if (body.size == 16) Message.Ack(body) else throw ProtocolException("accusé invalide")
            6 -> {
                val format = if (body.size > 17) ImageFormat.of(body[16]) else null
                Message.Image(body.copyOf(16), format ?: throw ProtocolException("image invalide"), body.copyOfRange(17, body.size))
            }
            else -> throw ProtocolException("type inconnu")
        }
    }

    private fun utf8(bytes: ByteArray) = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()

    fun frame(body: ByteArray) = byteArrayOf((body.size shr 8).toByte(), body.size.toByte()) + body

    fun seal(m: Message, cipher: CipherState): ByteArray {
        val data = encode(m)
        require(data.size <= maxMessage(data[0]))
        val out = ByteArrayOutputStream()
        var offset = 0
        do {
            val end = minOf(offset + CHUNK, data.size)
            val last: Byte = if (end == data.size) 1 else 0
            out.write(frame(cipher.encrypt(byteArrayOf(last) + data.copyOfRange(offset, end))))
            offset = end
        } while (offset < data.size)
        return out.toByteArray()
    }

    class Assembler {
        private val buffer = ByteArrayOutputStream()
        private var limit = 0
        fun add(chunk: ByteArray): Message? {
            if (chunk.isEmpty() || chunk[0] !in 0..1) throw ProtocolException("morceau invalide")
            if (buffer.size() == 0 && chunk.size > 1) limit = maxMessage(chunk[1])
            if (buffer.size() + chunk.size - 1 > limit) throw ProtocolException("message trop long")
            buffer.write(chunk, 1, chunk.size - 1)
            if (chunk[0].toInt() == 0) return null
            return decode(buffer.toByteArray().also { buffer.reset() })
        }
    }
}

object LocalAddress {
    /** Seules les adresses IPv4 privées sont acceptées : jamais Internet. */
    fun isPrivate(address: InetAddress): Boolean {
        if (address !is Inet4Address) return false
        val b = address.address.map { it.toInt() and 0xff }
        return b[0] == 10 || b[0] == 127 || (b[0] == 172 && b[1] in 16..31) || (b[0] == 192 && b[1] == 168) || (b[0] == 169 && b[1] == 254)
    }

    /** Lit une adresse IPv4 écrite en chiffres, sans jamais interroger un DNS. */
    fun parse(text: String): InetAddress? {
        val parts = text.split(".").map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return null }
        if (parts.size != 4) return null
        return InetAddress.getByAddress(ByteArray(4) { parts[it].toByte() }).takeIf(::isPrivate)
    }
}

class PairingCode(val macKey: ByteArray, val secret: ByteArray, val port: Int, val hosts: List<InetAddress>, val macName: String) {
    companion object {
        fun parse(text: String): PairingCode? = runCatching {
            val uri = URI(text)
            require(uri.scheme == "clipbridge" && uri.host == "pair")
            val q = uri.rawQuery.split("&").associate {
                it.substringBefore("=") to URLDecoder.decode(it.substringAfter("=", "").replace("+", "%2B"), "UTF-8")
            }
            require(q["v"] == "1")
            val key = Base64.getUrlDecoder().decode(q.getValue("k"))
            val secret = Base64.getUrlDecoder().decode(q.getValue("s"))
            val port = q.getValue("p").toInt()
            val hosts = q.getValue("h").split(",").mapNotNull(LocalAddress::parse)
            require(key.size == 32 && secret.size == 32 && port in 1..65535 && hosts.isNotEmpty())
            PairingCode(key, secret, port, hosts, q["n"].orEmpty().take(60).ifBlank { "Mac" })
        }.getOrNull()
    }
}

fun serviceName(macKey: ByteArray) = "clip-bridge-" + MessageDigest.getInstance("SHA-256").digest(macKey).copyOf(4).toHexString()
