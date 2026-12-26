package io.github.sj42tech.route42.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.sj42tech.route42.data.ProfilesRepository
import io.github.sj42tech.route42.data.ProfilesRecoveryNotice
import io.github.sj42tech.route42.config.SingBoxConfigGenerator
import io.github.sj42tech.route42.model.AppRoutingMode
import io.github.sj42tech.route42.model.ConnectionProfile
import io.github.sj42tech.route42.model.ConnectionProfileWithRouting
import io.github.sj42tech.route42.model.DnsMode
import io.github.sj42tech.route42.model.MatchType
import io.github.sj42tech.route42.model.ProfilesSnapshot
import io.github.sj42tech.route42.model.RoutingProfile
import io.github.sj42tech.route42.model.RoutingAction
import io.github.sj42tech.route42.model.RoutingMode
import io.github.sj42tech.route42.model.RoutingPreset
import io.github.sj42tech.route42.model.RoutingRule
import io.github.sj42tech.route42.model.RoutingRuleSource
import io.github.sj42tech.route42.model.ThemeMode
import io.github.sj42tech.route42.model.TunStack
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import io.github.sj42tech.route42.model.routingProfileFor
import io.github.sj42tech.route42.tunnel.ProfileHealthCheck
import io.github.sj42tech.route42.tunnel.ProfileHealthCheckRunner
import io.github.sj42tech.route42.tunnel.TunnelRuntime
import io.github.sj42tech.route42.tunnel.TunnelState
import io.github.sj42tech.route42.tunnel.TunnelStatus
import io.nekohasekai.libbox.Libbox
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = ProfilesRepository(application.applicationContext)
    private val mutableProfileHealthChecks = MutableStateFlow<Map<String, ProfileHealthCheck>>(emptyMap())
    private val healthJobs = mutableMapOf<String, Job>()

    val snapshot = repository.profiles.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = null,
    )
    val storageRecoveryNotice = ProfilesRecoveryNotice.message.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = null,
    )
    val profileHealthChecks = mutableProfileHealthChecks.asStateFlow()

    init {
        viewModelScope.launch {
            TunnelRuntime.state
                .map { it.copy(logs = emptyList()) }
                .distinctUntilChanged()
                .combine(snapshot.filterNotNull()) { tunnel, saved -> tunnel to saved }
                .collectLatest { (tunnel, saved) -> handleTunnelStateForHealthCheck(tunnel, saved) }
        }
    }

    suspend fun upsertProfile(profile: ConnectionProfileWithRouting): String = repository.upsertProfile(profile)

    fun dismissStorageRecoveryNotice() {
        ProfilesRecoveryNotice.dismiss()
    }

    fun setTunStack(stack: TunStack) {
        viewModelScope.launch { repository.setTunStack(stack) }
    }

    fun setThemeMode(themeMode: ThemeMode) {
        viewModelScope.launch {
            repository.setThemeMode(themeMode)
        }
    }

    fun setRoutingMode(profileId: String, mode: RoutingMode) {
        viewModelScope.launch {
            repository.setRoutingMode(profileId, mode)
        }
    }

    fun assignRoutingProfile(profileId: String, routingProfileId: String) {
        viewModelScope.launch {
            repository.assignRoutingProfile(profileId, routingProfileId)
        }
    }

    fun duplicateRoutingProfile(profileId: String) {
        viewModelScope.launch {
            repository.duplicateRoutingProfile(profileId)
        }
    }

    fun createPresetRoutingProfile(profileId: String, preset: RoutingPreset) {
        viewModelScope.launch {
            repository.createPresetRoutingProfile(profileId, preset)
        }
    }

    fun setDnsMode(profileId: String, dnsMode: DnsMode) {
        viewModelScope.launch {
            repository.setDnsMode(profileId, dnsMode)
        }
    }

    fun setAppRoutingMode(profileId: String, appRoutingMode: AppRoutingMode) {
        viewModelScope.launch {
            repository.setAppRoutingMode(profileId, appRoutingMode)
        }
    }

    fun applySelectedAppPackages(profileId: String, selectedAppPackages: List<String>) {
        viewModelScope.launch {
            repository.setSelectedAppPackages(profileId, selectedAppPackages)
            repository.setAppRoutingMode(profileId, AppRoutingMode.ONLY_SELECTED_APPS)
        }
    }

    fun setAppPackageSelected(profileId: String, packageName: String, selected: Boolean) {
        viewModelScope.launch {
            repository.setAppPackageSelected(profileId, packageName, selected)
        }
    }

    fun addRule(
        profileId: String,
        action: RoutingAction,
        matchType: MatchType = MatchType.DOMAIN,
        value: String = "",
    ) {
        viewModelScope.launch {
            repository.addRule(
                profileId = profileId,
                rule = RoutingRule(
                    action = action,
                    matchType = matchType,
                    value = value,
                    source = RoutingRuleSource.USER,
                ),
            )
        }
    }

    fun updateRule(profileId: String, rule: RoutingRule) {
        viewModelScope.launch {
            repository.updateRule(profileId, rule)
        }
    }

    fun deleteRule(profileId: String, ruleId: String) {
        viewModelScope.launch {
            repository.deleteRule(profileId, ruleId)
        }
    }

    fun runProfileHealthCheck(profile: ConnectionProfile, routingProfile: RoutingProfile) {
        val state = TunnelRuntime.state.value
        if (state.status == TunnelStatus.RUNNING && state.profileId == profile.id) {
            TunnelRuntime.requestCheck(profile.id)
        } else {
            checkEndpoint(profile, routingProfile, state, snapshot.value?.tunStack ?: return)
        }
    }

    private fun handleTunnelStateForHealthCheck(state: TunnelState, saved: ProfilesSnapshot) {
        val activeId = state.profileId.takeIf { state.status == TunnelStatus.RUNNING }
        mutableProfileHealthChecks.update { checks ->
            checks.filter { (id, check) -> check.checkId == null || (id == activeId && check.checkId == state.checkId) }
        }
        val profile = saved.profiles.firstOrNull { it.id == activeId } ?: return
        val last = mutableProfileHealthChecks.value[profile.id]
        if (last?.checkId == state.checkId) return
        healthJobs.remove(profile.id)?.cancel()
        if (state.resolvingPublicIp) {
            mutableProfileHealthChecks.update { it - profile.id }
            return
        }
        checkEndpoint(profile, saved.routingProfileFor(profile), state, state.stack ?: saved.tunStack)
    }

    private fun checkEndpoint(
        profile: ConnectionProfile,
        routing: RoutingProfile,
        state: TunnelState,
        stack: TunStack,
    ) {
        val checkId = state.checkId.takeIf { state.status == TunnelStatus.RUNNING && state.profileId == profile.id }
        healthJobs.remove(profile.id)?.cancel()
        mutableProfileHealthChecks.update { it + (profile.id to ProfileHealthCheck(running = true, checkId = checkId)) }
        healthJobs[profile.id] = viewModelScope.launch {
            val resolved = ConnectionProfileWithRouting(profile, routing)
            val result = ProfileHealthCheckRunner.run(
                profile = resolved,
                configCheck = { Libbox.checkConfig(SingBoxConfigGenerator.generate(resolved, stack)) },
                tunnelState = state,
            )
            val now = TunnelRuntime.state.value
            if (checkId != null && (now.status != TunnelStatus.RUNNING || now.checkId != checkId)) return@launch
            mutableProfileHealthChecks.update { it + (profile.id to result.copy(checkId = checkId)) }
        }
    }

    companion object {
        val factory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>, extras: androidx.lifecycle.viewmodel.CreationExtras): T {
                val application = checkNotNull(extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY])
                return AppViewModel(application) as T
            }
        }
    }
}
