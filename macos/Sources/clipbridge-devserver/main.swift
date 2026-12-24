// Serveur de test sans interface : ne touche ni au presse-papiers ni au Trousseau.
import ClipBridgeCore
import Foundation

let server = BridgeServer(identity: try Identity(store: MemoryStore()), name: "Mac de test", advertise: false)
var shown = false
server.onChange = {
    guard server.port != 0, !shown else { return }
    shown = true
    print(server.beginPairing(hosts: ["127.0.0.1"]))
    fflush(stdout)
}
server.onPaired = { _ in
    server.send(.text("Été à Noël 🎄 " + String(repeating: "abc é 🎁 ", count: 20_000)))
}
server.onClip = {
    switch $0 {
    case .text(let text): server.send(.text("écho " + text))
    case .image: server.send($0)
    }
}
server.start(port: 0)
RunLoop.main.run()
