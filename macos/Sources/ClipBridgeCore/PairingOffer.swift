import Foundation

/// Secret à usage unique affiché dans le QR code.
public struct PairingOffer {
    public static let lifetime: TimeInterval = 120
    public let secret: Data
    public let expires: Date
    var failures = 0

    public init(now: Date = Date(), lifetime: TimeInterval = PairingOffer.lifetime) {
        var bytes = [UInt8](repeating: 0, count: 32)
        precondition(SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess)
        secret = Data(bytes)
        expires = now.addingTimeInterval(lifetime)
    }

    public func isValid(now: Date = Date()) -> Bool { now < expires && failures < 5 }

    public func uri(publicKey: Data, port: UInt16, hosts: [String], name: String) -> String {
        var c = URLComponents()
        c.scheme = "clipbridge"
        c.host = "pair"
        c.queryItems = [
            .init(name: "v", value: "1"), .init(name: "k", value: publicKey.base64URL),
            .init(name: "s", value: secret.base64URL), .init(name: "p", value: String(port)),
            .init(name: "h", value: hosts.joined(separator: ",")), .init(name: "n", value: name),
        ]
        return c.string!
    }
}
