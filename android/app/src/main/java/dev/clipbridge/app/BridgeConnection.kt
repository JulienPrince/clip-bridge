package dev.clipbridge.app

import java.io.DataInputStream
import java.io.EOFException
import java.net.ProtocolException
import java.net.Socket
import java.net.SocketTimeoutException

/** Une connexion chiffrée avec le Mac, sur une socket déjà ouverte. Aucune dépendance Android. */
class BridgeConnection(private val socket: Socket) {
    private val input = DataInputStream(socket.getInputStream().buffered())
    private val output = socket.getOutputStream()
    private lateinit var transport: NoiseTransport
    private val assembler = Wire.Assembler()
    @Volatile var lastReceived = System.nanoTime()
        private set

    /** Négocie le chiffrement et renvoie le nom du Mac. Le Mac est authentifié par sa clé. */
    fun handshake(staticKey: ByteArray, macKey: ByteArray, secret: ByteArray?, deviceName: String): String {
        socket.soTimeout = 8_000
        val prologue = Wire.MAGIC + (if (secret != null) 0 else 1).toByte()
        val noise = NoiseInitiator(staticKey, macKey, prologue, secret)
        output.write(prologue + Wire.frame(noise.writeMessage1()))
        output.flush()
        transport = noise.readMessage2(readFrame(input.read())).second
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
    fun run(idleMs: Int = 50_000, onClip: (String) -> Unit) {
        var silent = 0
        while (true) {
            socket.soTimeout = idleMs
            val first = try {
                input.read()
            } catch (e: SocketTimeoutException) {
                if (++silent > 1) throw e
                send(Message.Ping)
                continue
            }
            socket.soTimeout = 15_000
            val chunk = transport.receive.decrypt(readFrame(first))
            silent = 0
            lastReceived = System.nanoTime()
            when (val message = assembler.add(chunk)) {
                is Message.Clip -> { onClip(message.text); send(Message.Ack(message.id)) }
                Message.Ping -> send(Message.Pong)
                else -> Unit
            }
        }
    }

    fun close() = runCatching { socket.close() }
}
