package io.github.sj42tech.route42.tunnel

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper

internal class ResolverNetworkController(
    private val connectivity: ConnectivityManager,
    private val onNetworkChanged: (Network?) -> Unit,
) {
    @Volatile
    var currentNetwork: Network? = null
        private set

    private var callback: ConnectivityManager.NetworkCallback? = null
    private var interfaceName: String? = null

    @Synchronized
    fun start() {
        if (callback != null) return
        currentNetwork = connectivity.activeNetwork?.takeIf { network ->
            connectivity.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true
        }
        interfaceName = currentNetwork?.let { connectivity.getLinkProperties(it)?.interfaceName }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            .build()
        val observer = object : ConnectivityManager.NetworkCallback() {
            private var best: Network? = null

            override fun onAvailable(network: Network) {
                best = network
            }

            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                if (best == network && properties.interfaceName != null) {
                    publish(this, network, properties.interfaceName)
                }
            }

            override fun onLost(network: Network) {
                if (best == network) best = null
                if (network == currentNetwork) publish(this, null, null)
            }
        }
        callback = observer
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            connectivity.registerBestMatchingNetworkCallback(request, observer, Handler(Looper.getMainLooper()))
        } else {
            connectivity.requestNetwork(request, observer)
        }
    }

    @Synchronized
    private fun publish(source: ConnectivityManager.NetworkCallback, network: Network?, name: String?) {
        if (callback !== source || (network == currentNetwork && name == interfaceName)) return
        currentNetwork = network
        interfaceName = name
        onNetworkChanged(network)
    }

    @Synchronized
    fun stop() {
        callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        callback = null
        currentNetwork = null
        interfaceName = null
    }

    fun requireNetwork(): Network = checkNotNull(currentNetwork) { "No physical network available" }
}
