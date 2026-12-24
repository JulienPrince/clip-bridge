package dev.clipbridge.app

import android.content.Context
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Cherche le Mac associé sur le Wi-Fi quand son adresse a changé. */
class MacFinder(private val context: Context) {
    fun find(macKey: ByteArray, network: Network, timeoutMs: Long = 8_000): InetSocketAddress? {
        val manager = context.getSystemService(NsdManager::class.java)
        val wanted = serviceName(macKey)
        val direct = Runnable::run
        val found = CompletableFuture<InetSocketAddress?>()
        var watcher: NsdManager.ServiceInfoCallback? = null

        val discovery = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                if (!info.serviceName.startsWith(wanted)) return
                synchronized(found) {
                    if (watcher != null || found.isDone) return
                    val callback = object : NsdManager.ServiceInfoCallback {
                        override fun onServiceInfoCallbackRegistrationFailed(error: Int) { found.complete(null) }
                        override fun onServiceUpdated(service: NsdServiceInfo) {
                            service.hostAddresses.firstOrNull(LocalAddress::isPrivate)?.let { found.complete(InetSocketAddress(it, service.port)) }
                        }
                        override fun onServiceLost() = Unit
                        override fun onServiceInfoCallbackUnregistered() = Unit
                    }
                    watcher = callback
                    manager.registerServiceInfoCallback(info, direct, callback)
                }
            }
            override fun onStartDiscoveryFailed(type: String, error: Int) { found.complete(null) }
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onServiceLost(info: NsdServiceInfo) = Unit
        }
        return try {
            manager.discoverServices("_clipbridge._tcp", NsdManager.PROTOCOL_DNS_SD, network, direct, discovery)
            found.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            null
        } finally {
            synchronized(found) {
                found.complete(null)
                watcher?.let { runCatching { manager.unregisterServiceInfoCallback(it) } }
            }
            runCatching { manager.stopServiceDiscovery(discovery) }
        }
    }
}
