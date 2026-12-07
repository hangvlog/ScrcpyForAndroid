package io.github.miuzarte.scrcpyforandroid.pages

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.StreamActivity
import io.github.miuzarte.scrcpyforandroid.models.ConnectionTarget
import io.github.miuzarte.scrcpyforandroid.models.DeviceConnectionType
import io.github.miuzarte.scrcpyforandroid.models.DeviceShortcut
import io.github.miuzarte.scrcpyforandroid.models.DeviceShortcuts
import io.github.miuzarte.scrcpyforandroid.models.SshTunnelConfig
import io.github.miuzarte.scrcpyforandroid.models.SshTunnelImportPayload
import io.github.miuzarte.scrcpyforandroid.nativecore.ClawKitHttpException
import io.github.miuzarte.scrcpyforandroid.nativecore.ClawKitSsoClient
import io.github.miuzarte.scrcpyforandroid.nativecore.ClawKitSsoSession
import io.github.miuzarte.scrcpyforandroid.nativecore.ClawKitSsoStore
import io.github.miuzarte.scrcpyforandroid.nativecore.DirectAdbTransport
import io.github.miuzarte.scrcpyforandroid.nativecore.LocalDeviceFilter
import io.github.miuzarte.scrcpyforandroid.nativecore.QrPairingCredentials
import io.github.miuzarte.scrcpyforandroid.nativecore.SshTunnelCredentialStore
import io.github.miuzarte.scrcpyforandroid.nativecore.SshTunnelCredentials
import io.github.miuzarte.scrcpyforandroid.nativecore.SshTunnelSession
import io.github.miuzarte.scrcpyforandroid.nativecore.SsoAuthTokens
import io.github.miuzarte.scrcpyforandroid.nativecore.SsoPollResult
import io.github.miuzarte.scrcpyforandroid.nativecore.UsbAdbSession
import io.github.miuzarte.scrcpyforandroid.nativecore.UsbDeviceInfo
import io.github.miuzarte.scrcpyforandroid.scrcpy.Scrcpy
import io.github.miuzarte.scrcpyforandroid.services.*
import io.github.miuzarte.scrcpyforandroid.services.EventLogger.logEvent
import io.github.miuzarte.scrcpyforandroid.storage.AppSettings
import io.github.miuzarte.scrcpyforandroid.storage.ScrcpyOptions
import io.github.miuzarte.scrcpyforandroid.storage.Settings
import io.github.miuzarte.scrcpyforandroid.storage.Storage.appSettings
import io.github.miuzarte.scrcpyforandroid.storage.Storage.quickDevices
import io.github.miuzarte.scrcpyforandroid.storage.Storage.scrcpyOptions
import io.github.miuzarte.scrcpyforandroid.storage.Storage.scrcpyProfiles
import io.github.miuzarte.scrcpyforandroid.widgets.ClawKitSsoUiState
import io.github.miuzarte.scrcpyforandroid.widgets.VirtualButtonAction
import io.github.miuzarte.scrcpyforandroid.widgets.VirtualButtonActions
import io.github.miuzarte.scrcpyforandroid.widgets.VirtualButtonSurface
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import java.util.concurrent.atomic.AtomicLong

private const val ADB_CONNECT_TIMEOUT_MS = 12_000L
private const val ADB_KEEPALIVE_INTERVAL_MS = 3_000L
private const val ADB_KEEPALIVE_TIMEOUT_MS = 1_500L
private const val ADB_AUTO_RECONNECT_DISCOVER_TIMEOUT_MS = 2_000L
private const val ADB_AUTO_RECONNECT_RETRY_INTERVAL_MS = 2_000L
private const val ADB_TCP_PROBE_TIMEOUT_MS = 500
private const val ADB_HEALTH_CHECK_INTERVAL_MS = 3_000L
private const val TAG = "DeviceTabViewModel"

// 扫码配对: 手机停留在扫码页期间服务才存在, 因此由客户端决定整体等待预算
private const val QR_PAIRING_TOTAL_TIMEOUT_MS = 120_000L
private const val QR_PAIRING_DISCOVERY_WINDOW_MS = 4_000L
private const val QR_PAIRING_RETRY_MIN_MS = 1_000L
private const val QR_PAIRING_RETRY_MAX_MS = 3_000L
private const val QR_PAIRING_CONNECT_DISCOVERY_MS = 8_000L

/**
 * State of the QR code pairing dialog.
 *
 * [payload] is the QR content; [statusRes] (with optional [statusArg]) is shown under
 * the dialog title. The dialog stays open on failure so the reason remains readable.
 */
internal data class QrPairingUiState(
    val visible: Boolean = false,
    val payload: String = "",
    @field:StringRes val statusRes: Int = R.string.device_pairing_qr_waiting,
    val statusArg: String? = null,
)

@OptIn(FlowPreview::class)
internal class DeviceTabViewModel(
    internal val scrcpy: Scrcpy,
    connectionServices: DeviceConnectionServices,
): ViewModel() {

    val scrcpyListings: Scrcpy.Listings get() = scrcpy.listings

    private val adbCoordinator = connectionServices.adbCoordinator
    private val connectionStateStore = connectionServices.connectionStateStore
    private val connectionController = connectionServices.connectionController
    private val autoReconnectManager = connectionServices.autoReconnectManager

    private val _asBundle = MutableStateFlow(appSettings.bundleState.value)
    val asBundle: StateFlow<AppSettings.Bundle> = _asBundle.asStateFlow()

    private val _qdBundle = MutableStateFlow(quickDevices.bundleState.value)

    val soBundle: StateFlow<ScrcpyOptions.Bundle> = scrcpyOptions.bundleState
    val scrcpyProfilesState = scrcpyProfiles.state
    val connectionState = connectionStateStore.state
    val sessionInfo: StateFlow<Scrcpy.Session.SessionInfo?> = scrcpy.currentSessionState
    val listingsRefreshBusy: StateFlow<Boolean> = scrcpy.listings.refreshBusyState
    val listingsRefreshVersion: StateFlow<Int> = scrcpy.listings.refreshVersionState

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _adbConnecting = MutableStateFlow(false)
    val adbConnecting: StateFlow<Boolean> = _adbConnecting.asStateFlow()

    private val _editingDeviceId = MutableStateFlow<String?>(null)
    val editingDeviceId: StateFlow<String?> = _editingDeviceId.asStateFlow()

    private val _activeDeviceActionId = MutableStateFlow<String?>(null)
    val activeDeviceActionId: StateFlow<String?> = _activeDeviceActionId.asStateFlow()

    private val _showRecentTasksSheet = MutableStateFlow(false)
    val showRecentTasksSheet: StateFlow<Boolean> = _showRecentTasksSheet.asStateFlow()

    private val _showAllAppsSheet = MutableStateFlow(false)
    val showAllAppsSheet: StateFlow<Boolean> = _showAllAppsSheet.asStateFlow()

    private val _imeRequestToken = MutableStateFlow(0)
    val imeRequestToken: StateFlow<Int> = _imeRequestToken.asStateFlow()

    private val _pendingScrollToPreview = MutableStateFlow(false)
    val pendingScrollToPreview: StateFlow<Boolean> = _pendingScrollToPreview.asStateFlow()

    private val _quickConnectInput = MutableStateFlow(_qdBundle.value.quickConnectInput)
    val quickConnectInput: StateFlow<String> = _quickConnectInput.asStateFlow()

    private val _savedShortcuts = MutableStateFlow(
        DeviceShortcuts(
            DeviceShortcuts.unmarshalFrom(_qdBundle.value.quickDevicesList)
                .devices
                .filterNot { LocalDeviceFilter.isInvalidEmptyShortcut(it) },
        ),
    )
    val savedShortcuts: StateFlow<DeviceShortcuts> = _savedShortcuts.asStateFlow()

    private val _clawKitSsoState = MutableStateFlow(
        ClawKitSsoUiState(session = ClawKitSsoStore.load()),
    )
    val clawKitSsoState: StateFlow<ClawKitSsoUiState> = _clawKitSsoState.asStateFlow()
    private var ssoJob: Job? = null

    private val _isAppInForeground = MutableStateFlow(true)
    val isAppInForeground: StateFlow<Boolean> = _isAppInForeground.asStateFlow()

    private val sessionReconnectBlacklistHosts = mutableSetOf<String>()

    // 防止快速多次点击 USB 卡片 (1 秒 debounce)
    private val lastUsbClickMs = AtomicLong(0L)

    // 用户主动取消 USB 连接尝试 (cancelUsbConnect 置位): 失败路径据此静默, 不弹误导提示
    @Volatile
    private var usbConnectCancelled = false

    val adbConnected: StateFlow<Boolean> = connectionState
        .map { it.adbSession.isConnected }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            connectionState.value.adbSession.isConnected,
        )

    val statusLine: StateFlow<String> = connectionState
        .map { it.adbSession.statusLine }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            connectionState.value.adbSession.statusLine,
        )

    val isQuickConnected: StateFlow<Boolean> = connectionState
        .map { it.adbSession.isQuickConnected }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            connectionState.value.adbSession.isQuickConnected,
        )

    val currentTarget: StateFlow<ConnectionTarget?> = connectionState
        .map { it.adbSession.currentTarget }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            connectionState.value.adbSession.currentTarget,
        )

    val connectedDeviceLabel: StateFlow<String> = connectionState
        .map { it.adbSession.connectedDeviceLabel }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            connectionState.value.adbSession.connectedDeviceLabel,
        )

    val connectedScrcpyProfileId: StateFlow<String> = combine(
        connectionState.map { it.adbSession },
        _savedShortcuts,
        AppRuntime.currentConnectionProfileId,
    ) { session, shortcuts, runtimeProfileId ->
        val target = session.currentTarget
        if (session.isConnected && target != null)
            shortcuts.firstOrNull { it.matchesAddress(target) }?.scrcpyProfileId
                ?: runtimeProfileId
        else
            runtimeProfileId
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        connectionState.value.adbSession.connectedScrcpyProfileId,
    )

    val connectedScrcpyBundle: StateFlow<ScrcpyOptions.Bundle> = combine(
        connectedScrcpyProfileId,
        soBundle,
        scrcpyProfilesState,
    ) { profileId, globalBundle, profiles ->
        if (profileId == ScrcpyOptions.GLOBAL_PROFILE_ID) globalBundle
        else profiles.profiles.firstOrNull { it.id == profileId }?.bundle ?: globalBundle
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        soBundle.value,
    )

    val connectedVideoPlaybackEnabled: StateFlow<Boolean> = connectedScrcpyBundle
        .map { it.video && it.videoPlayback }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            false,
        )

    val connectedScrcpyProfileName: StateFlow<String> =
        combine(
            connectedScrcpyProfileId,
            scrcpyProfilesState,
        ) { profileId, profiles ->
            profiles.profiles
                .firstOrNull { it.id == profileId }
                ?.name
                ?: AppRuntime.stringResource(ScrcpyOptions.GLOBAL_PROFILE_NAME_RES_ID)
        }.stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            AppRuntime.stringResource(ScrcpyOptions.GLOBAL_PROFILE_NAME_RES_ID),
        )

    val canShowPreviewControls: StateFlow<Boolean> = combine(
        adbConnected,
        connectedVideoPlaybackEnabled,
        sessionInfo,
    ) { connected, videoPlayback, info ->
        connected && videoPlayback && info != null && info.width > 0 && info.height > 0
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        false,
    )

    val virtualButtonLayout: StateFlow<Pair<List<VirtualButtonAction>, List<VirtualButtonAction>>> =
        _asBundle.map {
            VirtualButtonActions.splitLayout(
                VirtualButtonActions.parseStoredLayout(it.virtualButtonsLayout),
                // 设备页预览卡: 全屏专属动作 (如退出全屏) 在这里不出现
                VirtualButtonSurface.PREVIEW,
            )
        }.stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            VirtualButtonActions.splitLayout(
                VirtualButtonActions.parseStoredLayout(_asBundle.value.virtualButtonsLayout),
                VirtualButtonSurface.PREVIEW,
            ),
        )

    private val _fullscreenRequests = Channel<Unit>(Channel.BUFFERED)
    val fullscreenRequests: Flow<Unit> = _fullscreenRequests.receiveAsFlow()

    init {
        // Sync asBundle from storage -> local
        viewModelScope.launch {
            appSettings.bundleState.collectLatest { shared ->
                if (_asBundle.value != shared) {
                    _asBundle.value = shared
                }
            }
        }

        // Debounced save asBundle local -> storage
        viewModelScope.launch {
            _asBundle.debounce(Settings.BUNDLE_SAVE_DELAY).collectLatest { bundle ->
                if (bundle != appSettings.bundleState.value) {
                    appSettings.saveBundle(bundle)
                }
            }
        }

        // Sync qdBundle from storage -> local
        viewModelScope.launch {
            quickDevices.bundleState.collectLatest { shared ->
                if (_qdBundle.value != shared) {
                    _qdBundle.value = shared
                }
            }
        }

        // Debounced save qdBundle local -> storage
        viewModelScope.launch {
            _qdBundle.debounce(Settings.BUNDLE_SAVE_DELAY).collectLatest { bundle ->
                if (bundle != quickDevices.bundleState.value) {
                    quickDevices.saveBundle(bundle)
                }
            }
        }

        // Sync savedShortcuts from qdBundle serialized list (purging blank or self-device entries)
        viewModelScope.launch {
            _qdBundle.collectLatest { bundle ->
                val rawParsed = DeviceShortcuts.unmarshalFrom(bundle.quickDevicesList)
                val localIps = withContext(Dispatchers.IO) { LocalDeviceFilter.localIpAddresses() }
                val filteredDevices = rawParsed.devices.filterNot {
                    LocalDeviceFilter.shouldAutoPurgeShortcut(
                        device = it,
                        localIps = localIps,
                        currentDeviceModel = Build.MODEL.orEmpty(),
                        extraSelfNames = selfDeviceAliases(),
                    )
                }
                val parsed = DeviceShortcuts(filteredDevices)
                if (parsed.marshalToString() != _savedShortcuts.value.marshalToString()) {
                    _savedShortcuts.value = parsed
                }
                if (filteredDevices.size != rawParsed.devices.size) {
                    val cleaned = parsed.marshalToString()
                    if (cleaned != _qdBundle.value.quickDevicesList) {
                        _qdBundle.update { it.copy(quickDevicesList = cleaned) }
                    }
                }
            }
        }

        // Persist savedShortcuts -> qdBundle (debounced)
        viewModelScope.launch {
            _savedShortcuts.debounce(Settings.BUNDLE_SAVE_DELAY).collectLatest { shortcuts ->
                val serialized = shortcuts.marshalToString()
                if (serialized != _qdBundle.value.quickDevicesList) {
                    _qdBundle.update { it.copy(quickDevicesList = serialized) }
                }
            }
        }
    }

    override fun onCleared() {
        // 显式停止健康检查循环 (viewModelScope 取消亦可终止, 这里同步复位标志)
        stopConnectionHealthCheckLoop()
        runBlocking(Dispatchers.IO) {
            appSettings.saveBundle(_asBundle.value)
            quickDevices.saveBundle(_qdBundle.value)
        }
        // 异步兜底释放 USB 隧道 (进程存活时生效):
        // 不可在主线程 runBlocking 等共用锁, 可能恰逢隧道操作持锁导致 ANR;
        // viewModelScope 已随 onCleared 取消, 使用独立作用域
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { UsbAdbSession.disconnect() }
        }
    }

    fun resolveScrcpyBundle(profileId: String): ScrcpyOptions.Bundle {
        if (profileId == ScrcpyOptions.GLOBAL_PROFILE_ID) return soBundle.value
        return scrcpyProfilesState.value.profiles
            .firstOrNull { it.id == profileId }
            ?.bundle
            ?: soBundle.value
    }

    fun setQuickConnectInput(value: String) {
        _quickConnectInput.value = value
    }

    fun saveQuickConnectInput() {
        _qdBundle.update { it.copy(quickConnectInput = _quickConnectInput.value) }
    }

    fun setEditingDeviceId(id: String?) {
        _editingDeviceId.value = id
    }

    fun setAppInForeground(foreground: Boolean) {
        _isAppInForeground.value = foreground
    }

    fun showRecentTasks() {
        _showRecentTasksSheet.value = true
    }

    fun hideRecentTasks() {
        _showRecentTasksSheet.value = false
    }

    fun showAllApps() {
        _showAllAppsSheet.value = true
    }

    fun hideAllApps() {
        _showAllAppsSheet.value = false
    }

    fun toggleIme() {
        _imeRequestToken.update { it + 1 }
    }

    fun updateAsBundle(transform: (AppSettings.Bundle) -> AppSettings.Bundle) {
        _asBundle.update(transform)
    }

    fun updateShortcut(
        id: String? = null,
        host: String? = null,
        port: Int? = null,
        name: String? = null,
        startScrcpyOnConnect: Boolean? = null,
        openFullscreenOnStart: Boolean? = null,
        scrcpyProfileId: String? = null,
        newPort: Int? = null,
        updateNameOnlyWhenEmpty: Boolean = false,
        addresses: List<String>? = null,
        sshTunnel: SshTunnelConfig? = null,
        updateSshTunnel: Boolean = false,
    ) {
        _savedShortcuts.update {
            it.update(
                id = id,
                host = host,
                port = port,
                name = name,
                startScrcpyOnConnect = startScrcpyOnConnect,
                openFullscreenOnStart = openFullscreenOnStart,
                scrcpyProfileId = scrcpyProfileId,
                newPort = newPort,
                updateNameOnlyWhenEmpty = updateNameOnlyWhenEmpty,
                addresses = addresses,
                sshTunnel = sshTunnel,
                updateSshTunnel = updateSshTunnel,
            )
        }
    }

    private fun selfDeviceAliases(): List<String> =
        listOf(Build.DEVICE.orEmpty(), Build.PRODUCT.orEmpty()).filter { it.isNotBlank() }

    private suspend fun purgeInvalidAndSelfShortcuts() {
        val localIps = withContext(Dispatchers.IO) { LocalDeviceFilter.localIpAddresses() }
        val aliases = selfDeviceAliases()
        _savedShortcuts.update { current ->
            val filtered = current.devices.filterNot {
                LocalDeviceFilter.shouldAutoPurgeShortcut(
                    device = it,
                    localIps = localIps,
                    currentDeviceModel = Build.MODEL.orEmpty(),
                    extraSelfNames = aliases,
                )
            }
            if (filtered.size == current.devices.size) current else DeviceShortcuts(filtered)
        }
    }

    fun upsertShortcut(shortcut: DeviceShortcut) {
        if (LocalDeviceFilter.isInvalidEmptyShortcut(shortcut)) return
        _savedShortcuts.update { it.upsert(shortcut) }
    }

    fun addManualShortcut(rawInput: String, onAdded: () -> Unit) {
        val target = ConnectionTarget.unmarshalFrom(rawInput)
        if (target == null || target.host.isBlank()) {
            AppRuntime.snackbar(R.string.device_invalid_address)
            return
        }
        viewModelScope.launch {
            val isLocal = withContext(Dispatchers.IO) {
                LocalDeviceFilter.isLocalDeviceHost(target.host)
            }
            if (isLocal) {
                AppRuntime.snackbar(R.string.device_cannot_add_self)
                return@launch
            }
            upsertShortcut(DeviceShortcut(addresses = listOf(target.toString())))
            AppRuntime.snackbar(R.string.device_added, target.host, target.port)
            onAdded()
        }
    }

    fun removeShortcut(id: String) {
        SshTunnelCredentialStore.delete(id)
        _savedShortcuts.update { it.remove(id) }
    }

    fun createEmptySshShortcut(): DeviceShortcut {
        val created = DeviceShortcut(
            name = "SSH Remote",
            addresses = listOf(""),
            startScrcpyOnConnect = true,
            openFullscreenOnStart = true,
            sshTunnel = SshTunnelConfig(enabled = true),
        )
        var savedId = ""
        _savedShortcuts.update { current ->
            val updated = current.upsert(created)
            savedId = updated.devices.lastOrNull()?.id.orEmpty()
            updated
        }
        val persisted = _savedShortcuts.value.get(savedId) ?: created.copy(id = savedId)
        setEditingDeviceId(persisted.id)
        return persisted
    }

    fun importSshShortcutFromJson(rawJson: String, targetDeviceId: String? = null): DeviceShortcut {
        return importSshShortcutPayload(SshTunnelImportPayload.parse(rawJson), targetDeviceId)
    }

    fun importSshShortcutPayload(
        payload: SshTunnelImportPayload,
        targetDeviceId: String? = null,
    ): DeviceShortcut {
        val tunnelCfg = payload.toTunnelConfig()
        val displayName = payload.name.trim().ifBlank {
            "${tunnelCfg.sshUser}@${tunnelCfg.sshHost}"
        }
        var resultId = targetDeviceId.orEmpty()
        _savedShortcuts.update { current ->
            val existing = when {
                !targetDeviceId.isNullOrBlank() -> current.get(targetDeviceId)
                else -> current.devices.firstOrNull { d ->
                    val t = d.sshTunnel
                    t != null && t.enabled &&
                            t.sshHost == tunnelCfg.sshHost &&
                            t.sshPort == tunnelCfg.sshPort &&
                            t.sshUser == tunnelCfg.sshUser &&
                            t.remoteBindHost == tunnelCfg.remoteBindHost &&
                            t.remoteBindPort == tunnelCfg.remoteBindPort
                }
            }
            if (existing != null) {
                resultId = existing.id
                current.update(
                    id = existing.id,
                    name = displayName,
                    startScrcpyOnConnect = payload.startScrcpyOnConnect,
                    openFullscreenOnStart = payload.openFullscreenOnStart,
                    sshTunnel = tunnelCfg,
                    updateSshTunnel = true,
                )
            } else {
                val created = DeviceShortcut(
                    name = displayName,
                    addresses = listOf(""),
                    startScrcpyOnConnect = payload.startScrcpyOnConnect,
                    openFullscreenOnStart = payload.openFullscreenOnStart,
                    sshTunnel = tunnelCfg,
                )
                val updated = current.upsert(created)
                resultId = updated.devices.lastOrNull()?.id.orEmpty()
                updated
            }
        }
        val saved = _savedShortcuts.value.get(resultId)
            ?: error("Failed to save imported SSH shortcut")
        SshTunnelCredentialStore.saveAll(
            saved.id,
            SshTunnelCredentials(
                privateKeyPem = payload.privateKey,
                passphrase = payload.passphrase,
                wakeToken = payload.wakeToken,
            ),
        )
        return saved
    }

    fun startClawKitBrowserSso(
        serverBase: String,
        onOpenUrl: (String) -> Unit,
    ) {
        ssoJob?.cancel()
        val base = ClawKitSsoStore.normalizeServerBase(serverBase)
        ssoJob = viewModelScope.launch {
            _clawKitSsoState.update {
                it.copy(
                    busy = true,
                    waitingBrowser = true,
                    statusText = AppRuntime.stringResource(R.string.sso_starting_hint),
                )
            }
            runCatching {
                val deviceId = withContext(Dispatchers.IO) { ClawKitSsoStore.getOrCreateDeviceId() }
                val begin = withContext(Dispatchers.IO) {
                    ClawKitSsoClient.startBrowserSso(base, deviceId)
                }
                _clawKitSsoState.update {
                    it.copy(statusText = AppRuntime.stringResource(R.string.sso_waiting_browser_hint))
                }
                onOpenUrl(begin.loginUrl)

                val deadlineMs = SystemClock.elapsedRealtime() + begin.expiresInSec * 1000L
                var tokens: SsoAuthTokens? = null
                while (SystemClock.elapsedRealtime() < deadlineMs && currentCoroutineContext().isActive) {
                    delay(1500L)
                    when (val polled = withContext(Dispatchers.IO) {
                        ClawKitSsoClient.pollBrowserSso(base, begin.state, begin.pollToken)
                    }) {
                        is SsoPollResult.Pending -> Unit
                        is SsoPollResult.Authenticated -> {
                            tokens = polled.tokens
                            break
                        }
                    }
                }
                val authed = tokens ?: error(AppRuntime.stringResource(R.string.sso_timeout_error))
                completeClawKitBootstrap(base, authed)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                val msg = err.message ?: err.javaClass.simpleName
                logEvent("ClawKit SSO failed: $msg", level = Log.WARN, error = err)
                _clawKitSsoState.update {
                    it.copy(busy = false, waitingBrowser = false, statusText = "")
                }
                AppRuntime.snackbar(R.string.sso_failed, msg)
            }
        }
    }

    fun loginClawKitWithPassword(
        serverBase: String,
        username: String,
        password: String,
    ) {
        ssoJob?.cancel()
        val base = ClawKitSsoStore.normalizeServerBase(serverBase)
        ssoJob = viewModelScope.launch {
            _clawKitSsoState.update {
                it.copy(
                    busy = true,
                    waitingBrowser = false,
                    statusText = AppRuntime.stringResource(R.string.sso_logging_in_hint),
                )
            }
            runCatching {
                val deviceId = withContext(Dispatchers.IO) { ClawKitSsoStore.getOrCreateDeviceId() }
                val authed = withContext(Dispatchers.IO) {
                    ClawKitSsoClient.loginWithPassword(base, deviceId, username, password)
                }
                completeClawKitBootstrap(base, authed)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                val msg = err.message ?: err.javaClass.simpleName
                logEvent("ClawKit password login failed: $msg", level = Log.WARN, error = err)
                _clawKitSsoState.update {
                    it.copy(busy = false, waitingBrowser = false, statusText = "")
                }
                AppRuntime.snackbar(R.string.sso_failed, msg)
            }
        }
    }

    fun syncClawKitRemotePhones() {
        val currentSession = _clawKitSsoState.value.session
        if (!currentSession.isSignedIn) return
        ssoJob?.cancel()
        ssoJob = viewModelScope.launch {
            _clawKitSsoState.update {
                it.copy(
                    busy = true,
                    waitingBrowser = false,
                    statusText = AppRuntime.stringResource(R.string.sso_syncing_hint),
                )
            }
            runCatching {
                val base = currentSession.serverBase
                val deviceId = withContext(Dispatchers.IO) { ClawKitSsoStore.getOrCreateDeviceId() }
                val activeTokens = SsoAuthTokens(
                    accessToken = currentSession.accessToken,
                    refreshToken = currentSession.refreshToken,
                    username = currentSession.username,
                    nickname = currentSession.nickname,
                )
                try {
                    completeClawKitBootstrap(base, activeTokens)
                } catch (e: ClawKitHttpException) {
                    if (e.statusCode == 401 && currentSession.refreshToken.isNotBlank()) {
                        val renewed = withContext(Dispatchers.IO) {
                            ClawKitSsoClient.refreshAccessToken(base, deviceId, currentSession.refreshToken)
                        }
                        completeClawKitBootstrap(base, renewed)
                    } else {
                        throw e
                    }
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                val msg = err.message ?: err.javaClass.simpleName
                logEvent("ClawKit sync failed: $msg", level = Log.WARN, error = err)
                _clawKitSsoState.update {
                    it.copy(busy = false, waitingBrowser = false, statusText = "")
                }
                AppRuntime.snackbar(R.string.sso_failed, msg)
            }
        }
    }

    fun cancelClawKitSso() {
        ssoJob?.cancel()
        ssoJob = null
        _clawKitSsoState.update {
            it.copy(busy = false, waitingBrowser = false, statusText = "")
        }
    }

    fun logoutClawKitSso() {
        ssoJob?.cancel()
        ssoJob = null
        ClawKitSsoStore.clearAuthKeepServer()
        _clawKitSsoState.value = ClawKitSsoUiState(session = ClawKitSsoStore.load())
        AppRuntime.snackbar(R.string.sso_logged_out)
    }

    private suspend fun completeClawKitBootstrap(
        serverBase: String,
        tokens: SsoAuthTokens,
    ) {
        _clawKitSsoState.update {
            it.copy(
                busy = true,
                waitingBrowser = false,
                statusText = AppRuntime.stringResource(R.string.sso_syncing_hint),
            )
        }
        val adbPubKey = withContext(Dispatchers.IO) {
            DirectAdbTransport.getAdbPublicKeyLine().orEmpty()
        }
        val deviceLabel = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val result = withContext(Dispatchers.IO) {
            ClawKitSsoClient.bootstrapRemotePhones(
                serverBase = serverBase,
                accessToken = tokens.accessToken,
                adbPublicKey = adbPubKey,
                deviceLabel = deviceLabel,
            )
        }
        val importedNames = result.profiles.map { payload ->
            importSshShortcutPayload(payload).displayTitle
        }
        purgeInvalidAndSelfShortcuts()
        val adbSyncedCount = result.adbKeySync.count { it.status == "succeeded" }
        val summary = if (adbSyncedCount > 0) {
            AppRuntime.stringResource(R.string.sso_sync_summary_authorized, importedNames.size)
        } else {
            AppRuntime.stringResource(R.string.sso_sync_summary_queued, importedNames.size)
        }
        val savedSession = ClawKitSsoSession(
            serverBase = serverBase,
            accessToken = tokens.accessToken,
            refreshToken = tokens.refreshToken,
            username = result.username.ifBlank { tokens.username },
            nickname = result.nickname.ifBlank { tokens.nickname },
            lastSyncSummary = summary,
        )
        withContext(Dispatchers.IO) { ClawKitSsoStore.save(savedSession) }
        _clawKitSsoState.value = ClawKitSsoUiState(
            session = savedSession,
            busy = false,
            waitingBrowser = false,
            statusText = "",
        )
        logEvent("ClawKit SSO synced ${importedNames.size} device(s): ${importedNames.joinToString()}")
        AppRuntime.snackbar(R.string.sso_sync_success, importedNames.joinToString(", "))
    }

    /**
     * 注入一个虚拟按钮按键
     *
     * 按键类动作由 [VirtualButtonActions.perform] 统一分发, 这里只负责下发与日志
     */
    fun injectVirtualKeycode(keycode: Int) {
        val action = VirtualButtonActions.byKeycode(keycode)
        runBusy(
            EventLogMessage.Resource(
                R.string.vm_send_action,
                listOf(
                    action?.let { EventLogMessage.Resource(it.titleResId) }
                        ?: EventLogMessage.Raw(keycode.toString()),
                ),
            ),
        ) {
            withContext(Dispatchers.IO) {
                scrcpy.injectKeycode(0, keycode)
                scrcpy.injectKeycode(1, keycode)
            }
        }
    }

    fun startScrcpy() = runBusy(EventLogMessage.Resource(R.string.vm_start_scrcpy)) {
        // 启动前检查 ADB 连接状态, 如已断开则尝试重连
        ensureAdbConnectedBeforeAction()
        startScrcpySession()
    }

    fun stopScrcpy() = runBusy(EventLogMessage.Resource(R.string.vm_stop_scrcpy)) {
        stopScrcpySession()
    }

    fun startScrcpy(packageName: String) = runBusy(EventLogMessage.Resource(R.string.vm_start_scrcpy)) {
        ensureAdbConnectedBeforeAction()
        startScrcpySession(startAppOverride = packageName)
    }

    fun launchAppWithFallback(packageName: String) = runBusy(EventLogMessage.Resource(R.string.vm_launch_app)) {
        ensureAdbConnectedBeforeAction()
        runCatching { scrcpy.startApp(packageName) }
            .onSuccess { logEvent(R.string.vm_app_started_on_display, packageName) }
            .onFailure { error ->
                AppRuntime.snackbar(R.string.vm_start_app_fallback_adb)
                logEvent(R.string.vm_start_app_fallback_adb, level = Log.WARN, error = error)
                adbCoordinator.startApp(packageName = packageName)
                logEvent(R.string.vm_app_started_via_adb, packageName)
            }
    }

    private fun runBusy(
        label: EventLogMessage,
        onFinished: (() -> Unit)? = null,
        block: suspend () -> Unit,
    ) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            try {
                block()
            } catch (_: TimeoutCancellationException) {
                logEvent(R.string.vm_label_timeout, label, level = Log.WARN)
            } catch (e: IllegalArgumentException) {
                val detail = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                logEvent(R.string.vm_label_param_error, label, detail, level = Log.WARN, error = e)
                AppRuntime.snackbar(R.string.vm_label_param_error, label.render(AppRuntime.context), detail)
            } catch (e: Exception) {
                val detail = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                logEvent(R.string.vm_label_failed, label, detail, level = Log.ERROR, error = e)
            } finally {
                _busy.value = false
                onFinished?.invoke()
            }
        }
    }

    @Volatile
    private var _adbConnectJob: Job? = null

    /**
     * 取消当前正在进行的 ADB 连接
     * 先通过 coordinator 强制关闭 pendingSocket 中断阻塞的 socket.connect(),
     * 再取消协程 Job, USB 连接在途时同时置取消标志并 abort 隧道
     * (解除 bulkTransfer 阻塞, 不取锁), 使取消在 openTunnel/握手各阶段都生效
     */
    fun cancelAdbConnect() {
        // 置位取消标志: connectUsbDevice 失败路径据此静默, 不弹误导的授权提示
        usbConnectCancelled = true
        adbCoordinator.cancelPendingConnect()
        // abort 含 binder close 调用, 切 IO 线程避免主线程卡顿 (无隧道时为 no-op)
        runCatching {
            CoroutineScope(Dispatchers.IO).launch { UsbAdbSession.abortCurrentTunnel() }
        }
        _adbConnectJob?.cancel()
        _adbConnectJob = null
    }

    private fun runAdbConnect(
        label: EventLogMessage,
        onStarted: (() -> Unit)? = null,
        onFinished: (() -> Unit)? = null,
        block: suspend () -> Unit,
    ) {
        if (_adbConnecting.value) return
        _adbConnectJob = viewModelScope.launch {
            onStarted?.invoke()
            _adbConnecting.value = true
            try {
                block()
            } catch (_: CancellationException) {
                logEvent(R.string.vm_label_cancelled, label, level = Log.INFO)
            } catch (_: TimeoutCancellationException) {
                logEvent(R.string.vm_label_timeout, label, level = Log.WARN)
            } catch (e: IllegalArgumentException) {
                val detail = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                logEvent(R.string.vm_label_param_error, label, detail, level = Log.WARN, error = e)
                AppRuntime.snackbar(R.string.vm_label_param_error, label.render(AppRuntime.context), detail)
            } catch (e: Exception) {
                val detail = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                logEvent(R.string.vm_label_failed, label, detail, level = Log.ERROR, error = e)
            } finally {
                _adbConnecting.value = false
                _adbConnectJob = null
                onFinished?.invoke()
            }
        }
    }

    suspend fun disconnectAdbConnection(
        clearQuickOnlineForTarget: ConnectionTarget? = currentTarget.value,
        logMessage: String? = null,
        cause: DisconnectCause = DisconnectCause.User,
        statusLine: String = "Disconnected",
    ) {
        connectionController.disconnectAdbConnection(
            clearQuickOnlineForTarget,
            cause,
            statusLine,
        )
        logMessage?.let { logEvent(it) }
    }

    suspend fun disconnectCurrentTargetBeforeConnecting(newHost: String, newPort: Int) {
        val disconnected = connectionController.disconnectCurrentTargetBeforeConnecting(newHost, newPort)
            ?: return
        sessionReconnectBlacklistHosts += disconnected.host
    }

    suspend fun connectWithTimeout(host: String, port: Int, timeoutMs: Long = ADB_CONNECT_TIMEOUT_MS) {
        connectionController.connectWithTimeout(host, port, timeoutMs)
    }

    suspend fun connectAddresses(addresses: List<String>): ConnectionTarget {
        return connectionController.connectAddresses(addresses, ADB_CONNECT_TIMEOUT_MS, ADB_TCP_PROBE_TIMEOUT_MS)
    }

    /**
     * 连接 USB 设备
     *
     * @param deviceInfo USB 设备信息
     */
    fun connectUsbDevice(deviceInfo: UsbDeviceInfo) {
        // 1 秒 debounce: 防止快速连点重复弹授权
        val now = System.currentTimeMillis()
        if (now - lastUsbClickMs.get() < 1000) return
        lastUsbClickMs.set(now)
        // 防重入: 已有 ADB 连接动作在途 (USB/LAN) 则忽略, 与 runAdbConnect 一致
        if (_adbConnecting.value) return

        // 以 VID/PID 作为动作标识, 驱动条目上的转圈与取消
        val vidPid = String.format(
            "0x%04X/0x%04X", deviceInfo.device.vendorId, deviceInfo.device.productId,
        )

        // 纳入 adbConnecting 状态机 (与 runAdbConnect 同款管理):
        // 置位后 USB 卡片的转圈/取消按钮才可达 (DeviceTabScreen 依赖 adbConnecting),
        // _adbConnectJob 使取消能真正终止协程, 并防止重复点击堆叠多个连接
        _adbConnectJob = viewModelScope.launch {
            usbConnectCancelled = false
            _adbConnecting.value = true
            _activeDeviceActionId.value = vidPid
            try {
                if (!deviceInfo.hasPermission) {
                    logEvent("USB permission required for ${deviceInfo.getDisplayName()}")
                    return@launch
                }

                // 切换场景收敛: 若当前已连接 LAN 或其他 USB 设备, 先断开并停 scrcpy,
                // 与 LAN 快捷方式切换 (disconnectCurrentTargetBeforeConnecting) 行为一致;
                // 避免 connectUsb 内部静默丢弃旧连接后 stateStore 仍显示旧 target 已连接
                // (界面假连接 / 触发对旧目标的意外自动回连)
                disconnectCurrentTargetBeforeConnecting(vidPid, 0)

                // 隧道由 App 级单例 UsbAdbSession 统一管理 (关旧开新, 幂等)
                // open() 含权限等待与 USB 枚举等阻塞操作, 且持有连接共用锁,
                // 必须切 IO 线程: 否则阻塞主线程并锁死整个 ADB 子系统
                val appContext = AppRuntime.context
                val (inputStream, outputStream) = withContext(Dispatchers.IO) {
                    UsbAdbSession.openTunnel(appContext, deviceInfo.device)
                }

                adbCoordinator.connectUsb(
                    deviceInfo.device,
                    inputStream,
                    outputStream,
                    abortHandshake = {
                        // 握手超时守卫: 强制关隧道解除 bulkTransfer 阻塞 (不取锁)
                        UsbAdbSession.abortCurrentTunnel()
                    },
                )

                handleAdbConnected(
                    host = vidPid, port = 0,
                    deviceId = deviceInfo.device.deviceId,
                    connectionType = DeviceConnectionType.USB,
                )

                logEvent("USB connected to ${deviceInfo.getDisplayName()}")
            } catch (e: CancellationException) {
                // 协程取消 (用户取消/VM 销毁): 直接上抛, 避免被下面的 catch(Exception) 吞掉
                throw e
            } catch (e: Exception) {
                runCatching {
                    withContext(Dispatchers.IO) {
                        UsbAdbSession.disconnect()
                    }
                }
                // 重置 debounce, 允许拔线后立即重试
                lastUsbClickMs.set(0L)
                val detail = e.message ?: e.javaClass.simpleName
                logEvent("USB connection failed: $detail")
                // 兜底收敛状态: 切换已先断开旧连接, 此处再清一次以防
                // handleAdbConnected 半途失败等路径残留假连接状态 (无连接时为 no-op)
                runCatching {
                    disconnectAdbConnection(
                        clearQuickOnlineForTarget = currentTarget.value,
                        logMessage = "USB connection failed, state cleaned",
                        cause = DisconnectCause.SwitchTarget,
                        statusLine = "Disconnected",
                    )
                }
                when {
                    // 用户主动取消: abort 隧道导致的 "Tunnel is closed" 类异常, 静默即可
                    usbConnectCancelled -> Unit
                    // 握手超时 (10s 无响应): 常见于设备端 USB 调试授权未确认或设备无响应
                    detail.contains("handshake timeout", ignoreCase = true) ->
                        AppRuntime.snackbar(R.string.usb_connection_no_response)
                    // 其余失败 (权限被拒/授权未确认等) 统一提示去设备端确认
                    else -> AppRuntime.snackbar(R.string.usb_permission_request_hint)
                }
            } finally {
                usbConnectCancelled = false
                _adbConnecting.value = false
                _adbConnectJob = null
                _activeDeviceActionId.value = null
            }
        }
    }

    /**
     * 取消进行中的 USB 连接尝试: 与统一取消入口 cancelAdbConnect 等价
     * (置取消标志 + abort 隧道 + 取消协程), 后续清理由 connectUsbDevice
     * 的失败路径完成, 避免状态流中途抖动
     */
    fun cancelUsbConnect() {
        cancelAdbConnect()
    }

    /**
     * 主动断开 USB 连接: 顺序与双击返回退出一致
     * 先停投屏 → 再释放隧道 → 最后清理连接状态
     */
    fun disconnectUsbDevice() {
        viewModelScope.launch {
            runCatching { scrcpy.stop() }
            // close() 是阻塞调用且可能等待共用锁, 切 IO 线程
            runCatching {
                withContext(Dispatchers.IO) {
                    UsbAdbSession.disconnect()
                }
            }
            runCatching {
                disconnectAdbConnection(
                    clearQuickOnlineForTarget = currentTarget.value,
                    logMessage = "USB disconnected",
                    cause = DisconnectCause.User,
                    statusLine = "USB disconnected",
                )
            }
        }
    }

    suspend fun disconnectCurrentTargetBeforeConnectingAny(addresses: List<String>) {
        val disconnected = connectionController.disconnectCurrentTargetBeforeConnectingAny(addresses)
            ?: return
        sessionReconnectBlacklistHosts += disconnected.host
    }

    fun applyConnectedDeviceCapabilities(sdkInt: Int) {
        connectionController.applyConnectedDeviceCapabilities(sdkInt)
    }

    suspend fun handleAdbConnected(
        host: String,
        port: Int,
        autoStartScrcpy: Boolean = false,
        autoEnterFullScreen: Boolean = false,
        scrcpyProfileId: String = ScrcpyOptions.GLOBAL_PROFILE_ID,
        deviceId: Int? = null,
        connectionType: DeviceConnectionType = DeviceConnectionType.LAN,
        shortcutId: String? = null,
        displayLabel: String? = null,
    ) {
        val connected = connectionController.handleAdbConnected(
            host = host,
            port = port,
            scrcpyProfileId = scrcpyProfileId,
            deviceId = deviceId,
            connectionType = connectionType,
            shortcutId = shortcutId,
            displayLabel = displayLabel,
        )
        val info = connected.info
        val fullLabel =
            if (info.serial.isNotBlank()) "${info.model} (${info.serial})" else info.model

        applyConnectedDeviceCapabilities(info.sdkInt)

        if (!shortcutId.isNullOrBlank()) {
            _savedShortcuts.update {
                it.update(
                    id = shortcutId,
                    name = fullLabel,
                    updateNameOnlyWhenEmpty = true,
                )
            }
        } else {
            // 端口是临时的: 按 host 定位条目, 否则端口不一致时 (如 mDNS 换了端口) 名字会静默写不进去
            // USB 的 host 是 VID/PID; 快捷方式地址本身带 usb: 前缀 (解析后 host 即 VID/PID), 同样按 host 命中
            _savedShortcuts.update {
                it.updateNameByHost(
                    host = host,
                    name = fullLabel,
                    updateNameOnlyWhenEmpty = true,
                )
            }
        }

        logEvent(
            "ADB connected: model=${info.model}, serial=${info.serial.ifBlank { "unknown" }}, " +
                    "manufacturer=${info.manufacturer.ifBlank { "unknown" }}, brand=${info.brand.ifBlank { "unknown" }}, " +
                    "device=${info.device.ifBlank { "unknown" }}, android=${info.androidRelease.ifBlank { "unknown" }}, sdk=${info.sdkInt}",
        )
        AppRuntime.snackbar(R.string.vm_adb_connected)

        if (_asBundle.value.adbAutoLoadAppListOnConnect) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { scrcpy.listings.getApps(forceRefresh = true) }
                    .onFailure { error ->
                        logEvent(
                            R.string.vm_failed_app_list_msg,
                            error.message ?: error.javaClass.simpleName,
                            level = Log.WARN,
                            error = error,
                        )
                    }
            }
        }

        if (autoStartScrcpy && sessionInfo.value == null) {
            runBusy(EventLogMessage.Resource(R.string.vm_start_scrcpy)) {
                startScrcpySession(openFullscreen = autoStartScrcpy && autoEnterFullScreen)
            }
        }
    }

    suspend fun startScrcpySession(
        openFullscreen: Boolean = false,
        startAppOverride: String? = null,
    ) {
        val activeBundle = resolveScrcpyBundle(connectedScrcpyProfileId.value)
        val rawOptions = scrcpyOptions.toClientOptions(activeBundle).fix()
        val isSshWan = currentTarget.value?.connectionType == DeviceConnectionType.SSH_TUNNEL
        val wanTuned = if (isSshWan) {
            // Keep MediaCodec in zero-reorder low-latency mode & stay well below 5 Mbps VPS cap
            // to prevent TCP bufferbloat over SSH forwarding.
            scrcpy.sessionConfig = scrcpy.sessionConfig.copy(lowLatency = true)
            val isDefaultProfile = connectedScrcpyProfileId.value == ScrcpyOptions.GLOBAL_PROFILE_ID
            rawOptions.copy(
                maxSize = if (rawOptions.maxSize == 0u.toUShort()) 960u else rawOptions.maxSize,
                videoBitRate = if (rawOptions.videoBitRate <= 0) 2_000_000 else rawOptions.videoBitRate,
                maxFps = rawOptions.maxFps.ifBlank { "35" },
                videoCodecOptions = rawOptions.videoCodecOptions.ifBlank { "i-frame-interval=2" },
                audio = if (isDefaultProfile) false else rawOptions.audio,
                audioPlayback = if (isDefaultProfile) false else rawOptions.audioPlayback,
                cleanup = false,
            )
        } else {
            rawOptions
        }
        val resolvedOptions = startAppOverride
            ?.takeIf { it.isNotBlank() }
            ?.let { wanTuned.copy(startApp = it) }
            ?: wanTuned
        val session = scrcpy.start(resolvedOptions)
        _pendingScrollToPreview.value = resolvedOptions.video && resolvedOptions.videoPlayback

        if (resolvedOptions.startApp.isNotBlank() && resolvedOptions.control) {
            runCatching { scrcpy.startApp(resolvedOptions.startApp) }
                .onSuccess {
                    logEvent(R.string.vm_scrcpy_requested_app, resolvedOptions.startApp)
                }
                .onFailure { error ->
                    logEvent(
                        R.string.vm_scrcpy_start_app_failed,
                        error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName,
                        level = Log.WARN,
                        error = error,
                    )
                }
        }

        if ((resolvedOptions.fullscreen || openFullscreen) &&
            resolvedOptions.video && resolvedOptions.videoPlayback
        ) {
            _fullscreenRequests.trySend(Unit)
        }
        if (resolvedOptions.disableScreensaver) AppScreenOn.acquire()
        connectionController.markScrcpyStarted()

        val videoDetail =
            if (!resolvedOptions.video) "off"
            else {
                val codec = session.codec?.string ?: "null"
                val sizeHint =
                    if (session.width > 0 && session.height > 0) " ${session.width}x${session.height}" else ""
                val bitrateSuffix = if (activeBundle.videoBitRate <= 0) " @default"
                else " @%.1fMbps".format(activeBundle.videoBitRate / 1_000_000f)
                "$codec$sizeHint$bitrateSuffix"
            }

        val audioDetail =
            if (!activeBundle.audio) "off"
            else if (activeBundle.audioBitRate <= 0) "${resolvedOptions.audioCodec} default source=${resolvedOptions.audioSource}"
            else "${resolvedOptions.audioCodec} ${activeBundle.audioBitRate / 1_000f}Kbps" +
                    " source=${resolvedOptions.audioSource}" +
                    if (!resolvedOptions.audioPlayback) "(no-playback)" else ""

        logEvent(
            "scrcpy 已启动: device=${session.deviceName}, video=$videoDetail, audio=$audioDetail, " +
                    "control=${resolvedOptions.control}, turnScreenOff=${resolvedOptions.turnScreenOff}, " +
                    "maxSize=${resolvedOptions.maxSize}, maxFps=${resolvedOptions.maxFps}",
        )
        AppRuntime.snackbar(
            if (resolvedOptions.recordFilename.isNotBlank()) R.string.vm_scrcpy_started_recording
            else R.string.vm_scrcpy_started,
        )
    }

    suspend fun stopScrcpySession() {
        val activeBundle = resolveScrcpyBundle(connectedScrcpyProfileId.value)
        val options = scrcpyOptions.toClientOptions(activeBundle).fix()

        if (options.killAdbOnClose) {
            currentTarget.value?.host?.let { sessionReconnectBlacklistHosts += it }
            connectionController.stopScrcpySession(killAdbOnClose = true)
            logEvent(R.string.vm_scrcpy_stopped_adb_disconnected_log)
            AppRuntime.snackbar(R.string.vm_scrcpy_stopped_adb_disconnected)
        } else {
            connectionController.stopScrcpySession(killAdbOnClose = false)
            logEvent(R.string.vm_scrcpy_stopped)
            AppRuntime.snackbar(R.string.vm_scrcpy_stopped)
        }
    }

    fun shouldOpenFullscreenCompat(): Boolean = _asBundle.value.fullscreenCompatibilityMode

    fun openStreamActivity(context: Context) {
        context.startActivity(StreamActivity.createIntent(context))
    }

    suspend fun refreshApps() {
        runCatching { scrcpy.listings.getApps(forceRefresh = true) }
            .onFailure { error ->
                val detail = error.message ?: error.javaClass.simpleName
                logEvent(R.string.vm_failed_app_list_msg, detail, level = Log.WARN, error = error)
                withContext(Dispatchers.Main) {
                    AppRuntime.snackbar(
                        R.string.vm_failed_app_list_msg,
                        detail,
                    )
                }
            }
    }

    suspend fun refreshRecentTasks() {
        runCatching { scrcpy.listings.getRecentTasks(forceRefresh = true) }
            .onFailure { error ->
                val detail = error.message ?: error.javaClass.simpleName
                logEvent(R.string.vm_failed_recent_tasks_msg, detail, level = Log.WARN, error = error)
                withContext(Dispatchers.Main) {
                    AppRuntime.snackbar(
                        R.string.vm_failed_recent_tasks_msg,
                        detail,
                    )
                }
            }
    }

    suspend fun pasteLocalClipboard(context: Context) {
        val text = LocalInputService.getClipboardText(context)
            ?.takeIf { it.isNotBlank() }
        if (text == null) {
            AppRuntime.snackbar(R.string.vm_clipboard_paste_failed)
            return
        }
        val useLegacyPaste = connectedScrcpyBundle.value.legacyPaste
        runCatching {
            withContext(Dispatchers.IO) {
                if (useLegacyPaste) scrcpy.injectText(text)
                else scrcpy.setClipboard(text, paste = true)
            }
            logEvent(
                if (useLegacyPaste) R.string.vm_legacy_paste_injected
                else R.string.vm_clipboard_synced_paste,
            )
        }.onFailure { error ->
            logEvent(R.string.vm_clipboard_paste_failed, level = Log.WARN, error = error)
            AppRuntime.snackbar(
                if (useLegacyPaste) R.string.fullscreen_legacy_paste_failed
                else R.string.fullscreen_clipboard_sync_failed,
            )
        }
    }

    suspend fun commitImeText(text: String) {
        submitImeText(
            scrcpy = scrcpy, text = text,
            keyInjectMode = scrcpyOptions.toClientOptions(connectedScrcpyBundle.value).keyInjectMode,
        ) { error, useClipboardPaste ->
            logEvent(
                R.string.vm_ime_text_failed,
                error.message ?: error.javaClass.simpleName,
                level = Log.WARN,
                error = error,
            )
            AppRuntime.snackbar(
                if (useClipboardPaste) R.string.fullscreen_paste_non_ascii
                else R.string.fullscreen_text_input_failed,
            )
        }
    }

    fun onDeviceAction(device: DeviceShortcut) {
        val connected = adbConnected.value
                && currentTarget.value?.let { device.matchesAddress(it) } == true

        if (!connected) {
            if (device.isSshTunnelEnabled) {
                connectSshTunnelDevice(device)
                return
            }
            runAdbConnect(
                label = EventLogMessage.Resource(R.string.vm_connect_adb),
                onStarted = { _activeDeviceActionId.value = device.id },
                onFinished = { _activeDeviceActionId.value = null },
            ) {
                disconnectCurrentTargetBeforeConnectingAny(device.addresses)
                try {
                    val matched = connectAddresses(device.addresses)
                    handleAdbConnected(
                        host = matched.host,
                        port = matched.port,
                        autoStartScrcpy = device.startScrcpyOnConnect,
                        autoEnterFullScreen = device.startScrcpyOnConnect && device.openFullscreenOnStart,
                        scrcpyProfileId = device.scrcpyProfileId,
                    )
                    connectionController.updateQuickConnected(false)
                } catch (error: Exception) {
                    connectionController.markConnectionFailed(error)
                    logEvent(R.string.vm_adb_connection_failed, level = Log.ERROR, error = error)
                    AppRuntime.snackbar(R.string.vm_adb_connection_failed)
                }
            }
            return
        }

        runAdbConnect(
            label = EventLogMessage.Resource(R.string.vm_disconnect_adb),
            onStarted = { _activeDeviceActionId.value = device.id },
            onFinished = { _activeDeviceActionId.value = null },
        ) {
            val activeTarget = currentTarget.value ?: ConnectionTarget(device.host, device.port)
            if (activeTarget.connectionType == DeviceConnectionType.LAN) {
                sessionReconnectBlacklistHosts += device.host
            }
            disconnectAdbConnection(
                activeTarget,
                logMessage = "ADB disconnected: ${device.displayTitle}",
            )
        }
    }

    private fun connectSshTunnelDevice(device: DeviceShortcut) {
        val sshCfg = device.sshTunnel?.normalized() ?: return
        runAdbConnect(
            label = EventLogMessage.Resource(R.string.vm_connect_ssh_tunnel),
            onStarted = { _activeDeviceActionId.value = device.id },
            onFinished = { _activeDeviceActionId.value = null },
        ) {
            if (adbConnected.value && currentTarget.value?.shortcutId != device.id) {
                disconnectAdbConnection(
                    clearQuickOnlineForTarget = currentTarget.value,
                    cause = DisconnectCause.SwitchTarget,
                )
            }
            try {
                val creds = SshTunnelCredentialStore.get(device.id)
                val tunnel = withContext(Dispatchers.IO) {
                    SshTunnelSession.openTunnel(device.id, sshCfg, creds)
                }

                // Wait for remote host reverse tunnel + adbd to come online when on-demand wake ran.
                val waitBudgetMs = if (tunnel.wakeTriggered && !tunnel.remoteAlreadyRunning) {
                    sshCfg.wakeWaitSeconds.coerceIn(5, 60) * 1000L
                } else {
                    6_000L
                }
                val deadline = SystemClock.elapsedRealtime() + waitBudgetMs
                var lastErr: Exception? = null
                var connectedOk = false
                while (!connectedOk) {
                    currentCoroutineContext().ensureActive()
                    try {
                        val attemptTimeout = (deadline - SystemClock.elapsedRealtime()).coerceIn(1_200L, 2_500L)
                        connectWithTimeout(tunnel.localHost, tunnel.localPort, attemptTimeout)
                        connectedOk = true
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (e: Exception) {
                        lastErr = e
                        val remaining = deadline - SystemClock.elapsedRealtime()
                        if (remaining <= 400L || !SshTunnelSession.isAlive()) {
                            break
                        }
                        delay(300L)
                    }
                }
                if (!connectedOk) {
                    throw lastErr ?: IllegalStateException("ADB handshake over SSH tunnel timed out")
                }

                handleAdbConnected(
                    host = tunnel.localHost,
                    port = tunnel.localPort,
                    autoStartScrcpy = device.startScrcpyOnConnect,
                    autoEnterFullScreen = device.startScrcpyOnConnect && device.openFullscreenOnStart,
                    scrcpyProfileId = device.scrcpyProfileId,
                    connectionType = DeviceConnectionType.SSH_TUNNEL,
                    shortcutId = device.id,
                    displayLabel = tunnel.displayLabel,
                )
                connectionController.updateQuickConnected(false)
            } catch (cancel: CancellationException) {
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { SshTunnelSession.disconnect(triggerStopOverride = false) }
                }
                throw cancel
            } catch (error: Exception) {
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { SshTunnelSession.disconnect(triggerStopOverride = false) }
                }
                connectionController.markConnectionFailed(error)
                val detail = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
                logEvent(R.string.vm_ssh_tunnel_failed, detail, level = Log.ERROR, error = error)
                AppRuntime.snackbar(R.string.vm_ssh_tunnel_failed, detail)
            }
        }
    }

    fun onQuickConnect(target: ConnectionTarget) {
        runAdbConnect(
            label = EventLogMessage.Resource(R.string.vm_connect_adb),
            onStarted = { _activeDeviceActionId.value = target.toString() },
            onFinished = { _activeDeviceActionId.value = null },
        ) {
            disconnectCurrentTargetBeforeConnecting(target.host, target.port)
            try {
                connectWithTimeout(target.host, target.port)
                handleAdbConnected(
                    host = target.host,
                    port = target.port,
                    autoStartScrcpy = false,
                    autoEnterFullScreen = false,
                    scrcpyProfileId = ScrcpyOptions.GLOBAL_PROFILE_ID,
                )
                connectionController.updateQuickConnected(true)
            } catch (error: Exception) {
                connectionController.markConnectionFailed(error)
                logEvent(R.string.vm_adb_connection_failed, level = Log.ERROR, error = error)
                AppRuntime.snackbar(R.string.vm_adb_connection_failed)
            }
        }
    }

    fun onDisconnectCurrent(target: ConnectionTarget?) {
        runAdbConnect(EventLogMessage.Resource(R.string.vm_disconnect_adb)) {
            target?.let {
                sessionReconnectBlacklistHosts += it.host
                disconnectAdbConnection(it, logMessage = "ADB disconnected")
            }
        }
    }

    fun onPair(host: String, port: String, code: String) {
        runBusy(EventLogMessage.Resource(R.string.vm_execute_pairing)) {
            val h = host.trim()
            val p = port.trim().toIntOrNull() ?: return@runBusy
            val c = code.trim()
            val ok = adbCoordinator.pair(h, p, c).success
            logEvent(
                if (ok) R.string.vm_pairing_succeeded else R.string.vm_pairing_failed,
                level = if (ok) Log.INFO else Log.ERROR,
            )
            AppRuntime.snackbar(
                if (ok) R.string.vm_pairing_succeeded
                else R.string.vm_pairing_failed,
            )
        }
    }

    suspend fun onDiscoverPairingTarget(): Pair<String, Int>? {
        return adbCoordinator.discoverPairingService(includeLanDevices = _asBundle.value.adbMdnsLanDiscovery)
    }

    private val _qrPairingState = MutableStateFlow(QrPairingUiState())
    val qrPairingState: StateFlow<QrPairingUiState> = _qrPairingState.asStateFlow()

    private var qrPairingJob: Job? = null

    /** Show the pairing QR code and start looking for the phone that scans it. */
    fun startQrPairing() {
        if (qrPairingJob?.isActive == true) return
        val credentials = QrPairingCredentials.generate()
        _qrPairingState.value = QrPairingUiState(
            visible = true,
            payload = credentials.payload,
            statusRes = R.string.device_pairing_qr_waiting,
        )
        qrPairingJob = viewModelScope.launch { pairScannedDevice(credentials) }
    }

    /** Dismiss the dialog and stop discovery/pairing. */
    fun cancelQrPairing() {
        qrPairingJob?.cancel()
        qrPairingJob = null
        // 协程取消打断不了阻塞中的 socket.connect, 这里显式中断在途连接
        adbCoordinator.cancelPendingConnect()
        _qrPairingState.value = QrPairingUiState()
    }

    private suspend fun pairScannedDevice(credentials: QrPairingCredentials) {
        // 整个扫码配对会话期间置忙: 既阻止用户并发操作, 也让自动重连循环让位
        // (runAutoReconnectLoop 的 isBusy 门控), 否则它会周期性争抢服务发现
        _busy.value = true
        try {
            val deadline = SystemClock.elapsedRealtime() + QR_PAIRING_TOTAL_TIMEOUT_MS
            var retryDelayMs = QR_PAIRING_RETRY_MIN_MS
            while (SystemClock.elapsedRealtime() < deadline) {
                // 手机把配对服务以二维码里的服务名原样广播, 因此只接受同名实例,
                // 避免配对上附近正在配对的其它设备
                val target = adbCoordinator.discoverPairingService(
                    timeoutMs = QR_PAIRING_DISCOVERY_WINDOW_MS,
                    includeLanDevices = true,
                    matchInstanceName = credentials.serviceName,
                )
                if (target == null) {
                    delay(retryDelayMs)
                    retryDelayMs = (retryDelayMs * 2).coerceAtMost(QR_PAIRING_RETRY_MAX_MS)
                    continue
                }
                retryDelayMs = QR_PAIRING_RETRY_MIN_MS

                val (host, port) = target
                updateQrPairingStatus(credentials, R.string.device_pairing_qr_pairing, host)
                // 失败后继续监听: 手机重新进入扫码页会以同样的服务名/密码再次广播,
                // 因此用户重新扫同一个二维码即可重试, 无需换码
                val paired = try {
                    adbCoordinator.pair(host, port, credentials.password)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    val detail = error.message?.takeIf { it.isNotBlank() }
                        ?: error.javaClass.simpleName
                    logEvent(R.string.vm_pairing_failed, detail, level = Log.ERROR, error = error)
                    updateQrPairingStatus(credentials, R.string.device_pairing_qr_failed, detail)
                    delay(retryDelayMs)
                    continue
                }
                if (!paired.success) {
                    logEvent(R.string.vm_pairing_failed, level = Log.ERROR)
                    updateQrPairingStatus(
                        credentials,
                        R.string.device_pairing_qr_failed_unknown,
                        null,
                    )
                    delay(retryDelayMs)
                    continue
                }

                logEvent(R.string.vm_pairing_succeeded)
                updateQrPairingStatus(credentials, R.string.device_pairing_qr_connecting, host)
                if (connectPairedDevice(host, paired.deviceGuid)) {
                    AppRuntime.snackbar(R.string.device_pairing_qr_connected)
                    // 配对并连接成功: 收起对话框
                    _qrPairingState.update {
                        if (it.payload == credentials.payload) QrPairingUiState() else it
                    }
                    return
                }
                updateQrPairingStatus(
                    credentials,
                    R.string.device_pairing_qr_connect_failed,
                    host,
                )
                delay(retryDelayMs)
            }
            updateQrPairingStatus(credentials, R.string.device_pairing_qr_timeout, null)
        } finally {
            _busy.value = false
        }
    }

    /**
     * 只在本次会话的二维码仍在显示时写入状态: 取消后立刻重开会生成新的 S/P,
     * 迟到的写入不应污染新会话
     */
    private fun updateQrPairingStatus(
        credentials: QrPairingCredentials,
        @StringRes statusRes: Int,
        statusArg: String?,
    ) {
        _qrPairingState.update {
            if (it.payload == credentials.payload) {
                it.copy(statusRes = statusRes, statusArg = statusArg)
            } else {
                it
            }
        }
    }

    /**
     * 配对成功后立即连接: 手机把 `_adb-tls-connect._tcp` 以设备 GUID 为实例名广播,
     * 因此优先按 GUID 精确发现, 失败再按配对时用的地址兜底
     */
    private suspend fun connectPairedDevice(pairHost: String, deviceGuid: String?): Boolean {
        val (host, port) = findConnectTarget(pairHost, deviceGuid) ?: return false
        return try {
            disconnectCurrentTargetBeforeConnecting(host, port)
            // 先登记为快速设备 (同 IP 只更新端口), 这样 handleAdbConnected 能把设备名写进去
            rememberPairedDevice(host, port)
            connectWithTimeout(host, port)
            handleAdbConnected(
                host = host,
                port = port,
                autoStartScrcpy = false,
                autoEnterFullScreen = false,
                scrcpyProfileId = ScrcpyOptions.GLOBAL_PROFILE_ID,
            )
            // 已配对并存入快速设备列表, 按普通设备而非临时连接处理
            connectionController.updateQuickConnected(false)
            true
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            connectionController.markConnectionFailed(error)
            logEvent(R.string.vm_adb_connection_failed, level = Log.ERROR, error = error)
            false
        }
    }

    /** 扫码配对得到的设备直接进快速设备列表: 同 IP 更新端口, 无条目则新增 (排除空地址与本机) */
    private suspend fun rememberPairedDevice(host: String, port: Int) {
        val trimmed = host.trim()
        if (trimmed.isEmpty()) return
        val isLocal = withContext(Dispatchers.IO) { LocalDeviceFilter.isLocalDeviceHost(trimmed) }
        if (isLocal) return
        _savedShortcuts.update { it.upsertByHost(trimmed, port) }
    }

    private suspend fun findConnectTarget(
        pairHost: String,
        deviceGuid: String?,
    ): Pair<String, Int>? {
        if (deviceGuid != null) {
            adbCoordinator.discoverConnectService(
                timeoutMs = QR_PAIRING_CONNECT_DISCOVERY_MS,
                includeLanDevices = true,
                matchInstanceName = deviceGuid,
            )?.let { return it }
        }
        return adbCoordinator.discoverConnectService(
            timeoutMs = QR_PAIRING_CONNECT_DISCOVERY_MS,
            includeLanDevices = true,
            matchHostAddress = pairHost,
        )
    }

    // TODO: unused
    fun blacklistHost(host: String) {
        sessionReconnectBlacklistHosts += host
    }

    fun startKeepAliveLoop() {
        if (_keepAliveLoopStarted) return
        _keepAliveLoopStarted = true
        viewModelScope.launch {
            try {
                autoReconnectManager.runKeepAliveLoop(
                    isForeground = { _isAppInForeground.value },
                    intervalMs = ADB_KEEPALIVE_INTERVAL_MS,
                    connectTimeoutMs = ADB_CONNECT_TIMEOUT_MS,
                    keepAliveTimeoutMs = ADB_KEEPALIVE_TIMEOUT_MS,
                    onReconnectSuccess = { host, port ->
                        logEvent(R.string.vm_quick_probe_success, host, port)
                        AppRuntime.snackbar(R.string.vm_auto_reconnect_succeeded)
                    },
                    onReconnectFailure = { error ->
                        viewModelScope.launch {
                            disconnectAdbConnection(
                                cause = DisconnectCause.KeepAliveFailed,
                                statusLine = "ADB disconnected",
                            )
                        }
                        logEvent(R.string.vm_auto_reconnect_failed, level = Log.ERROR, error = error)
                        AppRuntime.snackbar(R.string.vm_auto_reconnect_failed)
                    },
                )
            } finally {
                _keepAliveLoopStarted = false
            }
        }
    }

    private var _keepAliveLoopStarted = false

    fun startAutoReconnectLoop() {
        if (_autoReconnectLoopStarted) return
        _autoReconnectLoopStarted = true
        viewModelScope.launch {
            autoReconnectManager.runAutoReconnectLoop(
                isForeground = { _isAppInForeground.value },
                isAutoReconnectEnabled = { _asBundle.value.adbAutoReconnectPairedDevice },
                isBusy = { _busy.value },
                isAdbConnecting = { _adbConnecting.value },
                hasActiveSession = { sessionInfo.value != null },
                savedShortcuts = { _savedShortcuts.value.toList() },
                isBlacklisted = { host ->
                    sessionReconnectBlacklistHosts.contains(host) || LocalDeviceFilter.isLocalDeviceHost(host)
                },
                connectTimeoutMs = ADB_CONNECT_TIMEOUT_MS,
                probeTimeoutMs = ADB_TCP_PROBE_TIMEOUT_MS,
                discoverConnectService = {
                    val found = adbCoordinator.discoverConnectService(
                        ADB_AUTO_RECONNECT_DISCOVER_TIMEOUT_MS,
                        _asBundle.value.adbMdnsLanDiscovery,
                    )
                    found?.takeUnless { (host, _) -> LocalDeviceFilter.isLocalDeviceHost(host) }
                },
                onMdnsPortChanged = { host, oldPort, newPort ->
                    if (!LocalDeviceFilter.isLocalDeviceHost(host)) {
                        _savedShortcuts.update { it.upsertByHost(host, newPort) }
                        logEvent(R.string.vm_mdns_updated, host, oldPort, newPort)
                    }
                },
                onKnownDeviceReconnected = { target ->
                    if (!LocalDeviceFilter.isLocalDeviceHost(target.host)) {
                        _savedShortcuts.update { it.update(host = target.host, port = target.port) }
                        logEvent(R.string.vm_quick_probe_success, target.host, target.port)
                    }
                },
                onDiscoveredDeviceReconnected = { host, port, _ ->
                    if (!LocalDeviceFilter.isLocalDeviceHost(host)) {
                        _savedShortcuts.update { it.upsertByHost(host, port) }
                        logEvent(R.string.vm_quick_probe_success, host, port)
                    }
                },
                retryIntervalMs = ADB_AUTO_RECONNECT_RETRY_INTERVAL_MS,
            )
        }
    }

    private var _autoReconnectLoopStarted = false

    fun startProfileIdSync() {
        if (_profileIdSyncStarted) return
        _profileIdSyncStarted = true
        viewModelScope.launch {
            combine(adbConnected, currentTarget, _savedShortcuts) { connected, target, shortcuts ->
                Triple(connected, target, shortcuts)
            }.collect { (connected, target, shortcuts) ->
                if (!connected || target == null) return@collect
                val boundProfileId = shortcuts.firstOrNull { it.matchesAddress(target) }
                    ?.scrcpyProfileId ?: ScrcpyOptions.GLOBAL_PROFILE_ID
                if (boundProfileId != connectionState.value.adbSession.connectedScrcpyProfileId) {
                    connectionController.syncConnectedScrcpyProfileId(boundProfileId)
                    logEvent(R.string.vm_device_switched_profile, boundProfileId)
                }
            }
        }
    }

    private var _profileIdSyncStarted = false

    fun startRecentTasksAutoRefresh() {
        if (_recentTasksAutoRefreshStarted) return
        _recentTasksAutoRefreshStarted = true
        viewModelScope.launch {
            combine(adbConnected, currentTarget, _isAppInForeground) { connected, _, foreground ->
                connected && foreground
            }.collect { shouldRefresh ->
                if (!shouldRefresh) return@collect
                withContext(Dispatchers.IO) {
                    runCatching { scrcpy.listings.getRecentTasks(forceRefresh = true) }
                        .onFailure { error ->
                            logEvent(
                                R.string.vm_failed_recent_tasks_msg,
                                error.message ?: error.javaClass.simpleName,
                                level = Log.WARN,
                                error = error,
                            )
                        }
                }
            }
        }
    }

    private var _recentTasksAutoRefreshStarted = false

    fun clearPendingScrollToPreview() {
        _pendingScrollToPreview.value = false
    }

    suspend fun injectTouch(
        action: Int,
        pointerId: Long,
        x: Int,
        y: Int,
        screenWidth: Int,
        screenHeight: Int,
        pressure: Float,
        actionButton: Int = 0,
        buttons: Int = 0,
    ) {
        scrcpy.injectTouch(
            action,
            pointerId,
            x,
            y,
            screenWidth,
            screenHeight,
            pressure,
            actionButton,
            buttons,
        )
    }

    suspend fun pressBackOrTurnScreenOn(action: Int) {
        scrcpy.pressBackOrTurnScreenOn(action)
    }

    fun findCachedApp(packageName: String): Scrcpy.AppInfo? =
        scrcpy.listings.findCachedApp(packageName)

    suspend fun startApp(packageName: String) {
        scrcpy.startApp(packageName)
    }

    suspend fun startAppViaAdb(packageName: String) {
        adbCoordinator.startApp(packageName = packageName)
    }

    /**
     * 在执行 ADB 操作前检查连接状态, 如果已断开则尝试自动重连
     * @throws IllegalStateException 如果无法重连
     */
    private suspend fun ensureAdbConnectedBeforeAction() {
        val state = connectionState.value.adbSession
        if (!state.isConnected) return

        // 真实链路探测 (shell 往返): 标志位查询无法发现 TCP 半开/USB 假死,
        // 与 health check 保持一致, 避免操作直接打在假死连接上
        val isActuallyConnected = runCatching {
            connectionController.keepAliveCheck(ADB_KEEPALIVE_TIMEOUT_MS)
        }.getOrDefault(false)

        if (isActuallyConnected) return

        // 连接已断开, 尝试自动重连
        val target = state.currentTarget
        if (target != null) {
            // USB 或已断线的 SSH 隧道不做直接 TCP 重连: 清理状态并释放隧道
            if (target.connectionType == DeviceConnectionType.USB) {
                Log.w(TAG, "USB连接已断开，直接清理状态")
                connectionController.disconnectAdbConnection(
                    clearQuickOnlineForTarget = target,
                    cause = DisconnectCause.KeepAliveFailed,
                    statusLine = "ADB connection lost",
                )
                runCatching {
                    withContext(Dispatchers.IO) { UsbAdbSession.disconnect() }
                }
                throw IllegalStateException("USB连接已断开，请重新连接设备")
            }
            if (target.connectionType == DeviceConnectionType.SSH_TUNNEL && !SshTunnelSession.isAlive()) {
                Log.w(TAG, "SSH隧道已断开，清理连接状态")
                connectionController.disconnectAdbConnection(
                    clearQuickOnlineForTarget = target,
                    cause = DisconnectCause.KeepAliveFailed,
                    statusLine = "SSH tunnel lost",
                )
                throw IllegalStateException("SSH隧道已断开，请重新连接设备")
            }
            Log.w(TAG, "ADB连接已断开，尝试自动重连到 ${target.host}:${target.port}")
            try {
                connectionController.connectWithTimeout(target.host, target.port, ADB_CONNECT_TIMEOUT_MS)
                connectionController.handleAdbConnected(
                    host = target.host,
                    port = target.port,
                    scrcpyProfileId = state.connectedScrcpyProfileId,
                    deviceId = target.deviceId,
                    connectionType = target.connectionType,
                    shortcutId = target.shortcutId,
                    displayLabel = target.displayLabel,
                )
                Log.i(TAG, "ADB自动重连成功")
                AppRuntime.snackbar(R.string.vm_auto_reconnect_succeeded)
            } catch (e: Exception) {
                // 重连失败, 更新状态为断开
                connectionController.disconnectAdbConnection(
                    clearQuickOnlineForTarget = target,
                    cause = DisconnectCause.KeepAliveFailed,
                    statusLine = "ADB connection lost",
                )
                Log.e(TAG, "ADB自动重连失败", e)
                throw IllegalStateException("ADB连接已断开且自动重连失败，请手动重新连接", e)
            }
        } else {
            // 没有保存的目标, 直接断开状态
            connectionController.disconnectAdbConnection(
                cause = DisconnectCause.KeepAliveFailed,
                statusLine = "ADB connection lost",
            )
            throw IllegalStateException("ADB连接已断开，请重新连接设备")
        }
    }

    /**
     * 启动定时连接状态检测循环, 每 3 秒检测一次实际连接状态
     */
    fun startConnectionHealthCheckLoop() {
        if (_connectionHealthCheckStarted) return
        _connectionHealthCheckStarted = true
        viewModelScope.launch {
            while (_connectionHealthCheckStarted) {
                // 有连接动作在途 (USB/LAN 连接, 断开等) 时跳过本轮探测:
                // 这些动作持有 ADB 全局连接锁, 探测等锁超时会误判"已断开",
                // 进而触发断开清理, 破坏正在进行的握手 (如 USB 切换时的慢握手/授权弹窗)
                val connectionActionInFlight =
                    _adbConnecting.value || _activeDeviceActionId.value != null
                if (!connectionActionInFlight) {
                    try {
                        val state = connectionState.value.adbSession
                        if (state.isConnected) {
                            // 真实链路探测 (shell 往返): 标志位查询无法发现 TCP 半开/USB 假死
                            val isActuallyConnected = runCatching {
                                connectionController.keepAliveCheck(ADB_KEEPALIVE_TIMEOUT_MS)
                            }.getOrDefault(false)

                            if (!isActuallyConnected) {
                                // 检测到连接已断开
                                val target = state.currentTarget
                                if (target != null) {
                                    if (target.connectionType == DeviceConnectionType.USB ||
                                        (target.connectionType == DeviceConnectionType.SSH_TUNNEL && !SshTunnelSession.isAlive())
                                    ) {
                                        connectionController.disconnectAdbConnection(
                                            clearQuickOnlineForTarget = target,
                                            cause = DisconnectCause.KeepAliveFailed,
                                            statusLine = "ADB connection lost",
                                        )
                                        // 释放 USB/SSH 隧道资源 (幂等), 阻塞操作切 IO 线程
                                        runCatching {
                                            withContext(Dispatchers.IO) {
                                                UsbAdbSession.disconnect()
                                                SshTunnelSession.disconnect()
                                            }
                                        }
                                        Log.w(TAG, "定时检测：${target.connectionType} 连接已断开")
                                    } else {
                                        // LAN 连接或活跃 SSH 隧道尝试自动重连 ADB
                                        try {
                                            connectionController.connectWithTimeout(
                                                target.host,
                                                target.port,
                                                ADB_CONNECT_TIMEOUT_MS,
                                            )
                                            connectionController.handleAdbConnected(
                                                host = target.host,
                                                port = target.port,
                                                scrcpyProfileId = state.connectedScrcpyProfileId,
                                                deviceId = target.deviceId,
                                                connectionType = target.connectionType,
                                                shortcutId = target.shortcutId,
                                                displayLabel = target.displayLabel,
                                            )
                                            Log.i(TAG, "定时检测：ADB自动重连成功")
                                            // ADB 重连成功后, 智能处理 scrcpy session
                                            restartScrcpySessionIfNeeded()
                                        } catch (e: Exception) {
                                            connectionController.disconnectAdbConnection(
                                                clearQuickOnlineForTarget = target,
                                                cause = DisconnectCause.KeepAliveFailed,
                                                statusLine = "ADB connection lost",
                                            )
                                            Log.e(TAG, "定时检测：ADB自动重连失败", e)
                                        }
                                    }
                                } else {
                                    connectionController.disconnectAdbConnection(
                                        cause = DisconnectCause.KeepAliveFailed,
                                        statusLine = "ADB connection lost",
                                    )
                                }
                            }
                        }
                    } catch (_: Exception) {
                        // 忽略检测过程中的异常
                    }
                }
                delay(ADB_HEALTH_CHECK_INTERVAL_MS)
            }
        }
    }

    fun stopConnectionHealthCheckLoop() {
        _connectionHealthCheckStarted = false
    }

    private var _connectionHealthCheckStarted = false

    /**
     * ADB 重连成功后, 智能处理 scrcpy session
     * - 如果 scrcpy session 还在运行 (控制通道已失效), 自动重启 session
     * - 如果 session 已停止, 仅提示用户手动重新投屏
     */
    private fun restartScrcpySessionIfNeeded() {
        viewModelScope.launch {
            if (scrcpy.isStarted()) {
                Log.i(TAG, "ADB重连后重启scrcpy session")
                try {
                    scrcpy.stop()
                } catch (_: Exception) {
                }
                delay(300)
                try {
                    startScrcpySession()
                    AppRuntime.snackbar(R.string.vm_auto_reconnect_restart_scrcpy)
                } catch (e: Exception) {
                    Log.e(TAG, "ADB重连后重启scrcpy失败", e)
                    AppRuntime.snackbar(R.string.vm_auto_reconnect_restart_scrcpy_failed)
                }
            } else {
                AppRuntime.snackbar(R.string.vm_auto_reconnect_succeeded)
            }
        }
    }

    class Factory(
        private val scrcpy: Scrcpy,
        private val connectionServices: DeviceConnectionServices,
    ): ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T: ViewModel> create(modelClass: Class<T>): T {
            return DeviceTabViewModel(scrcpy, connectionServices) as T
        }
    }
}
