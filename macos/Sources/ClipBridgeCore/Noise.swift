// Côté répondeur de Noise IK et IKpsk2 (25519, AESGCM, SHA256). Vérifié avec les vecteurs publics.
import CryptoKit
import Foundation

public enum NoiseError: Error { case malformed, authentication, exhausted }

public struct CipherState {
    private let key: SymmetricKey
    private var counter: UInt64 = 0
    init(key: Data) { self.key = SymmetricKey(data: key) }

    private mutating func nextNonce() throws -> AES.GCM.Nonce {
        guard counter < UInt64.max else { throw NoiseError.exhausted }
        var bytes = Data(count: 4)
        withUnsafeBytes(of: counter.bigEndian) { bytes.append(contentsOf: $0) }
        counter += 1
        return try AES.GCM.Nonce(data: bytes)
    }

    public mutating func encrypt(_ plaintext: Data, ad: Data = Data()) throws -> Data {
        let box = try AES.GCM.seal(plaintext, using: key, nonce: nextNonce(), authenticating: ad)
        return box.ciphertext + box.tag
    }

    public mutating func decrypt(_ message: Data, ad: Data = Data()) throws -> Data {
        guard message.count >= 16 else { throw NoiseError.malformed }
        let box = try AES.GCM.SealedBox(nonce: nextNonce(), ciphertext: message.dropLast(16), tag: message.suffix(16))
        do { return try AES.GCM.open(box, using: key, authenticating: ad) } catch { throw NoiseError.authentication }
    }
}

private struct SymmetricState {
    var chainingKey: Data
    var hash: Data
    var cipher: CipherState?

    init(protocolName: String) {
        let name = Data(protocolName.utf8)
        hash = name.count <= 32 ? name + Data(count: 32 - name.count) : Data(SHA256.hash(data: name))
        chainingKey = hash
    }

    mutating func mixHash(_ data: Data) { hash = Data(SHA256.hash(data: hash + data)) }

    static func hkdf(_ chainingKey: Data, _ input: Data, count: Int) -> [Data] {
        func mac(_ key: Data, _ data: Data) -> Data {
            Data(HMAC<SHA256>.authenticationCode(for: data, using: SymmetricKey(data: key)))
        }
        let temp = mac(chainingKey, input)
        var out: [Data] = []
        for i in 1...count { out.append(mac(temp, (out.last ?? Data()) + Data([UInt8(i)]))) }
        return out
    }

    mutating func mixKey(_ input: Data) {
        let k = Self.hkdf(chainingKey, input, count: 2)
        chainingKey = k[0]
        cipher = CipherState(key: k[1])
    }

    mutating func mixKeyAndHash(_ input: Data) {
        let k = Self.hkdf(chainingKey, input, count: 3)
        chainingKey = k[0]
        mixHash(k[1])
        cipher = CipherState(key: k[2])
    }

    mutating func encryptAndHash(_ plaintext: Data) throws -> Data {
        guard cipher != nil else { throw NoiseError.malformed }
        let out = try cipher!.encrypt(plaintext, ad: hash)
        mixHash(out)
        return out
    }

    mutating func decryptAndHash(_ message: Data) throws -> Data {
        guard cipher != nil else { throw NoiseError.malformed }
        let out = try cipher!.decrypt(message, ad: hash)
        mixHash(message)
        return out
    }
}

public struct NoiseTransport {
    public var send: CipherState
    public var receive: CipherState
    public let handshakeHash: Data
}

public final class NoiseResponder {
    public typealias PrivateKey = Curve25519.KeyAgreement.PrivateKey
    private var state: SymmetricState
    private let staticKey: PrivateKey
    private let ephemeral: PrivateKey
    private let psk: Data?
    private var remoteEphemeral = Data()
    public private(set) var remoteStatic = Data()

    public init(staticKey: PrivateKey, prologue: Data, psk: Data? = nil, ephemeral: PrivateKey = PrivateKey()) {
        self.staticKey = staticKey
        self.ephemeral = ephemeral
        self.psk = psk
        state = SymmetricState(protocolName: psk == nil ? "Noise_IK_25519_AESGCM_SHA256" : "Noise_IKpsk2_25519_AESGCM_SHA256")
        state.mixHash(prologue)
        state.mixHash(staticKey.publicKey.rawRepresentation)
    }

    private func dh(_ key: PrivateKey, _ remote: Data) throws -> Data {
        do {
            let secret = try key.sharedSecretFromKeyAgreement(with: .init(rawRepresentation: remote))
            return secret.withUnsafeBytes { Data($0) }
        } catch { throw NoiseError.malformed }
    }

    /// Message 1 : e, es, s, ss
    public func readMessage1(_ raw: Data) throws -> Data {
        let message = Data(raw)
        guard message.count >= 96 else { throw NoiseError.malformed }
        remoteEphemeral = Data(message[0..<32])
        state.mixHash(remoteEphemeral)
        if psk != nil { state.mixKey(remoteEphemeral) }
        state.mixKey(try dh(staticKey, remoteEphemeral))
        remoteStatic = try state.decryptAndHash(Data(message[32..<80]))
        state.mixKey(try dh(staticKey, remoteStatic))
        return try state.decryptAndHash(Data(message[80...]))
    }

    /// Message 2 : e, ee, se, (psk)
    public func writeMessage2(payload: Data = Data()) throws -> (Data, NoiseTransport) {
        guard remoteStatic.count == 32 else { throw NoiseError.malformed }
        let e = ephemeral.publicKey.rawRepresentation
        state.mixHash(e)
        if psk != nil { state.mixKey(e) }
        state.mixKey(try dh(ephemeral, remoteEphemeral))
        state.mixKey(try dh(ephemeral, remoteStatic))
        if let psk { state.mixKeyAndHash(psk) }
        let body = try state.encryptAndHash(payload)
        let k = SymmetricState.hkdf(state.chainingKey, Data(), count: 2)
        return (e + body, NoiseTransport(send: CipherState(key: k[1]), receive: CipherState(key: k[0]), handshakeHash: state.hash))
    }
}
