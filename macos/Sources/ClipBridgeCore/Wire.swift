import Foundation

public enum Wire {
    public static let magic = Data("CLB1".utf8)
    public static let maxText = 1_048_576
    public static let maxImage = 10_485_760
    /// Annoncé dans la charge utile du handshake : cet appareil sait recevoir des images.
    static let capabilities = Data([1])
    static func acceptsImages(_ capabilities: Data) -> Bool { (capabilities.first ?? 0) & 1 == 1 }

    /// La limite haute ne vaut que pour les images (type 6).
    static func maxMessage(type: UInt8?) -> Int { (type == 6 ? maxImage : maxText) + 64 }
    static let chunkSize = 65_000

    public enum Message: Equatable {
        case hello(String), clip(id: Data, text: String), image(id: Data, ImageFormat, Data), ping, pong, ack(Data)

        public func encoded() -> Data {
            switch self {
            case .hello(let name): return Data([1]) + Data(name.utf8)
            case .clip(let id, let text): return Data([2]) + id + Data(text.utf8)
            case .image(let id, let format, let data): return Data([6]) + id + Data([format.rawValue]) + data
            case .ping: return Data([3])
            case .pong: return Data([4])
            case .ack(let id): return Data([5]) + id
            }
        }

        public static func decode(_ raw: Data) throws -> Message {
            let data = Data(raw)
            guard let type = data.first else { throw NoiseError.malformed }
            let body = Data(data.dropFirst())
            switch type {
            case 1:
                guard body.count <= 256, let name = String(data: body, encoding: .utf8) else { throw NoiseError.malformed }
                return .hello(name)
            case 2:
                guard body.count > 16, let text = String(data: Data(body[16...]), encoding: .utf8) else { throw NoiseError.malformed }
                return .clip(id: Data(body[0..<16]), text: text)
            case 3: return .ping
            case 4: return .pong
            case 5:
                guard body.count == 16 else { throw NoiseError.malformed }
                return .ack(body)
            case 6:
                guard body.count > 17, let format = ImageFormat(rawValue: body[16]) else { throw NoiseError.malformed }
                return .image(id: Data(body[0..<16]), format, Data(body[17...]))
            default: throw NoiseError.malformed
            }
        }
    }

    public static func frame(_ body: Data) -> Data {
        Data([UInt8(body.count >> 8), UInt8(body.count & 0xff)]) + body
    }

    /// Chiffre un message en une ou plusieurs trames.
    public static func seal(_ message: Message, with cipher: inout CipherState) throws -> Data {
        let data = message.encoded()
        guard data.count <= maxMessage(type: data.first) else { throw NoiseError.malformed }
        var out = Data(), offset = 0
        repeat {
            let end = min(offset + chunkSize, data.count)
            out += frame(try cipher.encrypt(Data([end == data.count ? 1 : 0]) + data[offset..<end]))
            offset = end
        } while offset < data.count
        return out
    }

    /// Réassemble les morceaux déchiffrés.
    public struct Assembler {
        private var buffer = Data()
        public init() {}
        public mutating func add(_ chunk: Data) throws -> Message? {
            guard let flag = chunk.first, flag <= 1 else { throw NoiseError.malformed }
            buffer += chunk.dropFirst()
            guard buffer.count <= maxMessage(type: buffer.first) else { throw NoiseError.malformed }
            guard flag == 1 else { return nil }
            defer { buffer = Data() }
            return try Message.decode(buffer)
        }
    }
}

public extension Data {
    var base64URL: String {
        base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}
