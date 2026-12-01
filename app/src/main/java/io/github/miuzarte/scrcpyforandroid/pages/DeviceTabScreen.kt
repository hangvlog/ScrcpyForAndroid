package io.github.miuzarte.scrcpyforandroid.pages

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.constants.UiSpacing
import io.github.miuzarte.scrcpyforandroid.models.DeviceConnectionType
import io.github.miuzarte.scrcpyforandroid.models.DeviceShortcut
import io.github.miuzarte.scrcpyforandroid.nativecore.UsbAdbDeviceWatcher
import io.github.miuzarte.scrcpyforandroid.nativecore.UsbDeviceEvent
import io.github.miuzarte.scrcpyforandroid.password.rememberPasswordPickerEntries
import io.github.miuzarte.scrcpyforandroid.scrcpy.ClientOptions
import io.github.miuzarte.scrcpyforandroid.services.AppRuntime
import io.github.miuzarte.scrcpyforandroid.ui.contextClick
import io.github.miuzarte.scrcpyforandroid.widgets.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*

@Composable
internal fun DeviceTabScreen(
    viewModel: DeviceTabViewModel,
    bottomInnerPadding: Dp,
    onOpenReorderDevices: () -> Unit,
    onOpenAssistTab: () -> Unit,
    onPreviewGestureLockChanged: (Boolean) -> Unit = {},
    onOpenFullscreenCompat: () -> Unit = {},
) {
    val palette = rememberUuPalette()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val navigator = LocalRootNavigator.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val asBundle by viewModel.asBundle.collectAsState()
    val connectionState by viewModel.connectionState.collectAsState()
    val sessionInfo by viewModel.sessionInfo.collectAsState()
    val listingsRefreshBusy by viewModel.listingsRefreshBusy.collectAsState()
    val listingsRefreshVersion by viewModel.listingsRefreshVersion.collectAsState()
    val busy by viewModel.busy.collectAsState()
    val adbConnecting by viewModel.adbConnecting.collectAsState()
    val editingDeviceId by viewModel.editingDeviceId.collectAsState()
    val activeDeviceActionId by viewModel.activeDeviceActionId.collectAsState()
    val showRecentTasksSheet by viewModel.showRecentTasksSheet.collectAsState()
    val showAllAppsSheet by viewModel.showAllAppsSheet.collectAsState()
    val imeRequestToken by viewModel.imeRequestToken.collectAsState()
    val savedShortcuts by viewModel.savedShortcuts.collectAsState()
    val clawKitSsoState by viewModel.clawKitSsoState.collectAsState()
    val qrPairingState by viewModel.qrPairingState.collectAsState()

    val adbConnected by viewModel.adbConnected.collectAsState()
    val isQuickConnected by viewModel.isQuickConnected.collectAsState()
    val currentTarget by viewModel.currentTarget.collectAsState()
    val connectedScrcpyProfileId by viewModel.connectedScrcpyProfileId.collectAsState()
    val connectedScrcpyBundle by viewModel.connectedScrcpyBundle.collectAsState()
    val connectedScrcpyProfileName by viewModel.connectedScrcpyProfileName.collectAsState()
    val canShowPreviewControls by viewModel.canShowPreviewControls.collectAsState()
    val virtualButtonLayout by viewModel.virtualButtonLayout.collectAsState()

    var onlineExpanded by rememberSaveable { mutableStateOf(true) }
    var showSessionTools by rememberSaveable { mutableStateOf(false) }

    val usbWatcher = remember { UsbAdbDeviceWatcher(context) }
    val usbDevices by usbWatcher.devicesFlow.collectAsState()
    val usbEvents by usbWatcher.eventsFlow.collectAsState()
    LaunchedEffect(Unit) { usbWatcher.startWatching() }
    DisposableEffect(Unit) { onDispose { usbWatcher.stopWatching() } }

    val lastUsbEventSnackbarKey = remember { mutableStateOf<Pair<String, Long>?>(null) }
    LaunchedEffect(usbEvents) {
        val evt = usbEvents ?: return@LaunchedEffect
        val dev = when (evt) {
            is UsbDeviceEvent.Attached -> evt.device
            is UsbDeviceEvent.Detached -> evt.device
            else -> return@LaunchedEffect
        }
        val key = "${evt::class.simpleName}:${dev.vendorId}:${dev.productId}:${dev.deviceId}"
        val now = SystemClock.elapsedRealtime()
        val last = lastUsbEventSnackbarKey.value
        if (last?.first != key || now - last.second > 500L) {
            lastUsbEventSnackbarKey.value = key to now
            if (evt is UsbDeviceEvent.Attached) AppRuntime.snackbar(R.string.usb_device_detected)
            else AppRuntime.snackbar(R.string.usb_device_disconnected)
        }
    }

    val apps = remember(listingsRefreshVersion) { viewModel.scrcpyListings.apps }
    val recentTasks = remember(listingsRefreshVersion) { viewModel.scrcpyListings.recentTasks }

    LaunchedEffect(Unit) { viewModel.startKeepAliveLoop() }
    LaunchedEffect(Unit) { viewModel.startAutoReconnectLoop() }
    LaunchedEffect(Unit) { viewModel.startProfileIdSync() }
    LaunchedEffect(Unit) { viewModel.startRecentTasksAutoRefresh() }
    LaunchedEffect(Unit) { viewModel.startConnectionHealthCheckLoop() }

    fun openFullscreenControl() {
        if (viewModel.shouldOpenFullscreenCompat()) onOpenFullscreenCompat()
        else viewModel.openStreamActivity(context)
    }

    fun launchBrowserUrl(url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure { err ->
            AppRuntime.snackbar(R.string.sso_failed, err.message ?: err.javaClass.simpleName)
        }
    }

    DisposableEffect(Unit) {
        onDispose { onPreviewGestureLockChanged(false) }
    }

    DisposableEffect(lifecycleOwner) {
        viewModel.setAppInForeground(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.setAppInForeground(true)
                Lifecycle.Event.ON_STOP -> viewModel.setAppInForeground(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        viewModel.fullscreenRequests.collect { openFullscreenControl() }
    }

    val virtualButtonHost = remember(scope, context, viewModel) {
        object : VirtualButtonHost {
            override fun handleShowRecentTasks() {
                viewModel.showRecentTasks()
                if (viewModel.scrcpyListings.recentTasks.isEmpty() && !viewModel.listingsRefreshBusy.value) {
                    scope.launch(Dispatchers.IO) { viewModel.refreshApps() }
                    scope.launch(Dispatchers.IO) { viewModel.refreshRecentTasks() }
                }
            }

            override fun handleShowAllApps() {
                viewModel.showAllApps()
                if (viewModel.scrcpyListings.apps.isEmpty() && !viewModel.listingsRefreshBusy.value) {
                    scope.launch(Dispatchers.IO) { viewModel.refreshApps() }
                }
            }

            override fun handleToggleIme() = viewModel.toggleIme()
            override fun handlePasteLocalClipboard() {
                scope.launch { viewModel.pasteLocalClipboard(context) }
            }
        }
    }

    fun handleDevicePrimaryTap(device: DeviceShortcut) {
        val connectedToThis = adbConnected && currentTarget?.let { device.matchesAddress(it) } == true
        when {
            connectedToThis && sessionInfo != null -> openFullscreenControl()
            connectedToThis -> viewModel.startScrcpy()
            !adbConnecting && !busy -> viewModel.onDeviceAction(device)
        }
    }

    val totalOnlineCount = usbDevices.size + savedShortcuts.devices.size
    val showWelcomeLogin = !clawKitSsoState.session.isSignedIn && totalOnlineCount == 0

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background),
    ) {
        UuDevicesTopBar(
            title = stringResource(R.string.uu_controllable_devices),
            pillLabel = if (clawKitSsoState.session.isSignedIn) {
                stringResource(R.string.uu_sync_devices_pill)
            } else {
                stringResource(R.string.uu_all_devices_pill)
            },
            pillIcon = if (clawKitSsoState.session.isSignedIn) Icons.Rounded.Sync else Icons.Rounded.Devices,
            pillBusy = clawKitSsoState.busy,
            onPillClick = {
                if (clawKitSsoState.session.isSignedIn) viewModel.syncClawKitRemotePhones()
                else onOpenAssistTab()
            },
        )

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 4.dp,
                bottom = bottomInnerPadding + 20.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "update_banner") {
                UuUpdateCard(hideWhenUpToDate = true)
            }
            if (showWelcomeLogin) {
                item(key = "welcome_login") {
                    Spacer(Modifier.height(12.dp))
                    UuAccountAuthCard(
                        state = clawKitSsoState,
                        enabled = !adbConnecting && !busy,
                        isHero = true,
                        onBrowserSsoLogin = { base -> viewModel.startClawKitBrowserSso(base, ::launchBrowserUrl) },
                        onPasswordLogin = viewModel::loginClawKitWithPassword,
                        onSyncNow = viewModel::syncClawKitRemotePhones,
                        onCancel = viewModel::cancelClawKitSso,
                        onLogout = viewModel::logoutClawKitSso,
                    )
                }
            } else {
                item(key = "online_header") {
                    UuSectionHeader(
                        title = stringResource(R.string.uu_online_devices),
                        count = totalOnlineCount,
                        expanded = onlineExpanded,
                        onToggle = { onlineExpanded = !onlineExpanded },
                    )
                }

                if (onlineExpanded) {
                    usbDevices.forEachIndexed { idx, deviceInfo ->
                        val vidPid = String.format(
                            "0x%04X/0x%04X",
                            deviceInfo.device.vendorId,
                            deviceInfo.device.productId,
                        )
                        val connectedToThis = adbConnected &&
                                currentTarget?.connectionType == DeviceConnectionType.USB &&
                                currentTarget?.host == vidPid
                        val inProgress = adbConnecting && activeDeviceActionId == vidPid
                        item(key = "usb_$vidPid") {
                            UuDeviceHorizontalCard(
                                title = deviceInfo.getDisplayName(),
                                subtitle = when {
                                    inProgress -> stringResource(R.string.uu_hint_connecting)
                                    connectedToThis -> stringResource(R.string.uu_hint_tap_fullscreen)
                                    !deviceInfo.hasPermission -> stringResource(R.string.button_authorize)
                                    else -> "USB"
                                },
                                online = true,
                                connected = connectedToThis,
                                connecting = inProgress,
                                isUsb = true,
                                variantIndex = idx,
                                onClick = {
                                    when {
                                        connectedToThis && sessionInfo != null -> openFullscreenControl()
                                        connectedToThis -> viewModel.startScrcpy()
                                        !deviceInfo.hasPermission -> {
                                            AppRuntime.snackbar(R.string.usb_permission_request_hint)
                                            usbWatcher.requestUsbPermission(deviceInfo.device)
                                        }
                                        else -> viewModel.connectUsbDevice(deviceInfo)
                                    }
                                },
                                onLongClick = {},
                                onCancel = { viewModel.cancelUsbConnect() },
                                onDisconnect = { viewModel.disconnectUsbDevice() },
                            )
                        }
                    }

                    savedShortcuts.devices.forEachIndexed { idx, device ->
                        val connectedToThis = adbConnected &&
                                currentTarget?.let { device.matchesAddress(it) } == true
                        val inProgress = adbConnecting && activeDeviceActionId == device.id
                        item(key = "dev_${device.id}") {
                            if (editingDeviceId == device.id) {
                                DeviceTile(
                                    device = device,
                                    isConnected = connectedToThis,
                                    actionEnabled = !busy && !adbConnecting,
                                    actionInProgress = inProgress,
                                    editing = true,
                                    connectedAddress = currentTarget?.takeIf { device.matchesAddress(it) }?.toString(),
                                    onClick = {},
                                    onLongClick = { viewModel.setEditingDeviceId(null) },
                                    onAction = { viewModel.onDeviceAction(device) },
                                    onCancelAction = { viewModel.cancelAdbConnect() },
                                    onEditorSave = { updated ->
                                        viewModel.updateShortcut(
                                            id = device.id,
                                            name = updated.name,
                                            host = updated.host,
                                            port = updated.port,
                                            startScrcpyOnConnect = updated.startScrcpyOnConnect,
                                            openFullscreenOnStart = updated.openFullscreenOnStart,
                                            scrcpyProfileId = updated.scrcpyProfileId,
                                            addresses = updated.addresses,
                                            sshTunnel = updated.sshTunnel,
                                            updateSshTunnel = true,
                                        )
                                    },
                                    onEditorDelete = {
                                        viewModel.removeShortcut(device.id)
                                        viewModel.setEditingDeviceId(null)
                                    },
                                    onEditorCancel = { viewModel.setEditingDeviceId(null) },
                                )
                            } else {
                                UuDeviceHorizontalCard(
                                    title = device.displayTitle,
                                    subtitle = when {
                                        inProgress -> stringResource(R.string.uu_hint_waking)
                                        connectedToThis -> stringResource(R.string.uu_hint_tap_fullscreen)
                                        else -> ""
                                    },
                                    online = true,
                                    connected = connectedToThis,
                                    connecting = inProgress,
                                    isUsb = false,
                                    variantIndex = idx + usbDevices.size,
                                    onClick = { handleDevicePrimaryTap(device) },
                                    onLongClick = {
                                        if (connectedToThis) {
                                            AppRuntime.snackbar(R.string.device_cannot_modify_connected)
                                        } else {
                                            viewModel.setEditingDeviceId(device.id)
                                        }
                                    },
                                    onCancel = { viewModel.cancelAdbConnect() },
                                    onDisconnect = { viewModel.onDeviceAction(device) },
                                )
                            }
                        }
                    }
                }
            }

            if (adbConnected) {
                item(key = "active_bar") {
                    val shape = RoundedCornerShape(14.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(palette.card)
                            .border(BorderStroke(0.5.dp, palette.cardBorder), shape)
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1.3f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.accentBlue)
                                .clickable {
                                    haptic.contextClick()
                                    if (sessionInfo != null) openFullscreenControl()
                                    else viewModel.startScrcpy()
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.uu_enter_fullscreen),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.pillBg)
                                .clickable {
                                    haptic.contextClick()
                                    showSessionTools = !showSessionTools
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.uu_stream_options),
                                fontSize = 14.sp,
                                color = palette.primaryText,
                            )
                        }
                    }
                }

                if (showSessionTools) {
                    item(key = "session_tools") {
                        Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.PageItem)) {
                            if (canShowPreviewControls) {
                                PreviewCard(
                                    modifier = Modifier,
                                    sessionInfo = sessionInfo,
                                    previewHeightDp = asBundle.devicePreviewCardHeightDp.coerceAtLeast(120),
                                    onOpenFullscreen = ::openFullscreenControl,
                                    directControlEnabled = false,
                                    onInjectTouch = { action, pointerId, x, y, pressure, actionButton, buttons ->
                                        val session = sessionInfo
                                        if (session != null) {
                                            withContext(Dispatchers.IO) {
                                                viewModel.injectTouch(
                                                    action = action,
                                                    pointerId = pointerId,
                                                    x = x,
                                                    y = y,
                                                    screenWidth = session.width,
                                                    screenHeight = session.height,
                                                    pressure = pressure,
                                                    actionButton = actionButton,
                                                    buttons = buttons,
                                                )
                                            }
                                        }
                                    },
                                    onBackOrScreenOn = { action ->
                                        withContext(Dispatchers.IO) {
                                            viewModel.pressBackOrTurnScreenOn(action)
                                        }
                                    },
                                    imeRequestToken = imeRequestToken,
                                    onImeCommitText = { text ->
                                        scope.launch { viewModel.commitImeText(text) }
                                    },
                                    onImeDeleteSurroundingText = { beforeLength, _ ->
                                        submitImeDeleteSurroundingText(
                                            scrcpy = viewModel.scrcpy,
                                            beforeLength = beforeLength,
                                            afterLength = 0,
                                        )
                                    },
                                    onImeKeyEvent = { event ->
                                        submitImeKeyEvent(
                                            scrcpy = viewModel.scrcpy,
                                            event = event,
                                            keyInjectMode = sessionInfo?.keyInjectMode
                                                ?: ClientOptions.KeyInjectMode.MIXED,
                                            forwardKeyRepeat = sessionInfo?.forwardKeyRepeat ?: true,
                                        )
                                    },
                                    autoBringIntoView = false,
                                    onAutoBringIntoViewConsumed = { viewModel.clearPendingScrollToPreview() },
                                    onTouchActiveChanged = {},
                                )
                                VirtualButtonCard(
                                    busy = busy,
                                    outsideActions = virtualButtonLayout.first,
                                    moreActions = virtualButtonLayout.second,
                                    showText = asBundle.previewVirtualButtonShowText,
                                    onAction = { action ->
                                        VirtualButtonActions.perform(
                                            scope = scope,
                                            action = action,
                                            host = virtualButtonHost,
                                            onInjectKeycode = viewModel::injectVirtualKeycode,
                                        )
                                    },
                                    passwordChildren = rememberPasswordPickerEntries(),
                                    popupBottomPadding = bottomInnerPadding,
                                )
                            }
                            ConfigPanel(
                                busy = busy,
                                activeProfileId = connectedScrcpyProfileId,
                                activeBundle = connectedScrcpyBundle,
                                hideSimpleConfigItems = asBundle.hideSimpleConfigItems,
                                audioForwardingSupported = connectionState.adbSession.audioForwardingSupported,
                                cameraMirroringSupported = connectionState.adbSession.cameraMirroringSupported,
                                adbConnecting = adbConnecting,
                                isQuickConnected = isQuickConnected || (adbConnected && currentTarget?.connectionType == DeviceConnectionType.USB),
                                advancedEndActionText = connectedScrcpyProfileName,
                                allAppsEndActionText = if (listingsRefreshBusy) "..." else if (apps.isNotEmpty()) apps.size.toString() else stringResource(R.string.text_none),
                                onOpenAllApps = {
                                    viewModel.showAllApps()
                                    if (apps.isEmpty() && !listingsRefreshBusy) scope.launch(Dispatchers.IO) { viewModel.refreshApps() }
                                },
                                recentTasksEndActionText = if (listingsRefreshBusy) "..." else if (recentTasks.isNotEmpty()) recentTasks.size.toString() else stringResource(R.string.text_none),
                                onOpenRecentTasks = {
                                    viewModel.showRecentTasks()
                                    if (recentTasks.isEmpty() && !listingsRefreshBusy) scope.launch(Dispatchers.IO) { viewModel.refreshRecentTasks() }
                                },
                                onOpenAdvanced = { navigator.push(RootScreen.Advanced) },
                                onStart = viewModel::startScrcpy,
                                onStop = viewModel::stopScrcpy,
                                sessionInfo = sessionInfo,
                                onDisconnect = if (currentTarget?.connectionType == DeviceConnectionType.USB) null
                                else ({ viewModel.onDisconnectCurrent(currentTarget) }),
                                showFullscreenAction = false,
                                onOpenFullscreen = ::openFullscreenControl,
                            )
                        }
                    }
                }
            }
        }
    }

    AppListBottomSheet(
        show = showRecentTasksSheet,
        title = stringResource(R.string.bottomsheet_recent_tasks),
        loadingText = stringResource(R.string.bottomsheet_loading_tasks),
        emptyText = stringResource(R.string.bottomsheet_no_tasks),
        entries = recentTasks.map { task ->
            val app = viewModel.findCachedApp(task.packageName)
            AppListEntry(
                key = task.packageName,
                title = app?.label?.takeIf { it.isNotBlank() } ?: task.packageName,
                summary = if (app?.label != null) task.packageName else null,
                system = app?.system,
                onClick = {
                    haptic.contextClick()
                    viewModel.hideRecentTasks()
                    if (sessionInfo == null) viewModel.startScrcpy(task.packageName)
                    else viewModel.launchAppWithFallback(task.packageName)
                },
            )
        },
        refreshBusy = listingsRefreshBusy,
        onDismissRequest = { viewModel.hideRecentTasks() },
        onRefresh = { scope.launch(Dispatchers.IO) { viewModel.refreshRecentTasks() } },
    )

    AppListBottomSheet(
        show = showAllAppsSheet,
        title = stringResource(R.string.bottomsheet_all_apps),
        loadingText = stringResource(R.string.bottomsheet_loading_apps),
        emptyText = stringResource(R.string.bottomsheet_no_apps),
        entries = apps.map { app ->
            AppListEntry(
                key = app.packageName,
                title = app.label?.takeIf { it.isNotBlank() } ?: app.packageName,
                summary = if (app.label != null) app.packageName else null,
                system = app.system,
                onClick = {
                    viewModel.hideAllApps()
                    if (sessionInfo == null) viewModel.startScrcpy(app.packageName)
                    else viewModel.launchAppWithFallback(app.packageName)
                },
            )
        },
        refreshBusy = listingsRefreshBusy,
        onDismissRequest = { viewModel.hideAllApps() },
        onRefresh = { scope.launch(Dispatchers.IO) { viewModel.refreshApps() } },
    )

    QrPairingDialog(
        state = qrPairingState,
        onDismiss = { viewModel.cancelQrPairing() },
    )
}
