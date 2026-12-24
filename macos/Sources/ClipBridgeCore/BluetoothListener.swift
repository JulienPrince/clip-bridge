// Rend le Mac joignable en Bluetooth basse consommation, sans jumelage système.
import CoreBluetooth
import CryptoKit
import Foundation
import os

private let log = Logger(subsystem: "dev.clipbridge.mac", category: "bluetooth")

public enum BluetoothProblem { case off, unauthorized }

final class BluetoothListener: NSObject, CBPeripheralManagerDelegate {
    /// Contient le numéro du canal L2CAP (2 octets, gros-boutiste).
    static let channelNumber = CBUUID(string: "8C1F0B5E-6E1A-4F0B-9C5D-2B7A3F4E9D10")

    /// Identifiant propre à ce Mac, que seul un téléphone associé sait reconnaître.
    static func serviceID(publicKey: Data) -> CBUUID {
        CBUUID(data: Data(SHA256.hash(data: Data("clip-bridge bluetooth".utf8) + publicKey).prefix(16)))
    }

    private let service: CBUUID
    private let queue: DispatchQueue
    private var manager: CBPeripheralManager?
    private var psm: CBL2CAPPSM?
    private var ready = false
    private var visible = false
    var onChannel: ((CBL2CAPChannel) -> Void)?
    var onProblem: ((BluetoothProblem?) -> Void)?

    init(publicKey: Data, queue: DispatchQueue) {
        service = Self.serviceID(publicKey: publicKey)
        self.queue = queue
    }

    /// À appeler sur la file du serveur. macOS demande l'autorisation au premier démarrage.
    func set(on: Bool, visible: Bool) {
        self.visible = visible
        if on, manager == nil {
            manager = CBPeripheralManager(delegate: self, queue: queue, options: [CBPeripheralManagerOptionShowPowerAlertKey: false])
        } else if !on, let manager {
            if manager.state == .poweredOn {
                manager.stopAdvertising()
                if let psm { manager.unpublishL2CAPChannel(psm) }
                manager.removeAllServices()
            }
            manager.delegate = nil
            self.manager = nil
            psm = nil
            ready = false
            onProblem?(nil)
        }
        advertise()
    }

    private func advertise() {
        guard let manager, ready, manager.state == .poweredOn, manager.isAdvertising != visible else { return }
        if visible { manager.startAdvertising([CBAdvertisementDataServiceUUIDsKey: [service]]) } else { manager.stopAdvertising() }
    }

    func peripheralManagerDidUpdateState(_ manager: CBPeripheralManager) {
        ready = false
        psm = nil
        switch manager.state {
        case .poweredOn:
            onProblem?(nil)
            manager.removeAllServices()
            manager.publishL2CAPChannel(withEncryption: false) // Le chiffrement vient de Noise.
        case .unauthorized: onProblem?(.unauthorized)
        case .poweredOff, .unsupported: onProblem?(.off)
        default: break
        }
    }

    func peripheralManager(_ manager: CBPeripheralManager, didPublishL2CAPChannel PSM: CBL2CAPPSM, error: Error?) {
        guard error == nil else { return log.error("Canal Bluetooth refusé : \(error!.localizedDescription)") }
        psm = PSM
        let number = CBMutableCharacteristic(type: Self.channelNumber, properties: .read, value: Data([UInt8(PSM >> 8), UInt8(PSM & 0xff)]), permissions: .readable)
        let service = CBMutableService(type: service, primary: true)
        service.characteristics = [number]
        manager.add(service)
    }

    func peripheralManager(_ manager: CBPeripheralManager, didAdd service: CBService, error: Error?) {
        guard error == nil else { return log.error("Service Bluetooth refusé : \(error!.localizedDescription)") }
        ready = true
        log.notice("Bluetooth prêt")
        advertise()
    }

    func peripheralManager(_ manager: CBPeripheralManager, didOpen channel: CBL2CAPChannel?, error: Error?) {
        if let channel, error == nil { onChannel?(channel) }
    }
}
