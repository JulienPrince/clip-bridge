package dev.clipbridge.app

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.ProtocolException
import java.net.Socket
import java.net.SocketTimeoutException

/** Une connexion chiffrée avec le Mac, sur un flux déjà ouvert. Aucune dépendance Android. */
class BridgeConnection(
    input: InputStream,
    private val output: OutputStream,
    /** Délai maximal d'une lecture ; sans effet en Bluetooth, où BridgeService surveille le silence. */
    private val setTimeout: (Int) -> Unit,
    private val closer: () -> Unit,
) {
    constructor(socket: Socket) : this(socket.getInputStream(), socket.getOutputStream(), { socket.soTimeout = it }, socket::close)

    private val input = DataInputStream(input.buffered())
    private lateinit var transport: NoiseTransport
    private val assembler = Wire.Assembler()
    @Volatile var lastReceived = System.nanoTime()
        private set

    /** Le Mac sait recevoir des images (version 0.5.0 ou plus). */
    @Volatile var acceptsImages = false
        private set

    /** Négocie le chiffrement et renvoie le nom du Mac. Le Mac est authentifié par sa clé. */
    fun handshake(staticKey: ByteArray, macKey: ByteArray, secret: ByteArray?, deviceName: String): String {
        setTimeout(8_000)
        val prologue = Wire.MAGIC + (if (secret != null) 0 else 1).toByte()
        val noise = NoiseInitiator(staticKey, macKey, prologue, secret)
        output.write(prologue + Wire.frame(noise.writeMessage1(Wire.CAPABILITIES)))
        output.flush()
        val (capabilities, ciphers) = noise.readMessage2(readFrame(input.read()))
        transport = ciphers
        acceptsImages = Wire.acceptsImages(capabilities)
        send(Message.Hello(deviceName))
        val hello = generateSequence { assembler.add(transport.receive.decrypt(readFrame(input.read()))) ?: Message.Pong }
            .first { it !== Message.Pong } as? Message.Hello ?: throw ProtocolException("hello attendu")
        return hello.name
    }

    private fun readFrame(first: Int): ByteArray {
        if (first < 0) throw EOFException()
        val size = (first shl 8) or input.readUnsignedByte()
        if (size < 16) throw ProtocolException("trame trop courte")
        return ByteArray(size).also(input::readFully)
    }

    fun send(message: Message) = synchronized(output) {
        output.write(Wire.seal(message, transport.send))
        output.flush()
    }

    /** Lit jusqu'à la coupure. Envoie un ping après un silence, abandonne au deuxième. */
    fun run(
        idleMs: Int = 50_000,
        onAck: (ByteArray) -> Unit = {},
        isNew: (ByteArray) -> Boolean = { true },
        onImage: (Message.Image) -> Unit = {},
        onClip: (String) -> Unit,
    ) {
        var silent = 0
        while (true) {
            setTimeout(idleMs)
            val first = try {
                input.read()
            } catch (e: SocketTimeoutException) {
                if (++silent > 1) throw e
                send(Message.Ping)
                continue
            }
            setTimeout(15_000)
            val chunk = transport.receive.decrypt(readFrame(first))
            silent = 0
            lastReceived = System.nanoTime()
            when (val message = assembler.add(chunk)) {
                is Message.Clip -> { if (isNew(message.id)) onClip(message.text); send(Message.Ack(message.id)) }
                is Message.Image -> { if (isNew(message.id)) onImage(message); send(Message.Ack(message.id)) }
                is Message.Ack -> onAck(message.id)
                Message.Ping -> send(Message.Pong)
                else -> Unit
            }
        }
    }

    fun close() = runCatching { closer() }
}
