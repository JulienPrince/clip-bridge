// Serveur local : accepte les téléphones associés et leur envoie les copies du Mac.
import Foundation
import Network
import os

private let log = Logger(subsystem: "dev.clipbridge.mac", category: "server")

public final class BridgeServer {
    public enum Link { case wifi, bluetooth }

    public static let defaultPort: UInt16 = 47823
    static let resendWindow: TimeInterval = 1800

    private let identity: Identity
    private let name: String
    private let queue = DispatchQueue(label: "clipbridge.server")
    private var listener: NWListener?
    private var sessions: [ObjectIdentifier: Session] = [:]
    private var offer: PairingOffer?
    private var latest: (id: Data, content: Content, date: Date)?
    private var delivered: [Data: Data] = [:]
    private var lastClip: [Data: Data] = [:]
    private lazy var bluetooth = makeBluetooth()
    private var running = false
    private let advertise: Bool

    /// Appelés sur la file principale.
    public var onChange: (() -> Void)?
    public var onPaired: ((String) -> Void)?
    public var onClip: ((Content) -> Void)?
    public var onBluetoothProblem: ((BluetoothProblem?) -> Void)?
    public private(set) var port: UInt16 = 0

    public init(identity: Identity, name: String, advertise: Bool = true) {
        self.identity = identity
        self.name = String(name.prefix(60))
        self.advertise = advertise
    }

    public func start(port: UInt16 = BridgeServer.defaultPort) {
        queue.async { self.running = true; self.listen(port) }
    }

    /// Relance l'écoute, par exemple au réveil du Mac.
    public func restart() {
        queue.async {
            guard self.running else { return }
            self.sessions.values.forEach { $0.close() }
            self.listen(self.port == 0 ? Self.defaultPort : self.port)
        }
    }

    private func listen(_ wanted: UInt16) {
        listener?.stateUpdateHandler = nil
        listener?.cancel()
        let tcp = NWProtocolTCP.Options()
        // Pas de keepalive TCP : il réveillerait le téléphone. C'est lui qui envoie des pings quand il est actif.
        tcp.noDelay = true
        let parameters = NWParameters(tls: nil, tcp: tcp)
        parameters.allowLocalEndpointReuse = true
        parameters.includePeerToPeer = false
        (parameters.defaultProtocolStack.internetProtocol as? NWProtocolIP.Options)?.version = .v4
        guard let new = try? NWListener(using: parameters, on: NWEndpoint.Port(rawValue: wanted) ?? .any) else {
            return retry(0)
        }
        if advertise {
            new.service = .init(name: LocalNetwork.serviceName(publicKey: identity.key.publicKey.rawRepresentation), type: "_clipbridge._tcp")
        }
        new.stateUpdateHandler = { [weak self, weak new] state in
            guard let self, let new, new === self.listener else { return }
            switch state {
            case .ready:
                self.port = new.port?.rawValue ?? 0
                log.notice("Écoute sur le port \(self.port)")
                self.notify()
            case .failed(let error):
                log.error("Écoute impossible : \(error.localizedDescription)")
                self.retry(error == .posix(.EADDRINUSE) ? 0 : wanted)
            default: break
            }
        }
        new.newConnectionHandler = { [weak self] in self?.accept($0) }
        listener = new
        new.start(queue: queue)
    }

    private func retry(_ port: UInt16) {
        queue.asyncAfter(deadline: .now() + 2) { if self.running { self.listen(port) } }
    }

    private func accept(_ connection: NWConnection) {
        guard LocalNetwork.isPrivate(connection.endpoint) else { return connection.cancel() }
        accept(NetworkChannel(connection))
    }

    func accept(_ channel: Channel) {
        guard sessions.count < 8 else { return channel.cancel() }
        let session = Session(channel: channel, server: self)
        sessions[ObjectIdentifier(session)] = session
        session.start()
    }

    // MARK: - Bluetooth

    /// `on` : module activé. `visible` : le Mac s'annonce aux téléphones à portée.
    public func setBluetooth(on: Bool, visible: Bool) {
        queue.async {
            self.bluetooth.set(on: on, visible: visible)
            if !on { self.sessions.values.filter { $0.channel.link == .bluetooth }.forEach { $0.close() } }
        }
    }

    private func makeBluetooth() -> BluetoothListener {
        let listener = BluetoothListener(publicKey: identity.key.publicKey.rawRepresentation, queue: queue)
        listener.onChannel = { [weak self] in if let channel = BluetoothChannel($0) { self?.accept(channel) } }
        listener.onProblem = { [weak self] problem in DispatchQueue.main.async { self?.onBluetoothProblem?(problem) } }
        return listener
    }

    // MARK: - Association

    public func beginPairing(hosts: [String] = LocalNetwork.addresses(), lifetime: TimeInterval = PairingOffer.lifetime) -> String {
        queue.sync {
            let new = PairingOffer(lifetime: lifetime)
            offer = new
            return new.uri(publicKey: identity.key.publicKey.rawRepresentation, port: port, hosts: hosts, name: name)
        }
    }

    public func cancelPairing() { queue.async { self.offer = nil } }

    public func unpair(_ publicKey: Data) throws {
        try identity.remove(publicKey)
        queue.async {
            self.delivered[publicKey] = nil
            self.lastClip[publicKey] = nil
            self.sessions.values.filter { $0.peer == publicKey }.forEach { $0.close() }
        }
    }

    /// Téléphones connectés, avec le chemin utilisé.
    public var links: [Data: Link] {
        queue.sync { Dictionary(sessions.values.filter(\.ready).map { ($0.peer, $0.channel.link) }, uniquingKeysWith: { first, _ in first }) }
    }

    // MARK: - Envoi

    public func send(_ content: Content) {
        guard content.fits else { return }
        queue.async {
            self.latest = (Data(withUnsafeBytes(of: UUID().uuid) { Data($0) }), content, Date())
            self.sessions.values.filter(\.ready).forEach(self.deliver)
            if case .image = content { self.notify() }
        }
    }

    /// Une image est prête, mais le téléphone n'est joignable qu'en Bluetooth.
    public var imageWaitsForWifi: Bool {
        queue.sync {
            guard let latest, case .image = latest.content, Date().timeIntervalSince(latest.date) < Self.resendWindow else { return false }
            let ready = sessions.values.filter(\.ready)
            return ready.contains { $0.channel.link == .bluetooth && $0.acceptsImages && delivered[$0.peer] != latest.id }
                && !ready.contains { $0.channel.link == .wifi }
        }
    }

    /// Oublie la dernière copie (pause, copie sensible).
    public func forgetLatest() { queue.async { self.latest = nil } }

    private func deliver(to session: Session) {
        guard let latest, Date().timeIntervalSince(latest.date) < Self.resendWindow, delivered[session.peer] != latest.id else { return }
        switch latest.content {
        case .text(let text): session.send(.clip(id: latest.id, text: text))
        case .image(let data, let format):
            // Trop lent en Bluetooth : l'image part à la prochaine connexion Wi-Fi.
            guard session.channel.link == .wifi, session.acceptsImages else { return }
            session.send(.image(id: latest.id, format, data))
        }
    }

    private func notify() { DispatchQueue.main.async { self.onChange?() } }

    // MARK: - Session

    private final class Session {
        let channel: Channel
        unowned let server: BridgeServer
        private var transport: NoiseTransport?
        private var assembler = Wire.Assembler()
        private var pairing = false
        private var pairingSecret: Data?
        private(set) var peer = Data()
        private(set) var ready = false
        private(set) var acceptsImages = false
        private var closed = false
        private var lastSeen = Date()

        init(channel: Channel, server: BridgeServer) {
            self.channel = channel
            self.server = server
        }

        func start() {
            channel.start(queue: server.queue) { [weak self] in self?.close() }
            server.queue.asyncAfter(deadline: .now() + 10) { [weak self] in
                if let self, !self.ready { self.close() }
            }
            read(5) { [weak self] in try self?.preface($0) }
        }

        private func read(_ count: Int, _ next: @escaping (Data) throws -> Void) {
            channel.read(count) { [weak self] data in
                guard let self, !self.closed else { return }
                guard let data else { return self.close() }
                do { try next(data) } catch { self.fail() }
            }
        }

        private func readFrame(_ next: @escaping (Data) throws -> Void) {
            read(2) { [weak self] header in
                let length = Int(header[header.startIndex]) << 8 | Int(header[header.startIndex + 1])
                guard length >= 16 else { throw NoiseError.malformed }
                self?.read(length, next)
            }
        }

        private func preface(_ data: Data) throws {
            guard data.prefix(4) == Wire.magic, let mode = data.last, mode <= 1 else { throw NoiseError.malformed }
            pairing = mode == 0
            if pairing {
                // L'association reste en Wi-Fi : le Bluetooth n'accepte que les téléphones déjà associés.
                guard channel.link == .wifi, let offer = server.offer, offer.isValid() else { throw NoiseError.authentication }
                pairingSecret = offer.secret
            }
            let handshake = NoiseResponder(staticKey: server.identity.key, prologue: Data(data), psk: pairingSecret)
            readFrame { [weak self] message in
                guard let self else { return }
                self.acceptsImages = Wire.acceptsImages(try handshake.readMessage1(message))
                guard self.pairing || self.server.identity.isPaired(handshake.remoteStatic) else { throw NoiseError.authentication }
                self.peer = handshake.remoteStatic
                let (reply, transport) = try handshake.writeMessage2(payload: Wire.capabilities)
                self.transport = transport
                self.write(Wire.frame(reply))
                self.next()
            }
        }

        private func next() {
            readFrame { [weak self] body in
                guard let self else { return }
                let chunk = try self.transport!.receive.decrypt(body)
                self.lastSeen = Date()
                if let message = try self.assembler.add(chunk) { try self.handle(message) }
                if !self.closed { self.next() }
            }
        }

        private func handle(_ message: Wire.Message) throws {
            if !ready {
                guard case .hello(let deviceName) = message else { throw NoiseError.malformed }
                if pairing {
                    guard let offer = server.offer, offer.isValid(), offer.secret == pairingSecret else { throw NoiseError.authentication }
                    try server.identity.add(.init(publicKey: peer, name: String(deviceName.prefix(60)), pairedAt: Date()))
                    server.offer = nil
                    let callback = server.onPaired
                    DispatchQueue.main.async { callback?(deviceName) }
                } else if !server.identity.isPaired(peer) {
                    throw NoiseError.authentication
                }
                server.sessions.values.filter { $0 !== self && $0.peer == peer && $0.ready }.forEach { $0.close() }
                ready = true
                log.notice("Téléphone connecté (\(self.channel.link == .wifi ? "Wi-Fi" : "Bluetooth", privacy: .public))")
                send(.hello(server.name))
                server.deliver(to: self)
                server.notify()
                watch()
                return
            }
            switch message {
            case .ping: send(.pong)
            case .ack(let id): server.delivered[peer] = id
            case .clip(let id, let text): receive(id, .text(text))
            case .image(let id, let format, let data): receive(id, .image(data, format))
            case .pong, .hello: break
            }
        }

        private func receive(_ id: Data, _ content: Content) {
            send(.ack(id))
            // Même copie renvoyée après une coupure : déjà reçue.
            guard server.lastClip[peer] != id else { return }
            server.lastClip[peer] = id
            server.latest = nil // La copie du téléphone est plus récente.
            let callback = server.onClip
            DispatchQueue.main.async { callback?(content) }
        }

        private func watch() {
            server.queue.asyncAfter(deadline: .now() + 60) { [weak self] in
                guard let self, !self.closed else { return }
                if Date().timeIntervalSince(self.lastSeen) > 180 { self.close() } else { self.watch() }
            }
        }

        func send(_ message: Wire.Message) {
            guard !closed, transport != nil else { return }
            do { write(try Wire.seal(message, with: &transport!.send)) } catch { close() }
        }

        private func write(_ data: Data) {
            channel.write(data) { [weak self] in self?.close() }
        }

        private func fail() {
            if pairing && !ready { server.offer?.failures += 1 }
            log.notice("Connexion refusée ou invalide")
            close()
        }

        func close() {
            guard !closed else { return }
            closed = true
            channel.cancel()
            server.sessions[ObjectIdentifier(self)] = nil
            server.notify()
        }
    }
}
