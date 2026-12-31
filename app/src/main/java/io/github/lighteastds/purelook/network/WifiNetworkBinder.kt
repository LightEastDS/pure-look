package io.github.lighteastds.purelook.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Socket

/**
 * Locks process and socket routing onto the connected Wi-Fi network — including
 * local no-internet otoscope AP hotspots — without requesting any location permissions.
 */
class WifiNetworkBinder(context: Context) {

    private val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val _wifiNetwork = MutableStateFlow<Network?>(null)
    val wifiNetwork: StateFlow<Network?> = _wifiNetwork.asStateFlow()

    private val _gatewayIp = MutableStateFlow<String?>(null)
    val gatewayIp: StateFlow<String?> = _gatewayIp.asStateFlow()

    private var callback: ConnectivityManager.NetworkCallback? = null

    fun start() {
        if (callback != null) return

        // Immediate check for an already-connected Wi-Fi network
        findExistingWifiNetwork()?.let { net ->
            bindTo(net)
        }

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                DiagnosticLog.log("WiFi", "Wi-Fi network available: $network")
                bindTo(network)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                updateGateway(linkProperties)
            }

            override fun onLost(network: Network) {
                if (_wifiNetwork.value == network) {
                    DiagnosticLog.log("WiFi", "Wi-Fi network lost: $network")
                    _wifiNetwork.value = null
                    _gatewayIp.value = null
                    try {
                        cm.bindProcessToNetwork(null)
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        callback = cb
        try {
            cm.requestNetwork(request, cb)
        } catch (t: Throwable) {
            DiagnosticLog.log("WiFi", "requestNetwork fallback to registerNetworkCallback: ${t.message}")
            try {
                cm.registerNetworkCallback(request, cb)
            } catch (t2: Throwable) {
                DiagnosticLog.log("WiFi", "registerNetworkCallback error: ${t2.message}")
            }
        }
    }

    fun release() {
        callback?.let {
            try {
                cm.unregisterNetworkCallback(it)
            } catch (_: Throwable) {
            }
        }
        callback = null
        _wifiNetwork.value = null
        _gatewayIp.value = null
        try {
            cm.bindProcessToNetwork(null)
        } catch (_: Throwable) {
        }
    }

    fun bindSocket(socket: DatagramSocket) {
        val net = _wifiNetwork.value ?: return
        try {
            net.bindSocket(socket)
        } catch (t: Throwable) {
            DiagnosticLog.log("WiFi", "bindSocket(UDP) warning: ${t.message}")
        }
    }

    fun createBoundTcpSocket(): Socket {
        val net = _wifiNetwork.value
        return if (net != null) {
            try {
                net.socketFactory.createSocket()
            } catch (_: Throwable) {
                Socket()
            }
        } else {
            Socket()
        }
    }

    @Suppress("DEPRECATION")
    private fun findExistingWifiNetwork(): Network? {
        return try {
            val all = cm.allNetworks
            // Prefer a Wi-Fi network without internet validation (likely the otoscope AP)
            var fallbackWifi: Network? = null
            for (net in all) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        return net
                    }
                    fallbackWifi = net
                }
            }
            fallbackWifi
        } catch (_: Throwable) {
            null
        }
    }

    private fun bindTo(network: Network) {
        _wifiNetwork.value = network
        try {
            val bound = cm.bindProcessToNetwork(network)
            DiagnosticLog.log("WiFi", "bindProcessToNetwork($network) = $bound")
        } catch (t: Throwable) {
            DiagnosticLog.log("WiFi", "bindProcessToNetwork error: ${t.message}")
        }
        try {
            cm.getLinkProperties(network)?.let { updateGateway(it) }
        } catch (_: Throwable) {
        }
    }

    private fun updateGateway(lp: LinkProperties) {
        val gw = lp.routes
            .mapNotNull { it.gateway as? Inet4Address }
            .firstOrNull { !it.isAnyLocalAddress && !it.isLoopbackAddress }
            ?.hostAddress
        if (gw != null && gw != _gatewayIp.value) {
            _gatewayIp.value = gw
            DiagnosticLog.log("WiFi", "Detected Wi-Fi gateway IP: $gw")
        }
    }
}
