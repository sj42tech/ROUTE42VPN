package io.github.sj42tech.route42.tunnel

import android.net.ConnectivityManager
import android.net.InetAddresses
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Process
import java.net.Proxy
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

internal data class ResolvedTunnelAddresses(
    val publicIp: String? = null,
    val directPublicIp: String? = null,
    val localNetworkIp: String? = null,
    val tunnelSiteProbes: List<TunnelSiteProbe> = emptyList(),
    val tunTcp: TunTcpStatus = TunTcpStatus.UNAVAILABLE,
)

// A new physical network may be announced before existing connections have drained.
internal suspend fun checkVpnPath(
    afterHandover: Boolean,
    probe: suspend () -> ResolvedTunnelAddresses,
): ResolvedTunnelAddresses {
    delay(if (afterHandover) 1_800 else 600)
    val first = probe()
    if (!afterHandover) return first
    val complete = first.tunTcp == TunTcpStatus.PASSED &&
        first.publicIp != null && first.directPublicIp != null &&
        first.tunnelSiteProbes.isNotEmpty() && first.tunnelSiteProbes.all { it.reachable }
    if (complete) return first
    delay(1_500)
    return probe()
}

internal object TunnelAddressResolver {
    private val ipLookupEndpoints = listOf("https://api.ipify.org", "https://ipv4.icanhazip.com")
    private val sites = mapOf(
        "Google" to "https://www.google.com/robots.txt",
        "GitHub" to "https://github.com/robots.txt",
        "Cloudflare" to "https://www.cloudflare.com/cdn-cgi/trace",
    )

    suspend fun resolve(
        resolverNetwork: Network?,
        connectivity: ConnectivityManager,
    ): ResolvedTunnelAddresses = coroutineScope {
        if (resolverNetwork == null) return@coroutineScope ResolvedTunnelAddresses()
        // Android may publish the new VPN a little after Builder.establish().
        val vpn = awaitVpn(connectivity) ?: return@coroutineScope ResolvedTunnelAddresses()
        val direct = async { lookupIp(resolverNetwork) }
        val exit = async { lookupIp(vpn) }
        val probes = sites.map { (label, url) ->
            async {
                val reachable = runCatching { request(vpn, url) { response ->
                    response.responseCode in 200..299
                } }.getOrDefault(false)
                TunnelSiteProbe(label, url, reachable)
            }
        }.awaitAll()
        val exitIp = exit.await()
        val directIp = direct.await()
        if (ownVpn(connectivity) != vpn) return@coroutineScope ResolvedTunnelAddresses()
        ResolvedTunnelAddresses(
            publicIp = exitIp,
            directPublicIp = directIp,
            localNetworkIp = connectivity.getLinkProperties(resolverNetwork)?.linkAddresses
                ?.firstOrNull { !it.address.isLoopbackAddress }?.address?.hostAddress?.substringBefore('%'),
            tunnelSiteProbes = probes,
            tunTcp = if (exitIp != null || probes.any { it.reachable }) TunTcpStatus.PASSED else TunTcpStatus.FAILED,
        )
    }

    private suspend fun awaitVpn(connectivity: ConnectivityManager): Network? {
        repeat(20) {
            ownVpn(connectivity)?.let { return it }
            delay(150)
        }
        return ownVpn(connectivity)
    }

    private fun ownVpn(connectivity: ConnectivityManager): Network? {
        val network = connectivity.activeNetwork ?: return null
        val caps = connectivity.getNetworkCapabilities(network) ?: return null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return null
        if (Build.VERSION.SDK_INT >= 30 && caps.ownerUid != Process.myUid()) return null
        return network
    }

    private fun lookupIp(network: Network): String? = ipLookupEndpoints.firstNotNullOfOrNull { endpoint ->
        runCatching {
            request(network, endpoint) { response ->
                check(response.responseCode == 200)
                response.inputStream.bufferedReader().use { it.readLine()?.trim() }
                    ?.takeIf(InetAddresses::isNumericAddress)
            }
        }.getOrNull()
    }

    // Use a fresh TCP/TLS connection on this network. Never fall back to SOCKS or the default network.
    private inline fun <T> request(network: Network, url: String, read: (HttpsURLConnection) -> T): T {
        val connection = network.openConnection(URL(url), Proxy.NO_PROXY) as HttpsURLConnection
        return try {
            connection.connectTimeout = 4_000
            connection.readTimeout = 4_000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Connection", "close")
            read(connection)
        } finally {
            connection.disconnect()
        }
    }
}
