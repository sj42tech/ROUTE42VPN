package io.github.sj42tech.route42.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sj42tech.route42.model.*
import io.github.sj42tech.route42.tunnel.*
import io.github.sj42tech.route42.ui.components.*
import io.github.sj42tech.route42.ui.endpointConnectionSummary
import io.github.sj42tech.route42.ui.profileStatusLabel
import io.github.sj42tech.route42.ui.rememberTunnelConnectAction

@Composable
internal fun ProfileDetailScreen(
    profile: ConnectionProfile,
    stack: TunStack,
    routingProfile: RoutingProfile,
    routingUsageCount: Int,
    healthCheck: ProfileHealthCheck?,
    onBack: () -> Unit,
    onModeSelected: (RoutingMode) -> Unit,
    onDnsSelected: (DnsMode) -> Unit,
    onRunHealthCheck: () -> Unit,
    onOpenShareCode: () -> Unit,
    onManageRoutingProfile: () -> Unit,
    onOpenAppRouting: () -> Unit,
    onOpenRoutes: () -> Unit,
) {
    val state by TunnelRuntime.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val connect = rememberTunnelConnectAction(stack)
    val current = state.profileId == profile.id
    val active = current && state.status == TunnelStatus.RUNNING
    val busy = state.status == TunnelStatus.STARTING || state.status == TunnelStatus.STOPPING
    val action = if (active) "Disconnect" else "Connect"
    val colors = MaterialTheme.colorScheme

    Route42Scaffold(
        title = profile.name,
        onBack = onBack,
        actions = {
            TextButton(
                onClick = onOpenShareCode,
                modifier = Modifier.semantics { contentDescription = "Show share code for ${profile.name}" },
            ) { Text("Show Code") }
        },
    ) { padding ->
        Route42ScreenList(innerPadding = padding, contentPadding = PaddingValues(20.dp)) {
            item {
                Text(profileStatusLabel(state, profile.id), style = MaterialTheme.typography.headlineSmall)
                Text(
                    endpointConnectionSummary(profile.endpoint) + "  /  " + (if (active) state.stack ?: stack else stack).label,
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(16.dp))
                Button(
                    enabled = !busy,
                    onClick = { if (active) TunnelServiceController.stop(context) else connect(profile, routingProfile) },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "$action ${profile.name}" },
                ) { Text(action) }
            }
            item {
                ProfileHealthCheckCard(
                    check = healthCheck,
                    tunnel = state.takeIf { active },
                    onRunCheck = onRunHealthCheck,
                    busy = busy,
                )
            }
            item {
                HorizontalDivider(color = colors.outlineVariant)
                Spacer(Modifier.height(16.dp))
                Text("Routing", style = MaterialTheme.typography.titleLarge)
                Text(routingProfile.name, style = MaterialTheme.typography.bodyMedium)
                if (routingProfile.preset != RoutingPreset.NONE) {
                    Text("Preset: ${routingProfile.preset.label()}", style = MaterialTheme.typography.bodySmall)
                }
                if (routingUsageCount > 1) {
                    Text("Shared with $routingUsageCount connections. Edits apply to all of them.",
                        style = MaterialTheme.typography.bodySmall, color = colors.primary)
                }
                TextButton(onClick = onManageRoutingProfile) { Text("Choose Routing Profile") }
                OptionSelector("Mode", RoutingMode.entries, routingProfile.mode, RoutingMode::label, onModeSelected)
                OptionSelector("DNS", DnsMode.entries, routingProfile.dnsMode, DnsMode::label, onDnsSelected)
                TextButton(onClick = onOpenRoutes) { Text("Edit Routes (${routingProfile.rules.size})") }
            }
            item {
                HorizontalDivider(color = colors.outlineVariant)
                Spacer(Modifier.height(16.dp))
                Text("Apps", style = MaterialTheme.typography.titleLarge)
                Text(
                    if (routingProfile.appRoutingMode == AppRoutingMode.ALL_APPS) "All apps"
                    else "${routingProfile.selectedAppPackages.size} selected apps.",
                )
                TextButton(onClick = onOpenAppRouting) { Text("Choose Apps") }
            }
        }
    }
}
