package dev.clipbridge.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.ParcelUuid
import android.util.Log
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Identifiant Bluetooth propre au Mac associé (voir protocol/PROTOCOL.md). */
fun bluetoothServiceId(macKey: ByteArray): UUID = MessageDigest.getInstance("SHA-256")
    .digest("clip-bridge bluetooth".toByteArray() + macKey).let { ByteBuffer.wrap(it).run { UUID(long, long) } }

/** Le Mac trouvé en Bluetooth, avec le numéro de son canal. `release` ferme la liaison qui a servi à le lire. */
class BluetoothMac(val device: BluetoothDevice, val channel: Int, val release: () -> Unit)

/** Cherche le Mac associé en Bluetooth basse consommation, sans jumelage système. */
@SuppressLint("MissingPermission")
class BluetoothFinder(private val context: Context) {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter

    val usable get() = isAllowed(context) && adapter?.isEnabled == true

    /** `cancelled` est consulté pendant l'attente : écran éteint, réglage coupé… */
    fun find(macKey: ByteArray, cancelled: () -> Boolean): BluetoothMac? {
        val service = bluetoothServiceId(macKey)
        val device = scan(service, cancelled) ?: return null
        return readChannel(device, service, cancelled)
    }

    private fun scan(service: UUID, cancelled: () -> Boolean): BluetoothDevice? {
        val scanner = adapter?.bluetoothLeScanner ?: return null
        val found = CompletableFuture<BluetoothDevice?>()
        val callback = object : ScanCallback() {
            override fun onScanResult(type: Int, result: ScanResult) { found.complete(result.device) }
            override fun onScanFailed(error: Int) { Log.w(TAG, "Recherche Bluetooth refusée : $error"); found.complete(null) }
        }
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(service)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(listOf(filter), settings, callback)
        try {
            return found.await(SCAN_MS, cancelled)
        } finally {
            runCatching { scanner.stopScan(callback) }
        }
    }

    private fun readChannel(device: BluetoothDevice, service: UUID, cancelled: () -> Boolean): BluetoothMac? {
        val number = CompletableFuture<Int?>()
        val gatt = device.connectGatt(context, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, state: Int) {
                if (state == BluetoothProfile.STATE_CONNECTED) gatt.discoverServices() else number.complete(null)
            }
            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                val characteristic = gatt.getService(service)?.getCharacteristic(CHANNEL_NUMBER)
                if (characteristic == null || !gatt.readCharacteristic(characteristic)) number.complete(null)
            }
            override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
                number.complete(if (status == BluetoothGatt.GATT_SUCCESS && value.size == 2) ByteBuffer.wrap(value).short.toInt() and 0xffff else null)
            }
        }, BluetoothDevice.TRANSPORT_LE) ?: return null
        var kept = false
        try {
            val channel = number.await(8_000, cancelled) ?: return null
            kept = true
            return BluetoothMac(device, channel) { gatt.close() }
        } finally {
            if (!kept) { gatt.disconnect(); gatt.close() }
        }
    }

    private fun <T> CompletableFuture<T?>.await(ms: Long, cancelled: () -> Boolean): T? {
        val end = System.nanoTime() + ms * 1_000_000
        while (System.nanoTime() < end && !cancelled()) {
            try { return get(250, TimeUnit.MILLISECONDS) } catch (e: TimeoutException) { continue }
        }
        return null
    }

    companion object {
        private const val TAG = "clip-bridge"
        private const val SCAN_MS = 10_000L
        private val CHANNEL_NUMBER = UUID.fromString("8c1f0b5e-6e1a-4f0b-9c5d-2b7a3f4e9d10")
        val PERMISSIONS = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        fun isAllowed(context: Context) = PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }
}
