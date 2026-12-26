package io.github.sj42tech.route42.tunnel

import android.content.Intent
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import io.github.sj42tech.route42.Route42Application
import io.github.sj42tech.route42.model.TunStack
import io.nekohasekai.libbox.CommandServer
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification as BoxNotification
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class TunnelService : VpnService(), PlatformInterface, CommandServerHandler {
    private val serviceJob = Job()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)
    private val resolverNetworkController by lazy {
        ResolverNetworkController(
            connectivity = Route42Application.connectivity,
            onNetworkChanged = ::underlyingNetworkChanged,
        )
    }

    private val interfaceListeners = ConcurrentHashMap.newKeySet<InterfaceUpdateListener>()
    private var checkJob: Job? = null
    private var commandServer: CommandServer? = null
    private var tunDescriptor: ParcelFileDescriptor? = null
    private var currentProfileId: String? = null
    private var currentProfileName: String? = null
    private var currentConfig: String? = null
    private var currentOnlySelectedAppsUseVpn: Boolean = false
    private var pendingConnection: PendingConnection? = null
    private val connectRequestMutex = Mutex()
    @Volatile
    private var stopping = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when {
            intent == null -> Unit
            TunnelServiceController.isDisconnectAction(this, intent.action) -> stopTunnel("Disconnected by user")
            TunnelServiceController.isConnectAction(this, intent.action) -> {
                val profileId = TunnelServiceController.readProfileId(intent)
                val profileName = TunnelServiceController.readProfileName(intent)
                val config = TunnelServiceController.readConfig(intent)
                if (profileId.isNullOrBlank() || profileName.isNullOrBlank() || config.isNullOrBlank()) {
                    TunnelRuntime.setError("Missing VPN profile payload")
                    stopSelf()
                } else {
                    val request = PendingConnection(
                        profileId = profileId,
                        profileName = profileName,
                        config = config,
                        onlySelectedAppsUseVpn = TunnelServiceController.readOnlySelectedAppsUseVpn(intent),
                    )
                    serviceScope.launch {
                        connectRequestMutex.withLock {
                            handleConnectRequest(request)
                        }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent): IBinder? = super.onBind(intent)

    override fun onDestroy() {
        val hasActiveResources = commandServer != null || tunDescriptor != null || currentProfileId != null
        if (hasActiveResources && !stopping) {
            stopTunnel("Service destroyed")
        }
        serviceJob.cancel()
        super.onDestroy()
    }

    override fun onRevoke() = stopTunnel("VPN permission revoked")

    private suspend fun handleConnectRequest(request: PendingConnection) {
        if (stopping) {
            pendingConnection = request
            TunnelRuntime.appendLog("queued connect for ${request.profileName}")
            return
        }

        val activeStatus = TunnelRuntime.state.value.status
        val hasActiveTunnel = commandServer != null ||
            tunDescriptor != null ||
            activeStatus in setOf(TunnelStatus.STARTING, TunnelStatus.RUNNING, TunnelStatus.STOPPING)
        val isSameProfile = currentProfileId == request.profileId && currentConfig == request.config

        if (hasActiveTunnel && isSameProfile && activeStatus != TunnelStatus.ERROR) {
            TunnelRuntime.appendLog("connect ignored, profile already active")
            return
        }

        if (hasActiveTunnel) {
            pendingConnection = request
            stopTunnel(
                reason = if (currentProfileId == request.profileId) {
                    "Restarting tunnel"
                } else {
                    "Switching tunnel"
                },
            )
            return
        }

        startTunnel(
            profileId = request.profileId,
            profileName = request.profileName,
            config = request.config,
            onlySelectedAppsUseVpn = request.onlySelectedAppsUseVpn,
        )
    }

    private suspend fun startTunnel(
        profileId: String,
        profileName: String,
        config: String,
        onlySelectedAppsUseVpn: Boolean,
    ) {
        if (stopping) return
        TunnelRuntime.setStarting(profileId, profileName)
        currentProfileId = profileId
        currentProfileName = profileName
        currentConfig = config
        currentOnlySelectedAppsUseVpn = onlySelectedAppsUseVpn

        withContext(Dispatchers.Main) {
            ensureTunnelForeground(profileName, "Starting tunnel")
        }

        runCatching {
            resolverNetworkController.start()
            TunnelRuntime.underlyingNetwork = resolverNetworkController.currentNetwork
            Libbox.checkConfig(config)
            if (Route42Application.diagnosticsEnabled) {
                TunnelDiagnostics.logUpstreamReachability(
                    config = config,
                    requireResolverNetwork = resolverNetworkController::requireNetwork,
                    protectSocket = { socket -> protect(socket) },
                    log = ::appendDiagnosticLog,
                )
            }
            val server = commandServer ?: Libbox.newCommandServer(this@TunnelService, this@TunnelService).also {
                it.start()
                commandServer = it
            }
            server.startOrReloadService(config, OverrideOptions().apply { autoRedirect = false })
            val stackValue = Json.parseToJsonElement(config).jsonObject.getValue("inbounds")
                .jsonArray.first().jsonObject.getValue("stack").jsonPrimitive.content
            val stack = TunStack.entries.first { it.configValue == stackValue }
            TunnelRuntime.setRunning(profileId, profileName, stack)
            checkJob = serviceScope.launch { observeChecks(profileId) }
            withContext(Dispatchers.Main) {
                ensureTunnelForeground(profileName, "Tunnel connected")
            }
        }.onFailure {
            if (it is CancellationException) {
                TunnelRuntime.appendLog("tunnel start cancelled")
                return@onFailure
            }
            Log.e(TAG, "Tunnel start failed: ${it.javaClass.simpleName}")
            stopTunnel("Tunnel failed", failed = true)
        }
    }

    private fun stopTunnel(reason: String? = null, failed: Boolean = false) {
        if (stopping) return
        stopping = true
        checkJob?.cancel()
        checkJob = null
        TunnelRuntime.setStopping()
        serviceScope.launch {
            runCatching { commandServer?.closeService() }
            runCatching { commandServer?.close() }
            commandServer = null
            runCatching { tunDescriptor?.close() }
            tunDescriptor = null
            resolverNetworkController.stop()
            interfaceListeners.clear()
            TunnelRuntime.underlyingNetwork = null
            currentProfileId = null
            currentProfileName = null
            currentConfig = null
            currentOnlySelectedAppsUseVpn = false
            val nextConnection = pendingConnection
            pendingConnection = null
            withContext(Dispatchers.Main) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                if (failed) TunnelRuntime.setError("Check your connection and selected apps")
                else TunnelRuntime.setStopped(reason)
                stopping = false
                if (nextConnection == null) {
                    stopSelf()
                }
            }
            if (nextConnection != null) {
                TunnelRuntime.appendLog("restarting tunnel for ${nextConnection.profileName}")
                handleConnectRequest(nextConnection)
            }
        }
    }

    override fun serviceStop() = stopTunnel("Core requested stop")

    override fun serviceReload() {
        val profileId = currentProfileId ?: return
        val profileName = currentProfileName ?: return
        val config = currentConfig ?: return
        serviceScope.launch {
            connectRequestMutex.withLock {
                handleConnectRequest(
                    PendingConnection(
                        profileId = profileId,
                        profileName = profileName,
                        config = config,
                        onlySelectedAppsUseVpn = currentOnlySelectedAppsUseVpn,
                    ),
                )
            }
        }
    }

    override fun getSystemProxyStatus(): SystemProxyStatus =
        SystemProxyStatus().apply { available = false; enabled = false }

    override fun setSystemProxyEnabled(enabled: Boolean) =
        TunnelRuntime.appendLog("system proxy toggle ignored in MVP")

    override fun writeDebugMessage(message: String) {
        TunnelRuntime.appendLog(message)
        Log.d(TAG, message)
    }

    private fun appendDiagnosticLog(message: String) {
        TunnelRuntime.appendLog(message); Log.d(TAG, message)
    }

    private fun underlyingNetworkChanged(network: Network?) {
        TunnelRuntime.underlyingNetwork = network
        if (stopping) return
        val networks = network?.let { arrayOf(it) } ?: emptyArray()
        if (tunDescriptor != null) runCatching { setUnderlyingNetworks(networks) }
        currentProfileId?.let { TunnelRuntime.requestCheck(it, afterHandover = network != null) }
        serviceScope.launch {
            if (stopping || resolverNetworkController.currentNetwork != network) return@launch
            interfaceListeners.forEach { publishDefaultInterfaceSnapshot(it, network) }
        }
    }

    private suspend fun observeChecks(profileId: String) {
        TunnelRuntime.state.map { state ->
            state.checkId.takeIf {
                state.status == TunnelStatus.RUNNING && state.profileId == profileId && state.resolvingPublicIp
            }
        }.distinctUntilChanged().collectLatest { checkId ->
            if (checkId == null) return@collectLatest
            val state = TunnelRuntime.state.value
            if (state.checkId != checkId) return@collectLatest
            val result = checkVpnPath(state.afterHandover) {
                try {
                    TunnelAddressResolver.resolve(resolverNetworkController.currentNetwork, Route42Application.connectivity)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    ResolvedTunnelAddresses()
                }
            }
            TunnelRuntime.finishCheck(checkId, result)
        }
    }

    override fun localDNSTransport(): LocalDNSTransport =
        AndroidLocalDnsTransport(resolverNetworkController::requireNetwork)

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        check(protect(fd)) { "VPN socket protection failed" }
    }

    override fun openTun(options: TunOptions): Int {
        if (prepare(this) != null) error("VPN permission is missing")

        val builder = Builder()
            .setSession(currentProfileName ?: "Route42")
            .setMtu(options.mtu)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
        resolverNetworkController.currentNetwork?.let { network ->
            builder.setUnderlyingNetworks(arrayOf(network))
        }

        options.inet4Address.forEach { prefix ->
            builder.addAddress(prefix.address(), prefix.prefix())
        }
        options.inet6Address.forEach { prefix ->
            builder.addAddress(prefix.address(), prefix.prefix())
        }

        configureTunBuilder(builder, options, packageName, currentOnlySelectedAppsUseVpn, TunnelRuntime::appendLog)

        val newDescriptor = builder.establish() ?: error("Failed to establish VPN interface")
        tunDescriptor?.close()
        tunDescriptor = newDescriptor
        return newDescriptor.fd
    }

    override fun useProcFS(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int,
    ): ConnectionOwner = resolveConnectionOwner(
        ipProtocol = ipProtocol,
        sourceAddress = sourceAddress,
        sourcePort = sourcePort,
        destinationAddress = destinationAddress,
        destinationPort = destinationPort,
    )

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        interfaceListeners.add(listener)
        publishDefaultInterfaceSnapshot(listener, resolverNetworkController.currentNetwork)
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        interfaceListeners.remove(listener)
    }

    override fun getInterfaces(): NetworkInterfaceIterator = collectNetworkInterfaces()

    override fun underNetworkExtension(): Boolean = false

    override fun includeAllNetworks(): Boolean = false

    override fun readWIFIState(): WIFIState? = readWifiStateSnapshot()

    override fun systemCertificates(): StringIterator = readSystemCertificatesSnapshot()

    override fun clearDNSCache() = Unit

    override fun sendNotification(notification: BoxNotification) {
        val built = NotificationCompat.Builder(this, TunnelForeground.ChannelId)
            .setSmallIcon(android.R.drawable.stat_notify_more)
            .setContentTitle(notification.title)
            .setContentText(notification.body)
            .setAutoCancel(true)
            .build()
        Route42Application.notificationManager.notify(notification.typeID, built)
    }

    companion object {
        private const val TAG = "TunnelService"
    }
}
