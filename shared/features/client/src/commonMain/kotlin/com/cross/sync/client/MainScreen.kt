package com.cross.sync.client

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import androidx.savedstate.serialization.SavedStateConfiguration
import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.clipboard.presentation.ClipboardScreen
import com.cross.sync.clipboard.presentation.ClipboardSectionHeader
import com.cross.sync.setting.presentation.SettingScreen
import com.cross.sync.setting.presentation.SettingViewModel
import com.cross.sync.syncing.domain.entity.ClientConnectState
import com.cross.sync.syncing.presentation.ConnectionScreen
import com.cross.sync.syncing.presentation.ConnectDeviceViewModel
import kotlinx.serialization.Serializable
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass
import org.koin.compose.koinInject

@Serializable
private data object ClipboardRoute : NavKey

@Serializable
private data object SettingsRoute : NavKey

@Serializable
private data object ConnectionRoute : NavKey

@Serializable
private data object FileTransferRoute : NavKey

@Serializable
private data object FileHistoryRoute : NavKey

enum class FileTransferMode { Send, Receive }

private val navigationConfiguration = SavedStateConfiguration {
    serializersModule = SerializersModule {
        polymorphic(NavKey::class) {
            subclass(ClipboardRoute::class)
            subclass(SettingsRoute::class)
            subclass(ConnectionRoute::class)
            subclass(FileTransferRoute::class)
            subclass(FileHistoryRoute::class)
        }
    }
}

@Composable
fun MainScreen(
    modifier: Modifier = Modifier,
    isClient: Boolean,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onPairRequested: ((() -> Unit), () -> Unit) -> Unit = { onGranted, _ -> onGranted() },
    sharedText: String? = null,
    onSharedTextHandled: () -> Unit = {},
    fileTransferRequest: FileTransferMode? = null,
    onFileTransferRequestHandled: () -> Unit = {},
    fileTransferContent: (@Composable (FileTransferMode, (FileTransferMode) -> Unit, () -> Unit, () -> Unit) -> Unit)? = null,
    fileHistoryContent: (@Composable (() -> Unit) -> Unit)? = null,
) {
    val connectDeviceViewModel: ConnectDeviceViewModel = koinInject()
    val settingViewModel: SettingViewModel = koinInject()

    val connectState by connectDeviceViewModel.state.collectAsState()
    val backStack = rememberNavBackStack(navigationConfiguration, ClipboardRoute)
    var fileMode by rememberSaveable { mutableStateOf(FileTransferMode.Send) }

    fun openFiles(mode: FileTransferMode) {
        if (fileTransferContent == null) return
        fileMode = mode
        if (backStack.lastOrNull() == FileHistoryRoute) backStack.removeLastOrNull()
        if (backStack.lastOrNull() != FileTransferRoute) backStack.add(FileTransferRoute)
    }

    LaunchedEffect(fileTransferRequest) {
        val mode = fileTransferRequest ?: return@LaunchedEffect
        openFiles(mode)
        onFileTransferRequestHandled()
    }

    LaunchedEffect(sharedText, connectState.connectState) {
        val text = sharedText ?: return@LaunchedEffect
        if (connectState.connectState is ClientConnectState.Connected) {
            connectDeviceViewModel.sendCopiedData(
                CopiedData.Text(
                    id = text.hashCode().toLong(),
                    text = text,
                    applicationId = "android.share"
                )
            )
            onSharedTextHandled()
        }
    }

    NavDisplay(
        backStack = backStack,
        modifier = modifier,
        transitionSpec = { screenTransition() },
        popTransitionSpec = { screenTransition() },
        predictivePopTransitionSpec = { screenTransition() },
    ) { key ->
        when (key) {
            ClipboardRoute -> NavEntry(key) {
                if (isClient) {
                    ClientClipboardScreen(
                        modifier = Modifier,
                        onOpenFullApp = { backStack.add(SettingsRoute) },
                        onSendToMac = connectDeviceViewModel::sendCurrentClipboardData,
                        isSendAvailable = connectState.connectState is ClientConnectState.Connected,
                        isSendingToMac = connectState.isSendingCopiedData,
                        sendErrorMessage = connectState.sendErrorMessage,
                        isSendErrorVisible = connectState.isSendErrorVisible,
                        onDismissSendError = connectDeviceViewModel::dismissSendError,
                        contentPadding = contentPadding,
                        onSendFiles = fileTransferContent?.let { { openFiles(FileTransferMode.Send) } },
                        onOpenReceivedFiles = fileTransferContent?.let { { openFiles(FileTransferMode.Receive) } },
                    )
                } else {
                    ClipboardScreen(
                        modifier = Modifier,
                        onOpenFullApp = { backStack.add(SettingsRoute) },
                        contentPadding = contentPadding,
                        headerContent = {
                            ClipboardSectionHeader(
                                title = "Home",
                                description = "Clipboard history synchronized for desktop mode.",
                                horizontalPadding = 20.dp
                            )
                        }
                    )
                }
            }

            SettingsRoute -> NavEntry(key) {
                SettingScreen(
                    modifier = Modifier.padding(contentPadding),
                    viewModel = settingViewModel,
                    onBack = { backStack.removeLastOrNull() },
                    onOpenConnection = { backStack.add(ConnectionRoute) }
                )
            }

            ConnectionRoute -> NavEntry(key) {
                ConnectionScreen(
                    modifier = Modifier,
                    connectDeviceViewModel = connectDeviceViewModel,
                    contentPadding = contentPadding,
                    onPairRequested = onPairRequested,
                    onBack = { backStack.removeLastOrNull() }
                )
            }

            FileTransferRoute -> NavEntry(key) {
                fileTransferContent?.invoke(
                    fileMode,
                    { fileMode = it },
                    { if (backStack.lastOrNull() == FileTransferRoute) backStack.removeLastOrNull() },
                    { if (fileHistoryContent != null && backStack.lastOrNull() == FileTransferRoute) backStack.add(FileHistoryRoute) },
                )
            }

            FileHistoryRoute -> NavEntry(key) {
                fileHistoryContent?.invoke {
                    if (backStack.lastOrNull() == FileHistoryRoute) backStack.removeLastOrNull()
                }
            }
            else -> NavEntry(key) {}
        }
    }
}

private fun screenTransition() =
    (fadeIn(tween(250)) + scaleIn(tween(250), initialScale = 0.96f)) togetherWith
        (fadeOut(tween(250)) + scaleOut(tween(250), targetScale = 1.04f))
