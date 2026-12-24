// Appli de barre de menus clip-bridge.
import AppKit
import ClipBridgeCore
import CoreImage.CIFilterBuiltins
import ServiceManagement

final class AppDelegate: NSObject, NSApplicationDelegate, NSMenuDelegate, NSWindowDelegate {
    private var item: NSStatusItem!
    private var identity: Identity!
    private var server: BridgeServer!
    private let monitor = ClipboardMonitor()
    private var window: NSWindow?
    private var pauseTimer: Timer?
    private var pairingTimer: Timer?
    private var paused = false
    private var lastBlocked = false

    private var sendEnabled: Bool {
        get { UserDefaults.standard.object(forKey: "sendToPhone") as? Bool ?? true }
        set { UserDefaults.standard.set(newValue, forKey: "sendToPhone") }
    }

    private var receiveEnabled: Bool {
        get { UserDefaults.standard.object(forKey: "receiveFromPhone") as? Bool ?? true }
        set { UserDefaults.standard.set(newValue, forKey: "receiveFromPhone") }
    }

    func applicationDidFinishLaunching(_ notification: Notification) {
        item = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
        let menu = NSMenu()
        menu.delegate = self
        item.menu = menu
        do { identity = try Identity(store: KeychainStore()) } catch {
            alert("Trousseau inaccessible", "clip-bridge ne peut pas lire ses clés dans le Trousseau. Autorisez l'accès puis relancez l'appli.")
            return NSApp.terminate(nil)
        }
        server = BridgeServer(identity: identity, name: Host.current().localizedName ?? "Mac")
        server.onChange = { [weak self] in self?.refreshIcon() }
        server.onPaired = { [weak self] name in
            self?.window?.close()
            self?.alert("Téléphone associé", "« \(name) » est relié à ce Mac. Pour envoyer aussi ses copies ici, activez « Envoyer mes copies au Mac » sur le téléphone.")
        }
        server.onClip = { [weak self] text in
            guard let self, self.receiveEnabled, !self.paused else { return }
            self.monitor.write(text)
        }
        monitor.onDecision = { [weak self] in self?.handle($0) }
        server.start()
        monitor.start()
        NSWorkspace.shared.notificationCenter.addObserver(forName: NSWorkspace.didWakeNotification, object: nil, queue: .main) { [weak self] _ in
            self?.server.restart()
        }
        refreshIcon()
    }

    private func handle(_ decision: ClipboardMonitor.Decision) {
        lastBlocked = decision == .blocked
        guard sendEnabled, !paused else { return }
        switch decision {
        case .send(let text): server.send(text)
        case .blocked: server.forgetLatest()
        case .ignored: break
        }
    }

    private func refreshIcon() {
        let symbol = paused || !sendEnabled ? "pause.circle" : server.connectedKeys.isEmpty ? "doc.on.clipboard" : "doc.on.clipboard.fill"
        item.button?.image = NSImage(systemSymbolName: symbol, accessibilityDescription: "clip-bridge")
    }

    // MARK: - Menu

    func menuNeedsUpdate(_ menu: NSMenu) {
        menu.removeAllItems()
        guard server != nil else { return }
        let connected = server.connectedKeys, devices = identity.devices
        let status = paused ? "En pause" : devices.isEmpty ? "Aucun téléphone associé"
            : connected.isEmpty ? "Téléphone non connecté" : "Téléphone connecté"
        menu.addItem(withTitle: status, action: nil, keyEquivalent: "")
        if lastBlocked { menu.addItem(withTitle: "Dernière copie sensible : non envoyée", action: nil, keyEquivalent: "") }
        menu.addItem(.separator())
        add(menu, "Envoyer les copies au téléphone", #selector(toggleSend)).state = sendEnabled ? .on : .off
        add(menu, "Recevoir les copies du téléphone", #selector(toggleReceive)).state = receiveEnabled ? .on : .off
        if paused {
            add(menu, "Reprendre", #selector(resume))
        } else {
            let sub = NSMenu()
            for (title, minutes) in [("15 minutes", 15), ("1 heure", 60), ("Jusqu'à la reprise", 0)] {
                add(sub, title, #selector(pause(_:))).tag = minutes
            }
            menu.addItem(withTitle: "Mettre en pause", action: nil, keyEquivalent: "").submenu = sub
        }
        menu.addItem(.separator())
        add(menu, "Associer un téléphone…", #selector(pair))
        for device in devices {
            let sub = NSMenu()
            add(sub, "Dissocier", #selector(unpair(_:))).representedObject = device.publicKey
            let entry = menu.addItem(withTitle: device.name, action: nil, keyEquivalent: "")
            entry.state = connected.contains(device.publicKey) ? .on : .off
            entry.submenu = sub
        }
        menu.addItem(.separator())
        add(menu, "Ouvrir au démarrage du Mac", #selector(toggleLogin)).state = SMAppService.mainApp.status == .enabled ? .on : .off
        menu.addItem(withTitle: "Quitter clip-bridge", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
    }

    @discardableResult private func add(_ menu: NSMenu, _ title: String, _ action: Selector) -> NSMenuItem {
        let entry = menu.addItem(withTitle: title, action: action, keyEquivalent: "")
        entry.target = self
        return entry
    }

    @objc private func toggleSend() {
        sendEnabled.toggle()
        if !sendEnabled { server.forgetLatest() }
        refreshIcon()
    }

    @objc private func toggleReceive() { receiveEnabled.toggle() }

    @objc private func pause(_ sender: NSMenuItem) {
        paused = true
        server.forgetLatest()
        pauseTimer?.invalidate()
        if sender.tag > 0 {
            pauseTimer = .scheduledTimer(withTimeInterval: Double(sender.tag) * 60, repeats: false) { [weak self] _ in self?.resume() }
        }
        refreshIcon()
    }

    @objc private func resume() {
        pauseTimer?.invalidate()
        paused = false
        refreshIcon()
    }

    @objc private func unpair(_ sender: NSMenuItem) {
        guard let key = sender.representedObject as? Data else { return }
        do { try server.unpair(key) } catch { alert("Dissociation impossible", "Le Trousseau a refusé la modification.") }
    }

    @objc private func toggleLogin() {
        do {
            if SMAppService.mainApp.status == .enabled { try SMAppService.mainApp.unregister() } else { try SMAppService.mainApp.register() }
        } catch { alert("Réglage impossible", error.localizedDescription) }
    }

    // MARK: - Association

    @objc private func pair() {
        let hosts = LocalNetwork.addresses()
        guard !hosts.isEmpty, server.port != 0 else {
            return alert("Pas de réseau local", "Connectez le Mac au même Wi-Fi que le téléphone, puis réessayez.")
        }
        window?.close()
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(server.beginPairing(hosts: hosts).utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage?.transformed(by: .init(scaleX: 6, y: 6)),
              let cg = CIContext().createCGImage(output, from: output.extent) else { return }

        let image = NSImageView(image: NSImage(cgImage: cg, size: .init(width: 320, height: 320)))
        let label = NSTextField(wrappingLabelWithString: "Sur le téléphone, ouvrez clip-bridge et touchez « Associer mon Mac ».\nCe code est valable 2 minutes et ne sert qu'une fois.")
        label.alignment = .center
        label.preferredMaxLayoutWidth = 320
        let stack = NSStackView(views: [image, label])
        stack.orientation = .vertical
        stack.spacing = 16
        stack.edgeInsets = .init(top: 24, left: 24, bottom: 24, right: 24)

        let window = NSWindow(contentRect: .init(x: 0, y: 0, width: 368, height: 430), styleMask: [.titled, .closable], backing: .buffered, defer: false)
        window.title = "Associer un téléphone"
        window.contentView = stack
        window.isReleasedWhenClosed = false
        window.sharingType = .none // Le QR code n'apparaît pas dans les captures d'écran.
        window.delegate = self
        window.center()
        self.window = window
        NSApp.activate(ignoringOtherApps: true)
        window.makeKeyAndOrderFront(nil)
        pairingTimer = .scheduledTimer(withTimeInterval: PairingOffer.lifetime, repeats: false) { [weak window] _ in window?.close() }
    }

    func windowWillClose(_ notification: Notification) {
        guard notification.object as? NSWindow === window else { return }
        pairingTimer?.invalidate()
        server.cancelPairing()
        window = nil
    }

    private func alert(_ title: String, _ text: String) {
        let alert = NSAlert()
        alert.messageText = title
        alert.informativeText = text
        NSApp.activate(ignoringOtherApps: true)
        alert.runModal()
    }
}

let app = NSApplication.shared
let delegate = AppDelegate()
app.delegate = delegate
app.setActivationPolicy(.accessory)
app.run()
