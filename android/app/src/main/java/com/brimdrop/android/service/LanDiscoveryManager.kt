package com.brimdrop.android.service

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Zero-config LAN discovery helper (`_brimdrop._udp.`) using Android's native `NsdManager`.
 * Automatically refreshes a paired Mac's private RFC1918 / ULA IP when devices roam Wi-Fi subnets.
 */
object LanEndpointValidator {
    const val SERVICE_TYPE = "_brimdrop._udp."

    /**
     * Validates that `host` is a private RFC1918 IPv4 or RFC4193 ULA IPv6 address
     * (excluding loopback, link-local, CGNAT, Tailscale ULA, and public IPs) and formats `host:port`.
     */
    fun formatValidatedLanEndpoint(host: String, port: Int): String? {
        if (port !in 1..65535) return null
        val clean = host.trim().substringBefore('%')
        if (clean.isEmpty()) return null
        return try {
            val addr = InetAddress.getByName(clean)
            when (addr) {
                is Inet4Address -> {
                    val b = addr.address
                    val o0 = b[0].toInt() and 0xFF
                    val o1 = b[1].toInt() and 0xFF
                    val isRfc1918 = o0 == 10 ||
                        (o0 == 172 && o1 in 16..31) ||
                        (o0 == 192 && o1 == 168)
                    if (isRfc1918) "${addr.hostAddress}:$port" else null
                }
                is Inet6Address -> {
                    val b = addr.address
                    val b0 = b[0].toInt() and 0xFF
                    val b1 = b[1].toInt() and 0xFF
                    val b2 = b[2].toInt() and 0xFF
                    val b3 = b[3].toInt() and 0xFF
                    val b4 = b[4].toInt() and 0xFF
                    val b5 = b[5].toInt() and 0xFF
                    val isTailscaleUla = b0 == 0xFD && b1 == 0x7A &&
                        b2 == 0x11 && b3 == 0x5C && b4 == 0xA1 && b5 == 0xE0
                    val isUla = (b0 and 0xFE) == 0xFC && !isTailscaleUla
                    if (isUla) "[${addr.hostAddress?.substringBefore('%')}]:$port" else null
                }
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }
}

class LanDiscoveryManager(
    context: Context,
    private val onPeerLanDiscovered: (nodeId: String, lanSocket: String) -> Unit,
) {
    private val nsdManager: NsdManager? =
        context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    fun startAdvertising(localNodeId: String, quicPort: Int) {
        val manager = nsdManager ?: return
        if (quicPort !in 1..65535 || localNodeId.isBlank()) return
        stopAdvertising()
        val info = NsdServiceInfo().apply {
            serviceName = "brimdrop-${localNodeId.take(10)}"
            serviceType = LanEndpointValidator.SERVICE_TYPE
            port = quicPort
            setAttribute("node", localNodeId)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w("BrimdropNsd", "mDNS registration failed: $errorCode")
            }
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        registrationListener = listener
        runCatching { manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    fun startBrowsing() {
        val manager = nsdManager ?: return
        stopBrowsing()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit
            override fun onServiceFound(service: NsdServiceInfo) {
                if (!service.serviceType.contains("_brimdrop")) return
                @Suppress("DEPRECATION")
                runCatching {
                    manager.resolveService(
                        service,
                        object : NsdManager.ResolveListener {
                            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
                            override fun onServiceResolved(resolved: NsdServiceInfo) {
                                val nodeId = resolved.attributes["node"]
                                    ?.let { String(it, Charsets.UTF_8) }
                                    ?.trim()
                                    .orEmpty()
                                @Suppress("DEPRECATION")
                                val host = resolved.host?.hostAddress ?: return
                                val socket = LanEndpointValidator.formatValidatedLanEndpoint(host, resolved.port)
                                    ?: return
                                if (nodeId.isNotEmpty()) {
                                    onPeerLanDiscovered(nodeId, socket)
                                }
                            }
                        },
                    )
                }
            }
            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        discoveryListener = listener
        runCatching {
            manager.discoverServices(
                LanEndpointValidator.SERVICE_TYPE,
                NsdManager.PROTOCOL_DNS_SD,
                listener,
            )
        }
    }

    fun stopAdvertising() {
        val listener = registrationListener ?: return
        registrationListener = null
        runCatching { nsdManager?.unregisterService(listener) }
    }

    fun stopBrowsing() {
        val listener = discoveryListener ?: return
        discoveryListener = null
        runCatching { nsdManager?.stopServiceDiscovery(listener) }
    }

    fun stopAll() {
        stopAdvertising()
        stopBrowsing()
    }
}
