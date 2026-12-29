package com.cross.sync.syncing.network

import android.content.Context
import android.os.Build
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.nsd.DiscoveryRequest
import android.os.ext.SdkExtensions
import android.util.Log
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.net.Inet4Address
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

fun discoverMacServers(context: Context): Flow<DiscoveredServerEndpoint> = callbackFlow {
    val manager = context.getSystemService(NsdManager::class.java)
    if (manager == null) {
        close(MacServerDiscoveryException(MacServerDiscoveryFailure.Unavailable))
        return@callbackFlow
    }

    val extensionVersion = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU)
    } else {
        0
    }
    if (extensionVersion >= SERVICE_INFO_DISCOVERY_EXTENSION) {
        val emitted = Collections.synchronizedSet(mutableSetOf<Pair<String, Int>>())
        val updates = AtomicInteger()
        val request = DiscoveryRequest.Builder(SERVICE_TYPE).build()
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                val count = updates.incrementAndGet()
                val endpoints = discoveredEndpoints(serviceInfo, emitted)
                Log.i(TAG, "NSD service update #$count; address candidates=${endpoints.size}")
                endpoints.forEach { trySend(it) }
            }

            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                Log.w(TAG, "NSD callback registration failed; code=$errorCode")
                val failure = if (errorCode == NsdManager.FAILURE_PERMISSION_DENIED) {
                    MacServerDiscoveryFailure.PermissionDenied
                } else {
                    MacServerDiscoveryFailure.Unavailable
                }
                close(MacServerDiscoveryException(failure))
            }

            override fun onServiceInfoCallbackUnregistered() {
                Log.i(TAG, "NSD service-info callback unregistered; update count=${updates.get()}")
            }

            override fun onServiceLost() {
                Log.i(TAG, "NSD service lost; update count=${updates.get()}")
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                Log.i(TAG, "NSD service lost; update count=${updates.get()}")
            }
        }

        try {
            Log.i(TAG, "Registering modern NSD discovery callback; extension=$extensionVersion")
            manager.registerServiceInfoCallback(request, context.mainExecutor, callback)
        } catch (error: SecurityException) {
            close(MacServerDiscoveryException(MacServerDiscoveryFailure.PermissionDenied, error))
            return@callbackFlow
        } catch (error: RuntimeException) {
            close(MacServerDiscoveryException(MacServerDiscoveryFailure.Unavailable, error))
            return@callbackFlow
        }

        awaitClose {
            runCatching { manager.unregisterServiceInfoCallback(callback) }
        }
        return@callbackFlow
    }

    val resolving = Collections.synchronizedSet(mutableSetOf<String>())
    val emitted = Collections.synchronizedSet(mutableSetOf<Pair<String, Int>>())
    val found = AtomicInteger()
    val resolvedCount = AtomicInteger()
    val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) {
            Log.i(TAG, "Legacy NSD discovery started")
        }

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            Log.w(TAG, "Legacy NSD discovery failed; code=$errorCode")
            close(MacServerDiscoveryException(MacServerDiscoveryFailure.Unavailable))
        }

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            val count = found.incrementAndGet()
            Log.i(TAG, "Legacy NSD service found #$count")
            if (!resolving.add(serviceInfo.serviceName)) return

            manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    resolving.remove(serviceInfo.serviceName)
                    Log.w(TAG, "Legacy NSD resolve failed; code=$errorCode")
                }

                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    resolving.remove(resolved.serviceName)
                    val count = resolvedCount.incrementAndGet()
                    val endpoints = discoveredEndpoints(resolved, emitted)
                    Log.i(TAG, "Legacy NSD resolved #$count; address candidates=${endpoints.size}")
                    endpoints.forEach { trySend(it) }
                }
            })
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            resolving.remove(serviceInfo.serviceName)
        }

        override fun onDiscoveryStopped(serviceType: String) = Unit

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            Log.w(TAG, "Legacy NSD stop failed; code=$errorCode")
            close(MacServerDiscoveryException(MacServerDiscoveryFailure.Unavailable))
        }
    }

    try {
        manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
    } catch (error: SecurityException) {
        Log.w(TAG, "Legacy NSD permission denied", error)
        close(MacServerDiscoveryException(MacServerDiscoveryFailure.PermissionDenied, error))
        return@callbackFlow
    } catch (error: RuntimeException) {
        Log.w(TAG, "Legacy NSD discovery unavailable", error)
        close(MacServerDiscoveryException(MacServerDiscoveryFailure.Unavailable, error))
        return@callbackFlow
    }
    awaitClose {
        runCatching { manager.stopServiceDiscovery(discoveryListener) }
    }
}

private fun discoveredEndpoints(
    serviceInfo: NsdServiceInfo,
    emitted: MutableSet<Pair<String, Int>>,
): List<DiscoveredServerEndpoint> {
    if (serviceInfo.port <= 0) return emptyList()
    val addresses = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        serviceInfo.hostAddresses.ifEmpty { listOfNotNull(serviceInfo.host) }
    } else {
        listOfNotNull(serviceInfo.host)
    }
    return addresses
        .distinct()
        .sortedBy { if (it is Inet4Address) 0 else 1 }
        .mapNotNull { address ->
            val host = address.hostAddress ?: return@mapNotNull null
            (host to serviceInfo.port)
                .takeIf(emitted::add)
                ?.let { DiscoveredServerEndpoint(host, serviceInfo.port) }
        }
}

private const val SERVICE_TYPE = "_crosssync._tcp"
private const val SERVICE_INFO_DISCOVERY_EXTENSION = 22
private const val TAG = "MacDiscovery"
