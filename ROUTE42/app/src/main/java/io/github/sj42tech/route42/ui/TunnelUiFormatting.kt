package io.github.sj42tech.route42.ui

import io.github.sj42tech.route42.model.EndpointConfig
import io.github.sj42tech.route42.tunnel.TunnelState
import io.github.sj42tech.route42.tunnel.TunnelStatus

internal fun isProfileEnabled(
    tunnelState: TunnelState,
    profileId: String,
): Boolean = tunnelState.profileId == profileId && tunnelState.status in setOf(
    TunnelStatus.STARTING,
    TunnelStatus.RUNNING,
)

internal fun profileStatusLabel(
    tunnelState: TunnelState,
    profileId: String,
): String = when {
    tunnelState.profileId != profileId -> "Disconnected"
    tunnelState.status == TunnelStatus.STARTING -> "Connecting..."
    tunnelState.status == TunnelStatus.RUNNING -> "Connected"
    tunnelState.status == TunnelStatus.STOPPING -> "Disconnecting..."
    tunnelState.status == TunnelStatus.ERROR -> "Error"
    else -> "Disconnected"
}

internal fun tunnelRouteIpLabels(tunnelState: TunnelState): List<String> = buildList {
    when {
        !tunnelState.publicIp.isNullOrBlank() -> add("Exit IP: ${tunnelState.publicIp}")
        tunnelState.resolvingPublicIp -> add("Exit IP: detecting...")
        tunnelState.status == TunnelStatus.RUNNING -> add("Exit IP: unavailable")
    }
    when {
        !tunnelState.directPublicIp.isNullOrBlank() -> add("Direct IP: ${tunnelState.directPublicIp}")
        tunnelState.resolvingPublicIp -> add("Direct IP: detecting...")
    }
    when {
        !tunnelState.localNetworkIp.isNullOrBlank() -> add("LAN IP: ${tunnelState.localNetworkIp}")
        tunnelState.resolvingPublicIp -> add("LAN IP: detecting...")
    }
    when {
        tunnelState.tunnelSiteProbes.isNotEmpty() -> {
            val reachableCount = tunnelState.tunnelSiteProbes.count { it.reachable }
            add("Popular Sites: $reachableCount/${tunnelState.tunnelSiteProbes.size} reachable")
            tunnelState.tunnelSiteProbes.forEach { probe ->
                val status = if (probe.reachable) "reachable" else "failed"
                val detail = if (probe.reachable || probe.detail.isNullOrBlank()) {
                    ""
                } else {
                    " (${probe.detail})"
                }
                add("${probe.label}: $status$detail")
            }
        }
        tunnelState.resolvingPublicIp -> add("Popular Sites: checking...")
        tunnelState.status == TunnelStatus.RUNNING -> add("Popular Sites: unavailable")
    }
}

internal fun endpointConnectionSummary(endpoint: EndpointConfig): String = buildList {
    add(endpoint.protocol.name)
    add(endpoint.network.uppercase())
    endpoint.security
        ?.takeIf(String::isNotBlank)
        ?.replaceFirstChar { it.uppercase() }
        ?.let(::add)
}.joinToString(" / ")
