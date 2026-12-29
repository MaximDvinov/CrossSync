package com.cross.sync

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.cross.sync.client.FileTransferMode
import com.cross.sync.client.MainScreen
import com.cross.sync.syncing.data.repository.AndroidIncomingFiles
import com.cross.sync.syncing.domain.repository.SyncRepository
import com.cross.sync.syncing.network.ClipboardClient
import com.cross.sync.theme.AppTheme
import io.github.aakira.napier.DebugAntilog
import io.github.aakira.napier.Napier
import org.koin.android.ext.android.inject

class AppActivity : ComponentActivity() {
    private val clipboardClient: ClipboardClient by inject()
    private val sync: SyncRepository by inject()
    private val fileTransfer: FileTransferViewModel by viewModels {
        viewModelFactory { initializer { FileTransferViewModel(application, clipboardClient, sync) } }
    }
    private var sharedText by mutableStateOf<String?>(null)
    private var fileTransferRequest by mutableStateOf<FileTransferMode?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleIntent(intent)
        Napier.base(DebugAntilog())

        setCrossSyncContent {
            LocalNetworkPermissionGate { onPairRequested ->
                MainScreen(
                    modifier = Modifier.background(AppTheme.colors.background),
                    isClient = true,
                    contentPadding = WindowInsets.systemBars.asPaddingValues(),
                    onPairRequested = onPairRequested,
                    sharedText = sharedText,
                    onSharedTextHandled = { sharedText = null },
                    fileTransferRequest = fileTransferRequest,
                    onFileTransferRequestHandled = { fileTransferRequest = null },
                    fileTransferContent = { mode, selectMode, close, openHistory ->
                        val connection by clipboardClient.observeConnectedState().collectAsState()
                        FileTransferScreen(mode, selectMode, close, openHistory, fileTransfer, connection)
                    },
                    fileHistoryContent = { back -> FileHistoryScreen(fileTransfer, back) },
                )
                val pendingToken by clipboardClient.observeScreenRequests().collectAsState()
                pendingToken?.let { token ->
                    key(token) {
                        Dialog(onDismissRequest = { clipboardClient.consumeScreenRequest(token) }) {
                            ScreenCaptureApproval(
                                client = clipboardClient,
                                token = token,
                                onFinished = {},
                                modifier = Modifier.verticalScroll(rememberScrollState()),
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        if (intent.action == AndroidIncomingFiles.ACTION_OPEN_RECEIVED) {
            fileTransferRequest = FileTransferMode.Receive
            return
        }
        if (intent.action == "com.cross.sync.OPEN_SEND_FILES") {
            fileTransferRequest = FileTransferMode.Send
            return
        }
        val files = intent.sharedFiles()
        if (files.isNotEmpty()) {
            fileTransfer.addFiles(files)
            fileTransferRequest = FileTransferMode.Send
        } else {
            sharedText = intent.getSharedText()
        }
    }

    @Suppress("DEPRECATION")
    private fun Intent.sharedFiles(): List<Uri> {
        val streams = when (action) {
            Intent.ACTION_SEND -> listOfNotNull(getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else -> return emptyList()
        }
        val clips = clipData
        return (streams + List(clips?.itemCount ?: 0) { clips?.getItemAt(it)?.uri })
            .filterNotNull()
            .filter { it.scheme == "content" }
            .distinct()
    }

    private fun Intent.getSharedText(): String? {
        if (action != Intent.ACTION_SEND) return null

        return getCharSequenceExtra(Intent.EXTRA_TEXT)
            ?.toString()
            ?.takeIf(String::isNotBlank)
            ?: clipData
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.coerceToText(this@AppActivity)
                ?.toString()
                ?.takeIf(String::isNotBlank)
    }
}

@Composable
private fun LocalNetworkPermissionGate(
    content: @Composable (onPairRequested: ((() -> Unit), () -> Unit) -> Unit) -> Unit
) {
    val context = LocalContext.current
    var pendingPairing by remember { mutableStateOf<PendingPairing?>(null) }
    var initialRequestResolved by remember {
        mutableStateOf(!requiresLocalNetworkPermission(context))
    }
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        pendingPairing?.let { pairing ->
            if (isGranted) pairing.onGranted() else pairing.onDenied()
            pendingPairing = null
        }
        initialRequestResolved = true
    }

    LaunchedEffect(initialRequestResolved) {
        if (!initialRequestResolved) {
            launcher.launch(ACCESS_LOCAL_NETWORK_PERMISSION)
        }
    }

    if (initialRequestResolved) {
        content { onGranted, onDenied ->
            if (requiresLocalNetworkPermission(context)) {
                pendingPairing = PendingPairing(onGranted, onDenied)
                launcher.launch(ACCESS_LOCAL_NETWORK_PERMISSION)
            } else {
                onGranted()
            }
        }
    }
}

private fun requiresLocalNetworkPermission(context: android.content.Context): Boolean {
    return Build.VERSION.SDK_INT >= 37 && ContextCompat.checkSelfPermission(
        context,
        ACCESS_LOCAL_NETWORK_PERMISSION
    ) != android.content.pm.PackageManager.PERMISSION_GRANTED
}

private data class PendingPairing(
    val onGranted: () -> Unit,
    val onDenied: () -> Unit
)

private const val ACCESS_LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

internal fun ComponentActivity.setCrossSyncContent(content: @Composable () -> Unit) {
    enableEdgeToEdge()
    setContent {
        AppTheme(
            onThemeChanged = { isLight ->
                LaunchedEffect(isLight) {
                    WindowInsetsControllerCompat(window, window.decorView).apply {
                        isAppearanceLightStatusBars = isLight
                        isAppearanceLightNavigationBars = isLight
                    }
                }
            },
            content = content,
        )
    }
}
