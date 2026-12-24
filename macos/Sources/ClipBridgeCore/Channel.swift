import CoreBluetooth
import Foundation
import Network

/// Un flux d'octets vers un téléphone, en Wi-Fi ou en Bluetooth. Tout se passe sur la file du serveur.
protocol Channel: AnyObject {
    var link: BridgeServer.Link { get }
    func start(queue: DispatchQueue, onClose: @escaping () -> Void)
    /// Donne exactement `count` octets, ou nil si le flux est coupé.
    func read(_ count: Int, _ done: @escaping (Data?) -> Void)
    func write(_ data: Data, onError: @escaping () -> Void)
    func cancel()
}

final class NetworkChannel: Channel {
    let link = BridgeServer.Link.wifi
    private let connection: NWConnection

    init(_ connection: NWConnection) { self.connection = connection }

    func start(queue: DispatchQueue, onClose: @escaping () -> Void) {
        connection.stateUpdateHandler = { state in
            switch state {
            case .failed, .cancelled: onClose()
            default: break
            }
        }
        connection.start(queue: queue)
    }

    func read(_ count: Int, _ done: @escaping (Data?) -> Void) {
        connection.receive(minimumIncompleteLength: count, maximumLength: count) { data, _, _, error in
            done(error == nil && data?.count == count ? data : nil)
        }
    }

    func write(_ data: Data, onError: @escaping () -> Void) {
        connection.send(content: data, completion: .contentProcessed { if $0 != nil { onError() } })
    }

    func cancel() {
        connection.stateUpdateHandler = nil
        connection.cancel()
    }
}

final class BluetoothChannel: NSObject, Channel, StreamDelegate {
    let link = BridgeServer.Link.bluetooth
    private let channel: CBL2CAPChannel // À garder : le canal se ferme quand il est libéré.
    private let input: InputStream
    private let output: OutputStream
    private var onClose: (() -> Void)?
    private var incoming = Data()
    private var outgoing: [Data] = []
    private var offset = 0
    private var wanted: (count: Int, done: (Data?) -> Void)?
    private var delivering = false
    private var closed = false

    init?(_ channel: CBL2CAPChannel) {
        guard let input = channel.inputStream, let output = channel.outputStream else { return nil }
        self.channel = channel
        self.input = input
        self.output = output
    }

    func start(queue: DispatchQueue, onClose: @escaping () -> Void) {
        self.onClose = onClose
        input.delegate = self
        output.delegate = self
        CFReadStreamSetDispatchQueue(input, queue)
        CFWriteStreamSetDispatchQueue(output, queue)
        input.open()
        output.open()
    }

    func read(_ count: Int, _ done: @escaping (Data?) -> Void) {
        guard !closed else { return done(nil) }
        wanted = (count, done)
        deliver()
    }

    func write(_ data: Data, onError: @escaping () -> Void) {
        guard !closed else { return onError() }
        outgoing.append(data)
        pump()
    }

    func cancel() {
        guard !closed else { return }
        closed = true
        onClose = nil
        wanted = nil
        outgoing = []
        input.delegate = nil
        output.delegate = nil
        input.close()
        output.close()
        CFReadStreamSetDispatchQueue(input, nil)
        CFWriteStreamSetDispatchQueue(output, nil)
    }

    func stream(_ stream: Stream, handle event: Stream.Event) {
        switch event {
        case .hasBytesAvailable: receive()
        case .hasSpaceAvailable: pump()
        case .endEncountered, .errorOccurred: onClose?()
        default: break
        }
    }

    private func receive() {
        var buffer = [UInt8](repeating: 0, count: 16_384)
        while !closed, input.hasBytesAvailable {
            let n = input.read(&buffer, maxLength: buffer.count)
            guard n > 0 else { break }
            incoming.append(contentsOf: buffer[0..<n])
            deliver()
        }
    }

    private func deliver() {
        guard !delivering else { return }
        delivering = true
        defer { delivering = false }
        while let (count, done) = wanted, incoming.count >= count {
            wanted = nil
            let data = Data(incoming.prefix(count))
            incoming = Data(incoming.dropFirst(count))
            done(data)
        }
    }

    private func pump() {
        while !closed, let first = outgoing.first, output.hasSpaceAvailable {
            let n = first.withUnsafeBytes { output.write($0.bindMemory(to: UInt8.self).baseAddress! + offset, maxLength: first.count - offset) }
            guard n > 0 else { return }
            offset += n
            if offset == first.count { outgoing.removeFirst(); offset = 0 }
        }
    }
}
