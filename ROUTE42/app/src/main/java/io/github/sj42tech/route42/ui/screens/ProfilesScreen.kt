package io.github.sj42tech.route42.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sj42tech.route42.model.*
import io.github.sj42tech.route42.tunnel.*
import io.github.sj42tech.route42.ui.components.OptionSelector
import io.github.sj42tech.route42.ui.components.Route42Scaffold
import io.github.sj42tech.route42.ui.components.Route42ScreenList
import io.github.sj42tech.route42.ui.isProfileEnabled
import io.github.sj42tech.route42.ui.profileStatusLabel
import io.github.sj42tech.route42.ui.rememberTunnelConnectAction

@Composable
internal fun ProfilesScreen(
    snapshot: ProfilesSnapshot,
    profileHealthChecks: Map<String, ProfileHealthCheck>,
    storageRecoveryNotice: String?,
    onImport: () -> Unit,
    onOpenProfile: (String) -> Unit,
    onThemeModeChange: (ThemeMode) -> Unit,
    onStackChange: (TunStack) -> Unit,
    onDismissStorageRecoveryNotice: () -> Unit,
) {
    val state by TunnelRuntime.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val connect = rememberTunnelConnectAction(snapshot.tunStack)
    var settings by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val busy = state.status == TunnelStatus.STARTING || state.status == TunnelStatus.STOPPING
    Route42Scaffold(
        title = "Route42",
        actions = {
            TextButton(onClick = { settings = true }) { Text("Settings") }
            TextButton(onClick = onImport) { Text("Import") }
        },
    ) { padding ->
        Route42ScreenList(innerPadding = padding, verticalSpacing = 0.dp, contentPadding = PaddingValues(20.dp)) {
            if (storageRecoveryNotice != null) {
                item {
                    Text(storageRecoveryNotice, color = colors.error)
                    TextButton(onClick = onDismissStorageRecoveryNotice) { Text("Dismiss") }
                }
            }
            item {
                val status = when (state.status) {
                    TunnelStatus.RUNNING -> "Connected"
                    TunnelStatus.STOPPED -> "Disconnected"
                    TunnelStatus.STARTING -> "Connecting"
                    TunnelStatus.STOPPING -> "Disconnecting"
                    TunnelStatus.ERROR -> "Connection failed"
                }
                val check = profileHealthChecks[state.profileId]
                val failed = state.tunTcp == TunTcpStatus.FAILED || check?.grade == ProfileHealthGrade.BROKEN
                val accent = when {
                    state.status == TunnelStatus.ERROR -> colors.error
                    state.status == TunnelStatus.RUNNING && failed -> colors.error
                    state.status == TunnelStatus.RUNNING -> colors.primary
                    else -> colors.outline
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 14.dp)) {
                    Box(Modifier.size(10.dp).background(accent, CircleShape))
                    Spacer(Modifier.width(12.dp))
                    Text(status, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                }
                val detail = when {
                    state.status == TunnelStatus.ERROR -> state.errorMessage ?: "Check your profile"
                    state.status != TunnelStatus.RUNNING -> "VPN  /  ${snapshot.tunStack.label}"
                    state.resolvingPublicIp -> "Checking Android VPN"
                    failed -> "Check failed. Open the active profile."
                    state.tunTcp != TunTcpStatus.PASSED -> "Android VPN unverified"
                    else -> "${state.stack?.label}  /  TCP passed  /  ${check?.grade?.label() ?: "Checking"}"
                }
                Text(
                    detail, Modifier.padding(top = 6.dp, bottom = 34.dp),
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text("CONNECTIONS", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = colors.outlineVariant)
            }
            if (snapshot.profiles.isEmpty()) {
                item {
                    Spacer(Modifier.height(24.dp))
                    Text("No profiles yet", style = MaterialTheme.typography.titleLarge)
                    Text("Scan a code or paste a VLESS link.", color = colors.onSurfaceVariant)
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onImport) { Text("Import Link") }
                }
            }
            items(snapshot.profiles, key = ConnectionProfile::id) { profile ->
                val routing = snapshot.routingProfileFor(profile)
                val active = isProfileEnabled(state, profile.id)
                val action = if (active) "Disconnect" else "Connect"
                val scope = if (routing.appRoutingMode == AppRoutingMode.ALL_APPS) "All apps"
                    else "${routing.selectedAppPackages.size} apps"
                val mode = if (routing.preset != RoutingPreset.NONE && routing.mode == RoutingMode.RULE)
                    routing.preset.label() else routing.mode.label()
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).clickable { onOpenProfile(profile.id) }.padding(vertical = 12.dp, horizontal = 2.dp)) {
                        Text(
                            profile.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "$mode  /  $scope", color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        val check = profileHealthChecks[profile.id]
                        val latency = check?.tcpLatencyMs?.let { "  /  $it ms" }.orEmpty()
                        Text(
                            profileStatusLabel(state, profile.id) + latency,
                            color = if (active) colors.primary else colors.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Button(
                        enabled = !busy,
                        onClick = { if (active) TunnelServiceController.stop(context) else connect(profile, routing) },
                        modifier = Modifier.width(116.dp).semantics { contentDescription = "$action ${profile.name}" },
                        contentPadding = PaddingValues(horizontal = 6.dp),
                        colors = if (active) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(),
                    ) { Text(action, maxLines = 1) }
                }
                HorizontalDivider(color = colors.outlineVariant)
            }
        }
    }

    if (settings) {
        AlertDialog(
            onDismissRequest = { settings = false },
            title = { Text("Settings") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    OptionSelector("Appearance", ThemeMode.entries, snapshot.themeMode,
                        { if (it.isDarkTheme()) "Dark" else "Light" }, onThemeModeChange)
                    HorizontalDivider()
                    OptionSelector("Advanced / VPN stack", TunStack.entries, snapshot.tunStack, TunStack::label, onStackChange)
                    Text("gVisor is recommended. System uses Android's TCP stack. Changes apply to all profiles on the next connection.")
                }
            },
            confirmButton = { TextButton(onClick = { settings = false }) { Text("Done") } },
        )
    }
}
