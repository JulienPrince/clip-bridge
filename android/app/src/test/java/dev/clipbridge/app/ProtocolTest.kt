package dev.clipbridge.app

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetAddress
import java.net.Socket

class ProtocolTest {
    private fun vectors(): List<Map<String, String>> {
        val all = mutableListOf<Map<String, String>>()
        var current = mutableMapOf<String, String>()
        javaClass.getResource("/noise-vectors.txt")!!.readText().lines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach {
            val key = it.substringBefore("=")
            if (key == "end") { all += current; current = mutableMapOf() } else current[key] = it.substringAfter("=")
        }
        return all
    }

    private fun Map<String, String>.hex(key: String) = getValue(key).hexToByteArray()
    private fun initiator(v: Map<String, String>) = NoiseInitiator(
        v.hex("init_static"), v.hex("init_remote_static"), v.hex("init_prologue"), v["psk"]?.hexToByteArray(), v.hex("init_ephemeral"))

    @Test fun publicNoiseVectors() {
        assertEquals(2, vectors().size)
        for (v in vectors()) {
            val noise = initiator(v)
            assertArrayEquals(v.hex("ciphertext0"), noise.writeMessage1(v.hex("payload0")))
            val (payload, t) = noise.readMessage2(v.hex("ciphertext1"))
            assertArrayEquals(v.hex("payload1"), payload)
            assertArrayEquals(v.hex("handshake_hash"), t.handshakeHash)
            for (i in 2..5) {
                if (i % 2 == 0) assertArrayEquals(v.hex("ciphertext$i"), t.send.encrypt(v.hex("payload$i")))
                else assertArrayEquals(v.hex("payload$i"), t.receive.decrypt(v.hex("ciphertext$i")))
            }
        }
    }

    @Test fun tamperedReplyIsRejected() {
        for (v in vectors()) {
            val noise = initiator(v)
            noise.writeMessage1(v.hex("payload0"))
            val reply = v.hex("ciphertext1").also { it[40] = (it[40] + 1).toByte() }
            assertThrows(java.security.GeneralSecurityException::class.java) { noise.readMessage2(reply) }
        }
    }

    @Test fun onlyPrivateAddresses() {
        listOf("10.0.0.1", "172.16.0.1", "172.31.9.9", "192.168.1.5", "169.254.1.1").forEach { assertNotNull(it, LocalAddress.parse(it)) }
        listOf("8.8.8.8", "172.32.0.1", "172.15.0.1", "192.169.0.1", "exemple.fr", "1.2.3", "::1").forEach { assertNull(it, LocalAddress.parse(it)) }
        assertFalse(LocalAddress.isPrivate(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))))
    }

    @Test fun pairingCodeRejectsInternetAndGarbage() {
        val key = "A".repeat(43)
        fun code(host: String) = PairingCode.parse("clipbridge://pair?v=1&k=$key&s=$key&p=47823&h=$host&n=Mon%20Mac")
        assertEquals("Mon Mac", code("192.168.1.2")!!.macName)
        assertNull(code("8.8.8.8"))
        assertNull(PairingCode.parse("https://exemple.fr"))
        assertNull(PairingCode.parse("n'importe quoi"))
    }

    @Test fun recognisesCopySignals() {
        listOf("Copier", "copy", "Copier le lien", "Copy link address").forEach { assertTrue(it, CopySignals.isCopyButton(it)) }
        listOf("Copyright", "Coller", "Photocopier", "", null).forEach { assertFalse("$it", CopySignals.isCopyButton(it)) }
        listOf("Texte copié", "Copied to clipboard", "Adresse copiée.").forEach { assertTrue(it, CopySignals.isConfirmation(it)) }
        listOf("Copier", "Message envoyé", null).forEach { assertFalse("$it", CopySignals.isConfirmation(it)) }
    }

    @Test fun sensitiveAppsAreExcludedByDefault() {
        listOf("com.google.android.apps.walletnfcrel", "com.paypal.android.p2pmobile", "com.x8bit.bitwarden", "com.google.android.apps.authenticator2")
            .forEach { assertTrue(it, Exclusions.isExcluded(it, emptySet(), emptySet())) }
        assertFalse(Exclusions.isExcluded("com.whatsapp", emptySet(), emptySet()))
        assertTrue(Exclusions.isExcluded("com.whatsapp", setOf("com.whatsapp"), emptySet()))
        assertFalse(Exclusions.isExcluded("com.paypal.android.p2pmobile", emptySet(), setOf("com.paypal.android.p2pmobile")))
    }

    @Test fun imagesOnTheWire() {
        val id = ByteArray(16) { 1 }
        fun roundTrip(m: Message): Message? {
            val key = ByteArray(32) { 7 }
            val sealed = Wire.seal(m, CipherState(key))
            val input = CipherState(key)
            val assembler = Wire.Assembler()
            var offset = 0
            var result: Message? = null
            while (offset < sealed.size) {
                val n = (sealed[offset].toInt() and 0xff shl 8) or (sealed[offset + 1].toInt() and 0xff)
                result = assembler.add(input.decrypt(sealed.copyOfRange(offset + 2, offset + 2 + n)))
                offset += 2 + n
            }
            return result
        }
        val data = ByteArray(Wire.MAX_IMAGE) { it.toByte() }
        val image = roundTrip(Message.Image(id, ImageFormat.JPEG, data)) as Message.Image
        assertArrayEquals(data, image.data)
        assertEquals(ImageFormat.JPEG, image.format)
        assertThrows(IllegalArgumentException::class.java) { Wire.seal(Message.Image(id, ImageFormat.PNG, ByteArray(Wire.MAX_IMAGE + 100)), CipherState(ByteArray(32))) }
        // La limite du texte n'a pas bougé, même découpé par un émetteur malveillant.
        val assembler = Wire.Assembler()
        assertThrows(java.net.ProtocolException::class.java) { repeat(20) { assembler.add(byteArrayOf(0, 2) + ByteArray(64_000)) } }
        assertThrows(java.net.ProtocolException::class.java) { Wire.decode(byteArrayOf(6) + id + byteArrayOf(9, 1)) }
        assertFalse(Wire.acceptsImages(ByteArray(0))) // Version 0.4.0 en face.
        assertNull(ImageFormat.sniff("pas une image".toByteArray()))
    }

    /** Même valeur attendue côté Mac (CoreTests.swift). */
    @Test fun bluetoothServiceId() {
        assertEquals("0de732b7-d3fc-018f-4f28-c2de8b92dea0", bluetoothServiceId(ByteArray(32) { 7 }).toString())
    }

    /** Vraie connexion avec le serveur Swift, lancée par scripts/test-interop.sh. */
    @Test fun talksToSwiftServer() {
        val uri = System.getenv("CLIPBRIDGE_URI")
        assumeTrue("CLIPBRIDGE_URI absent", !uri.isNullOrBlank())
        val code = PairingCode.parse(uri!!)!!
        val expected = "Été à Noël 🎄 " + "abc é 🎁 ".repeat(20_000)
        val phone = X25519.newPrivateKey()

        fun connect(key: ByteArray, secret: ByteArray?) = BridgeConnection(Socket(code.hosts[0], code.port)).also {
            assertEquals("Mac de test", it.handshake(key, code.macKey, secret, "Pixel de test"))
        }
        fun receive(link: BridgeConnection, wanted: (String) -> Boolean = { true }): String {
            var text: String? = null
            runCatching { link.run(5_000) { if (wanted(it)) { text = it; link.close() } } }
            return text ?: error("aucune copie reçue")
        }

        // Mauvais secret et téléphone inconnu : refusés.
        assertThrows(Exception::class.java) { connect(phone, ByteArray(32)) }
        assertThrows(Exception::class.java) { connect(phone, null) }
        // Association, réception d'un long texte, puis reconnexion sans QR code.
        assertEquals(expected, receive(connect(phone, code.secret)))
        assertEquals(expected, receive(connect(phone, null)))
        // Téléphone vers Mac : le serveur de test renvoie en écho ce qu'il reçoit.
        val link = connect(phone, null)
        val sent = "Du téléphone : ça marche 📱 " + "é".repeat(100_000)
        link.send(Message.Clip(ByteArray(16) { 9 }, sent))
        var acked: ByteArray? = null
        var echo: String? = null
        runCatching { link.run(5_000, onAck = { acked = it }) { if (it.startsWith("écho")) { echo = it; link.close() } } }
        assertEquals("écho $sent", echo)
        assertArrayEquals(ByteArray(16) { 9 }, acked)
        // Image de 10 Mo, renvoyée en écho.
        val imageLink = connect(phone, null)
        assertTrue(imageLink.acceptsImages)
        val picture = ByteArray(Wire.MAX_IMAGE) { (it * 31).toByte() }
        imageLink.send(Message.Image(ByteArray(16) { 8 }, ImageFormat.PNG, picture))
        var back: Message.Image? = null
        runCatching { imageLink.run(5_000, onImage = { back = it; imageLink.close() }) {} }
        assertArrayEquals(picture, back!!.data)
        // Le code ne sert qu'une fois.
        assertThrows(Exception::class.java) { connect(X25519.newPrivateKey(), code.secret) }
    }
}
