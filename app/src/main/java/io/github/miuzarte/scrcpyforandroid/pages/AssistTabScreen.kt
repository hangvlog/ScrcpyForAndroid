package io.github.miuzarte.scrcpyforandroid.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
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
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.constants.UiSpacing
import io.github.miuzarte.scrcpyforandroid.models.ConnectionTarget
import io.github.miuzarte.scrcpyforandroid.models.DeviceShortcut
import io.github.miuzarte.scrcpyforandroid.scaffolds.SectionSmallTitle
import io.github.miuzarte.scrcpyforandroid.services.AppRuntime
import io.github.miuzarte.scrcpyforandroid.services.LocalInputService
import io.github.miuzarte.scrcpyforandroid.ui.contextClick
import io.github.miuzarte.scrcpyforandroid.widgets.PairingCard
import io.github.miuzarte.scrcpyforandroid.widgets.QuickConnectCard
import io.github.miuzarte.scrcpyforandroid.widgets.SshTunnelQuickImportCard
import io.github.miuzarte.scrcpyforandroid.widgets.rememberUuPalette
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun AssistTabScreen(
    viewModel: DeviceTabViewModel,
    bottomInnerPadding: Dp,
    isActive: Boolean,
    onTerminalGestureLockChanged: (Boolean) -> Unit,
    onCanNavigateUpChange: (Boolean) -> Unit,
    onNavigateUpActionChange: ((() -> Boolean)?) -> Unit,
    onSwitchToDevicesTab: () -> Unit,
) {
    val palette = rememberUuPalette()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var subTab by rememberSaveable { mutableIntStateOf(0) }

    val asBundle by viewModel.asBundle.collectAsState()
    val busy by viewModel.busy.collectAsState()
    val adbConnecting by viewModel.adbConnecting.collectAsState()
    val quickConnectInput by viewModel.quickConnectInput.collectAsState()

    val subLabels = listOf(
        stringResource(R.string.assist_sub_manual),
        stringResource(R.string.assist_sub_plugins),
        stringResource(R.string.main_tab_terminal),
        stringResource(R.string.main_tab_files),
    )

    LaunchedEffect(subTab) {
        if (subTab != 2) onTerminalGestureLockChanged(false)
        if (subTab != 3) {
            onCanNavigateUpChange(false)
            onNavigateUpActionChange(null)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.main_tab_assist),
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = palette.primaryText,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.pillBg)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                subLabels.forEachIndexed { idx, label ->
                    val selected = subTab == idx
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (selected) palette.card else Color.Transparent)
                            .clickable {
                                haptic.contextClick()
                                subTab = idx
                            }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) palette.accentBlue else palette.secondaryText,
                        )
                    }
                }
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (subTab) {
                0 -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 4.dp,
                            bottom = bottomInnerPadding + 16.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(UiSpacing.PageItem),
                    ) {
                        item {
                            QuickConnectCard(
                                input = quickConnectInput,
                                onValueChange = { viewModel.setQuickConnectInput(it) },
                                onFocusLost = { viewModel.saveQuickConnectInput() },
                                enabled = !adbConnecting,
                                connecting = adbConnecting,
                                onAddDevice = {
                                    val target = ConnectionTarget.unmarshalFrom(quickConnectInput)
                                        ?: return@QuickConnectCard
                                    viewModel.upsertShortcut(DeviceShortcut(addresses = listOf(target.toString())))
                                    AppRuntime.snackbar(R.string.device_added, target.host, target.port)
                                    onSwitchToDevicesTab()
                                },
                                onConnect = {
                                    val target = ConnectionTarget.unmarshalFrom(quickConnectInput)
                                        ?: return@QuickConnectCard
                                    viewModel.onQuickConnect(target)
                                    onSwitchToDevicesTab()
                                },
                                onCancelConnect = { viewModel.cancelAdbConnect() },
                                onShowQrPairing = { viewModel.startQrPairing() },
                            )
                        }
                        item {
                            SshTunnelQuickImportCard(
                                enabled = !adbConnecting && !busy,
                                onCreateEmpty = {
                                    viewModel.createEmptySshShortcut()
                                    onSwitchToDevicesTab()
                                },
                                onImportFromClipboard = {
                                    val clip = LocalInputService.getClipboardText(context).orEmpty()
                                    runCatching {
                                        viewModel.importSshShortcutFromJson(clip)
                                    }.onSuccess { imported ->
                                        AppRuntime.snackbar(R.string.ssh_device_imported, imported.displayTitle)
                                        onSwitchToDevicesTab()
                                    }.onFailure { e ->
                                        AppRuntime.snackbar(
                                            R.string.ssh_import_failed,
                                            e.message ?: e.javaClass.simpleName,
                                        )
                                    }
                                },
                            )
                        }
                        item {
                            SectionSmallTitle(stringResource(R.string.device_section_wireless_pairing))
                            PairingCard(
                                busy = busy,
                                autoDiscoverOnDialogOpen = asBundle.adbPairingAutoDiscoverOnDialogOpen,
                                onDiscoverTarget = { viewModel.onDiscoverPairingTarget() },
                                onPair = viewModel::onPair,
                            )
                        }
                    }
                }

                1 -> LocalPluginScreen(
                    bottomInnerPadding = bottomInnerPadding,
                )

                2 -> TerminalScreen(
                    bottomInnerPadding = bottomInnerPadding,
                    isActive = isActive && subTab == 2,
                    onTerminalGestureLockChanged = onTerminalGestureLockChanged,
                )

                3 -> FileManagerScreen(
                    bottomInnerPadding = bottomInnerPadding,
                    onCanNavigateUpChange = onCanNavigateUpChange,
                    onNavigateUpActionChange = onNavigateUpActionChange,
                )
            }
        }
    }
}
