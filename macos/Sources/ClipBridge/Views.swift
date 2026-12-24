import ClipBridgeCore
import SwiftUI

/// Panneau ouvert depuis la barre de menus.
struct PanelView: View {
    @ObservedObject var model: AppModel
    let pair: () -> Void

    var body: some View {
        VStack(spacing: 12) {
            StatusCard(model: model, pair: pair)
            if !model.devices.isEmpty {
                Card {
                    SettingToggle(title: "Envoyer au téléphone", symbol: "arrow.up.circle.fill", isOn: $model.sends)
                    Divider()
                    SettingToggle(title: "Recevoir du téléphone", symbol: "arrow.down.circle.fill", isOn: $model.receives)
                    Divider()
                    SettingToggle(title: "Images (en Wi-Fi)", symbol: "photo", isOn: $model.usesImages)
                    Divider()
                    SettingToggle(title: "Bluetooth en secours", symbol: "dot.radiowaves.left.and.right", isOn: $model.usesBluetooth)
                    if model.usesBluetooth, let problem = model.bluetoothProblem {
                        Text(problem == .off ? "Le Bluetooth du Mac est éteint." : "Autorisez clip-bridge dans Réglages Système → Confidentialité et sécurité → Bluetooth.")
                            .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true).frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
                Card {
                    ForEach(model.devices, id: \.publicKey) { device in
                        HStack {
                            Label(device.name, systemImage: "iphone.gen2").lineLimit(1)
                            Spacer()
                            Circle().fill(model.links[device.publicKey] != nil ? Color.green : Color.secondary.opacity(0.4)).frame(width: 8, height: 8)
                            Menu { Button("Dissocier", role: .destructive) { model.unpair(device) } } label: { Image(systemName: "ellipsis") }
                                .menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize()
                                .accessibilityLabel("Options de \(device.name)")
                        }
                        Divider()
                    }
                    Button(action: pair) { Label("Associer un autre téléphone", systemImage: "plus").frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle()) }
                        .buttonStyle(.plain).foregroundStyle(Color.accentColor)
                }
            }
            HStack {
                Toggle("Ouvrir au démarrage", isOn: Binding(get: { model.opensAtLogin }, set: model.setOpensAtLogin)).toggleStyle(.checkbox)
                Spacer()
                Button("Quitter") { NSApp.terminate(nil) }
            }
            .controlSize(.small).font(.callout).padding(.horizontal, 4)
        }
        .padding(14)
        .frame(width: 320)
    }
}

private struct StatusCard: View {
    @ObservedObject var model: AppModel
    let pair: () -> Void

    private var title: String {
        switch model.status {
        case .noDevice: "Reliez votre téléphone"
        case .paused: "En pause"
        case .waiting: "En attente du téléphone"
        case .connected: "Connecté"
        }
    }

    private var detail: String {
        if model.status == .connected, model.lastBlocked { return "Dernière copie sensible : non envoyée" }
        if model.status == .connected, model.lastTooLarge { return "Image trop lourde : 10 Mo au plus" }
        if model.status == .connected, model.imageWaitsForWifi { return "Image en attente du Wi-Fi" }
        switch model.status {
        case .noDevice: return "Copiez ici, collez là-bas. Sans cloud ni compte."
        case .paused: return "Aucune copie n'est échangée"
        case .waiting: return "Il se connecte quand son écran est allumé"
        case .connected:
            guard let device = model.devices.first(where: { model.links[$0.publicKey] != nil }) else { return "" }
            return device.name + (model.links[device.publicKey] == .bluetooth ? " · en Bluetooth" : " · en Wi-Fi")
        }
    }

    var body: some View {
        VStack(spacing: 14) {
            HStack(spacing: 0) {
                Bubble(symbol: "laptopcomputer")
                Rectangle().fill(.quaternary).frame(width: 24, height: 2)
                Circle().fill(model.status == .connected ? Color.green : model.status == .paused ? .orange : .secondary.opacity(0.4)).frame(width: 12, height: 12)
                Rectangle().fill(.quaternary).frame(width: 24, height: 2)
                Bubble(symbol: "iphone.gen2")
            }
            VStack(spacing: 3) {
                Text(title).font(.title3.weight(.semibold))
                Text(detail).font(.callout).foregroundStyle(.secondary).multilineTextAlignment(.center)
            }
            switch model.status {
            case .noDevice:
                Button(action: pair) { Text("Associer un téléphone").frame(maxWidth: .infinity) }.buttonStyle(.borderedProminent).controlSize(.large)
            case .paused:
                Button(action: model.resume) { Text("Reprendre").frame(maxWidth: .infinity) }.buttonStyle(.borderedProminent).controlSize(.large)
            default:
                Menu("Mettre en pause") {
                    Button("15 minutes") { model.pause(minutes: 15) }
                    Button("1 heure") { model.pause(minutes: 60) }
                    Button("Jusqu'à la reprise") { model.pause(minutes: nil) }
                }
                .fixedSize()
            }
        }
        .frame(maxWidth: .infinity)
        .padding(18)
        .background(.quinary, in: RoundedRectangle(cornerRadius: 14))
    }
}

private struct Bubble: View {
    let symbol: String
    var body: some View {
        Image(systemName: symbol).font(.system(size: 22)).foregroundStyle(Color.accentColor)
            .frame(width: 52, height: 52).background(Color.accentColor.opacity(0.15), in: Circle()).accessibilityHidden(true)
    }
}

private struct Card<Content: View>: View {
    @ViewBuilder let content: Content
    var body: some View {
        VStack(spacing: 10) { content }.padding(14).background(.quinary, in: RoundedRectangle(cornerRadius: 14))
    }
}

private struct SettingToggle: View {
    let title: String, symbol: String
    @Binding var isOn: Bool
    var body: some View {
        HStack {
            Image(systemName: symbol).frame(width: 22).accessibilityHidden(true)
            Text(title)
            Spacer()
            Toggle(title, isOn: $isOn).labelsHidden().toggleStyle(.switch).controlSize(.small)
        }
    }
}

/// Fenêtre du QR code.
struct PairingView: View {
    let image: NSImage
    let expires: Date

    var body: some View {
        VStack(spacing: 18) {
            Image(nsImage: image).interpolation(.none).padding(12).background(.white, in: RoundedRectangle(cornerRadius: 16))
                .accessibilityLabel("Code QR d'association")
            VStack(alignment: .leading, spacing: 8) {
                Label("Ouvrez clip-bridge sur le téléphone", systemImage: "1.circle.fill")
                Label("Touchez « Associer mon Mac »", systemImage: "2.circle.fill")
                Label("Visez ce code", systemImage: "3.circle.fill")
            }
            HStack(spacing: 4) {
                Text("Code à usage unique, valable")
                Text(timerInterval: Date()...expires, countsDown: true).monospacedDigit()
            }
            .font(.callout).foregroundStyle(.secondary)
        }
        .padding(28)
    }
}
