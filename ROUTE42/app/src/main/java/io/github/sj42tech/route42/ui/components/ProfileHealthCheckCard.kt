package io.github.sj42tech.route42.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.sj42tech.route42.model.label
import io.github.sj42tech.route42.tunnel.*
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ProfileHealthCheckCard(
    check: ProfileHealthCheck?,
    tunnel: TunnelState?,
    onRunCheck: () -> Unit,
    busy: Boolean,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val checking = check?.running == true || tunnel?.resolvingPublicIp == true
    val grade = check?.grade
    val summary = when {
        checking -> "Checking connection"
        check?.summary != null -> check.summary
        tunnel != null -> "Android VPN test pending"
        else -> "Connect to check Android VPN"
    }
    val color = when (grade) {
        ProfileHealthGrade.BROKEN -> MaterialTheme.colorScheme.error
        ProfileHealthGrade.HEALTHY -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurface
    }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(grade?.label() ?: "Diagnostics", Modifier.weight(1f), color, style = MaterialTheme.typography.titleMedium)
            TextButton(enabled = !busy && !checking, onClick = onRunCheck) { Text("Run Check") }
        }
        Text(summary, style = MaterialTheme.typography.bodyMedium, minLines = 2)
        val tun = tunnel?.tunTcp ?: TunTcpStatus.NOT_CHECKED
        val probes = tunnel?.tunnelSiteProbes.orEmpty()
        val sites = if (probes.isEmpty()) "Pending" else "${probes.count { it.reachable }}/${probes.size}"
        val status = when {
            tunnel == null -> "VPN offline"
            tunnel.resolvingPublicIp -> "Checking"
            else -> tun.label
        }
        Text("Android VPN TCP  /  $status", style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("HTTPS  /  ${if (tunnel == null) "Not checked" else sites}",
                Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide details" else "Details") }
        }
        if (expanded) {
            val textStyle = MaterialTheme.typography.bodySmall
            check?.let {
                Text("Server TCP: ${probeText(it.tcpReachable, it.tcpLatencyMs)}", style = textStyle)
                Text("Server TLS: ${probeText(it.tlsReachable, it.tlsLatencyMs)}", style = textStyle)
                it.checkedAtEpochMillis?.let { time ->
                    Text("Last check: ${DateFormat.getTimeInstance().format(Date(time))}", style = textStyle)
                }
            }
            if (tunnel != null) TunnelStatusCard(tunnel)
            else Text("Run a check while connected for TCP and HTTPS results through the VPN.", style = textStyle)
        }
    }
}

private fun probeText(ok: Boolean?, ms: Long?) = when (ok) {
    true -> "reachable in $ms ms"
    false -> "failed"
    null -> "not checked"
}
