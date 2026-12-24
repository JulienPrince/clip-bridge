import CryptoKit
import Foundation
import Security

public struct PairedDevice: Codable, Equatable {
    public let publicKey: Data
    public var name: String
    public let pairedAt: Date

    public init(publicKey: Data, name: String, pairedAt: Date) {
        self.publicKey = publicKey
        self.name = name
        self.pairedAt = pairedAt
    }
}

public protocol SecretStore: AnyObject {
    func read(_ account: String) throws -> Data?
    func write(_ data: Data, account: String) throws
}

public final class MemoryStore: SecretStore {
    private var values: [String: Data] = [:]
    public init() {}
    public func read(_ account: String) -> Data? { values[account] }
    public func write(_ data: Data, account: String) { values[account] = data }
}

public struct KeychainError: Error { public let status: OSStatus }

public final class KeychainStore: SecretStore {
    private let service = "dev.clipbridge.mac"
    public init() {}

    private func query(_ account: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account]
    }

    public func read(_ account: String) throws -> Data? {
        var q = query(account)
        q[kSecReturnData as String] = true
        var out: CFTypeRef?
        let status = SecItemCopyMatching(q as CFDictionary, &out)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess else { throw KeychainError(status: status) }
        return out as? Data
    }

    public func write(_ data: Data, account: String) throws {
        var status = SecItemUpdate(query(account) as CFDictionary, [kSecValueData as String: data] as CFDictionary)
        if status == errSecItemNotFound {
            var q = query(account)
            q[kSecValueData as String] = data
            q[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            status = SecItemAdd(q as CFDictionary, nil)
        }
        guard status == errSecSuccess else { throw KeychainError(status: status) }
    }
}

public final class Identity {
    private let store: SecretStore
    public let key: Curve25519.KeyAgreement.PrivateKey
    private let lock = NSLock()
    private var list: [PairedDevice]

    public init(store: SecretStore) throws {
        self.store = store
        if let raw = try store.read("static-key") {
            key = try .init(rawRepresentation: raw)
        } else {
            key = .init()
            try store.write(key.rawRepresentation, account: "static-key")
        }
        list = try store.read("devices").map { try JSONDecoder().decode([PairedDevice].self, from: $0) } ?? []
    }

    public var devices: [PairedDevice] { lock.withLock { list } }
    public func isPaired(_ publicKey: Data) -> Bool { devices.contains { $0.publicKey == publicKey } }

    public func add(_ device: PairedDevice) throws {
        try lock.withLock { try save(list.filter { $0.publicKey != device.publicKey } + [device]) }
    }

    public func remove(_ publicKey: Data) throws {
        try lock.withLock { try save(list.filter { $0.publicKey != publicKey }) }
    }

    private func save(_ new: [PairedDevice]) throws {
        try store.write(JSONEncoder().encode(new), account: "devices")
        list = new
    }
}
