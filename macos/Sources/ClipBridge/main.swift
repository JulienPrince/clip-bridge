// Appli de barre de menus clip-bridge.
import AppKit
import ClipBridgeCore
import SwiftUI

final class AppDelegate: NSObject, NSApplicationDelegate, NSWindowDelegate {
    private var item: NSStatusItem!
    private var model: AppModel!
    private let popover = NSPopover()
    private var window: NSWindow?
    private var pairingTimer: Timer?

    func applicationDidFinishLaunching(_ notification: Notification) {
        do { model = AppModel(identity: try Identity(store: KeychainStore())) } catch {
            alert("Trousseau inaccessible", "clip-bridge ne peut pas lire ses clés dans le Trousseau. Autorisez l'accès puis relancez l'appli.")
            return NSApp.terminate(nil)
        }
        item = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
        item.button?.target = self
        item.button?.action = #selector(togglePanel)
        let content = NSHostingController(rootView: PanelView(model: model, pair: { [weak self] in self?.pair() }))
        content.sizingOptions = .preferredContentSize
        popover.contentViewController = content
        popover.behavior = .transient
        model.onRefresh = { [weak self] in self?.refreshIcon() }
        model.onError = { [weak self] in self?.alert($0, $1) }
        model.onPaired = { [weak self] _ in
            self?.window?.close()
            self?.togglePanel()
        }
        model.start()
    }

    private func refreshIcon() {
        let symbol = switch model.status {
        case .paused: "pause.circle"
        case .connected: "doc.on.clipboard.fill"
        default: "doc.on.clipboard"
        }
        item.button?.image = NSImage(systemSymbolName: symbol, accessibilityDescription: "clip-bridge")
    }

    @objc private func togglePanel() {
        guard let button = item.button else { return }
        if popover.isShown { return popover.performClose(nil) }
        NSApp.activate(ignoringOtherApps: true)
        popover.show(relativeTo: button.bounds, of: button, preferredEdge: .minY)
    }

    private func pair() {
        popover.performClose(nil)
        window?.close()
        guard let image = model.pairingImage() else {
            return alert("Pas de réseau local", "Connectez le Mac au même Wi-Fi que le téléphone, puis réessayez.")
        }
        let window = NSWindow(contentViewController: NSHostingController(rootView: PairingView(image: image, expires: Date() + PairingOffer.lifetime)))
        window.title = "Associer un téléphone"
        window.styleMask = [.titled, .closable]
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
        model.cancelPairing()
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

#if DEBUG
/// `ClipBridge --preview <dossier>` : images des écrans, avec des données fictives.
@MainActor func renderPreviews(to folder: String) throws {
    func save(_ view: some View, _ name: String, dark: Bool) throws {
        let host = NSHostingView(rootView: view.background(Color(nsColor: .windowBackgroundColor)))
        let window = NSWindow(contentRect: .init(origin: .init(x: -5000, y: -5000), size: host.fittingSize), styleMask: .borderless, backing: .buffered, defer: false)
        window.appearance = NSAppearance(named: dark ? .darkAqua : .aqua)
        window.contentView = host
        window.orderFrontRegardless()
        RunLoop.main.run(until: Date() + 0.5)
        let bitmap = host.bitmapImageRepForCachingDisplay(in: host.bounds)!
        host.cacheDisplay(in: host.bounds, to: bitmap)
        try bitmap.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: folder).appendingPathComponent(name + ".png"))
        window.orderOut(nil)
    }
    let empty = AppModel(identity: try Identity(store: MemoryStore()))
    let identity = try Identity(store: MemoryStore())
    try identity.add(.init(publicKey: Data([1]), name: "Pixel 6 Pro", pairedAt: Date()))
    let paired = AppModel(identity: identity)
    try save(PanelView(model: empty, pair: {}), "vide", dark: false)
    try save(PanelView(model: paired, pair: {}), "associe", dark: false)
    try save(PanelView(model: paired, pair: {}), "associe-sombre", dark: true)
    try save(PairingView(image: AppModel.qrCode("exemple")!, expires: Date() + 120), "code", dark: false)
}
if let index = CommandLine.arguments.firstIndex(of: "--preview") {
    _ = NSApplication.shared
    try MainActor.assumeIsolated { try renderPreviews(to: CommandLine.arguments[index + 1]) }
    exit(0)
}
#endif

let app = NSApplication.shared
let delegate = AppDelegate()
app.delegate = delegate
app.setActivationPolicy(.accessory)
app.run()
