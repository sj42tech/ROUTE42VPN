package io.github.sj42tech.route42.tunnel

import io.github.sj42tech.route42.model.TunStack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class TunTcpStatus(val label: String) {
    NOT_CHECKED("Not checked"),
    PASSED("Passed"),
    FAILED("Failed"),
    UNAVAILABLE("Unavailable"),
}

enum class TunnelStatus {
    STOPPED,
    STARTING,
    RUNNING,
    STOPPING,
    ERROR,
}

data class TunnelSiteProbe(
    val label: String,
    val url: String,
    val reachable: Boolean,
    val detail: String? = null,
)

data class TunnelState(
    val status: TunnelStatus = TunnelStatus.STOPPED,
    val profileId: String? = null,
    val profileName: String? = null,
    val errorMessage: String? = null,
    val publicIp: String? = null,
    val directPublicIp: String? = null,
    val localNetworkIp: String? = null,
    val resolvingPublicIp: Boolean = false,
    val tunnelSiteProbes: List<TunnelSiteProbe> = emptyList(),
    val tunTcp: TunTcpStatus = TunTcpStatus.NOT_CHECKED,
    val stack: TunStack? = null,
    val checkId: Long = 0,
    val afterHandover: Boolean = false,
    val logs: List<String> = emptyList(),
)

object TunnelRuntime {
    @Volatile
    internal var underlyingNetwork: android.net.Network? = null

    private const val MaxLogLines = 120
    @Volatile
    private var diagnosticsEnabled = false

    private val mutableState = MutableStateFlow(TunnelState())
    val state = mutableState.asStateFlow()

    fun setDiagnosticsEnabled(enabled: Boolean) {
        diagnosticsEnabled = enabled
        if (!enabled) {
            mutableState.update { it.copy(logs = emptyList()) }
        }
    }

    fun setStarting(profileId: String, profileName: String) {
        mutableState.update {
            TunnelState(TunnelStatus.STARTING, profileId, profileName, logs = it.logs, checkId = it.checkId + 1)
        }
    }

    fun setRunning(profileId: String, profileName: String, stack: TunStack) {
        mutableState.update {
            TunnelState(
                status = TunnelStatus.RUNNING,
                profileId = profileId,
                profileName = profileName,
                stack = stack,
                logs = it.logs,
                resolvingPublicIp = true,
                checkId = it.checkId + 1,
            )
        }
    }

    fun setStopping() {
        mutableState.update { it.copy(status = TunnelStatus.STOPPING, resolvingPublicIp = false) }
    }

    fun setStopped(reason: String? = null) {
        mutableState.update { TunnelState(logs = it.logs, checkId = it.checkId + 1) }
        if (!reason.isNullOrBlank()) appendLog(reason)
    }

    fun setError(message: String) {
        mutableState.update {
            TunnelState(TunnelStatus.ERROR, profileId = it.profileId, errorMessage = message, logs = it.logs, checkId = it.checkId + 1)
        }
        appendLog(message)
    }

    internal fun requestCheck(profileId: String, afterHandover: Boolean = false) {
        mutableState.update { state ->
            if (state.status != TunnelStatus.RUNNING || state.profileId != profileId) state
            else state.copy(
                checkId = state.checkId + 1,
                afterHandover = afterHandover,
                publicIp = null,
                directPublicIp = null,
                localNetworkIp = null,
                tunnelSiteProbes = emptyList(),
                tunTcp = TunTcpStatus.NOT_CHECKED,
                resolvingPublicIp = true,
            )
        }
    }

    internal fun finishCheck(checkId: Long, result: ResolvedTunnelAddresses) {
        mutableState.update { state ->
            if (state.status != TunnelStatus.RUNNING || state.checkId != checkId || !state.resolvingPublicIp) state
            else state.copy(
                publicIp = result.publicIp,
                directPublicIp = result.directPublicIp,
                localNetworkIp = result.localNetworkIp,
                tunnelSiteProbes = result.tunnelSiteProbes,
                tunTcp = result.tunTcp,
                resolvingPublicIp = false,
            )
        }
    }

    fun appendLog(message: String) {
        if (!diagnosticsEnabled) {
            return
        }
        mutableState.update { state ->
            val nextLogs = (state.logs + message.trim()).takeLast(MaxLogLines)
            state.copy(logs = nextLogs)
        }
    }
}
