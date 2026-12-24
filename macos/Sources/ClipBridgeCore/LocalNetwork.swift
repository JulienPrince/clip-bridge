import CryptoKit
import Darwin
import Foundation
import Network

public enum LocalNetwork {
    public static func isPrivate(_ address: IPv4Address) -> Bool {
        let b = [UInt8](address.rawValue)
        return b[0] == 10 || b[0] == 127 || (b[0] == 172 && (16...31).contains(b[1]))
            || (b[0] == 192 && b[1] == 168) || (b[0] == 169 && b[1] == 254)
    }

    public static func isPrivate(_ endpoint: NWEndpoint) -> Bool {
        guard case .hostPort(let host, _) = endpoint, case .ipv4(let address) = host else { return false }
        return isPrivate(address)
    }

    /// Adresses IPv4 privées des interfaces en* (Wi-Fi, Ethernet).
    public static func addresses() -> [String] {
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0 else { return [] }
        defer { freeifaddrs(list) }
        var result: [String] = []
        var current = list
        while let item = current?.pointee {
            defer { current = item.ifa_next }
            guard let sa = item.ifa_addr, sa.pointee.sa_family == UInt8(AF_INET),
                  item.ifa_flags & UInt32(IFF_UP) != 0, String(cString: item.ifa_name).hasPrefix("en") else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(sa, socklen_t(sa.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 else { continue }
            let text = String(cString: host)
            if let ip = IPv4Address(text), isPrivate(ip) { result.append(text) }
        }
        return result
    }

    public static func serviceName(publicKey: Data) -> String {
        "clip-bridge-" + SHA256.hash(data: publicKey).prefix(4).map { String(format: "%02x", $0) }.joined()
    }
}
