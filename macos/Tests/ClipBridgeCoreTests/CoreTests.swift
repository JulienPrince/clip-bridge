import AppKit
import CryptoKit
import Network
import XCTest
@testable import ClipBridgeCore

func hex(_ s: String) -> Data {
    var out = Data(), i = s.startIndex
    while i < s.endIndex { let j = s.index(i, offsetBy: 2); out.append(UInt8(s[i..<j], radix: 16)!); i = j }
    return out
}

final class CoreTests: XCTestCase {
    func vectors() throws -> [[String: String]] {
        let url = Bundle.module.url(forResource: "noise-vectors", withExtension: "txt", subdirectory: "Resources")!
        var all: [[String: String]] = [], current: [String: String] = [:]
        for line in try String(contentsOf: url, encoding: .utf8).split(separator: "\n") where !line.hasPrefix("#") {
            let pair = line.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
            if pair[0] == "end" { all.append(current); current = [:] } else { current[pair[0]] = pair[1] }
        }
        return all
    }

    func responder(_ v: [String: String]) throws -> NoiseResponder {
        NoiseResponder(staticKey: try .init(rawRepresentation: hex(v["resp_static"]!)), prologue: hex(v["init_prologue"]!),
                       psk: v["psk"].map(hex), ephemeral: try .init(rawRepresentation: hex(v["resp_ephemeral"]!)))
    }

    func testPublicNoiseVectors() throws {
        let all = try vectors()
        XCTAssertEqual(all.count, 2)
        for v in all {
            let r = try responder(v)
            XCTAssertEqual(try r.readMessage1(hex(v["ciphertext0"]!)), hex(v["payload0"]!))
            var (reply, t) = try r.writeMessage2(payload: hex(v["payload1"]!))
            XCTAssertEqual(reply, hex(v["ciphertext1"]!))
            XCTAssertEqual(t.handshakeHash, hex(v["handshake_hash"]!))
            for i in 2..<6 {
                if i % 2 == 0 { XCTAssertEqual(try t.receive.decrypt(hex(v["ciphertext\(i)"]!)), hex(v["payload\(i)"]!)) }
                else { XCTAssertEqual(try t.send.encrypt(hex(v["payload\(i)"]!)), hex(v["ciphertext\(i)"]!)) }
            }
        }
    }

    func testTamperedHandshakeIsRejected() throws {
        for v in try vectors() {
            var message = hex(v["ciphertext0"]!)
            message[40] ^= 1
            XCTAssertThrowsError(try responder(v).readMessage1(message))
        }
    }

    func testMessagesSurviveChunking() throws {
        let key = Data(repeating: 7, count: 32)
        var out = CipherState(key: key), input = CipherState(key: key), assembler = Wire.Assembler()
        let message = Wire.Message.clip(id: Data(repeating: 1, count: 16), text: String(repeating: "é🎄", count: 60_000))
        var data = try Wire.seal(message, with: &out), result: Wire.Message?
        while !data.isEmpty {
            let n = Int(data[0]) << 8 | Int(data[1])
            result = try assembler.add(input.decrypt(Data(data[2..<2 + n])))
            data = Data(data[(2 + n)...])
        }
        XCTAssertEqual(result, message)
    }

    func testOnlyPrivateAddresses() {
        for a in ["10.0.0.1", "172.16.0.1", "172.31.9.9", "192.168.1.5", "169.254.1.1"] { XCTAssertTrue(LocalNetwork.isPrivate(IPv4Address(a)!), a) }
        for a in ["8.8.8.8", "172.32.0.1", "172.15.0.1", "192.169.0.1", "11.0.0.1"] { XCTAssertFalse(LocalNetwork.isPrivate(IPv4Address(a)!), a) }
    }

    func testOfferExpires() {
        let now = Date()
        let offer = PairingOffer(now: now)
        XCTAssertTrue(offer.isValid(now: now.addingTimeInterval(119)))
        XCTAssertFalse(offer.isValid(now: now.addingTimeInterval(121)))
    }

    func testSensitiveCopiesAreBlocked() {
        let pb = NSPasteboard.withUniqueName()
        defer { pb.releaseGlobally() }
        pb.clearContents(); pb.setString("bonjour", forType: .string)
        XCTAssertEqual(ClipboardMonitor.evaluate(pb, frontApp: "com.apple.Safari"), .send("bonjour"))
        XCTAssertEqual(ClipboardMonitor.evaluate(pb, frontApp: "com.bitwarden.desktop"), .blocked)
        pb.setString("", forType: .init("org.nspasteboard.ConcealedType"))
        XCTAssertEqual(ClipboardMonitor.evaluate(pb, frontApp: "com.apple.Safari"), .blocked)
    }

    func testReceivedClipIsNotSentBack() {
        let pb = NSPasteboard.withUniqueName()
        defer { pb.releaseGlobally() }
        let monitor = ClipboardMonitor(pasteboard: pb)
        var decisions: [ClipboardMonitor.Decision] = []
        monitor.onDecision = { decisions.append($0) }
        monitor.write("du téléphone")
        monitor.poll()
        XCTAssertEqual(pb.string(forType: .string), "du téléphone")
        XCTAssertTrue(decisions.isEmpty)
        pb.clearContents(); pb.setString("du Mac", forType: .string)
        monitor.poll()
        XCTAssertEqual(decisions, [.send("du Mac")])
    }

    /// Même valeur attendue côté Android (ProtocolTest.kt).
    func testBluetoothServiceID() {
        XCTAssertEqual(BluetoothListener.serviceID(publicKey: Data(repeating: 7, count: 32)).uuidString, "0DE732B7-D3FC-018F-4F28-C2DE8B92DEA0")
    }

    func testPairingIsRefusedOverBluetooth() throws {
        final class Fake: Channel {
            let link: BridgeServer.Link
            var incoming = Data(), waiting = false, cancelled = false
            init(_ link: BridgeServer.Link) { self.link = link }
            func start(queue: DispatchQueue, onClose: @escaping () -> Void) {}
            func read(_ count: Int, _ done: @escaping (Data?) -> Void) {
                guard incoming.count >= count else { waiting = true; return }
                let data = Data(incoming.prefix(count)); incoming = Data(incoming.dropFirst(count)); done(data)
            }
            func write(_ data: Data, onError: @escaping () -> Void) {}
            func cancel() { cancelled = true }
        }
        let server = BridgeServer(identity: try Identity(store: MemoryStore()), name: "Mac", advertise: false)
        _ = server.beginPairing(hosts: ["127.0.0.1"])
        for link in [BridgeServer.Link.wifi, .bluetooth] {
            let fake = Fake(link)
            fake.incoming = Data("CLB1".utf8) + [0]
            server.accept(fake)
            XCTAssertEqual(fake.cancelled, link == .bluetooth)
            XCTAssertEqual(fake.waiting, link == .wifi)
        }
    }

    func testIdentityPersistsDevices() throws {
        let store = MemoryStore(), a = try Identity(store: store)
        try a.add(.init(publicKey: Data([1]), name: "Pixel", pairedAt: Date()))
        let b = try Identity(store: store)
        XCTAssertEqual(a.key.rawRepresentation, b.key.rawRepresentation)
        XCTAssertTrue(b.isPaired(Data([1])))
        try b.remove(Data([1]))
        XCTAssertFalse(try Identity(store: store).isPaired(Data([1])))
    }
}
