package io.github.sj42tech.route42.tunnel

import io.github.sj42tech.route42.model.ConnectionProfileWithRouting
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class ProfileHealthGrade {
    READY,
    HEALTHY,
    DEGRADED,
    BROKEN,
}

enum class TunnelExitStatus {
    NOT_CHECKED,
    DETECTED,
    UNAVAILABLE,
    MATCHES_DIRECT,
}

data class ProfileHealthCheck(
    val running: Boolean = false,
    val tunTcp: TunTcpStatus = TunTcpStatus.NOT_CHECKED,
    val checkId: Long? = null,
    val grade: ProfileHealthGrade? = null,
    val summary: String? = null,
    val checkedAtEpochMillis: Long? = null,
    val configValid: Boolean? = null,
    val configError: String? = null,
    val tcpReachable: Boolean? = null,
    val tcpLatencyMs: Long? = null,
    val tcpError: String? = null,
    val tlsReachable: Boolean? = null,
    val tlsLatencyMs: Long? = null,
    val tlsError: String? = null,
    val tunnelExitStatus: TunnelExitStatus = TunnelExitStatus.NOT_CHECKED,
    val exitIp: String? = null,
    val directIp: String? = null,
    val reachablePopularSites: Int? = null,
    val totalPopularSites: Int? = null,
    val failedPopularSites: List<String> = emptyList(),
)

internal data class ProbeOutcome(
    val reachable: Boolean,
    val latencyMs: Long? = null,
    val errorMessage: String? = null,
)

internal object ProfileHealthCheckRunner {
    suspend fun run(
        profile: ConnectionProfileWithRouting,
        configCheck: () -> Unit,
        tunnelState: TunnelState,
    ): ProfileHealthCheck = withContext(Dispatchers.IO) {
        val checkedAt = System.currentTimeMillis()
        val configProbe = runCatching {
            configCheck()
            ProbeOutcome(reachable = true)
        }.getOrElse { error ->
            ProbeOutcome(
                reachable = false,
                errorMessage = error.message ?: error::class.java.simpleName,
            )
        }

        if (!configProbe.reachable) {
            val failedCheck = ProfileHealthCheck(
                grade = ProfileHealthGrade.BROKEN,
                summary = "Profile config is invalid",
                checkedAtEpochMillis = checkedAt,
                configValid = false,
                configError = configProbe.errorMessage,
            )
            return@withContext failedCheck
        }

        val endpoint = profile.profile.endpoint
        val network = TunnelRuntime.underlyingNetwork
        val tcpProbe = socketProbe(network, host = endpoint.server, port = endpoint.serverPort)
        val tlsProbe = if (endpoint.security.equals("reality", ignoreCase = true) && !endpoint.serverName.isNullOrBlank()) {
            tlsProbe(
                network = network,
                host = endpoint.server,
                port = endpoint.serverPort,
                serverName = endpoint.serverName,
            )
        } else {
            null
        }
        val activeSiteProbes = activeTunnelSiteProbes(tunnelState, profile.profile.id)

        val result = ProfileHealthCheck(
            tunTcp = if (tunnelState.profileId == profile.profile.id) tunnelState.tunTcp else TunTcpStatus.NOT_CHECKED,
            grade = deriveProfileHealthGrade(
                tcpProbe = tcpProbe,
                tlsProbe = tlsProbe,
                tunnelState = tunnelState,
                profileId = profile.profile.id,
            ),
            summary = summarizeProfileHealth(
                tcpProbe = tcpProbe,
                tlsProbe = tlsProbe,
                tunnelState = tunnelState,
                profileId = profile.profile.id,
            ),
            checkedAtEpochMillis = checkedAt,
            configValid = true,
            tcpReachable = tcpProbe.reachable,
            tcpLatencyMs = tcpProbe.latencyMs,
            tcpError = tcpProbe.errorMessage,
            tlsReachable = tlsProbe?.reachable,
            tlsLatencyMs = tlsProbe?.latencyMs,
            tlsError = tlsProbe?.errorMessage,
            tunnelExitStatus = deriveTunnelExitStatus(tunnelState, profile.profile.id),
            exitIp = tunnelState.publicIp.takeIf { tunnelState.profileId == profile.profile.id },
            directIp = tunnelState.directPublicIp.takeIf { tunnelState.profileId == profile.profile.id },
            reachablePopularSites = activeSiteProbes.count { it.reachable }
                .takeIf { activeSiteProbes.isNotEmpty() },
            totalPopularSites = activeSiteProbes.size
                .takeIf { activeSiteProbes.isNotEmpty() },
            failedPopularSites = activeSiteProbes.filterNot { it.reachable }.map { it.label },
        )
        result
    }

    private fun socketProbe(network: android.net.Network?, host: String, port: Int): ProbeOutcome {
        val startedAt = System.nanoTime()
        return runCatching {
            (network?.socketFactory?.createSocket() ?: Socket()).use { socket ->
                socket.connect(network?.let { InetSocketAddress(it.getByName(host), port) } ?: InetSocketAddress(host, port), 3_500)
            }
            ProbeOutcome(
                reachable = true,
                latencyMs = elapsedMillis(startedAt),
            )
        }.getOrElse { error ->
            ProbeOutcome(
                reachable = false,
                errorMessage = error.message ?: error::class.java.simpleName,
            )
        }
    }

    private fun tlsProbe(network: android.net.Network?, host: String, port: Int, serverName: String): ProbeOutcome {
        val startedAt = System.nanoTime()
        return runCatching {
            (network?.socketFactory?.createSocket() ?: Socket()).use { rawSocket ->
                rawSocket.connect(network?.let { InetSocketAddress(it.getByName(host), port) } ?: InetSocketAddress(host, port), 3_500)
                val sslSocket = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(rawSocket, serverName, port, true) as SSLSocket
                sslSocket.use { secureSocket ->
                    secureSocket.soTimeout = 3_500
                    secureSocket.startHandshake()
                }
            }
            ProbeOutcome(
                reachable = true,
                latencyMs = elapsedMillis(startedAt),
            )
        }.getOrElse { error ->
            ProbeOutcome(
                reachable = false,
                errorMessage = error.message ?: error::class.java.simpleName,
            )
        }
    }

    private fun elapsedMillis(startedAtNanos: Long): Long =
        ((System.nanoTime() - startedAtNanos) / 1_000_000L).coerceAtLeast(1L)
}

private data class Assessment(val grade: ProfileHealthGrade, val summary: String)

private fun assess(
    tcp: ProbeOutcome,
    tls: ProbeOutcome?,
    state: TunnelState,
    profileId: String,
): Assessment {
    val exit = deriveTunnelExitStatus(state, profileId)
    val sites = activeTunnelSiteProbes(state, profileId)
    val active = exit != TunnelExitStatus.NOT_CHECKED
    return when {
        active && state.tunTcp == TunTcpStatus.FAILED ->
            Assessment(ProfileHealthGrade.BROKEN, "No HTTPS response through Android VPN")
        active && (state.resolvingPublicIp || state.tunTcp != TunTcpStatus.PASSED) ->
            Assessment(ProfileHealthGrade.DEGRADED, "Android VPN path unverified")
        !tcp.reachable -> Assessment(ProfileHealthGrade.BROKEN, "Server is not reachable")
        tls?.reachable == false -> Assessment(ProfileHealthGrade.BROKEN, "Server TLS check failed")
        !active -> Assessment(ProfileHealthGrade.READY, "Profile is ready to connect")
        exit == TunnelExitStatus.MATCHES_DIRECT ->
            Assessment(ProfileHealthGrade.DEGRADED, "Exit looks suspicious (same IP as direct)")
        exit == TunnelExitStatus.UNAVAILABLE || state.directPublicIp.isNullOrBlank() ->
            Assessment(ProfileHealthGrade.DEGRADED, "Could not compare exit and direct IP")
        sites.isEmpty() -> Assessment(ProfileHealthGrade.DEGRADED, "No HTTPS checks available")
        sites.none { it.reachable } -> Assessment(ProfileHealthGrade.BROKEN, "All popular sites failed")
        sites.any { !it.reachable } -> Assessment(ProfileHealthGrade.DEGRADED, "Some popular sites failed")
        (tcp.latencyMs ?: 0) > 1_200 || (tls?.latencyMs ?: 0) > 1_500 ->
            Assessment(ProfileHealthGrade.DEGRADED, "Server response was slow")
        else -> Assessment(ProfileHealthGrade.HEALTHY, "Android VPN checks passed")
    }
}

internal fun deriveProfileHealthGrade(
    tcpProbe: ProbeOutcome,
    tlsProbe: ProbeOutcome?,
    tunnelState: TunnelState,
    profileId: String,
): ProfileHealthGrade = assess(tcpProbe, tlsProbe, tunnelState, profileId).grade

internal fun deriveTunnelExitStatus(
    tunnelState: TunnelState,
    profileId: String,
): TunnelExitStatus {
    if (tunnelState.profileId != profileId || tunnelState.status != TunnelStatus.RUNNING) {
        return TunnelExitStatus.NOT_CHECKED
    }
    if (tunnelState.publicIp.isNullOrBlank()) {
        return TunnelExitStatus.UNAVAILABLE
    }
    if (!tunnelState.directPublicIp.isNullOrBlank() && tunnelState.publicIp == tunnelState.directPublicIp) {
        return TunnelExitStatus.MATCHES_DIRECT
    }
    return TunnelExitStatus.DETECTED
}

internal fun summarizeProfileHealth(
    tcpProbe: ProbeOutcome,
    tlsProbe: ProbeOutcome?,
    tunnelState: TunnelState,
    profileId: String,
): String = assess(tcpProbe, tlsProbe, tunnelState, profileId).summary

private fun activeTunnelSiteProbes(
    tunnelState: TunnelState,
    profileId: String,
): List<TunnelSiteProbe> {
    if (tunnelState.profileId != profileId || tunnelState.status != TunnelStatus.RUNNING) {
        return emptyList()
    }
    return tunnelState.tunnelSiteProbes
}
