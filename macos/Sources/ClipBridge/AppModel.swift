import AppKit
import ClipBridgeCore
import CoreImage.CIFilterBuiltins
import ServiceManagement

/// État et actions de l'appli, sans interface.
final class AppModel: ObservableObject {
    enum Status { case noDevice, paused, waiting, connected }

    @Published private(set) var devices: [PairedDevice] = []
    @Published private(set) var connected: Set<Data> = []
    @Published private(set) var paused = false
    @Published private(set) var lastBlocked = false
    @Published private(set) var opensAtLogin = SMAppService.mainApp.status == .enabled
    @Published var sends: Bool { didSet { UserDefaults.standard.set(sends, forKey: "sendToPhone"); if !sends { server?.forgetLatest() }; refresh() } }
    @Published var receives: Bool { didSet { UserDefaults.standard.set(receives, forKey: "receiveFromPhone") } }

    private let identity: Identity
    private var server: BridgeServer?
    private let monitor = ClipboardMonitor()
    private var pauseTimer: Timer?
    private var screenAsleep = false
    var onRefresh: (() -> Void)?
    var onPaired: ((String) -> Void)?
    var onError: ((String, String) -> Void)?

    init(identity: Identity) {
        self.identity = identity
        sends = UserDefaults.standard.object(forKey: "sendToPhone") as? Bool ?? true
        receives = UserDefaults.standard.object(forKey: "receiveFromPhone") as? Bool ?? true
        devices = identity.devices
    }

    var status: Status { paused ? .paused : devices.isEmpty ? .noDevice : connected.isEmpty ? .waiting : .connected }

    func start() {
        let server = BridgeServer(identity: identity, name: Host.current().localizedName ?? "Mac")
        self.server = server
        server.onChange = { [weak self] in self?.refresh() }
        server.onPaired = { [weak self] in self?.refresh(); self?.onPaired?($0) }
        server.onClip = { [weak self] text in
            guard let self, self.receives, !self.paused else { return }
            self.monitor.write(text)
        }
        monitor.onDecision = { [weak self] in self?.handle($0) }
        server.start()
        let center = NSWorkspace.shared.notificationCenter
        center.addObserver(forName: NSWorkspace.didWakeNotification, object: nil, queue: .main) { [weak self] _ in self?.server?.restart() }
        for (name, asleep) in [(NSWorkspace.screensDidSleepNotification, true), (NSWorkspace.screensDidWakeNotification, false)] {
            center.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                self?.screenAsleep = asleep
                self?.refresh()
            }
        }
        refresh()
    }

    /// Met l'état à jour et surveille le presse-papiers seulement quand c'est utile.
    private func refresh() {
        guard let server else { return }
        devices = identity.devices
        connected = server.connectedKeys
        if paused || !sends || screenAsleep || devices.isEmpty { monitor.stop() } else { monitor.start(interval: connected.isEmpty ? 1.5 : 0.5) }
        onRefresh?()
    }

    private func handle(_ decision: ClipboardMonitor.Decision) {
        lastBlocked = decision == .blocked
        switch decision {
        case .send(let text): server?.send(text)
        case .blocked: server?.forgetLatest()
        case .ignored: break
        }
    }

    func pause(minutes: Int?) {
        paused = true
        server?.forgetLatest()
        pauseTimer?.invalidate()
        if let minutes {
            pauseTimer = .scheduledTimer(withTimeInterval: Double(minutes) * 60, repeats: false) { [weak self] _ in self?.resume() }
        }
        refresh()
    }

    func resume() {
        pauseTimer?.invalidate()
        paused = false
        refresh()
    }

    func unpair(_ device: PairedDevice) {
        do { try server?.unpair(device.publicKey) } catch { onError?("Dissociation impossible", "Le Trousseau a refusé la modification.") }
        refresh()
    }

    func setOpensAtLogin(_ on: Bool) {
        do { if on { try SMAppService.mainApp.register() } else { try SMAppService.mainApp.unregister() } } catch {
            onError?("Réglage impossible", error.localizedDescription)
        }
        opensAtLogin = SMAppService.mainApp.status == .enabled
    }

    /// QR code d'une nouvelle association, ou nil sans réseau local.
    func pairingImage() -> NSImage? {
        let hosts = LocalNetwork.addresses()
        guard let server, server.port != 0, !hosts.isEmpty else { return nil }
        return Self.qrCode(server.beginPairing(hosts: hosts))
    }

    func cancelPairing() { server?.cancelPairing() }

    static func qrCode(_ text: String) -> NSImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage?.transformed(by: .init(scaleX: 8, y: 8)),
              let image = CIContext().createCGImage(output, from: output.extent) else { return nil }
        return NSImage(cgImage: image, size: .init(width: 240, height: 240))
    }
}
